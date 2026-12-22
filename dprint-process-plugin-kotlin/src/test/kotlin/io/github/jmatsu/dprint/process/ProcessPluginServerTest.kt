package io.github.jmatsu.dprint.process

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProcessPluginServerTest {
    data class Config(
        val upper: Boolean,
    )

    private val formatStarted = CountDownLatch(1)
    private val releaseFormat = CountDownLatch(1)

    private val handler =
        object : PluginHandler<Config> {
            override fun pluginInfo() = PluginInfo("test", "0.0.1", "test", "", "")

            override fun licenseText() = "MIT"

            override fun resolveConfig(
                config: JsonObject,
                globalConfig: GlobalConfiguration,
            ): ResolveConfigurationResult<Config> {
                val unknown = config.keys - "upper"
                return ResolveConfigurationResult(
                    config = Config(config["upper"]?.jsonPrimitive?.content == "true"),
                    fileMatching = FileMatchingInfo(fileExtensions = listOf("txt")),
                    diagnostics = unknown.map { ConfigurationDiagnostic(it, "Unknown property") },
                )
            }

            override fun serializeConfig(config: Config): JsonElement = JsonObject(mapOf("upper" to JsonPrimitive(config.upper)))

            override fun checkConfigUpdates(message: CheckConfigUpdatesMessage) =
                listOf(ConfigChange.Remove(listOf(ConfigChangePathItem.Key("old"))))

            override fun format(
                request: FormatRequest<Config>,
                host: HostFormatter,
            ): ByteArray? =
                when (request.fileText) {
                    "block" -> {
                        formatStarted.countDown()
                        releaseFormat.await(5, TimeUnit.SECONDS)
                        "blocked".encodeToByteArray()
                    }

                    "host" -> {
                        host.format(HostFormatRequest(request.filePath, "inner".encodeToByteArray()))
                    }

                    "fail" -> {
                        throw FormatException("boom")
                    }

                    else -> {
                        val result = if (request.config.upper) request.fileText.uppercase() else request.fileText
                        result.takeIf { it != request.fileText }?.encodeToByteArray()
                    }
                }
        }

    private val cliToPlugin = PipedOutputStream()
    private val pluginToCli = PipedOutputStream()
    private val cliWriter = MessageWriter(cliToPlugin)
    private val cliReader = MessageReader(PipedInputStream(pluginToCli, 1 shl 16))
    private var nextId = 100
    private val serverThread =
        thread {
            ProcessPluginServer(handler, PipedInputStream(cliToPlugin, 1 shl 16), pluginToCli).run()
            pluginToCli.close()
        }

    @AfterTest
    fun tearDown() {
        releaseFormat.countDown()
        serverThread.join(5_000)
    }

    private fun send(body: MessageBody): Int = (nextId++).also { cliWriter.write(Message(it, body)) }

    private fun receive(): MessageBody = cliReader.read()!!.body

    private fun handshake() {
        cliWriter.writeU32(0)
        assertEquals(0, cliReader.readU32())
        assertEquals(SCHEMA_VERSION, cliReader.readU32())
    }

    private fun registerConfig(
        configId: Int,
        pluginConfig: String,
    ) {
        val id = send(MessageBody.RegisterConfig(configId, """{"lineWidth":80}""".encodeToByteArray(), pluginConfig.encodeToByteArray()))
        assertEquals(MessageBody.Success(id), receive())
    }

    private fun format(
        text: String,
        configId: Int = 1,
        override: String = "",
    ): Int =
        send(
            MessageBody.Format("/a.txt", 0, text.length, configId, override.encodeToByteArray(), text.encodeToByteArray()),
        )

    private fun close() {
        val id = send(MessageBody.Close)
        assertEquals(MessageBody.Success(id), receive())
    }

    private fun receiveJson(expectedMessageId: Int): JsonElement {
        val body = assertIs<MessageBody.DataResponse>(receive())
        assertEquals(expectedMessageId, body.messageId)
        return Json.parseToJsonElement(body.data.decodeToString())
    }

    @Test
    fun `serves plugin info, config queries and config updates`() {
        handshake()

        val infoId = send(MessageBody.GetPluginInfo)
        val info = receiveJson(infoId).jsonObject
        assertEquals("test", info["configKey"]!!.jsonPrimitive.content)
        assertEquals("false", info["supportsRangeFormatting"]!!.jsonPrimitive.content)
        assertEquals("false", info["allowPluginOverrideConfig"]!!.jsonPrimitive.content)

        send(MessageBody.GetLicenseText)
        assertEquals("MIT", assertIs<MessageBody.DataResponse>(receive()).data.decodeToString())

        registerConfig(1, """{"upper":true,"bogus":1}""")
        val diagnosticsId = send(MessageBody.GetConfigDiagnostics(1))
        assertEquals(
            "bogus",
            receiveJson(diagnosticsId)
                .jsonArray
                .single()
                .jsonObject["propertyName"]!!
                .jsonPrimitive.content,
        )

        val matchingId = send(MessageBody.GetFileMatchingInfo(1))
        assertEquals(
            "txt",
            receiveJson(matchingId)
                .jsonObject["fileExtensions"]!!
                .jsonArray
                .single()
                .jsonPrimitive.content,
        )

        val resolvedId = send(MessageBody.GetResolvedConfig(1))
        assertEquals("true", receiveJson(resolvedId).jsonObject["upper"]!!.jsonPrimitive.content)

        val updatesId = send(MessageBody.CheckConfigUpdates("""{"config":{"old":1}}""".encodeToByteArray()))
        val change =
            receiveJson(updatesId)
                .jsonObject["changes"]!!
                .jsonArray
                .single()
                .jsonObject
        assertEquals("Remove", change["kind"]!!.jsonPrimitive.content)

        val releaseId = send(MessageBody.ReleaseConfig(1))
        assertEquals(MessageBody.Success(releaseId), receive())
        val missingId = send(MessageBody.GetResolvedConfig(1))
        assertEquals(missingId, assertIs<MessageBody.Error>(receive()).messageId)

        close()
    }

    @Test
    fun `formats with stored and override config`() {
        handshake()
        registerConfig(1, """{"upper":false}""")

        val unchangedId = format("abc")
        val unchanged = assertIs<MessageBody.FormatResponse>(receive())
        assertEquals(unchangedId, unchanged.messageId)
        assertNull(unchanged.data)

        val overriddenId = format("abc", override = """{"upper":true}""")
        val overridden = assertIs<MessageBody.FormatResponse>(receive())
        assertEquals(overriddenId, overridden.messageId)
        assertContentEquals("ABC".encodeToByteArray(), overridden.data)

        val failId = format("fail")
        val failure = assertIs<MessageBody.Error>(receive())
        assertEquals(failId, failure.messageId)
        assertEquals("boom", failure.message.decodeToString())

        val unknownConfigId = format("abc", configId = 42)
        assertEquals(unknownConfigId, assertIs<MessageBody.Error>(receive()).messageId)

        close()
    }

    @Test
    fun `round-trips host format requests`() {
        handshake()
        registerConfig(1, "{}")

        val formatId = format("host")
        val hostRequest = cliReader.read()!!
        val hostBody = assertIs<MessageBody.HostFormat>(hostRequest.body)
        assertEquals(formatId, hostBody.originalMessageId)
        assertEquals("inner", hostBody.fileBytes.decodeToString())

        send(MessageBody.FormatResponse(hostRequest.id, "INNER".encodeToByteArray()))
        val response = assertIs<MessageBody.FormatResponse>(receive())
        assertEquals(formatId, response.messageId)
        assertContentEquals("INNER".encodeToByteArray(), response.data)

        close()
    }

    @Test
    fun `does not respond to cancelled formats`() {
        handshake()
        registerConfig(1, "{}")

        val cancelledId = format("block")
        assertTrue(formatStarted.await(5, TimeUnit.SECONDS))
        send(MessageBody.CancelFormat(cancelledId))
        val aliveId = send(MessageBody.IsAlive)
        assertEquals(MessageBody.Success(aliveId), receive())
        releaseFormat.countDown()

        val nextId = format("abc")
        val next = assertIs<MessageBody.FormatResponse>(receive())
        assertEquals(nextId, next.messageId, "the cancelled format must not produce a response")

        close()
    }

    @Test
    fun `parses parent pid`() {
        assertEquals(123L, ProcessPlugin.parentProcessId(arrayOf("--parent-pid", "123", "--init")))
        assertNull(ProcessPlugin.parentProcessId(arrayOf("--init")))
    }
}
