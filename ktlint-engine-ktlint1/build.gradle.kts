// Adapter for ktlint 1.2.0+ (com.pinterest.ktlint); compiled against the newest 1.x, whose used API is unchanged since 1.2.0.
plugins {
    java
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(17)
}

dependencies {
    compileOnly(project(":ktlint-engine-api"))
    compileOnly(libs.ktlint1.rule.engine)
    compileOnly(libs.ktlint1.cli.ruleset.core)
}
