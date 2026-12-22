package io.github.jmatsu.dprint.process

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

internal const val SCHEMA_VERSION = 5
private const val SUCCESS_BYTES = -1 // 0xFFFFFFFF

internal class Message(
    val id: Int,
    val body: MessageBody,
)

internal sealed interface MessageBody {
    val kind: Int

    data class Success(
        val messageId: Int,
    ) : MessageBody {
        override val kind = 0
    }

    class DataResponse(
        val messageId: Int,
        val data: ByteArray,
    ) : MessageBody {
        override val kind = 1
    }

    class Error(
        val messageId: Int,
        val message: ByteArray,
    ) : MessageBody {
        override val kind = 2
    }

    data object Close : MessageBody {
        override val kind = 3
    }

    data object IsAlive : MessageBody {
        override val kind = 4
    }

    data object GetPluginInfo : MessageBody {
        override val kind = 5
    }

    data object GetLicenseText : MessageBody {
        override val kind = 6
    }

    class RegisterConfig(
        val configId: Int,
        val globalConfig: ByteArray,
        val pluginConfig: ByteArray,
    ) : MessageBody {
        override val kind = 7
    }

    data class ReleaseConfig(
        val configId: Int,
    ) : MessageBody {
        override val kind = 8
    }

    data class GetConfigDiagnostics(
        val configId: Int,
    ) : MessageBody {
        override val kind = 9
    }

    data class GetFileMatchingInfo(
        val configId: Int,
    ) : MessageBody {
        override val kind = 10
    }

    data class GetResolvedConfig(
        val configId: Int,
    ) : MessageBody {
        override val kind = 11
    }

    class CheckConfigUpdates(
        val body: ByteArray,
    ) : MessageBody {
        override val kind = 12
    }

    class Format(
        val filePath: String,
        val startByteIndex: Int,
        val endByteIndex: Int,
        val configId: Int,
        val overrideConfig: ByteArray,
        val fileBytes: ByteArray,
    ) : MessageBody {
        override val kind = 13
    }

    /** [data] is null for "no change". */
    class FormatResponse(
        val messageId: Int,
        val data: ByteArray?,
    ) : MessageBody {
        override val kind = 14
    }

    data class CancelFormat(
        val messageId: Int,
    ) : MessageBody {
        override val kind = 15
    }

    class HostFormat(
        val originalMessageId: Int,
        val filePath: String,
        val startByteIndex: Int,
        val endByteIndex: Int,
        val overrideConfig: ByteArray,
        val fileBytes: ByteArray,
    ) : MessageBody {
        override val kind = 16
    }
}

internal class UnknownMessageKindException(
    kind: Int,
) : IllegalStateException("Unknown message kind: $kind")

