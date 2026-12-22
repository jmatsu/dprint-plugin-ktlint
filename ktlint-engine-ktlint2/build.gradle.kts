// Adapter for ktlint 2.x (io.github.ktlint.core).
plugins {
    java
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(17)
}

dependencies {
    compileOnly(project(":ktlint-engine-api"))
    compileOnly(libs.ktlint2.rule.engine)
    compileOnly(libs.ktlint2.cli.ruleset.core)
}
