package io.github.jmatsu.dprint.process

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Path

@Serializable
public data class PluginInfo(
    val name: String,
    val version: String,
    val configKey: String,
    val helpUrl: String,
    val configSchemaUrl: String,
    val updateUrl: String? = null,
    val supportsRangeFormatting: Boolean = false,
    val skipStableFormat: Boolean = false,
    /** Process plugins are not sandboxed; keep false unless no config value could make the plugin do harm. */
    val allowPluginOverrideConfig: Boolean = false,
)

@Serializable
public enum class NewLineKind {
    @SerialName("auto")
    Auto,

    @SerialName("lf")
    LineFeed,

    @SerialName("crlf")
    CarriageReturnLineFeed,

    @SerialName("system")
    System,
}

@Serializable
public data class GlobalConfiguration(
    val lineWidth: Int? = null,
    val useTabs: Boolean? = null,
    val indentWidth: Int? = null,
    val newLineKind: NewLineKind? = null,
)

@Serializable
public data class ConfigurationDiagnostic(
    val propertyName: String,
    val message: String,
)

@Serializable
public data class FileMatchingInfo(
    val fileExtensions: List<String> = emptyList(),
    val fileNames: List<String> = emptyList(),
    val additive: Boolean = false,
)

public data class ResolveConfigurationResult<C>(
    val config: C,
    val fileMatching: FileMatchingInfo,
    val diagnostics: List<ConfigurationDiagnostic> = emptyList(),
)

@Serializable
public data class CheckConfigUpdatesMessage(
    /** Not set by dprint < 0.47. */
    val oldVersion: String? = null,
    val config: JsonObject,
)

public sealed interface ConfigChangePathItem {
    public data class Key(
        val name: String,
    ) : ConfigChangePathItem

    public data class Index(
        val index: Int,
    ) : ConfigChangePathItem
}

public sealed interface ConfigChange {
    public val path: List<ConfigChangePathItem>

    public data class Add(
        override val path: List<ConfigChangePathItem>,
        val value: JsonElement,
    ) : ConfigChange

    public data class Set(
        override val path: List<ConfigChangePathItem>,
        val value: JsonElement,
    ) : ConfigChange

    public data class Remove(
        override val path: List<ConfigChangePathItem>,
    ) : ConfigChange
}

internal fun ConfigChange.toJson(): JsonObject =
    buildJsonObject {
        put(
            "path",
            kotlinx.serialization.json.JsonArray(
                path.map {
                    when (it) {
                        is ConfigChangePathItem.Key -> JsonPrimitive(it.name)
                        is ConfigChangePathItem.Index -> JsonPrimitive(it.index)
                    }
                },
            ),
        )
        when (this@toJson) {
            is ConfigChange.Add -> {
                put("kind", "Add")
                put("value", value)
            }

            is ConfigChange.Set -> {
                put("kind", "Set")
                put("value", value)
            }

            is ConfigChange.Remove -> {
                put("kind", "Remove")
            }
        }
    }

/** Byte offsets into [FormatRequest.fileBytes]; end is exclusive. */
public data class FormatRange(
    val start: Int,
    val end: Int,
)

public class FormatRequest<C>(
    /** Usually absolute, but relative to dprint's working directory for e.g. `dprint fmt --stdin file.kt`. */
    public val filePath: Path,
    public val fileBytes: ByteArray,
    public val range: FormatRange,
    public val configId: Int,
    public val config: C,
    public val token: CancellationToken,
) {
    public val fileText: String by lazy { fileBytes.decodeToString() }

    public val isWholeFile: Boolean
        get() = range.start == 0 && range.end == fileBytes.size
}

public class HostFormatRequest(
    public val filePath: Path,
    public val fileBytes: ByteArray,
    public val range: FormatRange = FormatRange(0, fileBytes.size),
    public val overrideConfig: JsonObject = JsonObject(emptyMap()),
)

public fun interface HostFormatter {
    /** Blocks until the CLI answers. Returns null when the host made no change; throws [FormatException] on failure. */
    public fun format(request: HostFormatRequest): ByteArray?
}

public class FormatException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
