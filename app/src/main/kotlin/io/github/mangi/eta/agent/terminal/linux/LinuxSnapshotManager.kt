package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.core.AndroidAgentLogger
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermission
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants

data class SnapshotExportSummary(val entryCount: Int, val rawBytes: Long)

data class SnapshotRestoreSummary(val entryCount: Int)

object LinuxSnapshotManager {
    private const val MAX_RESTORE_ENTRIES = 200_000
    private const val MAX_RESTORE_ENTRY_BYTES = 1L * 1024 * 1024 * 1024
    private const val MAX_RESTORE_TOTAL_BYTES = 4L * 1024 * 1024 * 1024

    private val restoreLock = Mutex()
    private val executablePermissions = setOf(
        PosixFilePermission.OWNER_EXECUTE,
        PosixFilePermission.GROUP_EXECUTE,
        PosixFilePermission.OTHERS_EXECUTE,
    )

    suspend fun exportSnapshot(
        rootfsDir: File,
        outputStream: OutputStream,
        onBytesWritten: (Long) -> Unit = {},
    ): Result<SnapshotExportSummary> = snapshotResult {
        val root = rootfsDir.toPath()
        require(Files.isDirectory(root, NOFOLLOW_LINKS) &&
            Files.isRegularFile(root.resolve(LinuxEnvironmentPaths.READY_MARKER), NOFOLLOW_LINKS) &&
            LinuxEnvironmentPaths.rootfsReady(rootfsDir.absolutePath)) { "Linux 环境未就绪" }
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var entries = 0
        var bytes = 0L
        GZIPOutputStream(outputStream).use { gzip ->
            TarArchiveOutputStream(gzip).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                tar.setAddPaxHeadersForNonAsciiNames(true)

                suspend fun archive(path: Path) {
                    currentCoroutineContext().ensureActive()
                    val name = root.relativize(path).joinToString("/")
                    val entry = when {
                        Files.isSymbolicLink(path) -> TarArchiveEntry(name, TarConstants.LF_SYMLINK).apply {
                            linkName = Files.readSymbolicLink(path).toString().replace(path.fileSystem.separator, "/")
                        }
                        Files.isDirectory(path, NOFOLLOW_LINKS) -> TarArchiveEntry("$name/", TarConstants.LF_DIR)
                        Files.isRegularFile(path, NOFOLLOW_LINKS) -> TarArchiveEntry(path, name, NOFOLLOW_LINKS).apply {
                            val permissions = runCatching { Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) }.getOrNull()
                            if (permissions?.any { it in executablePermissions } == true) {
                                mode = mode or 0b001001001
                            }
                        }
                        else -> throw IOException("不支持的文件类型：$name")
                    }
                    tar.putArchiveEntry(entry)
                    if (entry.linkFlag == TarConstants.LF_NORMAL) {
                        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
                            copyEntry(input, tar, entry.size, buffer) { count ->
                                bytes += count
                                onBytesWritten(bytes)
                            }
                        }
                    }
                    tar.closeArchiveEntry()
                    entries++
                    if (entry.isDirectory) Files.newDirectoryStream(path).use { children ->
                        for (child in children) archive(child)
                    }
                }

