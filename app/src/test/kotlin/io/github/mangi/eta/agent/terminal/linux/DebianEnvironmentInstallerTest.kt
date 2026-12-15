package io.github.mangi.eta.agent.terminal.linux

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebianEnvironmentInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun artifactSelectionUsesPinnedTrixieIntegrityMetadata() {
        val artifact = DebianEnvironmentInstaller.artifactForAbis(
            listOf("armeabi-v7a", "arm64-v8a", "x86_64"),
        )

        requireNotNull(artifact)
        assertEquals("13", artifact.version)
        assertEquals("debian-trixie-aarch64-pd-v4.29.0.tar.xz", artifact.fileName)
        assertTrue(artifact.url.contains("termux/proot-distro/releases/download/v4.29.0"))
        assertEquals(1, artifact.preferredUrls.size)
        assertTrue(artifact.preferredUrls.single().startsWith("https://gh-proxy.com/"))
        assertTrue(artifact.preferredUrls.all { it.contains(artifact.fileName) })
        assertEquals(64, artifact.sha256.length)
        assertEquals(35_409_704L, artifact.sizeBytes)
    }

    @Test
    fun unsupportedAbiDoesNotGuessAnArtifact() {
        assertNull(DebianEnvironmentInstaller.artifactForAbis(listOf("armeabi-v7a", "x86")))
    }

    @Test
    fun readinessUsesInstallerMarkerOnly() {
        val rootfs = temporaryFolder.newFolder("rootfs")
        val marker = File(rootfs, LinuxEnvironmentPaths.READY_MARKER)

        assertFalse(LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath))
        marker.writeText("version=13\n")
        assertTrue(LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath))
    }

    @Test
    fun baseToolsetContainsGlibcAndAgentEssentials() {
        val packages = DebianEnvironmentInstaller.AGENT_PACKAGES

        assertTrue(packages.containsAll(listOf("bash", "coreutils", "git", "jq", "ripgrep", "sqlite3", "xz-utils")))
        assertFalse(packages.contains("nodejs"))
        assertFalse(packages.contains("npm"))
        assertFalse(packages.contains("python3"))
        assertFalse(packages.contains("python3-pip"))
        assertEquals(packages.distinct(), packages)
    }

    @Test
    fun aptMirrorsKeepDomesticCandidatesBeforeOfficialFallback() {
        assertEquals(listOf("tuna", "official"), DebianEnvironmentInstaller.APT_MIRRORS.map { it.id })
        assertTrue(DebianEnvironmentInstaller.APT_MIRRORS.dropLast(1).all { it.archiveBaseUrl.startsWith("https://mirrors.") })
        assertEquals(
            "https://security.debian.org/debian-security",
            DebianEnvironmentInstaller.APT_MIRRORS.first().securityBaseUrl,
        )
        val script = DebianEnvironmentInstaller.aptMirrorScript()
        assertTrue(script.contains("apt-get -o Acquire::Retries=2"))
        assertFalse(script.contains("mirrors.ustc.edu.cn"))
        assertFalse(script.contains("mirrors.aliyun.com"))
    }

    @Test
    fun aptMirrorScriptIsValidPosixShell() {
        assumePosixShellAvailable()
        val process = ProcessBuilder("sh", "-n").start()
        process.outputStream.use { output ->
            output.write(DebianEnvironmentInstaller.aptMirrorScript().toByteArray())
        }
        assertEquals(0, process.waitFor())
    }

    @Test
    fun rootfsActivationBacksUpExistingEnvironmentInsteadOfDeletingItFirst() {
        val script = DebianEnvironmentInstaller.rootfsActivationScript()

        assertTrue(script.contains("eta_previous=\"${'$'}{eta_rootfs}.previous\""))
        assertTrue(script.contains("mv \"${'$'}eta_rootfs\" \"${'$'}eta_previous\" || exit 68"))
        assertTrue(script.contains("mv \"${'$'}eta_previous\" \"${'$'}eta_rootfs\""))
        assertTrue(script.contains("exit 69"))
        // 激活前的残留备份清理失败必须中止，否则旧 rootfs 会被挪进残留目录。
        assertTrue(script.contains("rm -rf \"${'$'}eta_previous\" || exit 66"))
        // 激活成功后的备份清理失败只留下残留，不能把已成功的安装改判为失败。
        assertTrue(script.contains("rm -rf \"${'$'}eta_previous\" || true"))
        assertTrue(script.trimEnd().endsWith("rm -rf \"${'$'}eta_previous\" || true"))
        val backupIndex = script.indexOf("mv \"${'$'}eta_rootfs\" \"${'$'}eta_previous\"")
        val activationIndex = script.indexOf("mv \"${'$'}eta_temporary\" \"${'$'}eta_rootfs\"")
        assertTrue(backupIndex in 0 until activationIndex)
        assertFalse(script.contains("rm -rf \"${'$'}eta_rootfs\""))
    }

    @Test
    fun cleanupStagingRemovesLeftoverInstallingDirectory() {
        val rootfs = temporaryFolder.newFolder("cleanup-rootfs")
        val staging = File(rootfs.parentFile, "rootfs.installing")
        assertTrue(staging.mkdirs())
        File(staging, "partial").writeText("leftover")

        DebianEnvironmentInstaller.cleanupStaging(rootfs)

        assertFalse(staging.exists())
        assertTrue(rootfs.isDirectory)
    }

    /** Windows 等缺少 POSIX shell 的环境跳过语法校验；纯字符串断言仍跨平台执行。 */
    private fun assumePosixShellAvailable() {
        val usable = try {
            val probe = ProcessBuilder("sh", "-c", "exit 0").redirectErrorStream(true).start()
            probe.outputStream.close()
            probe.inputStream.use { it.readBytes() }
            probe.waitFor() == 0
        } catch (_: java.io.IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        assumeTrue("当前环境没有可用 sh，跳过 POSIX shell 校验", usable)
    }
}
