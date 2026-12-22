package io.github.jmatsu.dprint.ktlint

import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.collection.CollectRequest
import org.eclipse.aether.graph.Dependency
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.resolution.DependencyRequest
import org.eclipse.aether.supplier.RepositorySystemSupplier
import org.eclipse.aether.supplier.SessionBuilderSupplier
import org.eclipse.aether.util.artifact.JavaScopes
import org.eclipse.aether.util.filter.DependencyFilterUtils
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.readLines
import kotlin.io.path.writeLines

data class ResolvedArtifact(
    /** `group:artifact` */
    val module: String,
    val path: Path,
)

fun interface ArtifactResolver {
    /** Resolves [coordinates] together with their runtime dependencies, as one classpath. */
    fun resolve(
        coordinates: List<String>,
        repositoryUrls: List<String>,
        localRepository: Path,
    ): List<ResolvedArtifact>
}

/**
 * Resolves with Maven Resolver. Classpaths of fixed versions are remembered in [classpathCacheDir] so later runs skip
 * Maven Resolver, whose startup and POM parsing cost more than loading the jars themselves.
 */
class MavenArtifactResolver(
    private val classpathCacheDir: Path,
) : ArtifactResolver {
    override fun resolve(
        coordinates: List<String>,
        repositoryUrls: List<String>,
        localRepository: Path,
    ): List<ResolvedArtifact> {
        if (coordinates.isEmpty()) return emptyList()
        val cacheable = coordinates.all(::isImmutableCoordinate)
        val cacheFile = classpathCacheDir.resolve("${cacheKey(coordinates, repositoryUrls, localRepository)}.classpath")
        if (cacheable) cachedClasspath(cacheFile)?.let { return it }

        val (artifacts, hasSnapshot) = resolveWithMaven(coordinates, repositoryUrls, localRepository)
        if (cacheable && !hasSnapshot) writeAtomically(cacheFile, artifacts.map { "${it.module}\t${it.path}" })
        return artifacts
    }

    private fun cachedClasspath(cacheFile: Path): List<ResolvedArtifact>? {
        if (!cacheFile.isRegularFile()) return null
        val artifacts =
            cacheFile.readLines().map { line ->
                val (module, path) = line.split('\t', limit = 2)
                ResolvedArtifact(module, Path(path))
            }
        // A cleaned local repository invalidates the entry.
        return artifacts.takeIf { it.all { artifact -> artifact.path.isRegularFile() } }
    }

    private fun resolveWithMaven(
        coordinates: List<String>,
        repositoryUrls: List<String>,
        localRepository: Path,
    ): Pair<List<ResolvedArtifact>, Boolean> {
        val system = RepositorySystemSupplier().get()
        try {
            SessionBuilderSupplier(system)
                .get()
                .withLocalRepositoryBaseDirectories(localRepository)
                // Resolver 2 tracks "<id>-<url hash>" by default; Maven 3.9 tracks the bare id, as in `central`.
                .setConfigProperty("aether.system.trackingRepositoryKeyFunction", "simple")
                .build()
                .use { session ->
                    val repositories = repositoryUrls.map { RemoteRepository.Builder(repositoryId(it), "default", it).build() }
                    // One graph, so a ruleset's own ktlint and Kotlin dependencies mediate to the engine's (nearest wins).
                    val collectRequest =
                        CollectRequest(coordinates.map { Dependency(DefaultArtifact(it), JavaScopes.RUNTIME) }, emptyList(), repositories)
                    val request = DependencyRequest(collectRequest, DependencyFilterUtils.classpathFilter(JavaScopes.RUNTIME))
                    val artifacts = system.resolveDependencies(session, request).artifactResults.map { it.artifact }
                    return artifacts.map { ResolvedArtifact("${it.groupId}:${it.artifactId}", it.path) } to artifacts.any { it.isSnapshot }
                }
        } finally {
            system.shutdown()
        }
    }

    private fun writeAtomically(
        target: Path,
        lines: List<String>,
    ) {
        target.parent.createDirectories()
        val temp = Files.createTempFile(target.parent, target.fileName.toString(), ".tmp")
        temp.writeLines(lines)
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private const val CACHE_FORMAT = 2
        private val MAVEN_CENTRAL_URLS = setOf("https://repo.maven.apache.org/maven2", "https://repo1.maven.org/maven2")

        /**
         * `_remote.repositories` records which repository each artifact came from, and the artifact is reused only for
         * requests through the same one, so Maven Central must be `central` to share `~/.m2/repository` with Maven.
         */
        fun repositoryId(url: String): String {
            val normalized = url.trimEnd('/')
            return if (normalized in MAVEN_CENTRAL_URLS) "central" else "dprint-ktlint-" + sha256(normalized).take(12)
        }

        /** Snapshots, ranges and LATEST/RELEASE can resolve to different artifacts over time. */
        fun isImmutableCoordinate(coordinate: String): Boolean {
            val version = coordinate.substringAfterLast(':')
            return !version.endsWith("-SNAPSHOT") && version !in setOf("LATEST", "RELEASE") && version.none { it in "[]()," }
        }

        private fun cacheKey(
            coordinates: List<String>,
            repositoryUrls: List<String>,
            localRepository: Path,
        ): String =
            sha256(listOf(CACHE_FORMAT, coordinates.sorted(), repositoryUrls, localRepository.toAbsolutePath().normalize()).toString())

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}
