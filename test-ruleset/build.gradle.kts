// Fixture loaded at runtime by ktlint-plugin tests to exercise dynamic ruleset loading; never published.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    compileOnly(libs.ktlint2.cli.ruleset.core)
    compileOnly(libs.ktlint2.rule.engine.core)
}
