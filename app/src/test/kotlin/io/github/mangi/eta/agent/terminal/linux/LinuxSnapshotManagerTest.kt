package io.github.mangi.eta.agent.terminal.linux

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxSnapshotManagerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun exportsAndRestoresFilesAndDirectories() = runBlocking {
        val source = temporaryFolder.newFolder()
        source.resolve(LinuxEnvironmentPaths.READY_MARKER).writeText("ready")
        source.resolve("data").mkdir()
        source.resolve("data/message.txt").writeText("snapshot content")
        source.resolve("empty").mkdir()

        val archive = ByteArrayOutputStream()
        LinuxSnapshotManager.exportSnapshot(source, archive).getOrThrow()
        val environment = temporaryFolder.newFolder()
        LinuxSnapshotManager.restoreSnapshot(environment, archive.toByteArray().inputStream()).getOrThrow()

        val restored = environment.resolve("rootfs")
        assertTrue(restored.resolve(LinuxEnvironmentPaths.READY_MARKER).isFile)
        assertTrue(restored.resolve("empty").isDirectory)
        assertEquals("snapshot content", restored.resolve("data/message.txt").readText())
    }

    @Test
    fun exportsAndRestoresSymbolicLinks() = runBlocking {
        val source = temporaryFolder.newFolder()
        source.resolve(LinuxEnvironmentPaths.READY_MARKER).writeText("ready")
        source.resolve("data").mkdir()
        source.resolve("data/message.txt").writeText("snapshot content")
        val linkTarget = source.toPath().fileSystem.getPath("data", "message.txt")
        val link = runCatching { Files.createSymbolicLink(source.toPath().resolve("message"), linkTarget) }
        assumeTrue("Symbolic link creation is unavailable: ${link.exceptionOrNull()}", link.isSuccess)

        val archive = ByteArrayOutputStream()
        LinuxSnapshotManager.exportSnapshot(source, archive).getOrThrow()
        val environment = temporaryFolder.newFolder()
        LinuxSnapshotManager.restoreSnapshot(environment, archive.toByteArray().inputStream()).getOrThrow()

        val restoredLink = environment.resolve("rootfs/message").toPath()
        assertTrue(Files.isSymbolicLink(restoredLink))
        assertEquals(linkTarget, Files.readSymbolicLink(restoredLink))
    }

    @Test
    fun rejectsMissingReadyMarkerAndPreservesRootfs() = runBlocking {
        assertRejected(archive("replacement.txt"), "快照缺少环境就绪标记")
    }

    @Test
    fun rejectsPathTraversalAndPreservesRootfs() = runBlocking {
        assertRejected(archive("../evil", LinuxEnvironmentPaths.READY_MARKER), "归档路径无效")
    }

    @Test
    fun rejectsTotalByteLimitAndPreservesRootfs() = runBlocking {
        val payloadBytes = "snapshot content".toByteArray().size.toLong()
        assertRejected(archive("replacement.txt", LinuxEnvironmentPaths.READY_MARKER), "快照归档解压总大小超限") {
            environment, input -> LinuxSnapshotManager.restoreSnapshot(environment, input, maxTotalBytes = payloadBytes)
        }
    }

    @Test
    fun rejectsEntryCountLimitAndPreservesRootfs() = runBlocking {
        assertRejected(archive("replacement.txt", LinuxEnvironmentPaths.READY_MARKER), "快照归档条目数超限") {
            environment, input -> LinuxSnapshotManager.restoreSnapshot(environment, input, maxEntries = 1)
        }
    }

    private suspend fun assertRejected(
        archive: ByteArray,
        reason: String,
        restore: suspend (File, InputStream) -> Result<SnapshotRestoreSummary> = { environment, input ->
            LinuxSnapshotManager.restoreSnapshot(environment, input)
        },
    ) {
        val environment = temporaryFolder.newFolder()
        val rootfs = File(environment, "rootfs").apply { mkdir() }
        rootfs.resolve("original.txt").writeText("original content")
        rootfs.resolve(LinuxEnvironmentPaths.READY_MARKER).writeText("original marker")

        val failure = restore(environment, archive.inputStream()).exceptionOrNull()

        assertTrue("Unexpected failure: $failure", failure is IllegalArgumentException && failure.message.orEmpty().startsWith(reason))
        assertEquals("original content", rootfs.resolve("original.txt").readText())
        assertEquals("original marker", rootfs.resolve(LinuxEnvironmentPaths.READY_MARKER).readText())
        assertFalse(rootfs.resolve("replacement.txt").exists())
        assertFalse(environment.resolve("evil").exists())
        assertFalse(environment.resolve("rootfs.installing").exists())
    }

    private fun archive(vararg names: String): ByteArray {
        val buffer = ByteArrayOutputStream()
        TarArchiveOutputStream(GZIPOutputStream(buffer)).use { tar ->
            for (name in names) {
                val content = "snapshot content".toByteArray()
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = content.size.toLong() })
                tar.write(content)
                tar.closeArchiveEntry()
            }
        }
        return buffer.toByteArray()
    }
}
