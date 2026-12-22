import groovy.json.JsonSlurper
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.shadow)
    alias(libs.plugins.licensee)
    application
}

version = "0.1.0"

kotlin {
    jvmToolchain(17)
}

application {
    mainClass = "io.github.jmatsu.dprint.ktlint.MainKt"
}

/** Licenses some dependencies declare only as a URL, keyed to the SPDX id they were reviewed as. */
val reviewedLicenseUrls =
    mapOf(
        "https://opensource.org/license/mit" to "MIT",
        "https://asm.ow2.io/license.html" to "BSD-3-Clause",
    )

/** Dependencies whose POM declares no license at all, reviewed by hand, as `group:artifact` to SPDX id. */
val reviewedUnlistedLicenses = emptyMap<String, String>()

licensee {
    // Adding an id here requires a matching text in licenses/ for THIRD-PARTY-NOTICES.
    listOf("Apache-2.0", "MIT").forEach(::allow)
    reviewedLicenseUrls.forEach { (url, spdx) -> allowUrl(url) { because(spdx) } }
    reviewedUnlistedLicenses.forEach { (module, spdx) ->
        val (group, artifact) = module.split(":")
        ignoreDependencies(group, artifact) { because("$spdx, but its POM declares no license") }
    }
}

fun resolvable(
    name: String,
    transitive: Boolean = true,
) = configurations.create(name) {
    isCanBeConsumed = false
    isTransitive = transitive
}

// Bundled as resources and put into the engine class loader at runtime, next to the chosen ktlint version.
val engineAdapters = mapOf("ktlint1" to ":ktlint-engine-ktlint1", "ktlint2" to ":ktlint-engine-ktlint2")
val engineAdapterJars =
    engineAdapters.mapValues { (name, path) ->
        resolvable("${name}EngineAdapter", transitive = false).also { dependencies.add(it.name, project(path)) }
    }

// What the plugin resolves from Maven at runtime, resolved by Gradle so tests run offline.
val testEngines =
    mapOf(
        "ktlint1" to listOf(libs.ktlint1.rule.engine, libs.ktlint1.ruleset.standard, libs.ktlint1.cli.ruleset.core),
        "ktlint2" to listOf(libs.ktlint2.rule.engine, libs.ktlint2.ruleset.standard, libs.ktlint2.cli.ruleset.core),
    ).mapValues { (name, engine) ->
        resolvable("${name}TestEngine").also { configuration ->
            engine.forEach { dependencies.add(configuration.name, it) }
            dependencies.add(configuration.name, libs.slf4j.nop)
        }
    }
val testRulesets =
    mapOf("ktlint1" to ":test-ruleset-ktlint1", "ktlint2" to ":test-ruleset").mapValues { (name, path) ->
        resolvable("${name}TestRuleset", transitive = false).also { dependencies.add(it.name, project(path)) }
    }

dependencies {
    implementation(libs.dprint.process.plugin.kotlin)
    implementation(project(":ktlint-engine-api"))
    implementation(libs.maven.resolver.supplier)
    runtimeOnly(libs.slf4j.nop)

    testImplementation(kotlin("test"))
}

tasks.processResources {
    val pluginVersion = version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("dprint-plugin-ktlint.properties") {
        expand("version" to pluginVersion)
    }
    // Not at the root: the shadow jar drops root-level LICENSE files, which collide between dependencies.
    from(rootProject.layout.projectDirectory.file("LICENSE")) { into("META-INF/dprint-plugin-ktlint") }
    engineAdapterJars.forEach { (name, jar) ->
        from(jar) {
            into("engines")
            rename { "$name.jar" }
        }
    }
}

tasks.test {
    useJUnitPlatform()
    val classpaths =
        (testEngines.mapKeys { "dprint.ktlint.testEngine.${it.key}" } + testRulesets.mapKeys { "dprint.ktlint.testRuleset.${it.key}" })
            .mapValues { (_, configuration) ->
                inputs.files(configuration)
                configuration.elements.map { files -> files.joinToString(File.pathSeparator) { it.asFile.absolutePath } }
            }
    doFirst { classpaths.forEach { (key, value) -> systemProperty(key, value.get()) } }
    systemProperty(
        "dprint.ktlint.testCacheDir",
        layout.buildDirectory
            .dir("test-cache")
            .get()
            .asFile.absolutePath,
    )
    // Network-dependent Maven resolution test; enable with -PmavenIntegrationTest.
    systemProperty("dprint.ktlint.mavenIntegrationTest", providers.gradleProperty("mavenIntegrationTest").isPresent)
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
}

