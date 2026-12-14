package io.github.mangi.eta.data.update

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 纯 JVM 的下载回落测试：用 JDK [ServerSocket] 起假镜像，验证候选顺序、
 * HTML 拦截页 / 非 PK 脏包 / 非 2xx 状态码的自动回落，以及全部失败时的异常与临时文件清理。
 */
class AppUpdateInstallerTest {

    private val servers = mutableListOf<ServerSocket>()
    private val workDir: File = Files.createTempDirectory("eta-update-installer-test").toFile()

    @After
    fun tearDown() {
        servers.forEach { server ->
            try {
                server.close()
            } catch (_: IOException) {
                // 关闭中的 server 由守护线程自行退出
            }
        }
        workDir.deleteRecursively()
    }

    @Test
    fun candidatesUseCustomMirrorThenBuiltinThenOriginal() {
        val apkUrl = "https://github.com/Mangi-11/Eta/releases/download/v4.7.0/Eta-iOS-v4.7.0.apk"
        val candidates = AppUpdateInstaller.buildDownloadCandidates(
            apkUrl = apkUrl,
            mirrorEnabled = true,
            customMirrorPrefix = "https://mirror.example.com/gh",
        )
        assertEquals(
            listOf(
                "https://mirror.example.com/gh/$apkUrl",
                "https://ghfast.top/$apkUrl",
                "https://gh-proxy.com/$apkUrl",
                "https://ghproxy.net/$apkUrl",
                apkUrl,
            ),
            candidates,
        )
    }

    @Test
    fun objectsHostUsesBuiltinMirrors() {
        val apkUrl = "https://objects.githubusercontent.com/github-production-release-asset/1/app.apk"
        val candidates = AppUpdateInstaller.buildDownloadCandidates(apkUrl, mirrorEnabled = true)
        assertEquals(4, candidates.size)
        assertEquals("https://ghfast.top/$apkUrl", candidates.first())
        assertEquals(apkUrl, candidates.last())
    }

    @Test
    fun duplicateCustomPrefixIsRemoved() {
        val apkUrl = "https://github.com/Mangi-11/Eta/releases/download/v4.7.0/Eta-iOS-v4.7.0.apk"
        assertEquals(
            listOf(
                "https://ghfast.top/$apkUrl",
                "https://gh-proxy.com/$apkUrl",
                "https://ghproxy.net/$apkUrl",
                apkUrl,
            ),
            AppUpdateInstaller.buildDownloadCandidates(
                apkUrl = apkUrl,
                mirrorEnabled = true,
                customMirrorPrefix = "https://ghfast.top/",
            ),
        )
    }

    @Test
    fun mirrorDisabledOrNonGithubHostKeepsOriginalUrl() {
        val githubUrl = "https://github.com/Mangi-11/Eta/releases/download/v4.7.0/Eta.apk"
        val otherUrl = "https://download.example.test/Eta.apk"
        assertEquals(
            listOf(githubUrl),
            AppUpdateInstaller.buildDownloadCandidates(githubUrl, mirrorEnabled = false),
        )
        assertEquals(
            listOf(otherUrl),
            AppUpdateInstaller.buildDownloadCandidates(otherUrl, mirrorEnabled = true),
        )
    }

    @Test
    fun htmlMirrorResponseFallsBackToNextCandidate() {
        val server = startServer(
            mapOf(
                "/blocked" to Route(200, "text/html; charset=utf-8", "<html>mirror blocked</html>".toByteArray()),
                "/apk" to Route(200, APK_MIME_TYPE, zipBytes()),
            ),
        )
        val base = baseUrl(server)
        val target = File(workDir, "eta-update.apk")
        val progress = mutableListOf<Pair<Long, Long>>()

        val apk = runBlocking {
            AppUpdateInstaller.downloadApkToFile(
                candidates = listOf("$base/blocked", "$base/apk"),
                targetFile = target,
                onProgress = { downloaded, total -> progress += downloaded to total },
                client = testClient(),
            )
        }

        assertTrue(apk.isFile)
        assertEquals(zipBytes().toList(), apk.readBytes().toList())
        assertTrue(progress.isNotEmpty())
        assertEquals(zipBytes().size.toLong(), progress.last().second)
        assertFalse(File(workDir, "eta-update.apk.tmp").exists())
    }

