package io.github.mangi.eta.agent.terminal.linux

import android.app.Application
import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import io.github.mangi.eta.agent.terminal.LinuxDistribution

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class LinuxApkAnalysisInstallerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun artifactManifestPinsOfficialHttpsDownloadsAndIntegrityMetadata() {
        val artifacts = LinuxApkAnalysisInstaller.ARTIFACTS

        assertEquals(listOf("jadx", "apktool", "smali", "baksmali"), artifacts.map { it.id })
        assertTrue(artifacts.all { artifact -> artifact.url.startsWith("https://github.com/") })
        assertTrue(artifacts.all { artifact -> artifact.preferredUrls.size == 1 })
        assertTrue(
            artifacts.all { artifact ->
                artifact.preferredUrls.single().startsWith("https://gh-proxy.com/")
            },
        )
        assertTrue(
            artifacts.all { artifact ->
                artifact.preferredUrls.all { preferred -> preferred.endsWith(artifact.url) }
            },
        )
        assertTrue(artifacts.all { artifact -> artifact.sha256.matches(Regex("[0-9a-f]{64}")) })
        assertTrue(artifacts.all { artifact -> artifact.sizeBytes > 1_000_000L })
        assertEquals(97_957_320L, artifacts.sumOf { artifact -> artifact.sizeBytes })
        assertTrue(LinuxApkAnalysisInstaller.MIN_AVAILABLE_BYTES > artifacts.sumOf { it.sizeBytes } * 2)
    }

    @Test
    fun cachedArtifactVerificationRejectsWrongSizeAndDigest() {
        val file = temporaryFolder.newFile("artifact.bin")
        val artifact = VerifiedArtifact(
            id = "fixture",
            version = "1",
            fileName = file.name,
            url = "https://example.invalid/artifact.bin",
            sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sizeBytes = 3,
        )
        val downloader = VerifiedArtifactDownloader()

        file.writeText("ab")
        assertFalse(downloader.verify(artifact, file))
        file.writeText("abd")
        assertFalse(downloader.verify(artifact, file))
        file.writeText("abc")
        assertTrue(downloader.verify(artifact, file))
    }

    @Test
    fun apktoolWrapperRejectsBuildWithoutArm64Aapt2() {
        val wrapper = LinuxApkAnalysisInstaller.APKTOOL_WRAPPER

        assertTrue(wrapper.contains("b|build"))
        assertTrue(wrapper.contains("APKTOOL_BUILD_UNAVAILABLE"))
        assertTrue(wrapper.contains("exit 64"))
        assertTrue(wrapper.contains("exec java -jar"))
    }

    @Test
    fun javaWrapperUsesDistributionJavaAlternative() {
        val wrapper = LinuxApkAnalysisInstaller.JAVA_WRAPPER

        assertTrue(wrapper.contains("exec /usr/bin/java"))
    }

    @Test
    fun javaRuntimeUsesSelectedDistributionStablePackage() {
        assertEquals(
            "/usr/local/bin/eta-apk install openjdk25-jdk",
            linuxApkJavaInstallCommand(LinuxDistribution.ALPINE),
        )
        assertEquals(
            "/usr/local/bin/eta-apt install openjdk-25-jdk-headless",
            linuxApkJavaInstallCommand(LinuxDistribution.DEBIAN),
        )
    }

    @Test
    fun downloaderUsesPinnedFallbackAfterOfficialEndpointFails() = runBlocking {
        val requestedHosts = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requestedHosts += request.url.host
                if (request.url.host == "official.invalid") {
                    response(request, 502, ByteArray(0))
                } else {
                    response(request, 200, "abc".encodeToByteArray())
                }
            }
            .build()
        val artifact = VerifiedArtifact(
            id = "fixture",
            version = "1",
            fileName = "fixture.bin",
            url = "https://official.invalid/fixture.bin",
            sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sizeBytes = 3,
            fallbackUrls = listOf("https://fallback.invalid/fixture.bin"),
        )
        val target = File(temporaryFolder.root, artifact.fileName)

        assertTrue(VerifiedArtifactDownloader(client, NoopLogger).download(artifact, target))
        assertEquals(listOf("official.invalid", "fallback.invalid"), requestedHosts)
        assertEquals("abc", target.readText())
    }

    @Test
    fun downloaderUsesPreferredMirrorBeforeOfficialEndpoint() = runBlocking {
        val requestedHosts = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requestedHosts += request.url.host
                response(request, 200, "abc".encodeToByteArray())
            }
            .build()
        val artifact = VerifiedArtifact(
            id = "fixture",
            version = "1",
            fileName = "preferred-fixture.bin",
            url = "https://official.invalid/fixture.bin",
            sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sizeBytes = 3,
            preferredUrls = listOf("https://mirror.invalid/fixture.bin"),
        )
        val target = File(temporaryFolder.root, artifact.fileName)

        assertTrue(VerifiedArtifactDownloader(client, NoopLogger).download(artifact, target))
        assertEquals(listOf("mirror.invalid"), requestedHosts)
    }

    @Test
    fun prootRollbackRestoresPreviousProfileAndRebuildsLinks() = runBlocking {
        assumeSymbolicLinksSupported()
        val rootfs = temporaryFolder.newFolder("proot-rollback-rootfs")
        val profileRoot = File(rootfs, "opt/eta/apk-analysis")
        val current = File(profileRoot, "current").apply { mkdirs() }
        val previous = File(profileRoot, "previous").apply { mkdirs() }
        File(current, "bin").mkdirs()
        File(current, "bin/java").writeText("new")
        File(previous, "bin").mkdirs()
        File(previous, "bin/java").writeText("old")
        val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER).apply { writeText("profile=1\n") }
        val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        val link = File(localBin, "java").toPath()
        Files.createSymbolicLink(link, Paths.get("../../../opt/eta/apk-analysis/current/bin/java"))

        val rolledBack = LinuxApkAnalysisInstaller.rollbackRootlessProfile(rootfs)

        assertTrue(rolledBack)
        assertEquals("old", File(current, "bin/java").readText())
        assertFalse(previous.exists())
        assertFalse(marker.exists())
        assertTrue(Files.isSymbolicLink(link))
        assertEquals(
            Paths.get("../../../opt/eta/apk-analysis/current/bin/java"),
            Files.readSymbolicLink(link),
        )
    }

    @Test
    fun prootRollbackWithoutPreviousRemovesCurrentMarkerAndLinks() = runBlocking {
        assumeSymbolicLinksSupported()
        val rootfs = temporaryFolder.newFolder("proot-rollback-empty-rootfs")
        val profileRoot = File(rootfs, "opt/eta/apk-analysis")
        val current = File(profileRoot, "current").apply { mkdirs() }
        File(current, "bin").mkdirs()
        File(current, "bin/java").writeText("new")
        val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER).apply { writeText("profile=1\n") }
        val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        val link = File(localBin, "java").toPath()
        Files.createSymbolicLink(link, Paths.get("../../../opt/eta/apk-analysis/current/bin/java"))

        val rolledBack = LinuxApkAnalysisInstaller.rollbackRootlessProfile(rootfs)

        assertTrue(rolledBack)
        assertFalse(current.exists())
        assertFalse(marker.exists())
        assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun prootRollbackReportsFailureWhenLinksCannotBeSynchronized() = runBlocking {
        val rootfs = temporaryFolder.newFolder("proot-rollback-failure-rootfs")
        val profileRoot = File(rootfs, "opt/eta/apk-analysis")
        val current = File(profileRoot, "current").apply { mkdirs() }
        File(current, "bin").mkdirs()
        File(current, "bin/java").writeText("new")
        val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER).apply { writeText("profile=1\n") }
        // usr/local/bin 被普通文件占用时无法同步链接，回滚必须返回失败而非静默吞错。
        val blockedLocalBin = File(rootfs, "usr/local/bin")
        blockedLocalBin.parentFile.mkdirs()
        blockedLocalBin.writeText("blocker")

        val rolledBack = LinuxApkAnalysisInstaller.rollbackRootlessProfile(rootfs)

        assertFalse(rolledBack)
        assertFalse(current.exists())
        assertFalse(marker.exists())
        assertEquals("blocker", blockedLocalBin.readText())
    }

    @Test
    fun rootlessActivationFailureRestoresPreviousProfileAndClearsMarker() = runBlocking {
        val rootfs = temporaryFolder.newFolder("proot-activate-failure-rootfs")
        val profileRoot = File(rootfs, "opt/eta/apk-analysis")
        val current = File(profileRoot, "current").apply { mkdirs() }
        File(current, "bin").mkdirs()
        File(current, "bin/java").writeText("old")
        val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER).apply { writeText("profile=1\n") }
        // 缺少 jadx 时 chmod 失败，必须回滚到上一份 profile 并清掉就绪标记。
        val staging = File(rootfs, "staging").apply { mkdirs() }
        File(staging, "bin").mkdirs()
        File(staging, "bin/java").writeText("new")

        val activated = LinuxApkAnalysisInstaller.activateRootlessProfile(rootfs, staging)

        assertFalse(activated)
        assertEquals("old", File(current, "bin/java").readText())
        assertFalse(File(profileRoot, "previous").exists())
        assertFalse(marker.exists())
        assertFalse(staging.exists())
    }

    @Test
    fun rootlessActivationSuccessSwitchesProfileAndDropsPrevious() = runBlocking {
        assumeSymbolicLinksSupported()
        val rootfs = temporaryFolder.newFolder("proot-activate-success-rootfs")
        val profileRoot = File(rootfs, "opt/eta/apk-analysis")
        val current = File(profileRoot, "current").apply { mkdirs() }
        File(current, "bin").mkdirs()
        File(current, "bin/java").writeText("old")
        val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER).apply { writeText("profile=1\n") }
        val staging = File(rootfs, "staging").apply { mkdirs() }
        listOf("bin/java", "jadx/bin/jadx", "bin/apktool", "bin/smali", "bin/baksmali").forEach { relative ->
            File(staging, relative).apply {
                parentFile.mkdirs()
                writeText("new")
            }
        }

        val activated = LinuxApkAnalysisInstaller.activateRootlessProfile(rootfs, staging)

        assertTrue(activated)
        assertEquals("new", File(current, "bin/java").readText())
        assertFalse(File(profileRoot, "previous").exists())
        assertFalse(marker.exists())
        listOf("java", "jadx", "apktool", "smali", "baksmali").forEach { name ->
            assertTrue(Files.isSymbolicLink(File(rootfs, "usr/local/bin/$name").toPath()))
        }
    }

    @Test
    fun activationCommandRollsBackOnChmodAndLinkFailureWithoutSwallowingErrors() {
        val rootfs = temporaryFolder.newFolder("activation-command-rootfs")
        val staging = File(rootfs, "staging")

        val script = LinuxApkAnalysisInstaller.apkAnalysisActivationCommand(rootfs, staging)

        assertFalse(script.contains("|| true"))
        assertTrue(script.contains("eta_remove_links || return 1"))
        assertTrue(script.contains("eta_restore_previous || exit 78"))
        assertTrue(script.contains("exit 72"))
        // 建链失败必须回滚并清理 marker。
        assertTrue(script.contains("eta_link_commands || {"))
        // 回滚中途失败时也要尽量清掉残留入口并同步 marker。
        assertTrue(script.contains("eta_cleanup_failed_restore"))
        assertTrue(script.contains("eta_cleanup_links"))
        assertTrue(script.trimEnd().endsWith("}"))
    }

    @Test
    fun prootLinkSyncRemovesPartialLinksWhenOneEntryFails() = runBlocking {
        assumeSymbolicLinksSupported()
        val rootfs = temporaryFolder.newFolder("proot-partial-links-rootfs")
        val current = File(rootfs, "opt/eta/apk-analysis/current").apply { mkdirs() }
        File(current, "bin").mkdirs()
        File(current, "bin/java").writeText("new")
        val localBin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        // apktool 被非空目录占用：删除旧入口时抛错，此前已创建的 java/jadx 链接必须被清理。
        val blocked = File(localBin, "apktool").apply { mkdirs() }
        File(blocked, "keep.txt").writeText("keep")

        val synced = LinuxApkAnalysisInstaller.syncRootlessLinks(rootfs, active = true)

        assertFalse(synced)
        assertFalse(Files.exists(File(localBin, "java").toPath(), LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(File(localBin, "jadx").toPath(), LinkOption.NOFOLLOW_LINKS))
        assertEquals("keep", File(blocked, "keep.txt").readText())
    }

    @Test
    fun rollbackCommandChecksEveryStepExitCode() {
        val rootfs = temporaryFolder.newFolder("rollback-command-rootfs")

        val script = LinuxApkAnalysisInstaller.apkAnalysisRollbackCommand(rootfs)

        assertTrue(script.contains("|| exit 81"))
        assertTrue(script.contains("|| exit 82"))
        assertTrue(script.contains("|| exit 83"))
        assertTrue(script.contains("eta_link_commands || exit 84"))
        assertTrue(script.contains("eta_remove_links || exit 85"))
    }

    private fun response(request: Request, code: Int, body: ByteArray): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Failed")
            .body(body.toResponseBody())
            .build()

    private fun assumeSymbolicLinksSupported() {
        val probeDir = temporaryFolder.newFolder("symlink-probe")
        try {
            Files.createSymbolicLink(File(probeDir, "probe").toPath(), Paths.get("target"))
        } catch (error: Exception) {
            assumeNoException("当前文件系统不支持创建符号链接，跳过 proot 链接用例", error)
        }
    }

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
