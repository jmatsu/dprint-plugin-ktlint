package io.github.jmatsu.dprint.process

import java.util.concurrent.CopyOnWriteArrayList

public class CancellationToken {
    @Volatile
    public var isCancelled: Boolean = false
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    public fun onCancel(listener: () -> Unit) {
        listeners += listener
        if (isCancelled) listener()
    }

    internal fun cancel() {
        if (isCancelled) return
        isCancelled = true
        listeners.forEach { it() }
    }
}