internal class MessageReader(
    input: InputStream,
) {
    private val input = DataInputStream(input.buffered())

    fun readU32(): Int = input.readInt()

    /** Returns null on a clean end of stream between messages. */
    fun read(): Message? {
        val id =
            try {
                readU32()
            } catch (_: java.io.EOFException) {
                return null
            }
        val body = readBody(readU32())
        val success = readU32()
        check(success == SUCCESS_BYTES) { "Expected success bytes after message $id but got $success" }
        return Message(id, body)
    }

    private fun readBody(kind: Int): MessageBody =
        when (kind) {
            0 -> {
                MessageBody.Success(readU32())
            }

            1 -> {
                MessageBody.DataResponse(readU32(), readSized())
            }

            2 -> {
                MessageBody.Error(readU32(), readSized())
            }

            3 -> {
                MessageBody.Close
            }

            4 -> {
                MessageBody.IsAlive
            }

            5 -> {
                MessageBody.GetPluginInfo
            }

            6 -> {
                MessageBody.GetLicenseText
            }

            7 -> {
                MessageBody.RegisterConfig(readU32(), readSized(), readSized())
            }

            8 -> {
                MessageBody.ReleaseConfig(readU32())
            }

            9 -> {
                MessageBody.GetConfigDiagnostics(readU32())
            }

            10 -> {
                MessageBody.GetFileMatchingInfo(readU32())
            }

            11 -> {
                MessageBody.GetResolvedConfig(readU32())
            }

            12 -> {
                MessageBody.CheckConfigUpdates(readSized())
            }

            13 -> {
                MessageBody.Format(
                    filePath = readSized().decodeToString(),
                    startByteIndex = readU32(),
                    endByteIndex = readU32(),
                    configId = readU32(),
                    overrideConfig = readSized(),
                    fileBytes = readSized(),
                )
            }

            14 -> {
                val messageId = readU32()
                when (val responseKind = readU32()) {
                    0 -> MessageBody.FormatResponse(messageId, null)
                    1 -> MessageBody.FormatResponse(messageId, readSized())
                    else -> error("Unknown format response kind: $responseKind")
                }
            }

            15 -> {
                MessageBody.CancelFormat(readU32())
            }

            16 -> {
                MessageBody.HostFormat(
                    originalMessageId = readU32(),
                    filePath = readSized().decodeToString(),
                    startByteIndex = readU32(),
                    endByteIndex = readU32(),
                    overrideConfig = readSized(),
                    fileBytes = readSized(),
                )
            }

            else -> {
                throw UnknownMessageKindException(kind)
            }
        }

    private fun readSized(): ByteArray {
        val size = readU32()
        check(size >= 0) { "Content length too large: ${size.toUInt()}" }
        return ByteArray(size).also(input::readFully)
    }
}

internal class MessageWriter(
    output: OutputStream,
) {
    private val output = DataOutputStream(output.buffered())

    @Synchronized
    fun writeU32(value: Int) {
        output.writeInt(value)
        output.flush()
    }

    @Synchronized
    fun write(message: Message) {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).run {
            writeInt(message.id)
            writeInt(message.body.kind)
            writeBody(message.body)
            writeInt(SUCCESS_BYTES)
        }
        buffer.writeTo(output)
        output.flush()
    }

    private fun DataOutputStream.writeBody(body: MessageBody) {
        when (body) {
            is MessageBody.Success -> {
                writeInt(body.messageId)
            }

            is MessageBody.DataResponse -> {
                writeInt(body.messageId)
                writeSized(body.data)
            }

            is MessageBody.Error -> {
                writeInt(body.messageId)
                writeSized(body.message)
            }

            MessageBody.Close, MessageBody.IsAlive, MessageBody.GetPluginInfo, MessageBody.GetLicenseText -> {
                Unit
            }

            is MessageBody.RegisterConfig -> {
                writeInt(body.configId)
                writeSized(body.globalConfig)
                writeSized(body.pluginConfig)
            }

            is MessageBody.ReleaseConfig -> {
                writeInt(body.configId)
            }

            is MessageBody.GetConfigDiagnostics -> {
                writeInt(body.configId)
            }

            is MessageBody.GetFileMatchingInfo -> {
                writeInt(body.configId)
            }

            is MessageBody.GetResolvedConfig -> {
                writeInt(body.configId)
            }

            is MessageBody.CheckConfigUpdates -> {
                writeSized(body.body)
            }

            is MessageBody.Format -> {
                writeSized(body.filePath.encodeToByteArray())
                writeInt(body.startByteIndex)
                writeInt(body.endByteIndex)
                writeInt(body.configId)
                writeSized(body.overrideConfig)
                writeSized(body.fileBytes)
            }

            is MessageBody.FormatResponse -> {
                writeInt(body.messageId)
                if (body.data == null) {
                    writeInt(0)
                } else {
                    writeInt(1)
                    writeSized(body.data)
                }
            }

            is MessageBody.CancelFormat -> {
                writeInt(body.messageId)
            }

            is MessageBody.HostFormat -> {
                writeInt(body.originalMessageId)
                writeSized(body.filePath.encodeToByteArray())
                writeInt(body.startByteIndex)
                writeInt(body.endByteIndex)
                writeSized(body.overrideConfig)
                writeSized(body.fileBytes)
            }
        }
    }

    private fun DataOutputStream.writeSized(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }
}
