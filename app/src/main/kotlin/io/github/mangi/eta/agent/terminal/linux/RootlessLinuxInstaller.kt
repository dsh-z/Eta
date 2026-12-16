package io.github.mangi.eta.agent.terminal.linux

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.tukaani.xz.XZInputStream
import kotlin.coroutines.coroutineContext
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.terminalEnvironment
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository

internal class RootlessInstallFailure(val code: String, override val message: String) : IOException(message)

/** rootfs 的归属始终是 App UID；解包不创建设备节点，也不跟随归档中的链接写文件。 */
internal object RootlessLinuxInstaller {
    private const val MAX_EXPANDED_BYTES = 3L * 1024 * 1024 * 1024
    private const val MAX_ENTRIES = 200_000
    private const val STAGING_DIRECTORY_NAME = "rootfs.installing"
    private const val PREVIOUS_DIRECTORY_NAME = "rootfs.previous"

    suspend fun extract(archive: File, destination: File, xz: Boolean, stripComponents: Int = 0) {
        require(destination.mkdirs() || destination.isDirectory)
        val root = destination.canonicalFile
        val links = mutableListOf<Triple<File, String, Boolean>>()
        var bytes = 0L
        var entries = 0
        archive.inputStream().buffered().use { raw ->
            val compressed = if (xz) XZInputStream(raw, 128 * 1024) else GZIPInputStream(raw)
            TarArchiveInputStream(compressed).use { tar ->
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = tar.nextEntry ?: break
                    require(++entries <= MAX_ENTRIES) { "归档条目过多" }
                    val path = normalizedArchivePath(entry.name, stripComponents) ?: continue
                    val target = safePath(root, path)
                    require(entry.size >= 0 && entry.size <= MAX_EXPANDED_BYTES - bytes) { "归档展开大小超限" }
                    bytes += entry.size
                    when {
                        entry.isDirectory -> require(target.mkdirs() || target.isDirectory)
                        entry.isSymbolicLink || entry.isLink -> links += Triple(target, entry.linkName, entry.isLink)
                        entry.isFile -> {
                            require(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
                            require(!Files.isSymbolicLink(target.toPath()))
                            val available = root.usableSpace
                            if (available > 0 && entry.size + 16L * 1024 * 1024 > available) {
                                throw RootlessInstallFailure("INSUFFICIENT_STORAGE", "存储空间不足，请清理内部存储后重试")
                            }
                            target.outputStream().use { output ->
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                var remaining = entry.size
                                while (remaining > 0) {
                                    coroutineContext.ensureActive()
                                    val count = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                    if (count < 0) throw IOException("归档内容不完整")
                                    output.write(buffer, 0, count)
                                    remaining -= count
                                }
                            }
                            require(target.setReadable(true, true) && target.setWritable(true, true))
                            if (entry.mode and 0b001001001 != 0) require(target.setExecutable(true, false))
                        }
                        entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO -> Unit
                        else -> throw IOException("不支持的归档条目")
                    }
                }
            }
        }
        // 链接最后落盘；归档后续条目无法借链接覆盖环境外的文件。
        val pendingHardlinks = links.filter { it.third }.toMutableList()
        while (pendingHardlinks.isNotEmpty()) {
            var resolved = false
            val iterator = pendingHardlinks.iterator()
            while (iterator.hasNext()) {
                coroutineContext.ensureActive()
                val (target, linkName) = iterator.next()
                val source = safePath(root, requireNotNull(normalizedArchivePath(linkName, stripComponents)))
                if (!source.isFile || Files.isSymbolicLink(source.toPath())) continue
                require(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
                require(!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) { "重复归档路径" }
                Files.createLink(target.toPath(), source.toPath())
                iterator.remove()
                resolved = true
            }
            require(resolved) { "归档硬链接目标不存在或形成循环" }
        }
        links.filterNot { it.third }.forEach { (target, linkName) ->
            coroutineContext.ensureActive()
            require('\u0000' !in linkName && linkName.isNotEmpty())
            val source = if (linkName.startsWith('/')) File(root, linkName.removePrefix("/")) else File(target.parentFile, linkName)
            val normalized = source.toPath().normalize()
            require(normalized.startsWith(root.toPath())) { "归档链接越界" }
            require(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory)
            require(!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) { "重复归档路径" }
            Files.createSymbolicLink(target.toPath(), target.parentFile!!.toPath().relativize(normalized))
        }
    }

    private fun normalizedArchivePath(raw: String, strip: Int): String? {
        require(!raw.startsWith('/') && '\u0000' !in raw) { "归档路径无效" }
        val segments = raw.split('/').filter { it.isNotEmpty() && it != "." }
        require(segments.none { it == ".." }) { "归档路径越界" }
        return segments.drop(strip).joinToString("/").takeIf { it.isNotEmpty() }
    }

    private fun safePath(root: File, relative: String): File {
        val path = File(root, relative).canonicalFile
        require(path.toPath().startsWith(root.toPath()) && path != root) { "归档路径越界" }
        return path
    }

    fun buildResolvConfContent(customDnsRaw: String): String =
        LinuxEnvironmentSettingsRepository.parseDnsServers(customDnsRaw)
            .ifEmpty { listOf("223.5.5.5", "119.29.29.29", "1.1.1.1") }
            .joinToString("") { "nameserver $it\n" }

    fun effectiveApkMirrorUrls(customMirrorRaw: String): List<String> =
        (listOfNotNull(LinuxEnvironmentSettingsRepository.normalizeMirrorUrl(customMirrorRaw)) +
            AlpineEnvironmentInstaller.APK_MIRROR_BASE_URLS).distinct()

    fun effectiveAptMirrors(customMirrorRaw: String): List<DebianAptMirror> {
        val custom = LinuxEnvironmentSettingsRepository.normalizeMirrorUrl(customMirrorRaw)?.let {
            DebianAptMirror("custom", it, "http://security.debian.org/debian-security")
        }
        return (listOfNotNull(custom) + DebianEnvironmentInstaller.APT_MIRRORS)
            .distinctBy { it.archiveBaseUrl }
    }

    fun buildApkRepositoriesContent(customMirrorRaw: String): String {
        val mirror = effectiveApkMirrorUrls(customMirrorRaw).first()
        return "$mirror/v3.24/main\n$mirror/v3.24/community\n"
    }

    fun buildAptSourcesContent(customMirrorRaw: String): String {
        val mirror = effectiveAptMirrors(customMirrorRaw).first()
        return "deb ${mirror.archiveBaseUrl} trixie main\n" +
            "deb ${mirror.archiveBaseUrl} trixie-updates main\n" +
            "deb ${mirror.securityBaseUrl} trixie-security main\n"
    }

    fun syncNetworkConfigToRootfs(rootfsDir: File, distribution: LinuxDistribution) {
        if (!LinuxEnvironmentPaths.rootfsReady(rootfsDir.absolutePath) || !File(rootfsDir, "etc").isDirectory) return
        writeNetworkConfig(rootfsDir, distribution)
    }

    private fun writeNetworkConfig(rootfsDir: File, distribution: LinuxDistribution) {
        val mirror = LinuxEnvironmentSettingsRepository.customMirror(distribution)
        val (sourcesPath, sourcesContent) = when (distribution) {
            LinuxDistribution.ALPINE -> "etc/apk/repositories" to buildApkRepositoriesContent(mirror)
            LinuxDistribution.DEBIAN -> "etc/apt/sources.list" to buildAptSourcesContent(mirror)
        }
        replaceNetworkFile(rootfsDir, "etc/resolv.conf", buildResolvConfContent(LinuxEnvironmentSettingsRepository.customDns()))
        replaceNetworkFile(rootfsDir, sourcesPath, sourcesContent)
    }

    private fun replaceNetworkFile(rootfsDir: File, relativePath: String, content: String) {
        val target = File(rootfsDir, relativePath)
        val parent = target.parentFile!!.canonicalFile
        require(parent.toPath().startsWith(rootfsDir.canonicalFile.toPath())) { "网络配置路径越界" }
        if (!parent.mkdirs() && !parent.isDirectory) throw IOException("无法创建网络配置目录")
        val staged = File.createTempFile(".eta-network-", ".tmp", parent)
        try {
            staged.writeText(content)
            Files.move(staged.toPath(), File(parent, target.name).toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(staged.toPath())
        }
    }

    suspend fun installBase(artifact: VerifiedArtifact, archive: File, rootfs: File, distribution: LinuxDistribution): Boolean {
        val staging = File(rootfs.parentFile, STAGING_DIRECTORY_NAME)
        val previous = File(rootfs.parentFile, PREVIOUS_DIRECTORY_NAME)
        try {
            if (!staging.parentFile!!.mkdirs() && !staging.parentFile!!.isDirectory) throw RootlessInstallFailure("INSTALL_DIRECTORY_UNAVAILABLE", "无法创建环境目录，请检查内部存储")
            val available = staging.parentFile!!.usableSpace
            if (available in 1 until 512L * 1024 * 1024) throw RootlessInstallFailure("INSUFFICIENT_STORAGE", "安装 Linux 至少需要 512 MB 可用内部存储，请清理后重试")
            if (staging.exists() && !staging.deleteRecursively()) throw RootlessInstallFailure("STAGING_CLEANUP_FAILED", "无法清理未完成安装，请重启 Eta 后重试")
            extract(archive, staging, xz = distribution == LinuxDistribution.DEBIAN, stripComponents = if (distribution == LinuxDistribution.DEBIAN) 1 else 0)
            listOf("proc", "sys", "dev", "dev/shm", "workspace", "storage/emulated/0", "tmp", "usr/local/bin", "root").forEach { File(staging, it).mkdirs() }
            writeNetworkConfig(staging, distribution)
            val helper = when (distribution) {
                LinuxDistribution.ALPINE -> {
                    "eta-apk" to AlpineEnvironmentInstaller.apkMirrorScript()
                }
                LinuxDistribution.DEBIAN -> {
                    File(staging, "etc/apt/apt.conf.d").mkdirs()
                    File(staging, "etc/apt/apt.conf.d/99eta-rootless").writeText("APT::Sandbox::User \"root\";\nAcquire::Retries \"2\";\n")
                    File(staging, "usr/sbin/policy-rc.d").apply { writeText("#!/bin/sh\nexit 101\n"); setExecutable(true, false) }
                    "eta-apt" to DebianEnvironmentInstaller.aptMirrorScript()
                }
            }
            File(staging, "usr/local/bin/${helper.first}").apply { writeText(helper.second + "\n"); setExecutable(true, false) }
            val result = InstallerShellRunner.run("/bin/sh -c ':'", 20, distribution.terminalEnvironment, staging.absolutePath)
            if (result.exitCode != 0) throw RootlessInstallFailure("PROOT_START_FAILED", "免 Root Linux 无法启动（退出码 ${result.exitCode}），请确认使用受支持的 64 位设备并重试")
            File(staging, LinuxEnvironmentPaths.READY_MARKER).writeText("version=${artifact.version}\nsha256=${artifact.sha256}\nbackend=proot\n")
            activateStaging(staging, rootfs, previous)
            return true
        } finally {
            // previous 只在激活成功后删除；回滚失败时保留它，避免连带丢掉唯一可恢复的旧目录。
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /**
     * 就绪环境绝不被覆盖；残缺目录先备份为 .previous 再激活，激活失败必须把旧目录放回原位。
     * 成功后才删除备份，避免任何时刻同时丢失新旧两份环境。
     */
    internal fun activateStaging(staging: File, rootfs: File, previous: File) {
        if (LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath)) {
            throw RootlessInstallFailure("ENVIRONMENT_ALREADY_EXISTS", "已保留原环境目录，无法覆盖；请先导出所需文件再处理未完成的环境")
        }
        if (previous.exists() && !previous.deleteRecursively()) {
            throw RootlessInstallFailure("STAGING_CLEANUP_FAILED", "无法清理上次安装的备份环境，请重启 Eta 后重试")
        }
        val hadPreviousRootfs = rootfs.exists()
        if (hadPreviousRootfs && !rootfs.renameTo(previous)) {
            throw RootlessInstallFailure("ENVIRONMENT_ACTIVATION_FAILED", "无法启用新环境，请检查内部存储空间后重试")
        }
        if (!staging.renameTo(rootfs)) {
            val rollbackFailed = hadPreviousRootfs && previous.exists() && !previous.renameTo(rootfs)
            if (rollbackFailed) {
                AndroidAgentLogger.warn(
                    "Rootless environment action=rollback outcome=failed step=restore_previous",
                )
            }
            throw RootlessInstallFailure(
                "ENVIRONMENT_ACTIVATION_FAILED",
                if (rollbackFailed) {
                    "无法启用新环境，请检查内部存储空间后重试；旧环境未能自动恢复，请从 ${previous.name} 手动恢复"
                } else {
                    "无法启用新环境，请检查内部存储空间后重试"
                },
            )
        }
        if (hadPreviousRootfs && previous.exists() && !previous.deleteRecursively()) {
            // 新环境已经生效，备份残留只是可清理的垃圾，不能覆盖成功结果。
            AndroidAgentLogger.warn(
                "Rootless environment action=cleanup_previous outcome=failed step=remove_previous",
            )
        }
    }
}
