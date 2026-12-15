package io.github.mangi.eta.agent.terminal.linux

import android.content.Context
import android.os.Build
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.shellQuote

internal enum class ManagedLinuxTool {
    UV,
    NODE,
}

internal class PinnedLinuxToolInstaller(
    private val context: Context,
) {
    private val downloader = VerifiedArtifactDownloader()

    suspend fun install(
        tool: ManagedLinuxTool,
        distribution: LinuxDistribution,
        rootfs: File,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Boolean {
        val artifact = PinnedLinuxToolArtifacts.artifactFor(
            tool = tool,
            distribution = distribution,
            abis = Build.SUPPORTED_ABIS.toList(),
        ) ?: return false
        val archive = File(context.cacheDir, "linux-installer/profiles/${artifact.fileName}.download")
        return try {
            onProgress(0, artifact.sizeBytes)
            if (!downloader.download(artifact, archive, onProgress)) return false
            coroutineContext.ensureActive()
            activate(tool, artifact, archive, rootfs)
        } catch (_: java.io.IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } finally {
            archive.delete()
        }
    }

    private suspend fun activate(
        tool: ManagedLinuxTool,
        artifact: VerifiedArtifact,
        archive: File,
        rootfs: File,
    ): Boolean {
        if (LinuxEnvironmentPaths.backendOf(rootfs.absolutePath) == LinuxExecutionBackend.PROOT) {
            return activateRootless(tool, artifact, archive, rootfs)
        }
        val command = when (tool) {
            ManagedLinuxTool.UV -> uvActivationCommand(artifact, archive, rootfs)
            ManagedLinuxTool.NODE -> nodeActivationCommand(artifact, archive, rootfs)
        }
        val result = InstallerShellRunner.run(
            command = command,
            timeoutSeconds = 180,
            environment = TerminalEnvironment.ANDROID,
        )
        AndroidAgentLogger.info(
            "Managed Linux tool action=activate tool=${tool.name.lowercase()} version=${artifact.version} " +
                "outcome=${if (result.exitCode == 0) "succeeded" else "failed"} " +
                "exitCode=${result.exitCode} outputChars=${result.output.length}",
        )
        if (result.exitCode != 0) {
            throw IOException(
                "Managed Linux tool activation failed: exitCode=${result.exitCode}; detail=${result.tailLog()}",
            )
        }
        return true
    }

    private suspend fun activateRootless(tool: ManagedLinuxTool, artifact: VerifiedArtifact, archive: File, rootfs: File): Boolean =
        activateRootlessProfile(tool, artifact.version, archive, rootfs)

    companion object {
        private const val ROLLBACK_FAILED_EXIT_CODE = 75

        internal suspend fun activateRootlessProfile(
            tool: ManagedLinuxTool,
            version: String,
            archive: File,
            rootfs: File,
        ): Boolean {
            val name = tool.name.lowercase()
            val versions = File(rootfs, "opt/eta/$name")
            val target = File(versions, version)
            val previous = File(versions, "$version.previous")
            val staging = File(rootfs, "opt/eta/$name.installing")
            try {
                if (staging.exists() && !staging.deleteRecursively()) return false
                RootlessLinuxInstaller.extract(archive, staging, xz = tool == ManagedLinuxTool.NODE, stripComponents = 1)
                if (!versions.mkdirs() && !versions.isDirectory) return false
                if (previous.exists()) {
                    if (target.exists()) {
                        if (!previous.deleteRecursively()) {
                            AndroidAgentLogger.warn(
                                "Managed Linux tool action=activate_rootless tool=$name outcome=failed step=cleanup_previous",
                            )
                            return false
                        }
                    } else if (!previous.renameTo(target)) {
                        // target 缺失时 .previous 是唯一旧版本，先恢复为 target 再走备份切换，避免误删。
                        AndroidAgentLogger.warn(
                            "Managed Linux tool action=activate_rootless tool=$name outcome=failed step=preserve_previous",
                        )
                        return false
                    }
                }
                val hadTarget = target.exists()
                if (hadTarget && !target.renameTo(previous)) {
                    AndroidAgentLogger.warn(
                        "Managed Linux tool action=activate_rootless tool=$name outcome=failed step=backup_target",
                    )
                    return false
                }
                if (!staging.renameTo(target)) {
                    restoreRootlessPrevious(target, previous, hadTarget, name)
                    return false
                }
                val linked = try {
                    linkRootlessCommands(tool, rootfs, version)
                } catch (cancellation: CancellationException) {
                    // 取消也要把版本目录恢复到切换前，避免留下半激活状态。
                    restoreRootlessPrevious(target, previous, hadTarget, name)
                    throw cancellation
                } catch (error: Exception) {
                    AndroidAgentLogger.warn(
                        "Managed Linux tool action=activate_rootless tool=$name outcome=failed step=link errorType=${error.safeLogType()}",
                    )
                    false
                }
                if (!linked) {
                    restoreRootlessPrevious(target, previous, hadTarget, name)
                    return false
                }
                if (hadTarget && previous.exists() && !previous.deleteRecursively()) {
                    AndroidAgentLogger.warn(
                        "Managed Linux tool action=cleanup_previous tool=$name outcome=failed step=remove_previous",
                    )
                }
                return true
            } finally {
                if (staging.exists()) staging.deleteRecursively()
            }
        }

        private fun restoreRootlessPrevious(
            target: File,
            previous: File,
            hadTarget: Boolean,
            name: String,
        ): Boolean {
            var restored = true
            if (target.exists() && !target.deleteRecursively()) {
                AndroidAgentLogger.warn(
                    "Managed Linux tool action=rollback tool=$name outcome=failed step=remove_partial_target",
                )
                restored = false
            }
            if (hadTarget && previous.exists() && !previous.renameTo(target)) {
                AndroidAgentLogger.warn(
                    "Managed Linux tool action=rollback tool=$name outcome=failed step=restore_previous",
                )
                restored = false
            }
            return restored
        }

        private fun linkRootlessCommands(
            tool: ManagedLinuxTool,
            rootfs: File,
            version: String,
        ): Boolean {
            val localBin = File(rootfs, "usr/local/bin")
            if (!localBin.mkdirs() && !localBin.isDirectory) return false
            val commands = when (tool) {
                ManagedLinuxTool.UV -> listOf("uv", "uvx")
                ManagedLinuxTool.NODE -> listOf("node", "npm", "npx")
            }
            val backups = linkedMapOf<File, File>()
            val touched = mutableListOf<File>()
            var succeeded = false
            try {
                for (command in commands) {
                    val entry = File(localBin, command)
                    backupRootlessEntry(entry)?.let { backup -> backups[entry] = backup }
                    touched += entry
                    installRootlessEntry(tool, entry, version, command)
                }
                succeeded = true
                return true
            } finally {
                if (succeeded) {
                    backups.values.forEach(::deleteRootlessEntryQuietly)
                } else {
                    // 激活失败时先移除本次可能只写了一半的入口，再恢复被覆盖的旧入口，避免留下悬空链接。
                    touched.forEach(::deleteRootlessEntryQuietly)
                    backups.forEach { (entry, backup) -> restoreRootlessEntry(entry, backup) }
                }
            }
        }

        private fun backupRootlessEntry(entry: File): File? {
            val path = entry.toPath()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("入口路径被目录占用: ${entry.name}")
            }
            val backup = File(entry.parentFile, "${entry.name}.eta-previous")
            Files.deleteIfExists(backup.toPath())
            Files.move(path, backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return backup
        }

        private fun installRootlessEntry(
            tool: ManagedLinuxTool,
            entry: File,
            version: String,
            command: String,
        ) {
            // 先写临时入口再原子替换，避免中途失败留下半截 wrapper 或悬空链接。
            val staging = File(entry.parentFile, "${entry.name}.eta-new")
            Files.deleteIfExists(staging.toPath())
            try {
                when (tool) {
                    ManagedLinuxTool.UV -> {
                        staging.writeText(uvWrapper(version, command))
                        if (!staging.setExecutable(true, false)) {
                            throw IOException("无法设置入口权限: $command")
                        }
                    }
                    ManagedLinuxTool.NODE -> Files.createSymbolicLink(
                        staging.toPath(),
                        Paths.get("../../../opt/eta/node/$version/bin/$command"),
                    )
                }
                Files.move(staging.toPath(), entry.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                try {
                    Files.deleteIfExists(staging.toPath())
                } catch (error: Exception) {
                    AndroidAgentLogger.warn(
                        "Managed Linux tool action=cleanup_entry_staging outcome=failed " +
                            "target=${staging.name} errorType=${error.safeLogType()}",
                    )
                }
            }
        }

        private fun deleteRootlessEntryQuietly(entry: File) {
            try {
                val path = entry.toPath()
                // 目录不是本次创建的入口（例如预先存在的同名目录），保留原样以免误删用户数据。
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return
                Files.deleteIfExists(path)
            } catch (error: Exception) {
                AndroidAgentLogger.warn(
                    "Managed Linux tool action=cleanup_entry outcome=failed target=${entry.name} " +
                        "errorType=${error.safeLogType()}",
                )
            }
        }

        private fun restoreRootlessEntry(entry: File, backup: File) {
            try {
                Files.move(backup.toPath(), entry.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (error: Exception) {
                AndroidAgentLogger.warn(
                    "Managed Linux tool action=restore_entry outcome=failed target=${entry.name} " +
                        "errorType=${error.safeLogType()}",
                )
            }
        }

        private fun uvWrapper(version: String, command: String): String = """
            #!/bin/sh
            export UV_PYTHON_INSTALL_DIR=/opt/eta/python
            export UV_PYTHON_BIN_DIR=/usr/local/bin
            export UV_PYTHON_INSTALL_BIN=1
            export UV_TOOL_DIR=/opt/eta/uv-tools
            export UV_TOOL_BIN_DIR=/usr/local/bin
            exec /opt/eta/uv/$version/$command "${'$'}@"
        """.trimIndent() + "\n"

        internal fun uvActivationCommand(
            artifact: VerifiedArtifact,
            archive: File,
            rootfs: File,
        ): String {
            val target = File(rootfs, "opt/eta/uv/${artifact.version}")
            val staging = File(rootfs, "opt/eta/uv.installing")
            val versionsRoot = target.parentFile!!
            val previous = File(versionsRoot.parentFile!!, "${versionsRoot.name}.previous")
            val localBin = File(rootfs, "usr/local/bin")
            val uvWrapperText = uvWrapper(artifact.version, "uv")
            val uvxWrapperText = uvWrapper(artifact.version, "uvx")
            val uvPath = File(localBin, "uv")
            val uvxPath = File(localBin, "uvx")
            val uvBackup = File(localBin, "uv.eta-previous")
            val uvxBackup = File(localBin, "uvx.eta-previous")
            return """
                ${AndroidBusyBox.discoveryScript()}
                [ -n "${'$'}eta_busybox" ] || exit 127
                eta_archive=${shellQuote(archive.absolutePath)}
                eta_staging=${shellQuote(staging.absolutePath)}
                eta_target=${shellQuote(target.absolutePath)}
                eta_versions=${shellQuote(versionsRoot.absolutePath)}
                eta_previous=${shellQuote(previous.absolutePath)}
                eta_uv=${shellQuote(uvPath.absolutePath)}
                eta_uvx=${shellQuote(uvxPath.absolutePath)}
                eta_uv_backup=${shellQuote(uvBackup.absolutePath)}
                eta_uvx_backup=${shellQuote(uvxBackup.absolutePath)}
                eta_uv_touched=0
                eta_uvx_touched=0
                eta_restore_entries() {
                  eta_restore_failed=0
                  if [ "${'$'}eta_uv_touched" = 1 ]; then
                    "${'$'}eta_busybox" rm -f "${'$'}eta_uv" || eta_restore_failed=1
                    if [ -e "${'$'}eta_uv_backup" ] || [ -L "${'$'}eta_uv_backup" ]; then
                      "${'$'}eta_busybox" mv "${'$'}eta_uv_backup" "${'$'}eta_uv" || eta_restore_failed=1
                    fi
                  fi
                  if [ "${'$'}eta_uvx_touched" = 1 ]; then
                    "${'$'}eta_busybox" rm -f "${'$'}eta_uvx" || eta_restore_failed=1
                    if [ -e "${'$'}eta_uvx_backup" ] || [ -L "${'$'}eta_uvx_backup" ]; then
                      "${'$'}eta_busybox" mv "${'$'}eta_uvx_backup" "${'$'}eta_uvx" || eta_restore_failed=1
                    fi
                  fi
                  return "${'$'}eta_restore_failed"
                }
                eta_rollback() {
                  eta_rollback_failed=0
                  "${'$'}eta_busybox" rm -rf "${'$'}eta_staging" || eta_rollback_failed=1
                  "${'$'}eta_busybox" rm -rf "${'$'}eta_versions" || eta_rollback_failed=1
                  eta_restore_entries || eta_rollback_failed=1
                  if [ -d "${'$'}eta_previous" ]; then
                    "${'$'}eta_busybox" mv "${'$'}eta_previous" "${'$'}eta_versions" || eta_rollback_failed=1
                  fi
                  return "${'$'}eta_rollback_failed"
                }
                eta_fail() {
                  if eta_rollback; then
                    exit "${'$'}1"
                  fi
                  exit $ROLLBACK_FAILED_EXIT_CODE
                }
                "${'$'}eta_busybox" rm -rf "${'$'}eta_staging" || exit 65
                "${'$'}eta_busybox" rm -rf "${'$'}eta_previous" || exit 65
                "${'$'}eta_busybox" mkdir -p "${'$'}eta_staging" || exit 66
                "${'$'}eta_busybox" tar -xzf "${'$'}eta_archive" -C "${'$'}eta_staging" --strip-components=1 || exit 67
                "${'$'}eta_busybox" mkdir -p ${shellQuote(versionsRoot.parentFile!!.absolutePath)} ${shellQuote(localBin.absolutePath)} || exit 66
                if [ -d "${'$'}eta_versions" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_versions" "${'$'}eta_previous" || exit 68
                fi
                "${'$'}eta_busybox" mkdir -p "${'$'}eta_versions" || eta_fail 69
                "${'$'}eta_busybox" mv "${'$'}eta_staging" "${'$'}eta_target" || eta_fail 70
                "${'$'}eta_busybox" chmod 0755 "${'$'}eta_target/uv" "${'$'}eta_target/uvx" || eta_fail 71
                "${'$'}eta_busybox" rm -f "${'$'}eta_uv_backup" "${'$'}eta_uvx_backup" || true
                if [ -e "${'$'}eta_uv" ] || [ -L "${'$'}eta_uv" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_uv" "${'$'}eta_uv_backup" || eta_fail 72
                fi
                eta_uv_touched=1
                if [ -e "${'$'}eta_uvx" ] || [ -L "${'$'}eta_uvx" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_uvx" "${'$'}eta_uvx_backup" || eta_fail 72
                fi
                eta_uvx_touched=1
                printf %s ${shellQuote(uvWrapperText)} > "${'$'}eta_uv" || eta_fail 72
                printf %s ${shellQuote(uvxWrapperText)} > "${'$'}eta_uvx" || eta_fail 72
                "${'$'}eta_busybox" chmod 0755 "${'$'}eta_uv" "${'$'}eta_uvx" || eta_fail 72
                "${'$'}eta_busybox" rm -f "${'$'}eta_uv_backup" "${'$'}eta_uvx_backup" || true
                "${'$'}eta_busybox" rm -rf "${'$'}eta_previous" || true
            """.trimIndent()
        }

        internal fun nodeActivationCommand(
            artifact: VerifiedArtifact,
            archive: File,
            rootfs: File,
        ): String {
            val target = File(rootfs, "opt/eta/node/${artifact.version}")
            val staging = File(rootfs, "opt/eta/node.installing")
            val versionsRoot = target.parentFile!!
            val previous = File(versionsRoot.parentFile!!, "${versionsRoot.name}.previous")
            val localBin = File(rootfs, "usr/local/bin")
            val nodePath = File(localBin, "node")
            val npmPath = File(localBin, "npm")
            val npxPath = File(localBin, "npx")
            val nodeBackup = File(localBin, "node.eta-previous")
            val npmBackup = File(localBin, "npm.eta-previous")
            val npxBackup = File(localBin, "npx.eta-previous")
            return """
                ${AndroidBusyBox.discoveryScript()}
                [ -n "${'$'}eta_busybox" ] || exit 127
                eta_archive=${shellQuote(archive.absolutePath)}
                eta_staging=${shellQuote(staging.absolutePath)}
                eta_target=${shellQuote(target.absolutePath)}
                eta_versions=${shellQuote(versionsRoot.absolutePath)}
                eta_previous=${shellQuote(previous.absolutePath)}
                eta_node=${shellQuote(nodePath.absolutePath)}
                eta_npm=${shellQuote(npmPath.absolutePath)}
                eta_npx=${shellQuote(npxPath.absolutePath)}
                eta_node_backup=${shellQuote(nodeBackup.absolutePath)}
                eta_npm_backup=${shellQuote(npmBackup.absolutePath)}
                eta_npx_backup=${shellQuote(npxBackup.absolutePath)}
                eta_node_touched=0
                eta_npm_touched=0
                eta_npx_touched=0
                eta_restore_entries() {
                  eta_restore_failed=0
                  if [ "${'$'}eta_node_touched" = 1 ]; then
                    "${'$'}eta_busybox" rm -f "${'$'}eta_node" || eta_restore_failed=1
                    if [ -e "${'$'}eta_node_backup" ] || [ -L "${'$'}eta_node_backup" ]; then
                      "${'$'}eta_busybox" mv "${'$'}eta_node_backup" "${'$'}eta_node" || eta_restore_failed=1
                    fi
                  fi
                  if [ "${'$'}eta_npm_touched" = 1 ]; then
                    "${'$'}eta_busybox" rm -f "${'$'}eta_npm" || eta_restore_failed=1
                    if [ -e "${'$'}eta_npm_backup" ] || [ -L "${'$'}eta_npm_backup" ]; then
                      "${'$'}eta_busybox" mv "${'$'}eta_npm_backup" "${'$'}eta_npm" || eta_restore_failed=1
                    fi
                  fi
                  if [ "${'$'}eta_npx_touched" = 1 ]; then
                    "${'$'}eta_busybox" rm -f "${'$'}eta_npx" || eta_restore_failed=1
                    if [ -e "${'$'}eta_npx_backup" ] || [ -L "${'$'}eta_npx_backup" ]; then
                      "${'$'}eta_busybox" mv "${'$'}eta_npx_backup" "${'$'}eta_npx" || eta_restore_failed=1
                    fi
                  fi
                  return "${'$'}eta_restore_failed"
                }
                eta_rollback() {
                  eta_rollback_failed=0
                  "${'$'}eta_busybox" rm -rf "${'$'}eta_staging" || eta_rollback_failed=1
                  "${'$'}eta_busybox" rm -rf "${'$'}eta_versions" || eta_rollback_failed=1
                  eta_restore_entries || eta_rollback_failed=1
                  if [ -d "${'$'}eta_previous" ]; then
                    "${'$'}eta_busybox" mv "${'$'}eta_previous" "${'$'}eta_versions" || eta_rollback_failed=1
                  fi
                  return "${'$'}eta_rollback_failed"
                }
                eta_fail() {
                  if eta_rollback; then
                    exit "${'$'}1"
                  fi
                  exit $ROLLBACK_FAILED_EXIT_CODE
                }
                "${'$'}eta_busybox" rm -rf "${'$'}eta_staging" || exit 65
                "${'$'}eta_busybox" rm -rf "${'$'}eta_previous" || exit 65
                "${'$'}eta_busybox" mkdir -p "${'$'}eta_staging" || exit 66
                "${'$'}eta_busybox" tar -xJf "${'$'}eta_archive" -C "${'$'}eta_staging" --strip-components=1 || exit 67
                "${'$'}eta_busybox" mkdir -p ${shellQuote(versionsRoot.parentFile!!.absolutePath)} ${shellQuote(localBin.absolutePath)} || exit 66
                if [ -d "${'$'}eta_versions" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_versions" "${'$'}eta_previous" || exit 68
                fi
                "${'$'}eta_busybox" mkdir -p "${'$'}eta_versions" || eta_fail 69
                "${'$'}eta_busybox" mv "${'$'}eta_staging" "${'$'}eta_target" || eta_fail 70
                "${'$'}eta_busybox" rm -f "${'$'}eta_node_backup" "${'$'}eta_npm_backup" "${'$'}eta_npx_backup" || true
                if [ -e "${'$'}eta_node" ] || [ -L "${'$'}eta_node" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_node" "${'$'}eta_node_backup" || eta_fail 71
                fi
                eta_node_touched=1
                if [ -e "${'$'}eta_npm" ] || [ -L "${'$'}eta_npm" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_npm" "${'$'}eta_npm_backup" || eta_fail 71
                fi
                eta_npm_touched=1
                if [ -e "${'$'}eta_npx" ] || [ -L "${'$'}eta_npx" ]; then
                  "${'$'}eta_busybox" mv "${'$'}eta_npx" "${'$'}eta_npx_backup" || eta_fail 71
                fi
                eta_npx_touched=1
                "${'$'}eta_busybox" ln -sfn ${shellQuote("/opt/eta/node/${artifact.version}/bin/node")} "${'$'}eta_node" || eta_fail 71
                "${'$'}eta_busybox" ln -sfn ${shellQuote("/opt/eta/node/${artifact.version}/bin/npm")} "${'$'}eta_npm" || eta_fail 71
                "${'$'}eta_busybox" ln -sfn ${shellQuote("/opt/eta/node/${artifact.version}/bin/npx")} "${'$'}eta_npx" || eta_fail 71
                "${'$'}eta_busybox" rm -f "${'$'}eta_node_backup" "${'$'}eta_npm_backup" "${'$'}eta_npx_backup" || true
                "${'$'}eta_busybox" rm -rf "${'$'}eta_previous" || true
            """.trimIndent()
        }
    }
}

internal object PinnedLinuxToolArtifacts {
    private const val UV_VERSION = "0.12.7"
    private const val NODE_VERSION = "26.8.1"
    private const val GITHUB_PROXY_PREFIX = "https://gh-proxy.com/"

    fun artifactFor(
        tool: ManagedLinuxTool,
        distribution: LinuxDistribution,
        abis: List<String>,
    ): VerifiedArtifact? = when (tool) {
        ManagedLinuxTool.UV -> uvArtifact(distribution, abis)
        ManagedLinuxTool.NODE -> nodeArtifact(distribution, abis)
    }

    private fun uvArtifact(
        distribution: LinuxDistribution,
        abis: List<String>,
    ): VerifiedArtifact? {
        val libc = if (distribution == LinuxDistribution.ALPINE) "musl" else "gnu"
        return abis.firstNotNullOfOrNull { abi ->
            when (abi) {
                "arm64-v8a" -> uvArtifact(
                    architecture = "aarch64",
                    libc = libc,
                    sha256 = if (libc == "musl") {
                        "6dcf60e3c085de88ace3671b949ca99f0652be561ff5627f0d21394140f041db"
                    } else {
                        "66393193038dd7eb108abd7a218d9cec04ac70ab98242b0720fa94de19223b7c"
                    },
                    sizeBytes = if (libc == "musl") 20_492_921L else 18_594_128L,
                )
                "x86_64" -> uvArtifact(
                    architecture = "x86_64",
                    libc = libc,
                    sha256 = if (libc == "musl") {
                        "3d64d44ed67da7908dc7f5c4d64ebb44bad326fa17f8a0a52fc9a7793017bbe1"
                    } else {
                        "788f18abea7c5f55d6216e4f5613fd89d4d59b631efeec117b2b07fe72f1da21"
                    },
                    sizeBytes = if (libc == "musl") 22_282_878L else 19_419_908L,
                )
                else -> null
            }
        }
    }

    private fun uvArtifact(
        architecture: String,
        libc: String,
        sha256: String,
        sizeBytes: Long,
    ): VerifiedArtifact {
        val fileName = "uv-$architecture-unknown-linux-$libc.tar.gz"
        val officialUrl = "https://github.com/astral-sh/uv/releases/download/$UV_VERSION/$fileName"
        return VerifiedArtifact(
            id = "uv-$architecture-$libc",
            version = UV_VERSION,
            fileName = fileName,
            url = officialUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            preferredUrls = listOf(GITHUB_PROXY_PREFIX + officialUrl),
        )
    }

    private fun nodeArtifact(
        distribution: LinuxDistribution,
        abis: List<String>,
    ): VerifiedArtifact? {
        if (distribution != LinuxDistribution.DEBIAN) return null
        return abis.firstNotNullOfOrNull { abi ->
            when (abi) {
                "arm64-v8a" -> nodeArtifact(
                    architecture = "arm64",
                    sha256 = "23c1b4d19e2f12a7d06fe8aa3d6e0e4923cf77a47e13c5ccdf32fadaa33960f2",
                    sizeBytes = 32_709_132L,
                )
                "x86_64" -> nodeArtifact(
                    architecture = "x64",
                    sha256 = "3e301118d7df53d563b7e96c1617545f26e2f76f9724be668d6cab65c15dda5d",
                    sizeBytes = 33_703_524L,
                )
                else -> null
            }
        }
    }

    private fun nodeArtifact(
        architecture: String,
        sha256: String,
        sizeBytes: Long,
    ): VerifiedArtifact {
        val fileName = "node-v$NODE_VERSION-linux-$architecture.tar.xz"
        return VerifiedArtifact(
            id = "node-$architecture",
            version = NODE_VERSION,
            fileName = fileName,
            url = "https://nodejs.org/download/release/v$NODE_VERSION/$fileName",
            sha256 = sha256,
            sizeBytes = sizeBytes,
            preferredUrls = listOf("https://cdn.npmmirror.com/binaries/node/v$NODE_VERSION/$fileName"),
        )
    }
}
