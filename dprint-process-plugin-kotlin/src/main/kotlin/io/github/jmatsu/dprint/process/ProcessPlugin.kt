package io.github.jmatsu.dprint.process

import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public object ProcessPlugin {
    /**
     * Runs the plugin over stdin/stdout and exits the JVM when the CLI closes it or the parent process dies.
     * [createHandler] is invoked after stdout is reserved, so anything it prints goes to stderr.
     */
    public fun <C> run(
        args: Array<String>,
        createHandler: () -> PluginHandler<C>,
    ): Nothing {
        val stdout = FileOutputStream(FileDescriptor.out)
        // Stdout carries protocol messages only; stray prints from libraries would corrupt the stream.
        System.setOut(System.err)

        parentProcessId(args)?.let { ParentProcessChecker.start(it) }

        ProcessPluginServer(createHandler(), FileInputStream(FileDescriptor.`in`), stdout).run()
        exitProcess(0)
    }

    internal fun parentProcessId(args: Array<String>): Long? {
        val index = args.indexOf("--parent-pid")
        if (index < 0) return null
        return args.getOrNull(index + 1)?.toLongOrNull()
            ?: throw IllegalArgumentException("--parent-pid requires a numeric process id")
    }
}

public object ParentProcessChecker {
    public fun start(
        parentProcessId: Long,
        interval: Duration = 10.seconds,
    ) {
        Thread({
            while (ProcessHandle.of(parentProcessId).map { it.isAlive }.orElse(false)) {
                Thread.sleep(interval.inWholeMilliseconds)
            }
            exitProcess(1)
        }, "dprint-parent-process-checker").apply {
            isDaemon = true
            start()
        }
    }
}
