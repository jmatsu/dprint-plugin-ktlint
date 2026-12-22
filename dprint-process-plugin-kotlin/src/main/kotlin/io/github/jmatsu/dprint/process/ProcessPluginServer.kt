package io.github.jmatsu.dprint.process

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speaks dprint's process plugin protocol (schema version 5) over the given streams.
 * Messages are read on the calling thread; formatting runs on [executor].
 */
public class ProcessPluginServer<C>(
    private val handler: PluginHandler<C>,
    input: InputStream,
    output: OutputStream,
    private val executor: ExecutorService = defaultExecutor(),
) {
    private val reader = MessageReader(input)
    private val writer = MessageWriter(output)
    private val nextMessageId = AtomicInteger(0)
    private val configs = ConcurrentHashMap<Int, StoredConfig<C>>()
    private val runningFormats = ConcurrentHashMap<Int, RunningFormat>()
    private val pendingHostFormats = ConcurrentHashMap<Int, CompletableFuture<ByteArray?>>()

    /** Returns when the CLI asks to close or disconnects. */
    public fun run() {
        establishSchemaVersion()
        try {
            while (true) {
                val message = reader.read() ?: return
                if (!handle(message)) return
            }
        } finally {
            executor.shutdownNow()
            pendingHostFormats.values.forEach { it.cancel(false) }
        }
    }

    private fun establishSchemaVersion() {
        val request = reader.readU32()
        check(request == 0) { "Expected a schema version request of 0 but got $request" }
        writer.writeU32(0)
        writer.writeU32(SCHEMA_VERSION)
    }

    /** Returns false to stop reading. */
    private fun handle(message: Message): Boolean {
        val id = message.id
        when (val body = message.body) {
            MessageBody.Close -> {
                send(MessageBody.Success(id))
                return false
            }

            MessageBody.IsAlive -> {
                send(MessageBody.Success(id))
            }

            MessageBody.GetPluginInfo -> {
                respond(id) { json.encodeToString(handler.pluginInfo()).encodeToByteArray() }
            }

            MessageBody.GetLicenseText -> {
                respond(id) { handler.licenseText().encodeToByteArray() }
            }

            is MessageBody.RegisterConfig -> {
                reply(id) { registerConfig(body) }
            }

            is MessageBody.ReleaseConfig -> {
                configs.remove(body.configId)
                send(MessageBody.Success(id))
            }

            is MessageBody.GetConfigDiagnostics -> {
                respond(id) { json.encodeToString(storedConfig(body.configId).result.diagnostics).encodeToByteArray() }
            }

            is MessageBody.GetFileMatchingInfo -> {
                respond(id) { json.encodeToString(storedConfig(body.configId).result.fileMatching).encodeToByteArray() }
            }

            is MessageBody.GetResolvedConfig -> {
                respond(id) { handler.serializeConfig(storedConfig(body.configId).result.config).toString().encodeToByteArray() }
            }

            is MessageBody.CheckConfigUpdates -> {
                respond(id) { checkConfigUpdates(body.body) }
            }

            is MessageBody.Format -> {
                startFormat(id, body)
            }

            is MessageBody.CancelFormat -> {
                runningFormats.remove(body.messageId)?.cancel()
            }

            is MessageBody.FormatResponse -> {
                pendingHostFormats.remove(body.messageId)?.complete(body.data)
            }

            is MessageBody.Error -> {
                pendingHostFormats
                    .remove(body.messageId)
                    ?.completeExceptionally(FormatException(body.message.decodeToString()))
            }

            is MessageBody.Success, is MessageBody.DataResponse -> {
                Unit
            }

            is MessageBody.HostFormat -> {
                error("The CLI must not send host format requests to a plugin")
            }
        }
        return true
    }

    private fun registerConfig(body: MessageBody.RegisterConfig) {
        val globalConfig = json.decodeFromString<GlobalConfiguration>(body.globalConfig.decodeToString())
        val pluginConfig = json.decodeFromString<JsonObject>(body.pluginConfig.decodeToString())
        configs[body.configId] = StoredConfig(pluginConfig, globalConfig, handler.resolveConfig(pluginConfig, globalConfig))
    }

    private fun checkConfigUpdates(body: ByteArray): ByteArray {
        val message = json.decodeFromString<CheckConfigUpdatesMessage>(body.decodeToString())
        val changes = handler.checkConfigUpdates(message)
        return buildJsonObject { put("changes", JsonArray(changes.map { it.toJson() })) }.toString().encodeToByteArray()
    }

    private fun startFormat(
        id: Int,
        body: MessageBody.Format,
    ) {
        val config =
            try {
                resolveFormatConfig(body)
            } catch (e: Exception) {
                sendError(id, e)
                return
            }
        val token = CancellationToken()
        val request =
            FormatRequest(
                filePath = Path.of(body.filePath),
                fileBytes = body.fileBytes,
                range = FormatRange(body.startByteIndex, body.endByteIndex),
                configId = body.configId,
                config = config,
                token = token,
            )
        // Registered before submit so a cancel that arrives while queued is not lost.
        val running = RunningFormat(token)
        runningFormats[id] = running
        running.future =
            executor.submit {
                val response =
                    try {
                        MessageBody.FormatResponse(id, handler.format(request) { hostFormat(id, token, it) })
                    } catch (e: Throwable) {
                        errorBody(id, e)
                    } finally {
                        runningFormats.remove(id)
                    }
                if (!token.isCancelled) send(response)
            }
    }

    private fun resolveFormatConfig(body: MessageBody.Format): C {
        val stored = storedConfig(body.configId)
        val overrides = body.overrideConfig.takeIf { it.isNotEmpty() }?.let { json.decodeFromString<JsonObject>(it.decodeToString()) }
        if (overrides.isNullOrEmpty()) return stored.result.config
        return handler.resolveConfig(JsonObject(stored.pluginConfig + overrides), stored.globalConfig).config
    }

    private fun hostFormat(
        originalMessageId: Int,
        token: CancellationToken,
        request: HostFormatRequest,
    ): ByteArray? {
        val hostMessageId = nextMessageId.incrementAndGet()
        val future = CompletableFuture<ByteArray?>()
        pendingHostFormats[hostMessageId] = future
        token.onCancel {
            if (pendingHostFormats.remove(hostMessageId) != null) {
                send(MessageBody.CancelFormat(hostMessageId))
                future.cancel(false)
            }
        }
        writer.write(
            Message(
                hostMessageId,
                MessageBody.HostFormat(
                    originalMessageId = originalMessageId,
                    filePath = request.filePath.toString(),
                    startByteIndex = request.range.start,
                    endByteIndex = request.range.end,
                    overrideConfig =
                        if (request.overrideConfig.isEmpty()) {
                            ByteArray(0)
                        } else {
                            request.overrideConfig
                                .toString()
                                .encodeToByteArray()
                        },
                    fileBytes = request.fileBytes,
                ),
            ),
        )
        return try {
            future.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    private fun storedConfig(configId: Int): StoredConfig<C> =
        configs[configId] ?: throw FormatException("Configuration $configId is not registered")

    private fun respond(
        id: Int,
        data: () -> ByteArray,
    ) {
        try {
            send(MessageBody.DataResponse(id, data()))
        } catch (e: Exception) {
            sendError(id, e)
        }
    }

    private fun reply(
        id: Int,
        action: () -> Unit,
    ) {
        try {
            action()
            send(MessageBody.Success(id))
        } catch (e: Exception) {
            sendError(id, e)
        }
    }

    private fun sendError(
        id: Int,
        e: Throwable,
    ) = send(errorBody(id, e))

    private fun errorBody(
        id: Int,
        e: Throwable,
    ) = MessageBody.Error(id, (e.message ?: e.toString()).encodeToByteArray())

    private fun send(body: MessageBody) = writer.write(Message(nextMessageId.incrementAndGet(), body))

    private class StoredConfig<C>(
        val pluginConfig: JsonObject,
        val globalConfig: GlobalConfiguration,
        val result: ResolveConfigurationResult<C>,
    )

    private class RunningFormat(
        val token: CancellationToken,
    ) {
        @Volatile
        var future: Future<*>? = null

        fun cancel() {
            token.cancel()
            future?.cancel(false)
        }
    }

    public companion object {
        internal val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
                explicitNulls = true
            }

        public fun defaultExecutor(): ExecutorService =
            Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors()) { runnable ->
                Thread(runnable, "dprint-format").apply { isDaemon = true }
            }
    }
}
