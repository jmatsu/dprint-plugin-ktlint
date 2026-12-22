package io.github.jmatsu.dprint.ktlint

import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PluginEnvironmentTest {
    private fun environment(
        os: String,
        vararg env: Pair<String, String>,
    ) = PluginEnvironment(env = env.toMap()::get, home = "/home/me", osName = os)

    @Test
    fun `uses the platform cache directory`() {
        assertEquals(Path("/home/me/.cache/dprint-plugin-ktlint"), environment("Linux").cacheDir)
        assertEquals(Path("/xdg/dprint-plugin-ktlint"), environment("Linux", "XDG_CACHE_HOME" to "/xdg").cacheDir)
        // The XDG spec says relative values are invalid and must be ignored.
        assertEquals(Path("/home/me/.cache/dprint-plugin-ktlint"), environment("Linux", "XDG_CACHE_HOME" to "xdg").cacheDir)
        assertEquals(Path("/home/me/Library/Caches/dprint-plugin-ktlint"), environment("Mac OS X").cacheDir)
        assertEquals(Path("/home/me/AppData/Local/dprint-plugin-ktlint"), environment("Windows 11").cacheDir)
    }

    @Test
    fun `honors environment overrides`() {
        val env =
            environment(
                "Linux",
                PluginEnvironment.CACHE_DIR_ENV to "~/cache",
                PluginEnvironment.MAVEN_LOCAL_REPOSITORY_ENV to "/srv/m2",
            )
        assertEquals(Path("/home/me/cache"), env.cacheDir)
        assertEquals(Path("/srv/m2"), env.defaultMavenLocalRepository)
        assertEquals(Path("/home/me/.m2/repository"), environment("Linux").defaultMavenLocalRepository)
        assertFailsWith<IllegalArgumentException> { environment("Linux", PluginEnvironment.CACHE_DIR_ENV to "relative").cacheDir }
    }

    @Test
    fun `expands the home directory and rejects relative paths`() {
        val env = environment("Linux")
        assertEquals(Path("/home/me/rules.jar"), env.absolutePath("~/rules.jar"))
        assertEquals(Path("/opt/rules.jar"), env.absolutePath("/opt/./rules.jar"))
        assertNull(env.absolutePath("rules.jar"))
        assertNull(env.absolutePath("~user/rules.jar"))
    }
}
