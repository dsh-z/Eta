package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.agent.terminal.shellQuote
import java.io.File
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
// 固定 SDK 34：Robolectric 的 API 36 android-all jar 内置旧版 commons-compress，
// 会遮蔽项目依赖的 1.28.0，导致 TarArchive 相关调用抛 NoSuchMethodError。
@Config(sdk = [34])
class PinnedLinuxToolInstallerTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun uvActivationCommandBacksUpVersionsRootBeforeSwitchingAndRollsBack() {
        val rootfs = temporary.newFolder("uv-rootfs")
        val archive = File(temporary.root, "uv.tar.gz")
        val artifact = artifact("uv", UV_VERSION, "uv.tar.gz")

        val script = PinnedLinuxToolInstaller.uvActivationCommand(artifact, archive, rootfs)

        val versions = File(rootfs, "opt/eta/uv")
        val previous = File(rootfs, "opt/eta/uv.previous")
        assertTrue(script.contains("eta_versions=${shellQuote(versions.absolutePath)}"))
        assertTrue(script.contains("eta_previous=${shellQuote(previous.absolutePath)}"))
        assertTrue(script.contains("eta_rollback() {"))
        assertTrue(script.contains("mv \"${'$'}eta_previous\" \"${'$'}eta_versions\" || eta_rollback_failed=1"))
        assertTrue(script.contains("eta_fail 70"))
        assertTrue(script.contains("eta_fail 71"))
        assertTrue(script.contains("eta_fail 72"))
        assertTrue(script.contains("rm -rf \"${'$'}eta_previous\" || exit 65"))
        // 清理 .previous 失败不应把已成功的安装变成失败。
        assertTrue(script.trimEnd().endsWith("rm -rf \"${'$'}eta_previous\" || true"))
        assertTrue(script.contains("eta_restore_entries() {"))
        // 恢复入口失败必须上报，rollback 才能返回 75。
        assertTrue(script.contains("mv \"${'$'}eta_uv_backup\" \"${'$'}eta_uv\" || eta_restore_failed=1"))
        assertTrue(script.contains("mv \"${'$'}eta_uvx_backup\" \"${'$'}eta_uvx\" || eta_restore_failed=1"))
        assertTrue(script.contains("return \"${'$'}eta_restore_failed\""))
        assertTrue(script.contains("eta_restore_entries || eta_rollback_failed=1"))

