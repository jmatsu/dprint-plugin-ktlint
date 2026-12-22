// The boundary between the plugin and a ktlint engine class loader: JDK types only, so no Kotlin stdlib is shared.
plugins {
    `java-library`
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(17)
}
