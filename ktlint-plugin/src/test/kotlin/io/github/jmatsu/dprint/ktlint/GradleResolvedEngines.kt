package io.github.jmatsu.dprint.ktlint

import java.io.File
import java.nio.file.Path
import kotlin.io.path.Path

/** Serves the ktlint engines Gradle resolved for the tests, so they run offline and never touch Maven Resolver. */
object GradleResolvedEngines : ArtifactResolver {
    override fun resolve(
        coordinates: List<String>,
        repositoryUrls: List<String>,
        localRepository: Path,
    ): List<ResolvedArtifact> {
        val engine = KtlintVersion.parse(coordinates.first().substringAfterLast(':'))!!
        require(coordinates.toSet() == engine.engineCoordinates.toSet()) {
            "Only engines are available offline; ruleset coordinates need -PmavenIntegrationTest: $coordinates"
        }
        return classpath("dprint.ktlint.testEngine.${engine.adapterName}").map { jar ->
            // Gradle's cache layout: <group>/<artifact>/<version>/<hash>/<file>
            ResolvedArtifact("${jar.parent.parent.parent.parent.fileName}:${jar.parent.parent.parent.fileName}", jar)
        }
    }

    fun classpath(property: String): List<Path> = System.getProperty(property).split(File.pathSeparator).map(::Path)
}