        val cleanupIndex = script.indexOf("rm -rf \"${'$'}eta_previous\" || exit 65")
        val backupIndex = script.indexOf("mv \"${'$'}eta_versions\" \"${'$'}eta_previous\" || exit 68")
        val switchIndex = script.indexOf("mv \"${'$'}eta_staging\" \"${'$'}eta_target\" || eta_fail 70")
        assertTrue(cleanupIndex in 0 until backupIndex)
        assertTrue(backupIndex in 0 until switchIndex)
        // 激活失败时先移回新目录再恢复备份，避免把 old root 覆盖掉。
        val rollbackRemoveIndex = script.indexOf("rm -rf \"${'$'}eta_versions\"")
        val rollbackRestoreIndex = script.indexOf("mv \"${'$'}eta_previous\" \"${'$'}eta_versions\" || eta_rollback_failed=1")
        assertTrue(rollbackRemoveIndex in 0 until rollbackRestoreIndex)
        assertPosixShellSyntax(script)
    }

    @Test
    fun nodeActivationCommandBacksUpVersionsRootBeforeSwitchingAndRollsBack() {
        val rootfs = temporary.newFolder("node-rootfs")
        val archive = File(temporary.root, "node.tar.xz")
        val artifact = artifact("node", NODE_VERSION, "node.tar.xz")

        val script = PinnedLinuxToolInstaller.nodeActivationCommand(artifact, archive, rootfs)

        val versions = File(rootfs, "opt/eta/node")
        val previous = File(rootfs, "opt/eta/node.previous")
        assertTrue(script.contains("eta_versions=${shellQuote(versions.absolutePath)}"))
        assertTrue(script.contains("eta_previous=${shellQuote(previous.absolutePath)}"))
        assertTrue(script.contains("eta_rollback() {"))
        assertTrue(script.contains("mv \"${'$'}eta_previous\" \"${'$'}eta_versions\" || eta_rollback_failed=1"))
        assertTrue(script.contains("ln -sfn '/opt/eta/node/$NODE_VERSION/bin/node'"))
        assertTrue(script.contains("|| eta_fail 71"))
        assertTrue(script.trimEnd().endsWith("rm -rf \"${'$'}eta_previous\" || true"))
        assertTrue(script.contains("eta_restore_entries() {"))
        assertTrue(script.contains("mv \"${'$'}eta_node_backup\" \"${'$'}eta_node\" || eta_restore_failed=1"))
        assertTrue(script.contains("mv \"${'$'}eta_npm_backup\" \"${'$'}eta_npm\" || eta_restore_failed=1"))
        assertTrue(script.contains("mv \"${'$'}eta_npx_backup\" \"${'$'}eta_npx\" || eta_restore_failed=1"))
        assertTrue(script.contains("return \"${'$'}eta_restore_failed\""))
        assertTrue(script.contains("eta_restore_entries || eta_rollback_failed=1"))

        val cleanupIndex = script.indexOf("rm -rf \"${'$'}eta_previous\" || exit 65")
        val backupIndex = script.indexOf("mv \"${'$'}eta_versions\" \"${'$'}eta_previous\" || exit 68")
        val switchIndex = script.indexOf("mv \"${'$'}eta_staging\" \"${'$'}eta_target\" || eta_fail 70")
        assertTrue(cleanupIndex in 0 until backupIndex)
        assertTrue(backupIndex in 0 until switchIndex)
        assertPosixShellSyntax(script)
    }

    @Test
    fun rootlessActivationPreservesPreviousVersionWhenTargetIsMissing() = runBlocking {
        val rootfs = temporary.newFolder("rootless-missing-target-rootfs")
        val archive = gzipArchive(
            "uv-rootless-missing-target.tar.gz",
            mapOf(
                "uv-package/uv" to "uv-binary",
                "uv-package/uvx" to "uvx-binary",
            ),
        )
        val versions = File(rootfs, "opt/eta/uv")
        val target = File(versions, UV_VERSION)
        // target 缺失时 .previous 是唯一旧版本，不能被当作垃圾清掉。
        val previous = File(versions, "$UV_VERSION.previous")
        previous.mkdirs()
        File(previous, "stale.txt").writeText("stale")

        val activated = PinnedLinuxToolInstaller.activateRootlessProfile(
            tool = ManagedLinuxTool.UV,
            version = UV_VERSION,
            archive = archive,
            rootfs = rootfs,
        )

        assertTrue(activated)
        assertEquals("uv-binary", File(target, "uv").readText())
        assertFalse(previous.exists())
        assertFalse(File(rootfs, "opt/eta/uv.installing").exists())
    }

    @Test
    fun rootlessActivationReplacesTargetAndRemovesPrevious() = runBlocking {
        val rootfs = temporary.newFolder("rootless-success-rootfs")
        val archive = gzipArchive(
            "uv-rootless.tar.gz",
            mapOf(
                "uv-package/uv" to "uv-binary",
                "uv-package/uvx" to "uvx-binary",
            ),
        )
        val versions = File(rootfs, "opt/eta/uv")
        val target = File(versions, UV_VERSION)
        target.mkdirs()
        File(target, "old.txt").writeText("old")
        val previous = File(versions, "$UV_VERSION.previous")
        previous.mkdirs()
        File(previous, "stale.txt").writeText("stale")

        val activated = PinnedLinuxToolInstaller.activateRootlessProfile(
            tool = ManagedLinuxTool.UV,
            version = UV_VERSION,
            archive = archive,
            rootfs = rootfs,
        )

        assertTrue(activated)
        assertEquals("uv-binary", File(target, "uv").readText())
        assertFalse(File(target, "old.txt").exists())
        assertFalse(previous.exists())
        assertFalse(File(rootfs, "opt/eta/uv.installing").exists())
        val wrapper = File(rootfs, "usr/local/bin/uv")
        assertTrue(wrapper.isFile)
        assertTrue(wrapper.readText().contains("/opt/eta/uv/$UV_VERSION/uv"))
    }

    @Test
    fun rootlessActivationRestoresPreviousTargetWhenWrapperCreationFails() = runBlocking {
        val rootfs = temporary.newFolder("rootless-rollback-rootfs")
        val archive = gzipArchive(
            "uv-rootless-fail.tar.gz",
            mapOf(
                "uv-package/uv" to "new-uv",
                "uv-package/uvx" to "new-uvx",
            ),
        )
        val versions = File(rootfs, "opt/eta/uv")
        val target = File(versions, UV_VERSION)
        target.mkdirs()
        File(target, "old.txt").writeText("old")
        // usr/local/bin 是普通文件时无法创建 wrapper，激活必须在落盘后回滚。
        val blockedLocalBin = File(rootfs, "usr/local/bin")
        blockedLocalBin.parentFile.mkdirs()
        blockedLocalBin.writeText("blocker")

        val activated = PinnedLinuxToolInstaller.activateRootlessProfile(
            tool = ManagedLinuxTool.UV,
            version = UV_VERSION,
            archive = archive,
            rootfs = rootfs,
        )

        assertFalse(activated)
        assertEquals("old", File(target, "old.txt").readText())
        assertFalse(File(target, "uv").exists())
        val previous = File(versions, "$UV_VERSION.previous")
        assertFalse(previous.exists())
        assertFalse(File(rootfs, "opt/eta/uv.installing").exists())
        assertEquals("blocker", blockedLocalBin.readText())
    }

    @Test
    fun rootlessActivationCleansPartiallyCreatedEntriesWhenLinkCreationThrows() = runBlocking {
        val rootfs = temporary.newFolder("rootless-partial-link-rootfs")
        val archive = gzipArchive(
            "uv-rootless-partial.tar.gz",
            mapOf(
                "uv-package/uv" to "new-uv",
                "uv-package/uvx" to "new-uvx",
            ),
        )
        val versions = File(rootfs, "opt/eta/uv")
        val target = File(versions, UV_VERSION)
        target.mkdirs()
        File(target, "old.txt").writeText("old")
        // uvx 被目录占用会抛 IOException：已写入的 uv wrapper 必须被清理，旧版本目录必须恢复。
        val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        File(localBin, "uvx").mkdirs()

        val activated = PinnedLinuxToolInstaller.activateRootlessProfile(
            tool = ManagedLinuxTool.UV,
            version = UV_VERSION,
            archive = archive,
            rootfs = rootfs,
        )

        assertFalse(activated)
        assertEquals("old", File(target, "old.txt").readText())
        assertFalse(File(target, "uv").exists())
        assertFalse(File(localBin, "uv").exists())
        assertTrue(File(localBin, "uvx").isDirectory)
        assertFalse(File(versions, "$UV_VERSION.previous").exists())
        assertFalse(File(rootfs, "opt/eta/uv.installing").exists())
    }

    @Test
    fun rootlessActivationRestoresExistingEntriesWhenLinkCreationFails() = runBlocking {
        val rootfs = temporary.newFolder("rootless-restore-entry-rootfs")
        val archive = gzipArchive(
            "uv-rootless-restore.tar.gz",
            mapOf(
                "uv-package/uv" to "new-uv",
                "uv-package/uvx" to "new-uvx",
            ),
        )
        val versions = File(rootfs, "opt/eta/uv")
        val target = File(versions, UV_VERSION)
        target.mkdirs()
        File(target, "old.txt").writeText("old")
        val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        File(localBin, "uv").writeText("previous-wrapper")
        File(localBin, "uvx").mkdirs()

        val activated = PinnedLinuxToolInstaller.activateRootlessProfile(
            tool = ManagedLinuxTool.UV,
            version = UV_VERSION,
            archive = archive,
            rootfs = rootfs,
        )

        assertFalse(activated)
        assertEquals("old", File(target, "old.txt").readText())
        assertEquals("previous-wrapper", File(localBin, "uv").readText())
        assertTrue(File(localBin, "uvx").isDirectory)
        assertFalse(File(localBin, "uv.eta-previous").exists())
    }

    private fun artifact(id: String, version: String, fileName: String): VerifiedArtifact =
        VerifiedArtifact(
            id = id,
            version = version,
            fileName = fileName,
            url = "https://example.invalid/$fileName",
            sha256 = "a".repeat(64),
            sizeBytes = 1,
        )

    private fun gzipArchive(name: String, entries: Map<String, String>): File {
        val file = temporary.newFile(name)
        TarArchiveOutputStream(GZIPOutputStream(file.outputStream())).use { tar ->
            entries.forEach { (path, content) ->
                val bytes = content.toByteArray()
                tar.putArchiveEntry(
                    TarArchiveEntry(path).apply {
                        size = bytes.size.toLong()
                        mode = 493
                    },
                )
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
        return file
    }

    private fun assertPosixShellSyntax(script: String) {
        val process = try {
            ProcessBuilder("sh", "-n").redirectErrorStream(true).start()
        } catch (error: java.io.IOException) {
            assumeNoException("当前环境没有可用 sh，跳过 POSIX 语法校验", error)
            return
        }
        process.outputStream.use { output ->
            output.write(script.toByteArray())
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals("POSIX shell 语法校验失败: $output", 0, process.waitFor())
    }

    companion object {
        private const val UV_VERSION = "0.12.7"
        private const val NODE_VERSION = "26.8.1"
    }
}