    @Test
    fun dirtyPayloadWithoutPkSignatureFallsBackToNextCandidate() {
        val server = startServer(
            mapOf(
                "/dirty" to Route(200, "application/octet-stream", "this is not an apk".toByteArray()),
                "/apk" to Route(200, APK_MIME_TYPE, zipBytes()),
            ),
        )
        val base = baseUrl(server)

        val apk = runBlocking {
            AppUpdateInstaller.downloadApkToFile(
                candidates = listOf("$base/dirty", "$base/apk"),
                targetFile = File(workDir, "eta-update.apk"),
                client = testClient(),
            )
        }

        assertEquals(zipBytes().toList(), apk.readBytes().toList())
    }

    @Test
    fun nonSuccessfulStatusFallsBackToNextCandidate() {
        val server = startServer(
            mapOf(
                "/missing" to Route(404, "text/plain", "not found".toByteArray()),
                "/apk" to Route(200, APK_MIME_TYPE, zipBytes()),
            ),
        )
        val base = baseUrl(server)

        val apk = runBlocking {
            AppUpdateInstaller.downloadApkToFile(
                candidates = listOf("$base/missing", "$base/apk"),
                targetFile = File(workDir, "eta-update.apk"),
                client = testClient(),
            )
        }

        assertEquals(zipBytes().toList(), apk.readBytes().toList())
    }

    @Test
    fun allCandidatesFailThrowsAndCleansTempFile() {
        val server = startServer(
            mapOf(
                "/blocked" to Route(200, "text/html", "<html>blocked</html>".toByteArray()),
                "/missing" to Route(404, "text/plain", "not found".toByteArray()),
                "/dirty" to Route(200, "application/octet-stream", "not an apk".toByteArray()),
                "/empty" to Route(200, APK_MIME_TYPE, ByteArray(0)),
            ),
        )
        val base = baseUrl(server)
        val target = File(workDir, "eta-update.apk")

        try {
            runBlocking {
                AppUpdateInstaller.downloadApkToFile(
                    candidates = listOf("$base/blocked", "$base/missing", "$base/dirty", "$base/empty"),
                    targetFile = target,
                    client = testClient(),
                )
            }
            fail("所有候选都失败时应抛出 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }

        assertFalse(target.exists())
        assertFalse(File(workDir, "eta-update.apk.tmp").exists())
    }

    private fun baseUrl(server: ServerSocket): String = "http://127.0.0.1:${server.localPort}"

    private fun testClient(): OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .retryOnConnectionFailure(false)
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private fun startServer(routes: Map<String, Route>): ServerSocket {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        servers += server
        thread(isDaemon = true, name = "eta-fake-apk-${server.localPort}") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                try {
                    respond(socket, routes)
                } catch (_: IOException) {
                    // 客户端提前断开时忽略，继续接受下一次请求
                }
            }
        }
        return server
    }

    private fun respond(socket: Socket, routes: Map<String, Route>) {
        socket.use { connection ->
            connection.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(connection.getInputStream(), Charsets.US_ASCII))
            val requestLine = reader.readLine().orEmpty()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }
            val path = requestLine.split(' ').getOrNull(1).orEmpty().substringBefore('?')
            val route = routes[path] ?: Route(404, "text/plain", "not found".toByteArray())
            val reason = when (route.status) {
                200 -> "OK"
                404 -> "Not Found"
                else -> "Error"
            }
            val header = buildString {
                append("HTTP/1.1 ${route.status} $reason\r\n")
                route.contentType?.let { append("Content-Type: $it\r\n") }
                append("Content-Length: ${route.body.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            val output = connection.getOutputStream()
            output.write(header.toByteArray(Charsets.US_ASCII))
            output.write(route.body)
            output.flush()
        }
    }

    private class Route(
        val status: Int,
        val contentType: String?,
        val body: ByteArray,
    )

    private companion object {
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        fun zipBytes(size: Int = 4096): ByteArray = ByteArray(size).also { bytes ->
            bytes[0] = 0x50
            bytes[1] = 0x4B
            bytes[2] = 0x03
            bytes[3] = 0x04
        }
    }
}
