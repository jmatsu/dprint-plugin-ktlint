package io.github.jmatsu.dprint.ktlint

import io.github.jmatsu.dprint.process.CancellationToken
import io.github.jmatsu.dprint.process.FormatException
import io.github.jmatsu.dprint.process.FormatRange
import io.github.jmatsu.dprint.process.FormatRequest
import io.github.jmatsu.dprint.process.GlobalConfiguration
import io.github.jmatsu.dprint.process.HostFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Ktlint1PluginHandlerTest : KtlintPluginHandlerTest(ktlintVersion = "1.8.0", otherMajor = "ktlint2")

class Ktlint2PluginHandlerTest : KtlintPluginHandlerTest(ktlintVersion = "2.0.0", otherMajor = "ktlint1")

/** Runs every scenario against each supported ktlint major version. */
abstract class KtlintPluginHandlerTest(
    private val ktlintVersion: String,
    otherMajor: String,
) {
    private val testCacheDir: String = System.getProperty("dprint.ktlint.testCacheDir")
    private val environment =
        PluginEnvironment(
            env =
                mapOf(
                    PluginEnvironment.CACHE_DIR_ENV to "$testCacheDir/plugin",
                    PluginEnvironment.MAVEN_LOCAL_REPOSITORY_ENV to "$testCacheDir/m2",
                )::get,
        )
    private val handler = KtlintPluginHandler(environment, GradleResolvedEngines)
    private val major = KtlintVersion.parse(ktlintVersion)!!.adapterName
    private val rulesetJar = GradleResolvedEngines.classpath("dprint.ktlint.testRuleset.$major").single()
    private val otherMajorRulesetJar = GradleResolvedEngines.classpath("dprint.ktlint.testRuleset.$otherMajor").single()

    // A directory without .editorconfig so this repository's settings don't leak into the tests.
    private val workDir: Path = createTempDirectory("dprint-ktlint-test")

    private fun resolve(
        config: String = "{}",
        global: GlobalConfiguration = GlobalConfiguration(),
    ) = handler.resolveConfig(withVersion(config), global)

    private fun withVersion(config: String): JsonObject {
        val json = Json.parseToJsonElement(config).jsonObject
        return if ("ktlintVersion" in json) json else JsonObject(json + ("ktlintVersion" to JsonPrimitive(ktlintVersion)))
    }

    private fun format(
        text: String,
        config: String = "{}",
        fileName: String = "Sample.kt",
        global: GlobalConfiguration = GlobalConfiguration(),
        range: FormatRange? = null,
    ): String? {
        val resolved = resolve(config, global)
        assertEquals(emptyList(), resolved.diagnostics)
        val bytes = text.encodeToByteArray()
        val request =
            FormatRequest(
                filePath = workDir.resolve(fileName),
                fileBytes = bytes,
                range = range ?: FormatRange(0, bytes.size),
                configId = 1,
                config = resolved.config,
                token = CancellationToken(),
            )
        return handler.format(request, HostFormatter { error("unused") })?.decodeToString()
    }

    private fun diagnosticsOf(config: String) = resolve(config).diagnostics.map { it.propertyName to it.message }

    @Test
    fun `formats kotlin with the standard ruleset`() {
        assertEquals("fun foo() {}\n", format("fun  foo( ) {}\n"))
        assertNull(format("fun foo() {}\n"))
    }

    @Test
    fun `formats kotlin script files`() {
        assertEquals("println(\"a\")\n", format("println( \"a\" )\n", fileName = "build.gradle.kts"))
    }

    @Test
    fun `skips range formatting`() {
        assertNull(format("fun  foo( ) {}\n", range = FormatRange(0, 3)))
    }

    @Test
    fun `applies dprint global indent settings`() {
        val text = "fun foo() {\n  val a = 1\n}\n"
        assertEquals("fun foo() {\n    val a = 1\n}\n", format(text, global = GlobalConfiguration(indentWidth = 4)))
        assertNull(format(text, global = GlobalConfiguration(indentWidth = 2)))
        assertNull(format(text, config = """{"indentWidth":2}""", global = GlobalConfiguration(indentWidth = 4)))
    }

    @Test
    fun `respects editorconfig next to the file`() {
        workDir.resolve(".editorconfig").writeText("root = true\n[*.kt]\nindent_size = 2\n")
        assertNull(format("fun foo() {\n  val a = 1\n}\n"))
    }

    @Test
    fun `disables rules and rulesets`() {
        val text = "import a.*\n\nfun foo() = 1\n"
        assertFailsWith<FormatException> { format(text, """{"failOnUnfixable":true}""") }
        assertNull(format(text, """{"failOnUnfixable":true,"rules":{"standard:no-wildcard-imports":"disabled"}}"""))
        assertNull(format("fun  foo( ) {}\n", """{"rules":{"standard":false}}"""))
    }

    @Test
    fun `loads an external ruleset jar`() {
        assertEquals("// TODO: later\nval a = 1\n", format("// XXX: later\nval a = 1\n", """{"rulesets":["$rulesetJar"]}"""))
        assertEquals(
            "// TODO: later\nval a = 1\n",
            format("// FIXME: later\nval a = 1\n", """{"rulesets":["$rulesetJar"],"editorConfig":{"dprint_test_marker":"FIXME"}}"""),
        )
        assertNull(
            format("// XXX: later\nval a = 1\n", """{"rulesets":["$rulesetJar"],"rules":{"dprint-test:marker-comment":"disabled"}}"""),
        )
    }

    @Test
    fun `warns about rulesets built for the other ktlint major`() {
        val diagnostic = diagnosticsOf("""{"rulesets":["$otherMajorRulesetJar"]}""").single()
        assertEquals("rulesets", diagnostic.first)
        assertTrue(diagnostic.second.contains("does not declare"), diagnostic.second)
    }

    @Test
    fun `fails on unfixable errors only when asked`() {
        val text = "val forbidden = 1\n"
        assertNull(format(text, """{"rulesets":["$rulesetJar"]}"""))
        val error = assertFailsWith<FormatException> { format(text, """{"rulesets":["$rulesetJar"],"failOnUnfixable":true}""") }
        assertTrue(error.message!!.contains("dprint-test:no-forbidden"), error.message)
    }

    @Test
    fun `reports parse errors`() {
        assertFailsWith<FormatException> { format("fun {\n") }
    }

    @Test
    fun `reports configuration problems`() {
        assertEquals(listOf("bogus" to "Unknown property in configuration"), diagnosticsOf("""{"bogus":1}"""))
        assertEquals("codeStyle", diagnosticsOf("""{"codeStyle":"google"}""").single().first)
        assertEquals("lineWidth", diagnosticsOf("""{"lineWidth":"120"}""").single().first)
        assertEquals("ktlintVersion", diagnosticsOf("""{"ktlintVersion":"1.1.1"}""").single().first)
        assertEquals("rules.not valid", diagnosticsOf("""{"rules":{"not valid":"disabled"}}""").single().first)
        assertEquals("rules.standard:indent", diagnosticsOf("""{"rules":{"standard:indent":"off"}}""").single().first)
        assertEquals("editorConfig.unknown_property", diagnosticsOf("""{"editorConfig":{"unknown_property":"x"}}""").single().first)
        assertEquals("editorConfig.max_line_length", diagnosticsOf("""{"editorConfig":{"max_line_length":"wide"}}""").single().first)
        assertEquals("mavenLocalRepository", diagnosticsOf("""{"mavenLocalRepository":"relative/m2"}""").single().first)
        assertTrue(diagnosticsOf("""{"rulesets":["relative/rules.jar"]}""").single().second.contains("absolute"))
        assertTrue(diagnosticsOf("""{"rulesets":["/does/not/exist.jar"]}""").single().second.contains("not found"))
        assertNull(resolve("""{"bogus":1}""").config.formatter)
    }

    @Test
    fun `serializes the resolved configuration`() {
        val json = handler.serializeConfig(resolve("""{"codeStyle":"intellij_idea"}""", GlobalConfiguration(lineWidth = 100)).config) as JsonObject
        assertEquals("\"intellij_idea\"", json["codeStyle"].toString())
        assertEquals("100", json["lineWidth"].toString())
        assertEquals("\"$ktlintVersion\"", json["ktlintVersion"].toString())
    }

    @Test
    fun `isolates the engine from the plugin's own classes`() {
        val engine =
            EngineLoader(GradleResolvedEngines, environment, Path.of(testCacheDir, "isolation")).load(
                EngineSpec(KtlintVersion.parse(ktlintVersion)!!, emptyList(), emptyList(), Path.of(testCacheDir, "m2")),
            )
        val engineLoader = engine.factory.javaClass.classLoader
        // ktlint 2 depends on kotlinx-serialization itself; it must get its own copy, not the plugin's.
        runCatching { engineLoader.loadClass("kotlinx.serialization.json.Json") }.getOrNull()?.let { assertNotSame(Json::class.java, it) }
        assertFailsWith<ClassNotFoundException> { engineLoader.loadClass("org.eclipse.aether.RepositorySystem") }
        assertNotSame(Unit::class.java, engineLoader.loadClass("kotlin.Unit"), "ktlint must run on its own Kotlin stdlib")
    }
}
