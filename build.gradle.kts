buildscript {
    dependencies {
        constraints {
            // shadow pulls plexus-xml 4 (Maven 4 API), which licensee's Maven 3.9 model builder cannot use.
            classpath("org.codehaus.plexus:plexus-xml") { version { strictly("3.0.2") } }
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.shadow) apply false
    alias(libs.plugins.licensee) apply false
}
