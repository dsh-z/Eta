package io.github.mangi.eta.agent.terminal.linux

import android.content.Context
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.agent.terminal.terminalEnvironment

internal enum class ApkAnalysisInstallStage {
    CHECKING,
    DOWNLOADING,
    PREPARING,
    INSTALLING_JAVA,
    ACTIVATING,
    VERIFYING,
    COMPLETE,
}

internal data class ApkAnalysisInstallProgress(
    val stage: ApkAnalysisInstallStage,
    val artifactName: String? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
)

internal sealed interface ApkAnalysisInstallResult {
    data object AlreadyReady : ApkAnalysisInstallResult
    data object EnvironmentNotReady : ApkAnalysisInstallResult
    data class InsufficientSpace(val requiredBytes: Long, val availableBytes: Long) : ApkAnalysisInstallResult
    data object Installed : ApkAnalysisInstallResult
    data class Failed(
        val stage: ApkAnalysisInstallStage,
        val exitCode: Int? = null,
        val detailLog: String? = null,
        val message: String? = null,
    ) : ApkAnalysisInstallResult
}

internal fun linuxApkAnalysisReady(rootfs: File): Boolean {
    val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER)
    if (!marker.isFile) return false
    return marker.useLines { lines ->
        lines.any { line -> line.trim() == "profile=${AlpineEnvironmentPaths.APK_ANALYSIS_REVISION}" }
    }
}

internal fun linuxApkJavaInstallCommand(distribution: LinuxDistribution): String =
    when (distribution) {
        LinuxDistribution.ALPINE -> "/usr/local/bin/eta-apk install openjdk25-jdk"
        LinuxDistribution.DEBIAN -> "/usr/local/bin/eta-apt install openjdk-25-jdk-headless"
    }

