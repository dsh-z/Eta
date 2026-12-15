package io.github.mangi.eta.agent.terminal.linux

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class RootlessLinuxInstallerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun gzipExtractionPreservesExecutableHardlinksAndGuestAbsoluteLinks() = runBlocking {
        // 解包会落盘符号链接；Windows 未开开发者模式/非管理员时无权限，跳过该用例。
        assumeSymbolicLinksSupported()
        val archive = archive(false) {
            file("bin/tool", "hello", 493)
            link("bin/alias", "/bin/tool", TarConstants.LF_SYMLINK)
            link("bin/chain", "bin/hard", TarConstants.LF_LINK)
            link("bin/hard", "bin/tool", TarConstants.LF_LINK)
        }
        val root = temporary.newFolder("rootfs")
        RootlessLinuxInstaller.extract(archive, root, xz = false)
        assertEquals("hello", File(root, "bin/alias").readText())
        assertEquals("hello", File(root, "bin/hard").readText())
        assertEquals("hello", File(root, "bin/chain").readText())
        assertTrue(File(root, "bin/tool").canExecute())
        assertFalse(Files.readSymbolicLink(File(root, "bin/alias").toPath()).isAbsolute)
        val moved = File(temporary.root, "moved")
        assertTrue(root.renameTo(moved))
        assertEquals("hello", File(moved, "bin/alias").readText())
    }

    @Test fun xzExtractionStripsTheDebianRootfsPrefix() = runBlocking {
        val archive = archive(true) { file("rootfs/etc/issue", "Debian") }
        val root = temporary.newFolder("rootfs")
        RootlessLinuxInstaller.extract(archive, root, xz = true, stripComponents = 1)
        assertEquals("Debian", File(root, "etc/issue").readText())
        assertFalse(File(root, "rootfs").exists())
    }

    @Test fun rejectsTraversalWithoutWritingOutsideDestination() {
        val archive = archive(false) { file("../outside", "bad") }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { RootlessLinuxInstaller.extract(archive, temporary.newFolder("rootfs"), false) }
        }
        assertFalse(File(temporary.root, "outside").exists())
    }

    @Test fun rejectsEscapingSymlinks() {
        val archive = archive(false) { link("escape", "../../outside", TarConstants.LF_SYMLINK) }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { RootlessLinuxInstaller.extract(archive, temporary.newFolder("rootfs"), false) }
        }
        assertFalse(File(temporary.root, "outside").exists())
    }

    @Test fun archiveLinksCannotRedirectLaterFileWrites() {
        val archive = archive(false) {
            link("directory", "../outside", TarConstants.LF_SYMLINK)
            file("directory/sensitive", "bad")
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { RootlessLinuxInstaller.extract(archive, temporary.newFolder("rootfs"), false) }
        }
        assertFalse(File(temporary.root, "outside/sensitive").exists())
    }

    @Test fun activationRefusesToOverwriteReadyEnvironment() {
        val rootfs = temporary.newFolder("ready-rootfs")
        File(rootfs, LinuxEnvironmentPaths.READY_MARKER).writeText("version=13\n")
        val staging = temporary.newFolder("staging")
        File(staging, "new").writeText("new")
        val previous = File(temporary.root, "rootfs.previous")

        val failure = assertThrows(RootlessInstallFailure::class.java) {
            RootlessLinuxInstaller.activateStaging(staging, rootfs, previous)
        }

        assertEquals("ENVIRONMENT_ALREADY_EXISTS", failure.code)
        assertTrue(File(rootfs, LinuxEnvironmentPaths.READY_MARKER).isFile)
        assertTrue(staging.isDirectory)
        assertFalse(previous.exists())
    }

    @Test fun activationReplacesIncompleteDirectoryThroughPreviousBackup() {
        val rootfs = temporary.newFolder("incomplete-rootfs")
        File(rootfs, "stale").writeText("stale")
        val staging = temporary.newFolder("staging")
        File(staging, LinuxEnvironmentPaths.READY_MARKER).writeText("version=13\n")
        val previous = File(temporary.root, "rootfs.previous")

        RootlessLinuxInstaller.activateStaging(staging, rootfs, previous)

        assertTrue(File(rootfs, LinuxEnvironmentPaths.READY_MARKER).isFile)
        assertFalse(File(rootfs, "stale").exists())
        assertFalse(staging.exists())
        // 激活成功后备份必须被清理，不能留下两份环境。
        assertFalse(previous.exists())
    }

    @Test fun activationFailureRestoresPreviousRootfs() {
        val rootfs = temporary.newFolder("blocked-rootfs")
        File(rootfs, "stale").writeText("stale")
        // staging 不存在时 renameTo 必然失败，用于模拟激活阶段出错。
        val staging = File(temporary.root, "missing-staging")
        val previous = File(temporary.root, "rootfs.previous")
        previous.mkdirs()
        File(previous, "orphan").writeText("orphan")

        val failure = assertThrows(RootlessInstallFailure::class.java) {
            RootlessLinuxInstaller.activateStaging(staging, rootfs, previous)
        }

        assertEquals("ENVIRONMENT_ACTIVATION_FAILED", failure.code)
        assertTrue(File(rootfs, "stale").isFile)
        assertFalse(File(rootfs, "orphan").exists())
        assertFalse(previous.exists())
    }

    /** Windows 等缺少符号链接权限的环境跳过链接用例；其余纯文件断言仍跨平台执行。 */
    private fun assumeSymbolicLinksSupported() {
        val probeDir = temporary.newFolder("symlink-probe")
        val supported = try {
            Files.createSymbolicLink(File(probeDir, "probe").toPath(), Paths.get("target"))
            true
        } catch (_: UnsupportedOperationException) {
            false
        } catch (_: java.io.IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        assumeTrue("当前文件系统不支持创建符号链接，跳过链接用例", supported)
    }

    private fun archive(xz: Boolean, content: TarArchiveOutputStream.() -> Unit): File {
        val file = temporary.newFile(if (xz) "archive.tar.xz" else "archive.tar.gz")
        val output = if (xz) XZOutputStream(file.outputStream(), LZMA2Options()) else GZIPOutputStream(file.outputStream())
        TarArchiveOutputStream(output).use { it.content() }
        return file
    }

    private fun TarArchiveOutputStream.file(name: String, value: String, mode: Int = 420) {
        val bytes = value.toByteArray()
        putArchiveEntry(TarArchiveEntry(name).apply { size = bytes.size.toLong(); this.mode = mode })
        write(bytes)
        closeArchiveEntry()
    }

    private fun TarArchiveOutputStream.link(name: String, target: String, type: Byte) {
        putArchiveEntry(TarArchiveEntry(name, type).apply { linkName = target })
        closeArchiveEntry()
    }
}
