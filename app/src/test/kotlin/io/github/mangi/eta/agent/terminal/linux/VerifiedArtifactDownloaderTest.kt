package io.github.mangi.eta.agent.terminal.linux

import android.app.Application
import io.github.mangi.eta.core.AgentLogger
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VerifiedArtifactDownloaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun fullDownloadVerifiesSha256AndCommitsAtomically() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request -> response(request, 200, bytes) }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFileOf(target).exists())
        assertEquals(1, requests.size)
        assertNull(requests.single().header("Range"))
    }

    @Test
    fun existingVerifiedPartFileCommitsWithoutNetworkRequest() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        partFile.writeBytes(bytes)
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request -> response(request, 200, bytes) }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFile.exists())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun existingVerifiedTargetShortCircuitsWithoutNetworkRequest() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        target.writeBytes(bytes)
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request -> response(request, 200, bytes) }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun resumeSendsRangeAndAppendsPartialContent() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        val prefixBytes = 5
        partFile.writeBytes(bytes.copyOfRange(0, prefixBytes))
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request ->
            response(
                request = request,
                code = 206,
                body = bytes.copyOfRange(prefixBytes, bytes.size),
                contentRange = "bytes $prefixBytes-${bytes.size - 1}/${bytes.size}",
            )
        }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFile.exists())
        assertEquals(1, requests.size)
        assertEquals("bytes=$prefixBytes-", requests.single().header("Range"))
    }

    @Test
    fun serverIgnoringRangeWithFullResponseRewritesInsteadOfAppending() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        partFile.writeBytes(byteArrayOf(1, 2, 3))
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request -> response(request, 200, bytes) }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFile.exists())
        assertEquals("bytes=3-", requests.single().header("Range"))
    }

    @Test
    fun contentRangeMismatchDiscardsPartFileAndOverwritesFromStart() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        partFile.writeBytes(bytes.copyOfRange(0, 4))
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request ->
            response(
                request = request,
                code = 206,
                body = bytes,
                contentRange = "bytes 0-${bytes.size - 1}/${bytes.size}",
            )
        }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFile.exists())
        assertEquals("bytes=4-", requests.single().header("Range"))
    }

    @Test
    fun rangeNotSatisfiableCleansPartFileAndRetriesFullDownload() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        partFile.writeBytes(bytes.copyOfRange(0, 4))
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request ->
            if (request.header("Range") != null) {
                response(request, 416, ByteArray(0))
            } else {
                response(request, 200, bytes)
            }
        }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFile.exists())
        assertEquals(2, requests.size)
        assertEquals("bytes=4-", requests[0].header("Range"))
        assertNull(requests[1].header("Range"))
    }

    @Test
    fun cancellationDuringDownloadKeepsPartFileForResume() = runBlocking {
        val bytes = ByteArray(300_000) { index -> (index % 251).toByte() }
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        val client = recordingClient(mutableListOf()) { request -> response(request, 200, bytes) }
        var cancellation: CancellationException? = null

        try {
            VerifiedArtifactDownloader(client, NoopLogger)
                .download(artifact, target) { _, _ ->
                    throw CancellationException("cancelled by caller")
                }
        } catch (error: CancellationException) {
            cancellation = error
        }

        assertNotNull(cancellation)
        assertTrue(partFile.isFile)
        assertTrue(partFile.length() > 0L)
        assertTrue(partFile.length() < artifact.sizeBytes)
        assertFalse(target.exists())
    }

    @Test
    fun cancellationCancelsInFlightCallAndKeepsPartFile() = runBlocking {
        val bytes = ByteArray(64 * 1024) { index -> (index % 251).toByte() }
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        val firstChunk = 4 * 1024
        val callRef = AtomicReference<Call?>()
        val readBlocked = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                callRef.set(chain.call())
                responseWithBody(
                    request = chain.request(),
                    code = 200,
                    body = blockingBody(bytes, firstChunk, readBlocked, releaseRead),
                )
            }
            .build()

        val download = launch(Dispatchers.IO) {
            VerifiedArtifactDownloader(client, NoopLogger).download(artifact, target)
        }
        assertTrue(readBlocked.await(5, TimeUnit.SECONDS))
        val call = requireNotNull(callRef.get()) { "OkHttp Call was not captured" }

        download.cancel()

        // 协程取消必须立即 cancel 正在阻塞读取的 Call，而不是等读取超时。
        val callCanceled = waitUntil(5_000) { call.isCanceled() }
        releaseRead.countDown()
        withTimeout(5_000) { download.join() }

        assertTrue("cancelling the coroutine must cancel the in-flight OkHttp call", callCanceled)
        assertTrue(download.isCancelled)
        assertTrue(partFile.isFile)
        assertEquals(firstChunk.toLong(), partFile.length())
        assertArrayEquals(bytes.copyOfRange(0, firstChunk), partFile.readBytes())
        assertFalse(target.exists())
    }

    @Test
    fun commitReplacesExistingTargetWithoutDeletingItFirst() = runBlocking {
        val stale = "stale-artifact".toByteArray()
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        target.writeBytes(stale)
        val partFile = partFileOf(target)
        partFile.writeBytes(bytes)

        val committed = VerifiedArtifactDownloader(logger = NoopLogger)
            .commit(artifact, partFile, target)

        assertTrue(committed)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFile.exists())
        assertFalse(commitStagingFileOf(target).exists())
    }

    @Test
    fun failedCommitKeepsExistingTargetIntact() = runBlocking {
        val stale = "stale-artifact".toByteArray()
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        target.writeBytes(stale)
        val partFile = partFileOf(target)

        val committed = VerifiedArtifactDownloader(logger = NoopLogger)
            .commit(artifact, partFile, target)

        assertFalse(committed)
        assertTrue(target.isFile)
        assertArrayEquals(stale, target.readBytes())
        assertFalse(commitStagingFileOf(target).exists())
    }

    @Test
    fun concurrentDownloadsOfSameTargetAreSerialized() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val releaseFirstResponse = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                // 第一个请求先挂住，确保第二个协程确实在并发争用同一目标。
                if (requests.size == 1) releaseFirstResponse.await(5, TimeUnit.SECONDS)
                response(request, 200, bytes)
            }
            .build()
        val downloader = VerifiedArtifactDownloader(client, NoopLogger)

        val first = async(Dispatchers.IO) { downloader.download(artifact, target) }
        assertTrue("首个请求应已在飞行中", waitUntil(5_000) { requests.size == 1 })
        val second = async(Dispatchers.IO) { downloader.download(artifact, target) }
        // 留出时间让第二个协程进入互斥等待，再放行第一个响应。
        Thread.sleep(100)
        releaseFirstResponse.countDown()

        assertTrue("首个下载应成功", first.await())
        assertTrue("同目标并发下载应成功", second.await())
        assertEquals("同目标并发下载只允许触发一次网络请求", 1, requests.size)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(partFileOf(target).exists())
        assertFalse(commitStagingFileOf(target).exists())
    }

    @Test
    fun cancellationBeforeCommitKeepsPartFileAndLeavesNoStagingFile() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        val client = recordingClient(mutableListOf()) { request -> response(request, 200, bytes) }
        val download = launch(Dispatchers.IO) {
            VerifiedArtifactDownloader(client, NoopLogger).download(artifact, target) { _, _ ->
                // 校验已通过、提交尚未发生：此处的取消必须阻止 target 落地。
                coroutineContext.cancel(CancellationException("cancelled before commit"))
            }
        }
        withTimeout(5_000) { download.join() }

        assertTrue("提交前取消必须让下载协程以取消结束", download.isCancelled)
        assertFalse(target.exists())
        assertTrue("取消后必须保留 .part 以便续传", partFile.isFile)
        assertArrayEquals(bytes, partFile.readBytes())
        assertFalse("取消后不得残留 .commit.tmp", commitStagingFileOf(target).exists())
    }

    @Test
    fun cancelledCommitEntryKeepsPartFileAndLeavesNoStagingFile() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        partFile.writeBytes(bytes)
        val downloader = VerifiedArtifactDownloader(logger = NoopLogger)
        val commitScope = Job()
        var cancellation: CancellationException? = null

        // 进入 commit 的瞬间取消：commit 入口的 ensureActive 必须拦下提交，
        // 等价于续传分支 verify(.part) 与 commit 之间的取消窗口。
        try {
            withContext(commitScope) {
                commitScope.cancel(CancellationException("cancelled at commit entry"))
                downloader.commit(artifact, partFile, target)
            }
        } catch (error: CancellationException) {
            cancellation = error
        }

        assertNotNull("commit 入口取消必须抛出 CancellationException", cancellation)
        assertFalse("取消后不得提交 target", target.exists())
        assertTrue("取消后必须保留 .part", partFile.isFile)
        assertArrayEquals(bytes, partFile.readBytes())
        assertFalse("取消后不得残留 .commit.tmp", commitStagingFileOf(target).exists())
    }

    @Test
    fun copyIntoPlaceOverwritesStaleStagingFile() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        partFile.writeBytes(bytes)
        val staging = commitStagingFileOf(target)
        staging.writeText("stale-staging")

        val committed = VerifiedArtifactDownloader(logger = NoopLogger)
            .copyIntoPlace(artifact, partFile, target)

        assertTrue(committed)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(staging.exists())
        assertFalse(partFile.exists())
    }

    @Test
    fun copyIntoPlaceReplacesStagingSymlinkWithoutFollowingIt() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        partFile.writeBytes(bytes)
        val outside = File(temporaryFolder.root, "outside-target.bin").apply { writeText("outside") }
        val staging = commitStagingFileOf(target)
        try {
            java.nio.file.Files.createSymbolicLink(staging.toPath(), outside.toPath())
        } catch (error: Exception) {
            Assume.assumeNoException("当前环境无法创建符号链接，跳过 staging 链接防护测试", error)
        }

        val committed = VerifiedArtifactDownloader(logger = NoopLogger)
            .copyIntoPlace(artifact, partFile, target)

        assertTrue(committed)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse("staging 链接必须被替换而不是复用", java.nio.file.Files.isSymbolicLink(staging.toPath()))
        assertEquals("不得跟随 staging 链接写入其目标", "outside", outside.readText())
        assertFalse(partFile.exists())
    }

    @Test
    fun partFileSymlinkIsRemovedWithoutReadingOrOverwritingItsTarget() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        // 外部文件内容与制品完全一致：若实现跟随 .part 链接，会被当作可续传分片直接提交。
        val outside = File(temporaryFolder.root, "outside-part.bin").apply { writeBytes(bytes) }
        try {
            java.nio.file.Files.createSymbolicLink(partFile.toPath(), outside.toPath())
        } catch (error: Exception) {
            Assume.assumeNoException("当前环境无法创建符号链接，跳过 .part 链接防护测试", error)
        }
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request -> response(request, 200, bytes) }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertTrue(downloaded)
        assertArrayEquals(bytes, target.readBytes())
        assertFalse("不得残留 .part 链接", java.nio.file.Files.isSymbolicLink(partFile.toPath()))
        assertArrayEquals("不得跟随 .part 链接读取或覆盖其目标", bytes, outside.readBytes())
        assertEquals("链接分片不得被当作续传数据", 1, requests.size)
        assertNull("链接分片必须被丢弃后从头下载", requests.single().header("Range"))
    }

    @Test
    fun networkInterruptionKeepsPartFileForResume() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        val partial = bytes.copyOfRange(0, 6)
        partFile.writeBytes(partial)
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request ->
            throw IOException("simulated network interruption")
        }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertFalse(downloaded)
        assertTrue(partFile.isFile)
        assertArrayEquals(partial, partFile.readBytes())
        assertFalse(target.exists())
        assertEquals("bytes=6-", requests.single().header("Range"))
    }

    @Test
    fun nonSuccessStatusPreservesPartFileForNextCandidate() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        val partial = bytes.copyOfRange(0, 3)
        partFile.writeBytes(partial)
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request -> response(request, 503, ByteArray(0)) }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertFalse(downloaded)
        assertTrue(partFile.isFile)
        assertArrayEquals(partial, partFile.readBytes())
        assertFalse(target.exists())
    }

    @Test
    fun sha256MismatchDeletesPartFileAndTarget() = runBlocking {
        val bytes = payload()
        val artifact = artifactFor(bytes)
        val target = File(temporaryFolder.root, artifact.fileName)
        val partFile = partFileOf(target)
        val corrupted = bytes.copyOf().also { it[0] = (it[0] + 1).toByte() }
        val requests = mutableListOf<Request>()
        val client = recordingClient(requests) { request -> response(request, 200, corrupted) }

        val downloaded = VerifiedArtifactDownloader(client, NoopLogger)
            .download(artifact, target)

        assertFalse(downloaded)
        assertFalse(partFile.exists())
        assertFalse(target.exists())
        assertEquals(1, requests.size)
    }

    private fun payload(): ByteArray = "verified-artifact-payload-0123456789".toByteArray()

    private fun artifactFor(bytes: ByteArray): VerifiedArtifact = VerifiedArtifact(
        id = "fixture",
        version = "1.0.0",
        fileName = "fixture.bin",
        url = "https://download.invalid/fixture.bin",
        sha256 = sha256Hex(bytes),
        sizeBytes = bytes.size.toLong(),
    )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun partFileOf(target: File): File = File(target.parentFile, "${target.name}.part")

    private fun commitStagingFileOf(target: File): File =
        File(target.parentFile, "${target.name}.commit.tmp")

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(5)
        }
        return condition()
    }

    private fun recordingClient(
        requests: MutableList<Request>,
        handler: (Request) -> Response,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            requests += request
            handler(request)
        }
        .build()

    private fun response(
        request: Request,
        code: Int,
        body: ByteArray,
        contentRange: String? = null,
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Status $code")
            .body(body.toResponseBody("application/octet-stream".toMediaType()))
        if (contentRange != null) builder.header("Content-Range", contentRange)
        return builder.build()
    }

    private fun responseWithBody(request: Request, code: Int, body: ResponseBody): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body)
            .build()

    private fun blockingBody(
        bytes: ByteArray,
        firstChunk: Int,
        readBlocked: CountDownLatch,
        releaseRead: CountDownLatch,
    ): ResponseBody = object : ResponseBody() {
        override fun contentType() = "application/octet-stream".toMediaType()

        override fun contentLength(): Long = bytes.size.toLong()

        override fun source(): BufferedSource {
            val source = object : Source {
                private var offset = 0
                private var blocked = false

                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (offset == 0) {
                        val count = minOf(byteCount, firstChunk.toLong(), bytes.size.toLong()).toInt()
                        sink.write(bytes, 0, count)
                        offset = count
                        return count.toLong()
                    }
                    if (!blocked) {
                        blocked = true
                        readBlocked.countDown()
                        releaseRead.await()
                        // 模拟取消关闭 socket：阻塞中的读取以 IOException 结束。
                        throw IOException("Canceled")
                    }
                    return -1L
                }

                override fun timeout(): Timeout = Timeout.NONE

                override fun close() = Unit
            }
            return source.buffer()
        }
    }

    private object NoopLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
