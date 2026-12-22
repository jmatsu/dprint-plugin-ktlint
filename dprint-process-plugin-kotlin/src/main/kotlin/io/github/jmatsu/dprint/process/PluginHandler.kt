package io.github.jmatsu.dprint.process

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Implementations must be thread-safe: [format] runs concurrently on worker threads,
 * while the other callbacks run on the message-reading thread.
 */
public interface PluginHandler<C> {
    public fun pluginInfo(): PluginInfo

    public fun licenseText(): String

    public fun resolveConfig(
        config: JsonObject,
        globalConfig: GlobalConfiguration,
    ): ResolveConfigurationResult<C>

    public fun serializeConfig(config: C): JsonElement

    public fun checkConfigUpdates(message: CheckConfigUpdatesMessage): List<ConfigChange> = emptyList()

    /** Returns the formatted bytes, or null when nothing changed. Throw to report an error for this file. */
    public fun format(
        request: FormatRequest<C>,
        host: HostFormatter,
    ): ByteArray?
}