                Files.newDirectoryStream(root).use { children ->
                    for (child in children) archive(child)
                }
            }
        }
        SnapshotExportSummary(entries, bytes)
    }

    suspend fun restoreSnapshot(
        environmentDir: File,
        inputStream: InputStream,
        maxEntries: Int = MAX_RESTORE_ENTRIES,
        maxEntryBytes: Long = MAX_RESTORE_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_RESTORE_TOTAL_BYTES,
        onEntriesRestored: (Int) -> Unit = {},
    ): Result<SnapshotRestoreSummary> = snapshotResult {
        restoreLock.withLock {
            val environment = environmentDir.canonicalFile.toPath()
            Files.createDirectories(environment)
            val staging = environment.resolve("rootfs.installing")
            deleteTree(staging)
            Files.createDirectory(staging)
            try {
                val entries = extract(staging, inputStream, maxEntries, maxEntryBytes, maxTotalBytes, onEntriesRestored)
                val marker = staging.resolve(LinuxEnvironmentPaths.READY_MARKER)
                require(Files.isRegularFile(marker, NOFOLLOW_LINKS) && marker.toFile().isFile) {
                    "快照缺少环境就绪标记"
                }
                currentCoroutineContext().ensureActive()
                activate(staging, environment.resolve("rootfs"), environment.resolve("rootfs.previous"))
                SnapshotRestoreSummary(entries)
            } catch (failure: Exception) {
                try {
                    deleteTree(staging)
                } catch (cleanupFailure: IOException) {
                    failure.addSuppressed(cleanupFailure)
                }
                throw failure
            }
        }
    }

    private suspend fun extract(
        root: Path,
        input: InputStream,
        maxEntries: Int,
        maxEntryBytes: Long,
        maxTotalBytes: Long,
        onEntry: (Int) -> Unit,
    ): Int {
        require(maxEntries >= 0 && maxEntryBytes >= 0 && maxTotalBytes >= 0) { "快照恢复限制无效" }
        var archiveEntries = 0
        var totalBytes = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        val links = linkedMapOf<Path, TarArchiveEntry>()
        val seen = hashSetOf<Path>()
        var entries = 0
        GZIPInputStream(input).use { gzip ->
            TarArchiveInputStream(gzip).use { tar ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = tar.nextEntry ?: break
                    require(archiveEntries < maxEntries) { "快照归档条目数超限" }
                    archiveEntries++
                    require(entry.size in 0..maxEntryBytes) { "快照归档单条目大小超限" }
                    require(entry.size <= maxTotalBytes - totalBytes) { "快照归档解压总大小超限" }
                    require(entry.isFile || entry.size == 0L) { "非文件归档条目包含数据" }
                    val target = archivePath(root, entry.name)
                    require(entry.isCheckSumOK && tar.canReadEntryData(entry) && seen.add(target)) {
                        "无效或重复的归档条目：${entry.name}"
                    }
                    when (entry.linkFlag) {
                        TarConstants.LF_DIR -> Files.createDirectories(target)
                        TarConstants.LF_SYMLINK, TarConstants.LF_LINK -> {
                            Files.createDirectories(target.parent)
                            links[target] = entry
                            continue
                        }
                        TarConstants.LF_NORMAL, TarConstants.LF_OLDNORM -> {
                            Files.createDirectories(target.parent)
                            Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
                                var entryBytes = 0L
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = tar.read(buffer)
                                    if (count < 0) break
                                    require(count.toLong() <= maxEntryBytes - entryBytes) { "快照归档单条目大小超限" }
                                    require(count.toLong() <= maxTotalBytes - totalBytes) { "快照归档解压总大小超限" }
                                    entryBytes += count
                                    totalBytes += count
                                    output.write(buffer, 0, count)
                                }
                            }
                            if (entry.mode and 0b001001001 != 0) {
                                val permissions = Files.getPosixFilePermissions(target)
                                Files.setPosixFilePermissions(target, permissions + executablePermissions)
                            }
                        }
                        else -> throw IOException("不支持的归档条目：${entry.name}")
                    }
                    onEntry(++entries)
                }
                while (gzip.read(buffer) != -1) currentCoroutineContext().ensureActive()
            }
        }
        // 硬链接先落盘，符号链接最后创建，解包期间没有可被跟随的归档链接。
        val hardLinks = links.filterValues { it.isLink }.toMutableMap()
        while (hardLinks.isNotEmpty()) {
            var resolved = false
            val iterator = hardLinks.iterator()
            while (iterator.hasNext()) {
                currentCoroutineContext().ensureActive()
                val (target, entry) = iterator.next()
                val source = archivePath(root, entry.linkName)
                if (!Files.isRegularFile(source, NOFOLLOW_LINKS)) continue
                Files.createLink(target, source)
                iterator.remove()
                resolved = true
                onEntry(++entries)
            }
            require(resolved) { "归档硬链接目标缺失或形成循环" }
        }
        for ((target, entry) in links) {
            if (!entry.isSymbolicLink) continue
            currentCoroutineContext().ensureActive()
            val name = entry.linkName
            require(name.isNotEmpty() && '\u0000' !in name && '\\' !in name && ':' !in name) {
                "归档链接目标无效"
            }
            // 与安装器一致，Linux 绝对链接以容器根目录为基准。
            val source = if (name.startsWith('/')) root.resolve(name.trimStart('/')) else target.parent.resolve(name)
            val normalized = source.normalize()
            require(normalized.startsWith(root)) { "归档链接越界" }
            val relative = target.parent.relativize(normalized)
            Files.createSymbolicLink(target, if (relative.toString().isEmpty()) target.fileSystem.getPath(".") else relative)
            onEntry(++entries)
        }
        return entries
    }

    private fun archivePath(root: Path, name: String): Path {
        require(!name.startsWith('/') && '\\' !in name && ':' !in name && '\u0000' !in name &&
            name.split('/').none { it == ".." }) { "归档路径无效：$name" }
        val path = root.resolve(name).normalize()
        require(path != root && path.startsWith(root) &&
            path.toFile().canonicalFile.toPath() == path) { "归档路径越界：$name" }
        return path
    }

    private suspend fun copyEntry(
        input: InputStream,
        output: OutputStream,
        size: Long,
        buffer: ByteArray,
        onCopy: (Int) -> Unit = {},
    ) {
        require(size >= 0) { "归档条目大小无效" }
        var remaining = size
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count < 0) throw IOException("归档条目内容不完整")
            output.write(buffer, 0, count)
            remaining -= count
            onCopy(count)
        }
    }

    private fun activate(staging: Path, rootfs: Path, previous: Path) {
        deleteTree(previous)
        val hadRootfs = Files.exists(rootfs, NOFOLLOW_LINKS)
        if (hadRootfs) Files.move(rootfs, previous, ATOMIC_MOVE)
        try {
            Files.move(staging, rootfs, ATOMIC_MOVE)
        } catch (failure: Exception) {
            if (hadRootfs) {
                try {
                    Files.move(previous, rootfs, ATOMIC_MOVE)
                } catch (rollbackFailure: Exception) {
                    val error = IOException("快照激活失败，旧环境保留在 rootfs.previous", failure)
                    error.addSuppressed(rollbackFailure)
                    throw error
                }
            }
            throw failure
        }
        try {
            deleteTree(previous)
        } catch (failure: IOException) {
            AndroidAgentLogger.warn("Snapshot restore action=cleanup_previous outcome=failed")
        }
    }

    private fun deleteTree(path: Path) {
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
            Files.newDirectoryStream(path).use { children ->
                for (child in children) deleteTree(child)
            }
        }
        Files.deleteIfExists(path)
    }

    private suspend fun <T> snapshotResult(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
}
