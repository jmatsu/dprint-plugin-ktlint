rootProject.name = "dprint-plugin-ktlint"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

// Substitutes io.github.jmatsu:dprint-process-plugin-kotlin; drop this line once the library is published from its own repository.
includeBuild("dprint-process-plugin-kotlin")

include(":ktlint-plugin")
include(":ktlint-engine-api")
include(":ktlint-engine-ktlint1")
include(":ktlint-engine-ktlint2")
include(":test-ruleset")
include(":test-ruleset-ktlint1")
