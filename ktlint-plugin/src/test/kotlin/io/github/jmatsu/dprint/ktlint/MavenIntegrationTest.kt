package io.github.jmatsu.dprint.ktlint

import io.github.jmatsu.dprint.process.GlobalConfiguration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import kotlin.test.Test
import kotlin.test.assertEquals

/** Resolves real engines and rulesets from Maven Central; enable with -PmavenIntegrationTest. */
class MavenIntegrationTest {
    private val testCacheDir: String = System.getProperty("dprint.ktlint.testCacheDir")
    private val handler =
        KtlintPluginHandler(
            PluginEnvironment(
                env =
                    mapOf(
                        PluginEnvironment.CACHE_DIR_ENV to "$testCacheDir/maven-it/plugin",
                        PluginEnvironment.MAVEN_LOCAL_REPOSITORY_ENV to "$testCacheDir/maven-it/m2",
                    )::get,
            ),
        )

    @BeforeEach
    fun requireOptIn() {
        assumeTrue(System.getProperty("dprint.ktlint.mavenIntegrationTest") == "true")
    }

    private fun diagnosticsOf(config: String) =
        handler.resolveConfig(Json.parseToJsonElement(config).jsonObject, GlobalConfiguration()).diagnostics

    @Test
    fun `resolves ktlint 1 with a ruleset built for it`() {
        assertEquals(emptyList(), diagnosticsOf("""{"ktlintVersion":"1.8.0","rulesets":["io.nlopez.compose.rules:ktlint:0.5.6"]}"""))
    }

    @Test
    fun `resolves ktlint 2 with a ruleset built for it`() {
        assertEquals(emptyList(), diagnosticsOf("""{"ktlintVersion":"2.0.0","rulesets":["io.nlopez.compose.rules:ktlint:0.7.0"]}"""))
    }

    @Test
    fun `resolves the oldest supported ktlint`() {
        assertEquals(emptyList(), diagnosticsOf("""{"ktlintVersion":"1.2.0"}"""))
    }
}