/**
 * Writes THIRD-PARTY-NOTICES.txt for everything bundled into the shadow jar, and copies the license and notice files
 * each dependency ships into third-party/<group>/<artifact>/ (Apache-2.0 §4(d), and copyright lines for MIT/BSD).
 */
abstract class ThirdPartyNotices : DefaultTask() {
    @get:InputFile
    abstract val licenseeReport: RegularFileProperty

    /** `group:artifact:version<TAB>/path/to.jar` for every bundled external module. */
    @get:Input
    abstract val components: ListProperty<String>

    @get:Classpath
    abstract val jars: ConfigurableFileCollection

    @get:InputDirectory
    abstract val licenseTexts: DirectoryProperty

    /** See licenses/components/SOURCES.md. */
    @get:InputDirectory
    abstract val componentLicenses: DirectoryProperty

    @get:Input
    abstract val licenseUrlsToSpdx: MapProperty<String, String>

    @get:Input
    abstract val unlistedLicenses: MapProperty<String, String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val out = outputDir.get().asFile.apply { deleteRecursively() }
        val urlsToSpdx = licenseUrlsToSpdx.get()

        @Suppress("UNCHECKED_CAST")
        val report = JsonSlurper().parse(licenseeReport.get().asFile) as List<Map<String, Any?>>
        val reported =
            report.associate { entry ->
                @Suppress("UNCHECKED_CAST")
                fun ids(
                    key: String,
                    field: String,
                ) = (entry[key] as List<Map<String, String>>?).orEmpty().map { it.getValue(field) }
                "${entry["groupId"]}:${entry["artifactId"]}" to
                    (ids("spdxLicenses", "identifier") + ids("unknownLicenses", "url").map { urlsToSpdx[it] ?: it })
            }

        val byLicense = sortedMapOf<String, MutableList<String>>()
        val withoutLicenseFile = mutableListOf<String>()
        components.get().sorted().forEach { line ->
            val (id, path) = line.split("\t")
            val module = id.substringBeforeLast(":")
            val licenses = reported[module] ?: listOfNotNull(unlistedLicenses.get()[module])
            check(licenses.isNotEmpty()) { "No reviewed license for $id" }
            licenses.forEach { byLicense.getOrPut(it) { mutableListOf() } += id }
            val destination = out.resolve("third-party/${module.replace(':', '/')}")
            val copied = extractNoticeFiles(File(path), destination) + copyComponentLicenses(module, destination)
            // MIT and BSD require the original copyright line, which only the component's own license file carries.
            if (copied == 0 && licenses.any { it != "Apache-2.0" }) withoutLicenseFile += "$id (${licenses.joinToString()})"
        }

        val texts =
            byLicense.keys.joinToString("\n") { spdx ->
                val text = licenseTexts.get().file("$spdx.txt").asFile
                check(text.isFile) { "Missing licenses/$spdx.txt" }
                "==== $spdx ====\n\n${text.readText().trimEnd()}\n"
            }
        out.resolve("THIRD-PARTY-NOTICES.txt").writeText(
            buildString {
                appendLine("dprint-plugin-ktlint bundles the third-party software listed below, each under its own license.")
                appendLine("License and notice files shipped by a component are reproduced in third-party/<group>/<artifact>/.")
                appendLine()
                byLicense.forEach { (spdx, ids) ->
                    appendLine("$spdx:")
                    ids.forEach { appendLine("  - $it") }
                    appendLine()
                }
                append(texts)
            },
        )
        check(withoutLicenseFile.isEmpty()) {
            "Add the upstream license file to licenses/components/ for:\n  " + withoutLicenseFile.joinToString("\n  ")
        }
    }

    private fun extractNoticeFiles(
        jar: File,
        destination: File,
    ): Int =
        ZipFile(jar).use { zip ->
            zip
                .entries()
                .asSequence()
                .filter { !it.isDirectory && NOTICE_FILE.matches(it.name) && ".." !in it.name }
                .onEach { entry ->
                    destination
                        .resolve(entry.name)
                        .apply { parentFile.mkdirs() }
                        .outputStream()
                        .use { zip.getInputStream(entry).copyTo(it) }
                }.count()
        }

    private fun copyComponentLicenses(
        module: String,
        destination: File,
    ): Int {
        val (group, artifact) = module.split(":")
        val root = componentLicenses.get().asFile
        val files = listOf(root.resolve("$group/$artifact"), root.resolve(group)).flatMap { it.listFiles().orEmpty().filter(File::isFile) }
        files.forEach { it.copyTo(destination.resolve(it.name), overwrite = true) }
        return files.size
    }

    private companion object {
        val NOTICE_FILE = Regex("""(?i)((META-INF/)?(LICEN[CS]E|NOTICE|COPYING|COPYRIGHT)([._-][^/]*)?|(META-INF/)?licen[cs]es?/.+)""")
    }
}

