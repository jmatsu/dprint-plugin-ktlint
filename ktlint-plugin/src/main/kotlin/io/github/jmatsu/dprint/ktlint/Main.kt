package io.github.jmatsu.dprint.ktlint

import io.github.jmatsu.dprint.process.ProcessPlugin

fun main(args: Array<String>) {
    // dprint surfaces every stderr line as a plugin warning.
    System.setProperty("kotlin-logging.logStartupMessage", "false")
    ProcessPlugin.run(args) { KtlintPluginHandler() }
}
