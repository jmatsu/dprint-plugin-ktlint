package io.github.jmatsu.dprint.ktlint

import java.nio.file.Path
import kotlin.io.path.Path

/**
 * Locations on the host machine. Paths must be absolute or start with `~/`: the plugin runs inside its extracted zip,
 * and dprint does not tell where the config file is.
 */
class PluginEnvironment(
    private val env: (String) -> String? = System::getenv,
    private val home: String = System.getProperty("user.home"),
    private val osName: String = System.getProperty("os.name"),
) {
    /** Plugin-owned cache, e.g. resolved ruleset classpaths. */
    val cacheDir: Path by lazy {
        env(CACHE_DIR_ENV)?.let { absolutePath(it) ?: throw IllegalArgumentException("$CACHE_DIR_ENV must be an absolute path: $it") }
            ?: osCacheDir().resolve("dprint-plugin-ktlint")
    }

    /** Used when the dprint config does not set `mavenLocalRepository`; shared with Maven by default. */
    val defaultMavenLocalRepository: Path by lazy {
        env(MAVEN_LOCAL_REPOSITORY_ENV)?.let {
            absolutePath(it) ?: throw IllegalArgumentException("$MAVEN_LOCAL_REPOSITORY_ENV must be an absolute path: $it")
        } ?: Path(home, ".m2", "repository")
    }

    /** Returns null for relative paths. */
    fun absolutePath(path: String): Path? {
        val expanded = if (path == "~" || path.startsWith("~/")) Path(home, path.removePrefix("~").removePrefix("/")) else Path(path)
        return expanded.takeIf { it.isAbsolute }?.normalize()
    }

    private fun osCacheDir(): Path {
        val os = osName.lowercase()
        return when {
            os.contains("mac") -> Path(home, "Library", "Caches")
            os.contains("win") -> env("LOCALAPPDATA")?.let(::Path) ?: Path(home, "AppData", "Local")
            else -> env("XDG_CACHE_HOME")?.let(::absolutePath) ?: Path(home, ".cache")
        }
    }

    companion object {
        const val CACHE_DIR_ENV = "DPRINT_PLUGIN_KTLINT_CACHE_DIR"
        const val MAVEN_LOCAL_REPOSITORY_ENV = "DPRINT_PLUGIN_KTLINT_MAVEN_LOCAL_REPOSITORY"
    }
}