/** 为当前 Linux 发行版安装 Java 分析工具；APK 资源回编译仍需 ARM64 AAPT2 支持。 */
internal class LinuxApkAnalysisInstaller(
    private val context: Context,
    private val distribution: LinuxDistribution,
    private val artifactDownloader: VerifiedArtifactDownloader = VerifiedArtifactDownloader(),
) {
    private val rootfs = LinuxEnvironmentPaths.rootfsDir(context, distribution)
    private var lastCommandFailure: ApkAnalysisInstallResult.Failed? = null

    fun isReady(): Boolean = linuxApkAnalysisReady(rootfs)

    suspend fun install(
        onProgress: suspend (ApkAnalysisInstallProgress) -> Unit = {},
    ): ApkAnalysisInstallResult {
        installMutex.lock()
        return try {
            installLocked(onProgress)
        } finally {
            installMutex.unlock()
        }
    }

    private suspend fun installLocked(
        onProgress: suspend (ApkAnalysisInstallProgress) -> Unit,
    ): ApkAnalysisInstallResult = withContext(Dispatchers.IO) {
        if (isReady()) return@withContext ApkAnalysisInstallResult.AlreadyReady
        onProgress(ApkAnalysisInstallProgress(ApkAnalysisInstallStage.CHECKING))
        if (!LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath) ||
            !File(rootfs, AlpineEnvironmentPaths.COMMON_TOOLS_MARKER).isFile
        ) {
            return@withContext ApkAnalysisInstallResult.EnvironmentNotReady
        }
        val availableBytes = rootfs.parentFile?.usableSpace ?: context.filesDir.usableSpace
        if (availableBytes < MIN_AVAILABLE_BYTES) {
            return@withContext ApkAnalysisInstallResult.InsufficientSpace(
                requiredBytes = MIN_AVAILABLE_BYTES,
                availableBytes = availableBytes,
            )
        }

        val downloadedArtifacts = linkedMapOf<VerifiedArtifact, File>()
        lastCommandFailure = null
        for (artifact in ARTIFACTS) {
            coroutineContext.ensureActive()
            val target = File(AlpineEnvironmentPaths.artifactDir(context), artifact.fileName)
            onProgress(
                ApkAnalysisInstallProgress(
                    stage = ApkAnalysisInstallStage.DOWNLOADING,
                    artifactName = artifact.id,
                    totalBytes = artifact.sizeBytes,
                ),
            )
            val downloaded = try { artifactDownloader.download(artifact, target) { downloadedBytes, totalBytes ->
                onProgress(
                    ApkAnalysisInstallProgress(
                        stage = ApkAnalysisInstallStage.DOWNLOADING,
                        artifactName = artifact.id,
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                    ),
                )
            } } catch (cancellation: CancellationException) { throw cancellation } catch (error: Exception) {
                return@withContext ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.DOWNLOADING, message = error.message)
            }
            if (!downloaded) {
                return@withContext ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.DOWNLOADING)
            }
            downloadedArtifacts[artifact] = target
        }

        coroutineContext.ensureActive()
        onProgress(ApkAnalysisInstallProgress(ApkAnalysisInstallStage.PREPARING))
        val staging = AlpineEnvironmentPaths.profileStagingDir(context, PROFILE_ID)
        val prepared = try { prepareStaging(staging, downloadedArtifacts) } catch (cancellation: CancellationException) { throw cancellation } catch (error: Exception) {
            return@withContext ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.PREPARING, message = error.message)
        }
        if (!prepared) {
            return@withContext ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.PREPARING)
        }

        coroutineContext.ensureActive()
        onProgress(ApkAnalysisInstallProgress(ApkAnalysisInstallStage.INSTALLING_JAVA))
        if (!installJava(rootfs)) {
            return@withContext lastCommandFailure ?: ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.INSTALLING_JAVA)
        }

        coroutineContext.ensureActive()
        onProgress(ApkAnalysisInstallProgress(ApkAnalysisInstallStage.ACTIVATING))
        if (!activateStaging(rootfs, staging)) {
            return@withContext lastCommandFailure ?: ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.ACTIVATING)
        }

        coroutineContext.ensureActive()
        onProgress(ApkAnalysisInstallProgress(ApkAnalysisInstallStage.VERIFYING))
        if (!verifyAndMark(rootfs)) {
            if (!rollback(rootfs)) {
                AndroidAgentLogger.warn("APK analysis profile action=rollback outcome=failed")
            }
            return@withContext lastCommandFailure ?: ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.VERIFYING)
        }

        cleanupAfterSuccess(rootfs, downloadedArtifacts.values)
        onProgress(ApkAnalysisInstallProgress(ApkAnalysisInstallStage.COMPLETE))
        ApkAnalysisInstallResult.Installed
    }

    private fun prepareStaging(
        staging: File,
        artifacts: Map<VerifiedArtifact, File>,
    ): Boolean = try {
        staging.deleteRecursively()
        check(staging.mkdirs())
        val jadxArchive = artifacts.getValue(JADX_ARTIFACT)
        check(extractJadx(jadxArchive, staging))
        val libraryDir = File(staging, "lib").apply { check(mkdirs()) }
        artifacts.getValue(APKTOOL_ARTIFACT).copyTo(File(libraryDir, "apktool.jar"), overwrite = true)
        artifacts.getValue(SMALI_ARTIFACT).copyTo(File(libraryDir, "smali.jar"), overwrite = true)
        artifacts.getValue(BAKSMALI_ARTIFACT).copyTo(File(libraryDir, "baksmali.jar"), overwrite = true)
        val binDir = File(staging, "bin").apply { check(mkdirs()) }
        File(binDir, "java").writeText(JAVA_WRAPPER)
        File(binDir, "apktool").writeText(APKTOOL_WRAPPER)
        File(binDir, "smali").writeText(javaJarWrapper("smali.jar"))
        File(binDir, "baksmali").writeText(javaJarWrapper("baksmali.jar"))
        true
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        AndroidAgentLogger.warn(
            "APK analysis profile action=prepare outcome=failed errorType=${throwable.safeLogType()}",
        )
        staging.deleteRecursively()
        false
    }

    private fun extractJadx(archive: File, staging: File): Boolean {
        val targets = mapOf(
            "bin/jadx" to File(staging, "jadx/bin/jadx"),
            "lib/jadx-$JADX_VERSION-all.jar" to File(staging, "jadx/lib/jadx-$JADX_VERSION-all.jar"),
            "LICENSE" to File(staging, "licenses/jadx-LICENSE"),
        )
        val extracted = mutableSetOf<String>()
        var extractedBytes = 0L
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = targets[entry.name]
                if (target != null) {
                    check(!entry.isDirectory && extracted.add(entry.name))
                    target.parentFile?.mkdirs()
                    target.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            extractedBytes += count.toLong()
                            check(extractedBytes <= MAX_JADX_EXTRACTED_BYTES)
                            output.write(buffer, 0, count)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        return extracted == targets.keys
    }

    private suspend fun installJava(rootfs: File): Boolean {
        val result = try { InstallerShellRunner.run(
            command = linuxApkJavaInstallCommand(distribution),
            timeoutSeconds = 900,
            environment = distribution.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        ) } catch (cancellation: CancellationException) { throw cancellation } catch (error: Exception) {
            lastCommandFailure = ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.INSTALLING_JAVA, message = error.message)
            return false
        }
        AndroidAgentLogger.info(
            "APK analysis profile action=install_java " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}",
        )
        if (result.exitCode != 0) {
            lastCommandFailure = ApkAnalysisInstallResult.Failed(
                ApkAnalysisInstallStage.INSTALLING_JAVA,
                exitCode = result.exitCode,
                detailLog = result.tailLog().ifBlank { null },
            )
        }
        return result.exitCode == 0
    }

    private suspend fun activateStaging(rootfs: File, staging: File): Boolean {
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            return activateRootless(rootfs, staging)
        }
        val result = try { InstallerShellRunner.run(
            command = apkAnalysisActivationCommand(rootfs, staging),
            timeoutSeconds = 60,
            environment = TerminalEnvironment.ANDROID,
        ) } catch (cancellation: CancellationException) { throw cancellation } catch (error: Exception) {
            lastCommandFailure = ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.ACTIVATING, message = error.message)
            return false
        }
        AndroidAgentLogger.info(
            "APK analysis profile action=activate " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} exitCode=${result.exitCode}",
        )
        if (result.exitCode != 0) {
            lastCommandFailure = ApkAnalysisInstallResult.Failed(
                ApkAnalysisInstallStage.ACTIVATING,
                exitCode = result.exitCode,
                detailLog = result.tailLog().ifBlank { null },
            )
        }
        return result.exitCode == 0
    }

    private suspend fun verifyAndMark(rootfs: File): Boolean {
        val command = """
            rm -f /${AlpineEnvironmentPaths.APK_ANALYSIS_MARKER}
            java -version >/dev/null 2>&1 || exit 81
            jadx --version >/dev/null 2>&1 || exit 82
            apktool --version >/dev/null 2>&1 || exit 83
            smali --version >/dev/null 2>&1 || exit 84
            baksmali --version >/dev/null 2>&1 || exit 85
            cat > /${AlpineEnvironmentPaths.APK_ANALYSIS_MARKER} <<'ETA_APK_ANALYSIS_EOF'
            profile=${AlpineEnvironmentPaths.APK_ANALYSIS_REVISION}
            jadx=$JADX_VERSION
            apktool=$APKTOOL_VERSION
            smali=$SMALI_VERSION
            ETA_APK_ANALYSIS_EOF
            chmod 0644 /${AlpineEnvironmentPaths.APK_ANALYSIS_MARKER} || exit 86
        """.trimIndent()
        val result = try { InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 90,
            environment = distribution.terminalEnvironment,
            linuxRootfsPath = rootfs.absolutePath,
        ) } catch (cancellation: CancellationException) { throw cancellation } catch (error: Exception) {
            lastCommandFailure = ApkAnalysisInstallResult.Failed(ApkAnalysisInstallStage.VERIFYING, message = error.message)
            return false
        }
        AndroidAgentLogger.info(
            "APK analysis profile action=verify " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}",
        )
        if (result.exitCode != 0) {
            lastCommandFailure = ApkAnalysisInstallResult.Failed(
                ApkAnalysisInstallStage.VERIFYING,
                exitCode = result.exitCode,
                detailLog = result.tailLog().ifBlank { null },
            )
        }
        return result.exitCode == 0
    }

    private suspend fun rollback(rootfs: File): Boolean =
        rollbackProfile(rootfs, LinuxEnvironmentPaths.backendOf(rootfs.absolutePath))

    private suspend fun cleanupAfterSuccess(rootfs: File, artifacts: Collection<File>) {
        artifacts.forEach { artifact ->
            if (artifact.exists() && !artifact.delete()) {
                AndroidAgentLogger.warn("APK analysis profile action=cleanup outcome=failed target=artifact name=${artifact.name}")
            }
        }
        val previous = File(rootfs, "opt/eta/apk-analysis/previous")
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            if (previous.exists() && !previous.deleteRecursively()) {
                AndroidAgentLogger.warn("APK analysis profile action=cleanup backend=proot outcome=failed target=previous")
            }
            return
        }
        val command = """
            ${AndroidBusyBox.discoveryScript()}
            [ -n "${'$'}eta_busybox" ] || exit 127
            "${'$'}eta_busybox" rm -rf ${shellQuote(previous.absolutePath)}
        """.trimIndent()
        val result = InstallerShellRunner.run(command, 30, TerminalEnvironment.ANDROID)
        if (result.exitCode != 0) {
            AndroidAgentLogger.warn(
                "APK analysis profile action=cleanup backend=root outcome=failed exitCode=${result.exitCode}",
            )
        }
    }

    private fun activateRootless(rootfs: File, staging: File): Boolean =
        activateRootlessProfile(rootfs, staging)

    companion object {
        private const val PROFILE_ID = "apk-analysis"
        private const val JADX_VERSION = "1.5.6"
        private const val APKTOOL_VERSION = "3.0.3"
        private const val SMALI_VERSION = "3.0.10"
        private const val MAX_JADX_EXTRACTED_BYTES = 128L * 1024L * 1024L
        internal const val MIN_AVAILABLE_BYTES = 768L * 1024L * 1024L

        private val installMutex = Mutex()
        private val GITHUB_PROXY_PREFIXES = listOf(
            "https://gh-proxy.com/",
        )

        internal val JADX_ARTIFACT = githubReleaseArtifact(
            id = "jadx",
            version = JADX_VERSION,
            fileName = "jadx-$JADX_VERSION.zip",
            repository = "skylot/jadx",
            tag = "v$JADX_VERSION",
            sha256 = "545ea2be9c242511bc145755cf4bda2485ade42966e096f8b4d3da2a230e8974",
            sizeBytes = 72_646_741L,
        )
        internal val APKTOOL_ARTIFACT = githubReleaseArtifact(
            id = "apktool",
            version = APKTOOL_VERSION,
            fileName = "apktool_$APKTOOL_VERSION.jar",
            repository = "iBotPeaches/Apktool",
            tag = "v$APKTOOL_VERSION",
            sha256 = "dbf930b076c6b9be08d57c449cacefc3bdd6b71ebd59b3066fc0e1f5b14f9423",
            sizeBytes = 15_478_013L,
        )
        internal val SMALI_ARTIFACT = githubReleaseArtifact(
            id = "smali",
            version = SMALI_VERSION,
            fileName = "smali-$SMALI_VERSION-fat-release.jar",
            repository = "baksmali/smali",
            tag = SMALI_VERSION,
            sha256 = "32fa0e88a6c397b3922201adf5f3e534fbaed5a663c71d0c558c3ddce0af844a",
            sizeBytes = 5_384_623L,
        )
        internal val BAKSMALI_ARTIFACT = githubReleaseArtifact(
            id = "baksmali",
            version = SMALI_VERSION,
            fileName = "baksmali-$SMALI_VERSION-fat-release.jar",
            repository = "baksmali/smali",
            tag = SMALI_VERSION,
            sha256 = "37ae4a41a8886e15c20b8362fa4250f96bbdb55e1a608199ad8b5dff068b588f",
            sizeBytes = 4_447_943L,
        )
        internal val ARTIFACTS = listOf(
            JADX_ARTIFACT,
            APKTOOL_ARTIFACT,
            SMALI_ARTIFACT,
            BAKSMALI_ARTIFACT,
        )

        private const val PROFILE_DIRECTORY = "opt/eta/apk-analysis"
        private const val ROLLBACK_FAILED_EXIT_CODE = 78
        private val APK_ANALYSIS_LINKS = listOf(
            "java" to "bin/java",
            "jadx" to "jadx/bin/jadx",
            "apktool" to "bin/apktool",
            "smali" to "bin/smali",
            "baksmali" to "bin/baksmali",
        )

        internal suspend fun rollbackProfile(rootfs: File, backend: LinuxExecutionBackend): Boolean {
            if (backend == LinuxExecutionBackend.PROOT) return rollbackRootlessProfile(rootfs)
            val result = InstallerShellRunner.run(
                command = apkAnalysisRollbackCommand(rootfs),
                timeoutSeconds = 30,
                environment = TerminalEnvironment.ANDROID,
            )
            if (result.exitCode != 0) {
                AndroidAgentLogger.warn(
                    "APK analysis profile action=rollback backend=root outcome=failed exitCode=${result.exitCode}",
                )
                return false
            }
            return true
        }

        internal fun rollbackRootlessProfile(rootfs: File): Boolean {
            val profileRoot = File(rootfs, PROFILE_DIRECTORY)
            val current = File(profileRoot, "current")
            val previous = File(profileRoot, "previous")
            val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER)
            var ok = true
            try {
                if (current.exists() && !current.deleteRecursively()) {
                    AndroidAgentLogger.warn("APK analysis profile action=rollback backend=proot outcome=failed step=remove_current")
                    ok = false
                }
                if (previous.exists() && !previous.renameTo(current)) {
                    AndroidAgentLogger.warn("APK analysis profile action=rollback backend=proot outcome=failed step=restore_previous")
                    ok = false
                }
                if (marker.exists() && !marker.delete()) {
                    AndroidAgentLogger.warn("APK analysis profile action=rollback backend=proot outcome=failed step=remove_marker")
                    ok = false
                }
        } catch (error: Exception) {
                AndroidAgentLogger.warn(
                    "APK analysis profile action=rollback backend=proot outcome=failed " +
                        "errorType=${error.safeLogType()}",
                )
                ok = false
            }
            // 回滚未能完全恢复时清空入口，避免入口指向不存在或不完整的 profile。
            if (!syncRootlessLinks(rootfs, active = ok && current.isDirectory)) ok = false
            if (!ok) {
                AndroidAgentLogger.warn("APK analysis profile action=rollback backend=proot outcome=failed")
            }
            return ok
        }

        internal fun activateRootlessProfile(rootfs: File, staging: File): Boolean {
            val profileRoot = File(rootfs, PROFILE_DIRECTORY)
            val current = File(profileRoot, "current")
            val previous = File(profileRoot, "previous")
            val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER)
            if (!profileRoot.mkdirs() && !profileRoot.isDirectory) {
                AndroidAgentLogger.warn("APK analysis profile action=activate_rootless outcome=failed step=create_profile_root")
                return false
            }
            if (previous.exists() && !previous.deleteRecursively()) {
                AndroidAgentLogger.warn("APK analysis profile action=activate_rootless outcome=failed step=cleanup_previous")
                return false
            }
            if (current.exists() && !current.renameTo(previous)) {
                AndroidAgentLogger.warn("APK analysis profile action=activate_rootless outcome=failed step=backup_current")
                return false
            }
            return try {
                if (!staging.renameTo(current)) throw java.io.IOException("无法激活工具目录")
                APK_ANALYSIS_LINKS.forEach { (_, relative) ->
                    if (!File(current, relative).setExecutable(true, false)) {
                        throw java.io.IOException("无法设置工具权限")
                    }
                }
                if (!syncRootlessLinks(rootfs, active = true)) throw java.io.IOException("无法创建工具链接")
                if (!marker.delete() && marker.exists()) throw java.io.IOException("无法清理就绪标记")
                if (previous.exists() && !previous.deleteRecursively()) {
                    AndroidAgentLogger.warn("APK analysis profile action=cleanup_previous outcome=failed step=remove_previous")
                }
                true
            } catch (cancellation: CancellationException) {
                // 取消也要回滚，避免 current 已切换而入口仍指向半成品。
                rollbackRootlessProfile(rootfs)
                throw cancellation
            } catch (error: Exception) {
                AndroidAgentLogger.warn(
                    "APK analysis profile action=activate_rootless outcome=failed errorType=${error.safeLogType()}",
                )
                if (!rollbackRootlessProfile(rootfs)) {
                    AndroidAgentLogger.warn("APK analysis profile action=activate_rootless outcome=failed step=rollback")
                    // 回滚未能完全恢复时也要确保 marker 不残留，避免入口与 profile 状态不一致。
                    removeMarkerBestEffort(marker)
                }
                false
            }
        }

        private fun removeMarkerBestEffort(marker: File) {
            try {
                if (marker.exists() && !marker.delete()) {
                    AndroidAgentLogger.warn(
                        "APK analysis profile action=cleanup_marker outcome=failed step=remove_marker",
                    )
                }
            } catch (error: Exception) {
                AndroidAgentLogger.warn(
                    "APK analysis profile action=cleanup_marker outcome=failed errorType=${error.safeLogType()}",
                )
            }
        }

        internal fun syncRootlessLinks(rootfs: File, active: Boolean): Boolean {
            val localBin = File(rootfs, "usr/local/bin")
            if (!localBin.isDirectory && !localBin.mkdirs()) {
                AndroidAgentLogger.warn("APK analysis profile action=sync_links outcome=failed step=create_local_bin")
                return false
            }
            var ok = true
            try {
                APK_ANALYSIS_LINKS.forEach { (name, relative) ->
                    val path = File(localBin, name).toPath()
                    java.nio.file.Files.deleteIfExists(path)
                    if (active) {
                        java.nio.file.Files.createSymbolicLink(
                            path,
                            java.nio.file.Paths.get("../../../$PROFILE_DIRECTORY/current/$relative"),
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                cleanupRootlessLinks(localBin)
                throw cancellation
            } catch (error: Exception) {
                ok = false
                AndroidAgentLogger.warn(
                    "APK analysis profile action=sync_links outcome=failed errorType=${error.safeLogType()}",
                )
            }
            if (!ok) {
                // 中途失败可能已留下部分悬空链接，尽量清理，保证入口不指向回滚后的目录。
                cleanupRootlessLinks(localBin)
            }
            return ok
        }

        private fun cleanupRootlessLinks(localBin: File) {
            APK_ANALYSIS_LINKS.forEach { (name, _) ->
                try {
                    java.nio.file.Files.deleteIfExists(File(localBin, name).toPath())
                } catch (cleanupError: Exception) {
                    AndroidAgentLogger.warn(
                        "APK analysis profile action=sync_links command=$name outcome=failed " +
                            "step=cleanup_partial errorType=${cleanupError.safeLogType()}",
                    )
                }
            }
        }

        internal fun apkAnalysisActivationCommand(rootfs: File, staging: File): String {
            val profileRoot = File(rootfs, PROFILE_DIRECTORY)
            val current = File(profileRoot, "current")
            val installing = File(profileRoot, "current.installing")
            val previous = File(profileRoot, "previous")
            val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER)
            val executables = APK_ANALYSIS_LINKS.joinToString(" ") { (_, relative) ->
                shellQuote(File(installing, relative).absolutePath)
            }
            return """
                ${AndroidBusyBox.discoveryScript()}
                [ -n "${'$'}eta_busybox" ] || exit 127
                eta_staging=${shellQuote(staging.absolutePath)}
                eta_profile=${shellQuote(profileRoot.absolutePath)}
                eta_current=${shellQuote(current.absolutePath)}
                eta_installing=${shellQuote(installing.absolutePath)}
                eta_previous=${shellQuote(previous.absolutePath)}
                eta_marker=${shellQuote(marker.absolutePath)}
                ${linkCommandsScript(rootfs)}
                eta_restore_previous() {
                  "${'$'}eta_busybox" rm -rf "${'$'}eta_current" || {
                    eta_cleanup_failed_restore
                    return 1
                  }
                  if [ -d "${'$'}eta_previous" ]; then
                    "${'$'}eta_busybox" mv "${'$'}eta_previous" "${'$'}eta_current" || {
                      eta_cleanup_failed_restore
                      return 1
                    }
                    eta_link_commands || {
                      eta_cleanup_failed_restore
                      return 1
                    }
                  else
                    eta_remove_links || {
                      eta_cleanup_failed_restore
                      return 1
                    }
                  fi
                  # marker 必须与回滚后的 profile 状态一致，删不掉就按回滚失败上报。
                  "${'$'}eta_busybox" rm -f "${'$'}eta_marker" || return 1
                  return 0
                }
                eta_cleanup_failed_restore() {
                  eta_cleanup_links
                  "${'$'}eta_busybox" rm -f "${'$'}eta_marker"
                  return 0
                }
                "${'$'}eta_busybox" mkdir -p "${'$'}eta_profile" || exit 70
                "${'$'}eta_busybox" rm -rf "${'$'}eta_installing" || exit 70
                "${'$'}eta_busybox" mv "${'$'}eta_staging" "${'$'}eta_installing" || exit 71
                "${'$'}eta_busybox" chmod 0755 $executables || {
                  "${'$'}eta_busybox" rm -rf "${'$'}eta_installing"
                  "${'$'}eta_busybox" rm -f "${'$'}eta_marker" || exit $ROLLBACK_FAILED_EXIT_CODE
                  exit 72
                }
                if [ -d "${'$'}eta_current" ]; then
                  "${'$'}eta_busybox" rm -rf "${'$'}eta_previous" || exit 73
                  "${'$'}eta_busybox" mv "${'$'}eta_current" "${'$'}eta_previous" || exit 73
                fi
                "${'$'}eta_busybox" mv "${'$'}eta_installing" "${'$'}eta_current" || {
                  eta_restore_previous || exit $ROLLBACK_FAILED_EXIT_CODE
                  exit 74
                }
                eta_link_commands || {
                  eta_restore_previous || exit $ROLLBACK_FAILED_EXIT_CODE
                  exit 76
                }
                "${'$'}eta_busybox" rm -f "${'$'}eta_marker" || {
                  eta_restore_previous || exit $ROLLBACK_FAILED_EXIT_CODE
                  exit 77
                }
            """.trimIndent()
        }

        internal fun apkAnalysisRollbackCommand(rootfs: File): String {
            val profileRoot = File(rootfs, PROFILE_DIRECTORY)
            val current = File(profileRoot, "current")
            val previous = File(profileRoot, "previous")
            val marker = File(rootfs, AlpineEnvironmentPaths.APK_ANALYSIS_MARKER)
            return """
                ${AndroidBusyBox.discoveryScript()}
                [ -n "${'$'}eta_busybox" ] || exit 127
                eta_current=${shellQuote(current.absolutePath)}
                eta_previous=${shellQuote(previous.absolutePath)}
                eta_marker=${shellQuote(marker.absolutePath)}
                ${linkCommandsScript(rootfs)}
                "${'$'}eta_busybox" rm -rf "${'$'}eta_current" || exit 81
                "${'$'}eta_busybox" rm -f "${'$'}eta_marker" || exit 82
                if [ -d "${'$'}eta_previous" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_previous" "${'$'}eta_current" || exit 83
                  eta_link_commands || exit 84
                else
                  eta_remove_links || exit 85
                fi
            """.trimIndent()
        }

        private fun linkCommandsScript(rootfs: File): String {
            val localBin = File(rootfs, "usr/local/bin")
            val binPath = shellQuote(localBin.absolutePath)
            return """
                eta_remove_links() {
                  "${'$'}eta_busybox" mkdir -p $binPath || return 1
                  for eta_command in java jadx apktool smali baksmali; do
                    "${'$'}eta_busybox" rm -f $binPath/"${'$'}eta_command" || return 1
                  done
                  return 0
                }
                eta_link_commands() {
                  eta_remove_links || return 1
                  "${'$'}eta_busybox" ln -s ../../../$PROFILE_DIRECTORY/current/bin/java ${shellQuote(File(localBin, "java").absolutePath)} || {
                    eta_cleanup_links
                    return 1
                  }
                  "${'$'}eta_busybox" ln -s ../../../$PROFILE_DIRECTORY/current/jadx/bin/jadx ${shellQuote(File(localBin, "jadx").absolutePath)} || {
                    eta_cleanup_links
                    return 1
                  }
                  for eta_command in apktool smali baksmali; do
                    "${'$'}eta_busybox" ln -s ../../../$PROFILE_DIRECTORY/current/bin/"${'$'}eta_command" $binPath/"${'$'}eta_command" || {
                      eta_cleanup_links
                      return 1
                    }
                  done
                  return 0
                }
                eta_cleanup_links() {
                  eta_remove_links
                  return 0
                }
            """.trimIndent()
        }

        private fun githubReleaseArtifact(
            id: String,
            version: String,
            fileName: String,
            repository: String,
            tag: String,
            sha256: String,
            sizeBytes: Long,
        ): VerifiedArtifact {
            val officialUrl = "https://github.com/$repository/releases/download/$tag/$fileName"
            return VerifiedArtifact(
                id = id,
                version = version,
                fileName = fileName,
                url = officialUrl,
                sha256 = sha256,
                sizeBytes = sizeBytes,
                preferredUrls = GITHUB_PROXY_PREFIXES.map { prefix -> prefix + officialUrl },
            )
        }

        internal val APKTOOL_WRAPPER = """
            #!/bin/sh
            case "${'$'}{1:-}" in
              b|build)
                echo "APKTOOL_BUILD_UNAVAILABLE: Eta APK 分析档案暂不包含 ARM64 AAPT2，仅支持解码与检查。" >&2
                exit 64
                ;;
            esac
            exec java -jar /opt/eta/apk-analysis/current/lib/apktool.jar "${'$'}@"
        """.trimIndent() + "\n"

        internal val JAVA_WRAPPER = """
            #!/bin/sh
            exec /usr/bin/java "${'$'}@"
        """.trimIndent() + "\n"

        private fun javaJarWrapper(fileName: String): String =
            "#!/bin/sh\nexec java -jar /opt/eta/apk-analysis/current/lib/$fileName \"${'$'}@\"\n"
    }
}