val thirdPartyNotices =
    tasks.register<ThirdPartyNotices>("thirdPartyNotices") {
        dependsOn(tasks.named("licensee"))
        licenseeReport = layout.buildDirectory.file("reports/licensee/artifacts.json")
        val artifacts = configurations.runtimeClasspath.flatMap { it.incoming.artifacts.resolvedArtifacts }
        components =
            artifacts.map { results ->
                results.mapNotNull { result ->
                    (result.id.componentIdentifier as? ModuleComponentIdentifier)?.let {
                        "${it.group}:${it.module}:${it.version}\t${result.file.absolutePath}"
                    }
                }
            }
        jars.from(artifacts.map { results -> results.map { it.file } })
        licenseTexts = layout.projectDirectory.dir("licenses")
        componentLicenses = layout.projectDirectory.dir("licenses/components")
        licenseUrlsToSpdx = reviewedLicenseUrls
        unlistedLicenses = reviewedUnlistedLicenses
        outputDir = layout.buildDirectory.dir("generated/third-party")
    }

tasks.shadowJar {
    archiveFileName = "dprint-plugin-ktlint.jar"
    mergeServiceFiles()
    // Duplicates are dropped before transformers run, so the files they merge must reach them.
    filesMatching(listOf("META-INF/services/**", "META-INF/*.kotlin_module")) { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    // Each dependency's own copy collides here and only one would survive; they are kept per component instead.
    exclude("META-INF/LICENSE*", "META-INF/NOTICE*", "LICENSE*", "NOTICE*", "licenses/**", "META-INF/licenses/**")
    from(thirdPartyNotices) { into("META-INF/third-party") }
    manifest {
        attributes(
            "Main-Class" to application.mainClass.get(),
            // Required by the embedded Kotlin compiler (same as ktlint CLI's launcher).
            "Add-Opens" to "java.base/java.lang",
        )
    }
}

val pluginZip =
    tasks.register<Zip>("pluginZip") {
        archiveFileName = "dprint-plugin-ktlint.zip"
        destinationDirectory = layout.buildDirectory.dir("dist")
        from(tasks.shadowJar)
        from(rootProject.layout.projectDirectory.file("LICENSE"))
        from(thirdPartyNotices)
    }

val pluginJson =
    tasks.register("pluginJson") {
        description = "Writes plugin.json; pass -PpluginZipUrl=<released zip url> for releases."
        val zipFile = pluginZip.flatMap { it.archiveFile }
        val output = layout.buildDirectory.file("dist/plugin.json")
        val zipUrl = providers.gradleProperty("pluginZipUrl")
        val pluginVersion = version.toString()
        inputs.file(zipFile)
        inputs.property("zipUrl", zipUrl.orElse(""))
        outputs.file(output)
        doLast {
            val zip = zipFile.get().asFile
            val checksum = MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
            val reference = zipUrl.getOrElse(zip.name)
            output.get().asFile.writeText(
                """
            |{
            |  "schemaVersion": 2,
            |  "kind": "process",
            |  "name": "dprint-plugin-ktlint",
            |  "version": "$pluginVersion",
            |  "any": {
            |    "reference": "$reference",
            |    "checksum": "$checksum",
            |    "command": ["java", "-jar", "./dprint-plugin-ktlint.jar"]
            |  }
            |}
            |
                """.trimMargin(),
            )
        }
    }
