package io.github.jmatsu.dprint.ktlint

import io.github.jmatsu.dprint.process.ConfigurationDiagnostic
import io.github.jmatsu.dprint.process.FileMatchingInfo
import io.github.jmatsu.dprint.process.FormatException
import io.github.jmatsu.dprint.process.FormatRequest
import io.github.jmatsu.dprint.process.GlobalConfiguration
import io.github.jmatsu.dprint.process.HostFormatter
import io.github.jmatsu.dprint.process.PluginHandler
import io.github.jmatsu.dprint.process.PluginInfo
import io.github.jmatsu.dprint.process.ResolveConfigurationResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

class ResolvedConfig(
    val config: KtlintConfiguration,
    /** Null when the configuration has errors; dprint reports the diagnostics and does not format. */
    val formatter: KtlintFormatter?,
)

class KtlintPluginHandler(
    private val environment: PluginEnvironment = PluginEnvironment(),
    resolver: ArtifactResolver = MavenArtifactResolver(environment.cacheDir.resolve("classpaths")),
) : PluginHandler<ResolvedConfig> {
    private val engineLoader = EngineLoader(resolver, environment, environment.cacheDir.resolve("engines"))
    private val formatters =
        ConcurrentHashMap<EngineSpec, ConcurrentHashMap<KtlintConfiguration, Pair<KtlintFormatter, List<ConfigurationDiagnostic>>>>()

    override fun pluginInfo() =
        PluginInfo(
            name = "dprint-plugin-ktlint",
            version = VERSION,
            configKey = "ktlint",
            helpUrl = "https://github.com/jmatsu/dprint-plugin-ktlint",
            configSchemaUrl = "",
        )

    override fun licenseText(): String =
        listOf("/META-INF/dprint-plugin-ktlint/LICENSE", "/META-INF/third-party/THIRD-PARTY-NOTICES.txt")
            .mapNotNull { path -> javaClass.getResourceAsStream(path)?.use { it.readBytes().decodeToString() } }
            .joinToString("\n")

    override fun resolveConfig(
        config: JsonObject,
        globalConfig: GlobalConfiguration,
    ): ResolveConfigurationResult<ResolvedConfig> {
        val (ktlintConfig, parseDiagnostics) = KtlintConfiguration.parse(config, globalConfig)
        val diagnostics = parseDiagnostics.toMutableList()
        val mavenLocalRepository =
            ktlintConfig.mavenLocalRepository?.let { configured ->
                environment.absolutePath(configured).also {
                    if (it ==
                        null
                    ) {
                        diagnostics += ConfigurationDiagnostic("mavenLocalRepository", "Must be absolute or start with ~/: $configured")
                    }
                }
            } ?: environment.defaultMavenLocalRepository
        val formatter =
            if (diagnostics.isEmpty()) {
                val spec =
                    EngineSpec(
                        ktlintVersion = KtlintVersion.parse(ktlintConfig.ktlintVersion)!!,
                        rulesets = ktlintConfig.rulesets,
                        mavenRepositories = ktlintConfig.mavenRepositories,
                        mavenLocalRepository = mavenLocalRepository,
                    )
                try {
                    val engine = engineLoader.load(spec)
                    formatters
                        .computeIfAbsent(spec) { ConcurrentHashMap() }
                        .computeIfAbsent(ktlintConfig) {
                            val (formatter, formatterDiagnostics) = KtlintFormatter.create(it, engine.factory)
                            formatter to
                                engine.warnings.map { warning -> ConfigurationDiagnostic("rulesets", warning) } + formatterDiagnostics
                        }.also { diagnostics += it.second }
                        .first
                } catch (e: EngineLoadException) {
                    diagnostics +=
                        ConfigurationDiagnostic(if (spec.rulesets.isEmpty()) "ktlintVersion" else "rulesets", e.message.orEmpty())
                    null
                }
            } else {
                null
            }
        return ResolveConfigurationResult(
            config = ResolvedConfig(ktlintConfig, formatter.takeIf { diagnostics.isEmpty() }),
            fileMatching = FileMatchingInfo(fileExtensions = listOf("kt", "kts")),
            diagnostics = diagnostics,
        )
    }

    // Defaults included: dprint shows this as the effective configuration.
    override fun serializeConfig(config: ResolvedConfig): JsonElement =
        resolvedConfigJson.encodeToJsonElement(KtlintConfiguration.serializer(), config.config)

    override fun format(
        request: FormatRequest<ResolvedConfig>,
        host: HostFormatter,
    ): ByteArray? {
        // ktlint rewrites whole files; formatting a range could change code outside of it.
        if (!request.isWholeFile) return null
        val formatter = request.config.formatter ?: throw FormatException("The ktlint configuration has errors")
        if (request.token.isCancelled) return null
        return formatter.format(request.fileText, request.filePath)?.encodeToByteArray()
    }

    companion object {
        private val resolvedConfigJson = Json { encodeDefaults = true }

        val VERSION: String =
            Properties()
                .apply { KtlintPluginHandler::class.java.getResourceAsStream("/dprint-plugin-ktlint.properties")?.use(::load) }
                .getProperty("version", "0.0.0")
    }
}
