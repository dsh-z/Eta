package io.github.mangi.eta.agent.terminal.linux

import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AgentLogger
import io.github.mangi.eta.core.safeLogType
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal data class VerifiedArtifact(
    val id: String,
    val version: String,
    val fileName: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    /** 在官方地址前尝试的镜像；镜像只改变传输路径，完整大小和摘要校验仍以制品清单为准。 */
    val preferredUrls: List<String> = emptyList(),
    val fallbackUrls: List<String> = emptyList(),
)

internal class VerifiedArtifactDownloader(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val logger: AgentLogger = AndroidAgentLogger,
) {
    suspend fun download(
        artifact: VerifiedArtifact,
        target: File,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Boolean {
        // 同一目标串行化：并发下载会互相覆盖/删除同一个 .part 与 .commit.tmp，甚至把对方的
        // 半成品当成续传数据提交，因此先按规范化目标路径互斥，再进入实际下载流程。
        val targetKey = normalizedTargetKey(target)
        val mutex = retainTargetMutex(targetKey)
        try {
            return mutex.withLock { downloadExclusively(artifact, target, onProgress) }
        } finally {
            releaseTargetMutex(targetKey, mutex)
        }
    }

    private suspend fun downloadExclusively(
        artifact: VerifiedArtifact,
        target: File,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Boolean {
        target.parentFile?.mkdirs()
        val partFile = File(target.parentFile, "${target.name}.part")
        // 入口先清除 target / .part 上的符号链接：只删除链接自身，绝不跟随链接读写外部路径。
        if (!clearSymbolicLinks(target.toPath(), partFile.toPath())) {
            logger.warn(
                "Verified artifact action=download id=${artifact.id} outcome=rejected reason=symbolic_link",
            )
            return false
        }
        if (verify(artifact, target)) return true
        // 目标文件无效：先删除，避免与分片文件混用；分片文件保留用于断点续传。
        if (target.exists()) target.delete()
        val expectedBytes = artifact.sizeBytes
        if (partFile.isFile) {
            if (expectedBytes > 0 && partFile.length() == expectedBytes && verify(artifact, partFile)) {
                // 校验完成、提交之前确认取消：取消落在续传校验/提交窗口时不得提交 target。
                coroutineContext.ensureActive()
                if (commit(artifact, partFile, target)) {
                    logger.info("Verified artifact action=resume id=${artifact.id} outcome=succeeded source=part")
                    return true
                }
            } else if (expectedBytes > 0 && partFile.length() > expectedBytes) {
                logger.warn(
                    "Verified artifact action=resume id=${artifact.id} outcome=discarded reason=oversized",
                )
                partFile.delete()
            }
        }
        val candidates = (artifact.preferredUrls + artifact.url + artifact.fallbackUrls).distinct()
        for ((attempt, url) in candidates.withIndex()) {
            try {
                if (downloadOnce(artifact, target, partFile, url, attempt + 1, onProgress)) return true
            } catch (cancellation: CancellationException) {
                // 取消时保留 .part，交给下次调用续传。
                throw cancellation
            } catch (throwable: Throwable) {
                coroutineContext.ensureActive()
                logger.warn(
                    "Verified artifact action=download id=${artifact.id} attempt=${attempt + 1} " +
                        "outcome=failed errorType=${throwable.safeLogType()}",
                )
            }
        }
        if (target.exists()) target.delete()
        return false
    }

    private suspend fun downloadOnce(
        artifact: VerifiedArtifact,
        target: File,
        partFile: File,
        url: String,
        attempt: Int,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
        rangeRetried: Boolean = false,
    ): Boolean {
        val resumeOffset = if (partFile.isFile) partFile.length() else 0L
        val requestBuilder = Request.Builder().url(url).get()
        if (resumeOffset > 0) requestBuilder.header("Range", "bytes=$resumeOffset-")
        val request = requestBuilder.build()
        var retryWithoutRange = false
        coroutineContext.ensureActive()
        val call = httpClient.newCall(request)
        val cancellationGuard = CallCancellationGuard(call)
        val accepted = coroutineScope {
            // 用子协程的取消回调绑定阻塞式 Call：取消时立即 call.cancel()，中断阻塞中的建连与读取。
            launch(start = CoroutineStart.UNDISPATCHED) {
                cancellationGuard.awaitCancellation()
            }
            try {
                call.execute().use { response ->
                    when {
                        response.code == HTTP_RANGE_NOT_SATISFIABLE -> {
                            logger.warn(
                                "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                                    "outcome=range_not_satisfiable offset=$resumeOffset",
                            )
                            partFile.delete()
                            retryWithoutRange = resumeOffset > 0 && !rangeRetried
                            false
                        }

                        !response.isSuccessful -> {
                            logger.warn(
                                "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                                    "outcome=failed httpCode=${response.code}",
                            )
                            // 非成功状态码保留 .part，抛出后由 download() 切换下一个候选 URL。
                            throw IOException("unexpected HTTP status ${response.code} for artifact ${artifact.id}")
                        }

                        else -> {
                            val contentRange = response.header("Content-Range")
                            val append = resumeOffset > 0 &&
                                response.code == HTTP_PARTIAL_CONTENT &&
                                (contentRange == null || contentRange.trim().startsWith("bytes $resumeOffset-"))
                            if (resumeOffset > 0 && response.code == HTTP_PARTIAL_CONTENT && !append) {
                                // Content-Range 与本地分片不匹配：丢弃分片并回到从头写入。
                                logger.warn(
                                    "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                                        "outcome=discarded reason=content_range_mismatch",
                                )
                                partFile.delete()
                            }
                            val offset = if (append) resumeOffset else 0L
                            val declaredLength = response.body.contentLength()
                            if (declaredLength >= 0 && offset + declaredLength > artifact.sizeBytes) {
                                logger.warn(
                                    "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                                        "outcome=rejected reason=declared_length",
                                )
                                return@use false
                            }
                            if (!writeToPartFile(artifact, partFile, response, append, offset, onProgress)) {
                                return@use false
                            }
                            // 写入完成后、校验前确认取消：取消落在写入与校验之间的窗口时不得继续提交。
                            coroutineContext.ensureActive()
                            if (!verify(artifact, partFile)) {
                                partFile.delete()
                                target.delete()
                                logger.warn(
                                    "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                                        "outcome=rejected reason=integrity",
                                )
                                throw IOException("artifact integrity verification failed for ${artifact.id}")
                            }
                            onProgress(artifact.sizeBytes, artifact.sizeBytes)
                            // 校验完成后、提交前再次确认取消：取消落在校验/提交窗口时不得提交 target。
                            coroutineContext.ensureActive()
                            if (!commit(artifact, partFile, target)) {
                                partFile.delete()
                                throw IOException("failed to commit artifact ${artifact.id}")
                            }
                            logger.info(
                                "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                                    "outcome=succeeded bytes=${artifact.sizeBytes}",
                            )
                            true
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                // 取消时保留 .part，仅重抛异常。
                throw cancellation
            } catch (throwable: Throwable) {
                // 取消会立即 cancel Call，阻塞中的读取以 IOException 结束；先确认取消，
                // 避免把取消误判为普通网络失败而切换下一个候选 URL。
                coroutineContext.ensureActive()
                logger.warn(
                    "Verified artifact action=download id=${artifact.id} attempt=$attempt " +
                        "outcome=failed errorType=${throwable.safeLogType()}",
                )
                throw throwable
            } finally {
                cancellationGuard.release()
            }
        }
        if (retryWithoutRange) {
            // 服务端拒绝 Range：分片已删除，立即发起一次不带 Range 的全量请求。
            return downloadOnce(artifact, target, partFile, url, attempt, onProgress, rangeRetried = true)
        }
        return accepted
    }

    private suspend fun writeToPartFile(
        artifact: VerifiedArtifact,
        partFile: File,
        response: Response,
        append: Boolean,
        offset: Long,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Boolean {
        var written = 0L
        var lastReported = offset
        var tooLarge = false
        FileOutputStream(partFile, append).buffered().use { output ->
            response.body.byteStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    written += count.toLong()
                    if (offset + written > artifact.sizeBytes) {
                        tooLarge = true
                        break
                    }
                    output.write(buffer, 0, count)
                    if (offset + written - lastReported >= PROGRESS_INTERVAL_BYTES) {
                        lastReported = offset + written
                        onProgress(offset + written, artifact.sizeBytes)
                    }
                }
            }
        }
        if (tooLarge) {
            logger.warn(
                "Verified artifact action=download id=${artifact.id} outcome=rejected reason=oversized",
            )
            partFile.delete()
            return false
        }
        return true
    }

    /**
     * 提交分片到目标：同目录内优先用 ATOMIC_MOVE 覆盖目标，目标文件不会短暂缺失。
     * 文件系统不支持原子 move（[AtomicMoveNotSupportedException]）时回退为普通
     * REPLACE_EXISTING move，仍不先删除目标；move 整体失败（如跨文件系统）时再走
     * [copyIntoPlace]，先复制到同目录 `${target.name}.commit.tmp` 再替换，最后删除分片。
     *
     * 提交是挂起函数：入口与回退复制的每个分块之间都检查协程取消，取消时删除半成品
     * `.commit.tmp` 并保留 `.part`，由调用方决定是否重抛取消。
     */
    internal suspend fun commit(artifact: VerifiedArtifact, partFile: File, target: File): Boolean {
        coroutineContext.ensureActive()
        target.parentFile?.mkdirs()
        val partPath = partFile.toPath()
        val targetPath = target.toPath()
        // 提交入口同样清除 target 与作为复制源的 .part 上的符号链接：只删除链接自身，
        // 不跟随链接把内容写进或替换其指向的外部路径。
        if (!clearSymbolicLinks(targetPath, partPath)) {
            logger.warn(
                "Verified artifact action=commit id=${artifact.id} outcome=failed reason=symbolic_link",
            )
            return false
        }
        val moved = try {
            try {
                Files.move(
                    partPath,
                    targetPath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                // 文件系统不支持 ATOMIC_MOVE：回退为普通 REPLACE_EXISTING move，仍不先删除目标。
                Files.move(partPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (throwable: Throwable) {
            logger.warn(
                "Verified artifact action=commit id=${artifact.id} outcome=fallback_copy " +
                    "errorType=${throwable.safeLogType()}",
            )
            false
        }
        if (moved) return true
        return copyIntoPlace(artifact, partFile, target)
    }

    /**
     * 跨文件系统无法直接 move：先复制到目标同目录临时文件，再同目录替换，避免目标缺失。
     *
     * staging（`.commit.tmp`）只是本目标的临时落点，绝不跟随符号链接：已存在同名符号链接时
     * 先删除链接本身再创建普通文件，避免制品内容被写进链接指向的任意路径。
     * 复制循环逐块检查取消；取消时删除半成品 `.commit.tmp`、保留 `.part` 供后续续传，
     * 并向外抛出 [CancellationException]。
     */
    internal suspend fun copyIntoPlace(artifact: VerifiedArtifact, partFile: File, target: File): Boolean {
        val staging = File(target.parentFile, "${target.name}$COMMIT_STAGING_SUFFIX")
        return try {
            coroutineContext.ensureActive()
            if (Files.isSymbolicLink(staging.toPath())) {
                Files.deleteIfExists(staging.toPath())
            }
            FileInputStream(partFile).use { input ->
                FileOutputStream(staging, false).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            coroutineContext.ensureActive()
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            partFile.delete()
            true
        } catch (cancellation: CancellationException) {
            // 取消：删除半成品 staging，保留 .part 供下次续传，并把取消继续向上传递。
            runCatching { Files.deleteIfExists(staging.toPath()) }
            throw cancellation
        } catch (throwable: Throwable) {
            logger.warn(
                "Verified artifact action=commit id=${artifact.id} outcome=failed " +
                    "errorType=${throwable.safeLogType()}",
            )
            runCatching { Files.deleteIfExists(staging.toPath()) }
            false
        }
    }

    fun verify(artifact: VerifiedArtifact, file: File): Boolean {
        if (!file.isFile || file.length() != artifact.sizeBytes) return false
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().toHexString() == artifact.sha256
        }.getOrDefault(false)
    }

    companion object {
        private const val PROGRESS_INTERVAL_BYTES = 256L * 1024L
        private const val HTTP_PARTIAL_CONTENT = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val COMMIT_STAGING_SUFFIX = ".commit.tmp"

        /**
         * 按规范化目标路径索引的下载互斥锁。引用计数覆盖“持锁者 + 排队者”，归零即从表中
         * 移除，避免长期运行后按历史目标路径无界增长。
         */
        private val targetMutexes = ConcurrentHashMap<String, TargetMutex>()

        private class TargetMutex(val mutex: Mutex, val references: Int)

        private fun normalizedTargetKey(target: File): String =
            target.toPath().toAbsolutePath().normalize().toString()

        /** 登记一次使用并返回该目标的互斥锁；计数只增不减，直到 [releaseTargetMutex]。 */
        private fun retainTargetMutex(key: String): Mutex = requireNotNull(
            targetMutexes.compute(key) { _, existing ->
                TargetMutex(existing?.mutex ?: Mutex(), (existing?.references ?: 0) + 1)
            },
        ).mutex

        /** 释放一次使用：计数归零时移除表项，防止无界增长。 */
        private fun releaseTargetMutex(key: String, mutex: Mutex) {
            targetMutexes.computeIfPresent(key) { _, existing ->
                when {
                    existing.mutex !== mutex -> existing
                    existing.references <= 1 -> null
                    else -> TargetMutex(existing.mutex, existing.references - 1)
                }
            }
        }

        fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.MINUTES)
                .build()
    }
}

private fun ByteArray.toHexString(): String =
    joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

/**
 * 清除 [paths] 中自身即为符号链接的条目：只删除链接自身（[Files.deleteIfExists] 不跟随链接），
 * 绝不读写、也绝不删除链接指向的外部文件。
 *
 * 返回 false 表示存在符号链接但未能删除；调用方必须放弃本次下载/提交，
 * 避免在链接仍存在时经由它读写外部路径。
 */
private fun clearSymbolicLinks(vararg paths: Path): Boolean = paths.all { path ->
    if (!Files.isSymbolicLink(path)) {
        true
    } else {
        runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
    }
}

/**
 * 把阻塞式 [Call] 的生命周期绑定到协程取消：所在协程（含父协程）被取消时立即 [Call.cancel]，
 * 让阻塞中的建连/读取立刻抛出异常返回；正常结束时调用 [release] 解除监听，不取消已完成或收尾中的请求。
 */
private class CallCancellationGuard(private val call: Call) {
    /**
     * 单次完成的释放信号：守卫协程在 [release] 之前一直挂起等待。
     * [CompletableDeferred] 的 complete 与 await 由内部状态机原子配对，不存在旧实现
     * “先置 released 再登记 continuation”的窗口，因此不会永久挂起。
     */
    private val releaseSignal = CompletableDeferred<Unit>()

    /** 守卫协程体：挂起到 [release]；所在协程（含父协程）取消时立即取消 [call] 并重抛取消。 */
    suspend fun awaitCancellation() {
        try {
            releaseSignal.await()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

    fun release() {
        releaseSignal.complete(Unit)
    }
}
