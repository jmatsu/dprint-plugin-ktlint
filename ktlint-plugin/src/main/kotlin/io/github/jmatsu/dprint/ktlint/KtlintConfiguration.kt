package io.github.jmatsu.dprint.ktlint

import io.github.jmatsu.dprint.process.ConfigurationDiagnostic
import io.github.jmatsu.dprint.process.GlobalConfiguration
import io.github.jmatsu.dprint.process.NewLineKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Null values defer to `.editorconfig` and ktlint's code style defaults. */
@Serializable
data class KtlintConfiguration(
    /** Resolved from [mavenRepositories] at runtime; see [KtlintVersion.SUPPORTED]. */
    val ktlintVersion: String = KtlintVersion.DEFAULT,
    val codeStyle: String? = null,
    val lineWidth: Int? = null,
    val indentWidth: Int? = null,
    val useTabs: Boolean? = null,
    val newLineKind: String? = null,
    val rulesets: List<String> = emptyList(),
    val mavenRepositories: List<String> = listOf(MAVEN_CENTRAL),
    /** Defaults to `$DPRINT_PLUGIN_KTLINT_MAVEN_LOCAL_REPOSITORY`, then `~/.m2/repository`. */
    val mavenLocalRepository: String? = null,
    /** `<ruleSetId>` or `<ruleSetId>:<ruleId>` to `enabled` / `disabled`. */
    val rules: Map<String, String> = emptyMap(),
    /** Extra `.editorconfig` properties declared by the loaded rules, e.g. `ktlint_function_naming_ignore_when_annotated_with`. */
    val editorConfig: Map<String, String> = emptyMap(),
    val failOnUnfixable: Boolean = false,
) {
    companion object {
        const val MAVEN_CENTRAL = "https://repo.maven.apache.org/maven2"
        val CODE_STYLES = setOf("ktlint_official", "intellij_idea", "android_studio")

        fun parse(
            config: JsonObject,
            global: GlobalConfiguration,
        ): Pair<KtlintConfiguration, List<ConfigurationDiagnostic>> {
            val parser = Parser(config)
            val result =
                KtlintConfiguration(
                    ktlintVersion =
                        parser.string("ktlintVersion")?.also {
                            if (KtlintVersion.parse(it) == null) {
                                parser.diagnostics +=
                                    ConfigurationDiagnostic(
                                        "ktlintVersion",
                                        "Unsupported ktlint version '$it'; expected ${KtlintVersion.SUPPORTED}",
                                    )
                            }
                        } ?: KtlintVersion.DEFAULT,
                    codeStyle = parser.string("codeStyle")?.also { parser.requireOneOf("codeStyle", it, CODE_STYLES) },
                    lineWidth = parser.int("lineWidth") ?: global.lineWidth,
                    indentWidth = parser.int("indentWidth") ?: global.indentWidth,
                    useTabs = parser.boolean("useTabs") ?: global.useTabs,
                    newLineKind =
                        parser.string("newLineKind")?.also { parser.requireOneOf("newLineKind", it, setOf("auto", "lf", "crlf")) }
                            ?: global.newLineKind?.toEditorConfigValue(),
                    rulesets = parser.stringList("rulesets") ?: emptyList(),
                    mavenRepositories = parser.stringList("mavenRepositories") ?: listOf(MAVEN_CENTRAL),
                    mavenLocalRepository = parser.string("mavenLocalRepository"),
                    rules =
                        parser.stringMap("rules") { value ->
                            when {
                                value is JsonPrimitive && value.booleanOrNull != null -> if (value.booleanOrNull!!) "enabled" else "disabled"
                                value is JsonPrimitive && value.isString && value.content in setOf("enabled", "disabled") -> value.content
                                else -> null
                            }
                        } ?: emptyMap(),
                    editorConfig = parser.stringMap("editorConfig") { (it as? JsonPrimitive)?.content } ?: emptyMap(),
                    failOnUnfixable = parser.boolean("failOnUnfixable") ?: false,
                )
            parser.reportUnknownKeys()
            return result to parser.diagnostics
        }

        private fun NewLineKind.toEditorConfigValue(): String? =
            when (this) {
                NewLineKind.LineFeed -> "lf"
                NewLineKind.CarriageReturnLineFeed -> "crlf"
                NewLineKind.Auto, NewLineKind.System -> null
            }
    }

    private class Parser(
        private val config: JsonObject,
    ) {
        val diagnostics = mutableListOf<ConfigurationDiagnostic>()
        private val consumed = mutableSetOf<String>()

        private fun <T> read(
            key: String,
            expected: String,
            convert: (JsonElement) -> T?,
        ): T? {
            consumed += key
            val element = config[key] ?: return null
            return convert(element) ?: run {
                diagnostics += ConfigurationDiagnostic(key, "Expected $expected")
                null
            }
        }

        fun string(key: String) = read(key, "a string") { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }

        fun int(key: String) =
            read(key, "a positive integer") { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull?.takeIf { v -> v > 0 } }

        fun boolean(key: String) = read(key, "a boolean") { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.booleanOrNull }

        fun stringList(key: String) =
            read(key, "an array of strings") { element ->
                (element as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return@read null }
            }

        fun stringMap(
            key: String,
            value: (JsonElement) -> String?,
        ) = read(key, "an object") { element ->
            (element as? JsonObject)
                ?.mapNotNull { (name, raw) ->
                    value(raw)?.let { name to it } ?: run {
                        diagnostics += ConfigurationDiagnostic("$key.$name", "Unsupported value: $raw")
                        null
                    }
                }?.toMap()
        }

        fun requireOneOf(
            key: String,
            value: String,
            allowed: Set<String>,
        ) {
            if (value !in
                allowed
            ) {
                diagnostics += ConfigurationDiagnostic(key, "Expected one of ${allowed.joinToString()}, but got '$value'")
            }
        }

        fun reportUnknownKeys() {
            (config.keys - consumed).forEach { diagnostics += ConfigurationDiagnostic(it, "Unknown property in configuration") }
        }
    }
}
