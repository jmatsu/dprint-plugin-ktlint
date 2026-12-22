// Fixture for ktlint 1.x, loaded at runtime by ktlint-plugin tests; never published.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
    // Runs on the Kotlin stdlib that ships with ktlint 1.8 (2.2.x), not the one this build compiles with.
    compilerOptions {
        apiVersion = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2
        languageVersion = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2
    }
    coreLibrariesVersion = "2.2.21"
}

dependencies {
    compileOnly(libs.ktlint1.cli.ruleset.core)
    compileOnly(libs.ktlint1.rule.engine.core)
}
