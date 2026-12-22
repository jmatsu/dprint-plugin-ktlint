package io.github.jmatsu.dprint.ktlint

import io.github.jmatsu.dprint.ktlint.engine.api.EngineDiagnostic
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngine
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineException
import io.github.jmatsu.dprint.ktlint.engine.api.KtlintEngineFactory
import io.github.jmatsu.dprint.process.ConfigurationDiagnostic
import io.github.jmatsu.dprint.process.FormatException
import java.nio.file.Path

class KtlintFormatter private constructor(
    private val engine: KtlintEngine,
    private val failOnUnfixable: Boolean,
) {
    /** Returns null when ktlint made no change. */
    fun format(
        text: String,
        filePath: Path,
    ): String? {
        val outcome =
            try {
                engine.format(text, filePath)
            } catch (e: KtlintEngineException) {
                throw FormatException("$filePath:${e.message}", e)
            }
        // Like Spotless: the file is left as it was when ktlint reported something it couldn't correct.
        val uncorrected = outcome.uncorrected().distinct()
        if (failOnUnfixable && uncorrected.isNotEmpty()) {
            throw FormatException(
                uncorrected.joinToString("\n", prefix = "ktlint found errors it cannot fix:\n") {
                    "$filePath:${it.line()}:${it.column()}: ${it.detail()} (${it.ruleId()})"
                },
            )
        }
        return outcome.text().takeIf { it != text }
    }

    companion object {
        private val RULE_OR_RULESET_ID = Regex("""[A-Za-z0-9-]+(:[A-Za-z0-9-]+)?""")

        fun create(
            config: KtlintConfiguration,
            factory: KtlintEngineFactory,
        ): Pair<KtlintFormatter, List<ConfigurationDiagnostic>> {
            val diagnostics = mutableListOf<ConfigurationDiagnostic>()
            // .editorconfig property name to the dprint config key it came from, to report engine diagnostics against.
            val sources = linkedMapOf<String, String>()
            val overrides = linkedMapOf<String, String>()

            fun add(
                key: String,
                property: String,
                value: String,
            ) {
                overrides[property] = value
                sources[property] = key
            }

            config.codeStyle?.let { add("codeStyle", "ktlint_code_style", it) }
            config.lineWidth?.let { add("lineWidth", "max_line_length", it.toString()) }
            config.indentWidth?.let { add("indentWidth", "indent_size", it.toString()) }
            config.useTabs?.let { add("useTabs", "indent_style", if (it) "tab" else "space") }
            config.newLineKind?.takeIf { it != "auto" }?.let { add("newLineKind", "end_of_line", it) }
            config.rules.forEach { (id, execution) ->
                if (RULE_OR_RULESET_ID.matches(id)) {
                    add("rules.$id", "ktlint_" + id.replaceFirst(':', '_'), execution)
                } else {
                    diagnostics += ConfigurationDiagnostic("rules.$id", "Not a valid rule id ('ruleset:rule') or ruleset id")
                }
            }
            config.editorConfig.forEach { (name, value) -> add("editorConfig.$name", name, value) }

            val result = factory.create(overrides)
            diagnostics +=
                result.diagnostics().map {
                    val key = if (it.subject() == EngineDiagnostic.RULESETS) "rulesets" else sources[it.subject()] ?: it.subject()
                    ConfigurationDiagnostic(key, it.message())
                }
            return KtlintFormatter(result.engine(), config.failOnUnfixable) to diagnostics
        }
    }
}
