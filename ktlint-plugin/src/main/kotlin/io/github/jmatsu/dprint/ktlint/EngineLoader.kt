package io.github.jmatsu.dprint.ktlint

import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineFactory
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile

data class EngineSpec(
    val ktlintVersion: KtlintVersion,
    val rulesets: List<String>,
    val mavenRepositories: List<String>,
    val mavenLocalRepository: Path,
)

class LoadedEngine(
    val factory: KtlintEngineFactory,
    val warnings: List<String>,
)

class EngineLoadException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Builds one class loader per [EngineSpec] holding the bundled adapter, the chosen ktlint and the rulesets.
 * Rulesets live next to ktlint rather than below it, so their ktlint and Kotlin dependencies mediate to the engine's.
 */
class EngineLoader(
    private val resolver: ArtifactResolver,
    private val environment: PluginEnvironment,
    private val adapterDir: Path,
) {
    private val engines = ConcurrentHashMap<EngineSpec, LoadedEngine>()
    private val adapters = ConcurrentHashMap<String, Path>()

    fun load(spec: EngineSpec): LoadedEngine = engines.computeIfAbsent(spec, ::doLoad)

    private fun doLoad(spec: EngineSpec): LoadedEngine {
        val version = spec.ktlintVersion
        val (coordinates, paths) = spec.rulesets.partition(::isMavenCoordinate)
        val jars = paths.map(::toJarPath)
        val resolved =
            try {
                resolver.resolve(version.engineCoordinates + coordinates, spec.mavenRepositories, spec.mavenLocalRepository)
            } catch (e: Exception) {
                throw EngineLoadException(
                    "Failed to resolve ktlint ${version.value}${coordinates.joinToString { ", $it" }}: ${e.message}",
                    e,
                )
            }

        val classpath = listOf(adapterJar(version)) + resolved.map { it.path } + jars
        val loader =
            URLClassLoader(
                "ktlint-${version.value}",
                classpath.map { it.toUri().toURL() }.toTypedArray(),
                ApiOnlyClassLoader(javaClass.classLoader),
            )
        val factory =
            ServiceLoader.load(KtlintEngineFactory::class.java, loader).firstOrNull()
                ?: throw EngineLoadException("The ktlint ${version.major}.x adapter is missing from the plugin")

        val service = factory.ruleSetProviderService()
        val rulesetRoots =
            coordinates.associateWith { coordinate ->
                resolved.firstOrNull { it.module == coordinate.split(':').take(2).joinToString(":") }?.path
            }
        val warnings =
            jars.filterNot { declaresService(it, service) }.map { "$it does not declare a $service service" } +
                rulesetRoots.filter { (_, root) -> root == null || !declaresService(root, service) }.keys.map {
                    "$it does not declare a $service service; is it built for ktlint ${version.major}.x?"
                }
        return LoadedEngine(factory, warnings)
    }

    private fun toJarPath(entry: String): Path {
        val path = environment.absolutePath(entry) ?: throw EngineLoadException("Ruleset path must be absolute or start with ~/: $entry")
        if (!path.isRegularFile()) throw EngineLoadException("Ruleset jar not found: $entry")
        return path
    }

    /** Class loaders cannot read nested jars, so the bundled adapter is extracted, keyed by its content. */
    private fun adapterJar(version: KtlintVersion): Path =
        adapters.computeIfAbsent(version.adapterName) { name ->
            val bytes =
                javaClass.getResourceAsStream("/engines/$name.jar")?.use { it.readBytes() }
                    ?: throw EngineLoadException("The ktlint ${version.major}.x adapter is missing from the plugin")
            val digest =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                    .take(16)
            val target = adapterDir.resolve("$name-$digest.jar")
            if (!target.isRegularFile()) {
                adapterDir.createDirectories()
                val temp = Files.createTempFile(adapterDir, name, ".tmp")
                Files.write(temp, bytes)
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
            target
        }

    private fun declaresService(
        jar: Path,
        service: String,
    ): Boolean = JarFile(jar.toFile()).use { it.getEntry("META-INF/services/$service") != null }

    companion object {
        private val COORDINATE = Regex("""[^:/\\\s]+(:[^:/\\\s]+){2,4}""")

        fun isMavenCoordinate(entry: String): Boolean = !entry.endsWith(".jar") && COORDINATE.matches(entry)
    }
}

/**
 * The engine's parent: the JDK plus the engine API from the plugin, nothing else. ktlint then runs on the Kotlin
 * stdlib it was built with, and the plugin's own dependencies (kotlinx-serialization, Maven Resolver) stay invisible.
 */
private class ApiOnlyClassLoader(
    private val plugin: ClassLoader,
) : ClassLoader("ktlint-engine-api", getPlatformClassLoader()) {
    override fun loadClass(
        name: String,
        resolve: Boolean,
    ): Class<*> = if (name.startsWith(API_PACKAGE)) plugin.loadClass(name) else super.loadClass(name, resolve)

    private companion object {
        val API_PACKAGE = KtlintEngineFactory::class.java.packageName + "."
    }
}
