package io.github.jmatsu.dprint.ktlint

import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MavenArtifactResolverTest {
    private val root: Path = createTempDirectory("maven-resolver-test")
    private val remote = root.resolve("remote")
    private val local = root.resolve("local")
    private val classpathCache = root.resolve("classpaths")
    private val resolver = MavenArtifactResolver(classpathCache)

    /** A file:// repository holding the fixture ruleset, so no network is involved. */
    private fun publishFixture(version: String) {
        val dir = remote.resolve("com/example/fixture-rules/$version").createDirectories()
        GradleResolvedEngines.classpath("dprint.ktlint.testRuleset.ktlint2").single().copyTo(dir.resolve("fixture-rules-$version.jar"))
        dir.resolve("fixture-rules-$version.pom").writeText(
            """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>com.example</groupId>
              <artifactId>fixture-rules</artifactId>
              <version>$version</version>
            </project>
            """.trimIndent(),
        )
    }

    private fun resolve(coordinate: String) = resolver.resolve(listOf(coordinate), listOf(remote.toUri().toString()), local)

    @OptIn(kotlin.io.path.ExperimentalPathApi::class)
    @Test
    fun `reuses the resolved classpath without running Maven Resolver`() {
        publishFixture("1.0")
        val jars = resolve("com.example:fixture-rules:1.0")
        assertEquals(
            listOf(ResolvedArtifact("com.example:fixture-rules", local.resolve("com/example/fixture-rules/1.0/fixture-rules-1.0.jar"))),
            jars,
        )
        assertEquals(1, classpathCache.listDirectoryEntries("*.classpath").size)

        // Maven Resolver would now fail: the remote is gone and the local POM too.
        remote.deleteRecursively()
        local.resolve("com/example/fixture-rules/1.0/fixture-rules-1.0.pom").deleteIfExists()
        assertEquals(jars, resolve("com.example:fixture-rules:1.0"))

        // A missing jar invalidates the entry, which then goes back to Maven Resolver.
        jars.single().path.deleteIfExists()
        assertFailsWith<Exception> { resolve("com.example:fixture-rules:1.0") }
    }

    @Test
    fun `does not cache snapshots`() {
        publishFixture("1.0-SNAPSHOT")
        resolve("com.example:fixture-rules:1.0-SNAPSHOT")
        assertFalse(classpathCache.exists())
    }

    @Test
    fun `identifies immutable coordinates`() {
        assertTrue(MavenArtifactResolver.isImmutableCoordinate("g:a:1.0"))
        assertTrue(MavenArtifactResolver.isImmutableCoordinate("g:a:jar:all:1.0"))
        assertFalse(MavenArtifactResolver.isImmutableCoordinate("g:a:1.0-SNAPSHOT"))
        assertFalse(MavenArtifactResolver.isImmutableCoordinate("g:a:[1.0,2.0)"))
        assertFalse(MavenArtifactResolver.isImmutableCoordinate("g:a:LATEST"))
    }

    @Test
    fun `names maven central like maven does`() {
        assertEquals("central", MavenArtifactResolver.repositoryId("https://repo.maven.apache.org/maven2/"))
        assertEquals("central", MavenArtifactResolver.repositoryId("https://repo1.maven.org/maven2"))
        assertEquals(
            MavenArtifactResolver.repositoryId("https://example.com/m2"),
            MavenArtifactResolver.repositoryId("https://example.com/m2/"),
        )
    }
}
