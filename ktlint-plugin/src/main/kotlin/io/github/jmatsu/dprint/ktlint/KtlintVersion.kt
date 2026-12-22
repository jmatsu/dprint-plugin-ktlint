package io.github.jmatsu.dprint.ktlint

/** A ktlint release this plugin can run, with the Maven coordinates of its engine. */
data class KtlintVersion(
    val value: String,
    val major: Int,
) {
    /** The adapter bundled as `/engines/<name>.jar`. */
    val adapterName: String get() = "ktlint$major"

    val engineCoordinates: List<String>
        get() {
            val group = if (major == 1) "com.pinterest.ktlint" else "io.github.ktlint.core"
            return listOf("ktlint-rule-engine", "ktlint-ruleset-standard", "ktlint-cli-ruleset-core").map { "$group:$it:$value" } +
                // ktlint logs through slf4j, which warns on stderr (shown by dprint) when it has no provider.
                "org.slf4j:slf4j-nop:$SLF4J_VERSION"
        }

    companion object {
        const val DEFAULT = "2.0.0"
        const val SUPPORTED = "1.2.0 or later 1.x, or 2.x"
        private const val SLF4J_VERSION = "2.0.17"
        private val PATTERN = Regex("""(\d+)\.(\d+)\.(\d+)([-.][0-9A-Za-z.-]+)?""")

        /** Returns null for versions without a bundled adapter. ktlint 1.0/1.1 lack the API to pass a file path with the text. */
        fun parse(value: String): KtlintVersion? {
            val (major, minor) =
                PATTERN.matchEntire(value)?.destructured?.let { (major, minor) -> major.toInt() to minor.toInt() }
                    ?: return null
            return when {
                major == 1 && minor >= 2 -> KtlintVersion(value, 1)
                major == 2 -> KtlintVersion(value, 2)
                else -> null
            }
        }
    }
}
