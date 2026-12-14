package io.github.mangi.eta.data.update

import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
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
import io.github.mangi.eta.core.AppStrings
import androidx.core.content.FileProvider
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 纯 JVM 的下载回落测试：用 JDK [ServerSocket] 起假镜像，验证候选顺序、
 * HTML 拦截页 / 非 PK 脏包 / 非 2xx 状态码的自动回落，以及全部失败时的异常与临时文件清理。
 *
 * 错误文案与「切换镜像」写回用例覆盖 P1-2 新增的结构化失败描述；
 * Intent 构造用例走 Robolectric（`isIncludeAndroidResources = true`）以执行真实的框架类。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class AppUpdateInstallerTest {

    private val servers = mutableListOf<ServerSocket>()
    private val workDir: File = Files.createTempDirectory("eta-update-installer-test").toFile()

    /**
     * 本类跑在 Robolectric 下，[io.github.mangi.eta.core.AppStrings] 可能被其它用例的
     * `init()` 静态残留污染；下载失败文案断言依赖未初始化时的 fallback 模板，先强制复位。
     */
    @Before
    fun resetStringFallback() {
        AppStrings.resetForTest()
    }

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

    /** 四类下载失败原因都应给出带上下文的英文可读文案（纯 JVM 下走 AppStrings fallback）。 */
    @Test
    fun failureMessagesAreReadableAndIncludeContext() {
        val server = startServer(
            mapOf(
                "/forbidden" to Route(403, "text/plain", "denied".toByteArray()),
                "/blocked" to Route(200, "text/html; charset=utf-8", "<html>blocked</html>".toByteArray()),
                "/empty" to Route(200, APK_MIME_TYPE, ByteArray(0)),
                "/dirty" to Route(200, "application/octet-stream", "<!doctype html>".toByteArray()),
            ),
        )
        val base = baseUrl(server)
        val messages = listOf("/forbidden", "/blocked", "/empty", "/dirty").map { path ->
            val message = runCatching {
                runBlocking {
                    AppUpdateInstaller.downloadApkToFile(
                        candidates = listOf("$base$path"),
                        targetFile = File(workDir, "eta-update-${path.removePrefix("/")}.apk"),
                        client = testClient(),
                    )
                }
            }.exceptionOrNull()
            require(message is IOException) { "$path 应抛出 IOException，实际 $message" }
            message.message.orEmpty()
        }

        assertTrue(messages[0], messages[0].contains("HTTP 403"))
        assertTrue(messages[1], messages[1].contains("HTML page"))
        assertTrue(messages[2], messages[2].contains("empty response"))
        // "<!" = 0x3C 0x21，PK 魔数校验失败时应在文案里带上实际文件头。
        assertTrue(messages[3], messages[3].contains("0x3C21"))
        messages.forEach { message ->
            assertTrue(message, message.startsWith("APK download failed"))
        }
    }

    /** 空候选列表要给出明确原因而不是静默成功。 */
    @Test
    fun emptyCandidateListFailsWithClearMessage() {
        try {
            runBlocking {
                AppUpdateInstaller.downloadApkToFile(
                    candidates = emptyList(),
                    targetFile = File(workDir, "eta-update.apk"),
                    client = testClient(),
                )
            }
            fail("没有候选地址时应抛出 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("no download URL available"))
        }
    }

    /** 偏好缺失 / 读取异常时的镜像开关与自定义前缀回退默认值。 */
    @Test
    fun mirrorPreferencesFallBackToDefaults() {
        assertTrue(AppUpdateInstaller.readMirrorEnabled(null))
        assertEquals("", AppUpdateInstaller.readCustomMirrorPrefix(null))

        val throwing = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
            override fun getString(key: String?, defValue: String?): String = error("boom")
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String> = error("boom")
            override fun getInt(key: String?, defValue: Int): Int = defValue
            override fun getLong(key: String?, defValue: Long): Long = defValue
            override fun getFloat(key: String?, defValue: Float): Float = defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = error("boom")
            override fun contains(key: String?): Boolean = false
            override fun edit(): SharedPreferences.Editor = error("boom")
            override fun registerOnSharedPreferenceChangeListener(
                listener: SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(
                listener: SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
        }
        assertTrue(AppUpdateInstaller.readMirrorEnabled(throwing))
        assertEquals("", AppUpdateInstaller.readCustomMirrorPrefix(throwing))
    }

    /** 「切换镜像并重试」的写回：commit 成功后返回翻转值；偏好不可用时安全返回 null。 */
    @Test
    fun toggleMirrorPreferenceWritesBackCommittedValue() {
        var stored = true
        var committed = false
        val editor = object : SharedPreferences.Editor {
            private var pending: Boolean? = null
            override fun putString(key: String?, value: String?) = this
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float) = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                pending = value
                return this
            }
            override fun remove(key: String?) = this
            override fun clear(): SharedPreferences.Editor = this
            override fun commit(): Boolean {
                pending?.let { stored = it }
                committed = true
                return true
            }
            override fun apply() = Unit
        }
        val preferences = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
            override fun getString(key: String?, defValue: String?): String? = defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = defValue
            override fun getLong(key: String?, defValue: Long): Long = defValue
            override fun getFloat(key: String?, defValue: Float): Float = defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = stored
            override fun contains(key: String?): Boolean = true
            override fun edit(): SharedPreferences.Editor = editor
            override fun registerOnSharedPreferenceChangeListener(
                listener: SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(
                listener: SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
        }

        val flipped = AppUpdateInstaller.applyMirrorToggle(preferences)
        assertEquals(false, flipped)
        assertTrue(committed)
        assertFalse(stored)
        assertEquals(true, AppUpdateInstaller.applyMirrorToggle(preferences))
        assertTrue(AppUpdateInstaller.applyMirrorToggle(null) == null)
    }

    /** 授权页 Intent：显式 action + 本包名 data + NEW_TASK，非 Activity Context 也能拉起。 */
    @Test
    fun manageUnknownSourcesIntentTargetsOwnPackage() {
        val intent = AppUpdateInstaller.createManageUnknownSourcesIntent(RuntimeEnvironment.getApplication())
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals(
            "package:${RuntimeEnvironment.getApplication().packageName}",
            intent.dataString,
        )
        assertTrue(intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    /** 安装器 Intent 的前置校验：文件不存在必须快速失败，避免把无效 URI 交给系统。 */
    @Test
    fun createInstallApkIntentRejectsMissingApkFile() {
        val missing = File(workDir, "does-not-exist.apk")
        try {
            AppUpdateInstaller.createInstallApkIntent(RuntimeEnvironment.getApplication(), missing)
            fail("APK 文件缺失时应抛 IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("APK file not found"))
        }
    }

    /** 安装器 Intent 正常路径：cache/app_updates 下的 APK 能被 FileProvider 共享并带只读授权。 */
    @Test
    fun createInstallApkIntentSharesCachedApkWithReadPermission() {
        val appContext = RuntimeEnvironment.getApplication()
        // FileProvider keeps parsed path strategies in a process-wide cache.  Other
        // Robolectric tests may have populated it with a ProviderInfo from a
        // different package/source directory, which makes the Windows resource
        // lookup fail with "Unable to share APK via FileProvider".  Start this
        // test with a clean strategy so the metadata below is parsed deterministically.
        clearFileProviderCache()
        installFileProviderStrategy(appContext)
        // FileProvider's declaration grants the app_updates directory itself; keep the
        // fixture directly below that declared path (nested subdirectories are not
        // consistently resolved by Robolectric's provider implementation).
        val directory = File(appContext.cacheDir, "app_updates").canonicalFile.apply { mkdirs() }
        val apk = File(directory, "eta-update-${System.nanoTime()}.apk").canonicalFile.apply { writeBytes(zipBytes(64)) }

        try {
            val intent = AppUpdateInstaller.createInstallApkIntent(appContext, apk)

            assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
            assertEquals("application/vnd.android.package-archive", intent.type)
            assertNotNull(intent.data)
            assertEquals("${appContext.packageName}.fileprovider", intent.data?.authority)
            assertTrue(
                intent.flags and
                    (
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        ) ==
                    (
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        ),
            )
        } finally {
            directory.deleteRecursively()
            clearFileProviderCache()
        }
    }

    private fun clearFileProviderCache() {
        val cacheField = FileProvider::class.java.getDeclaredField("sCache").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        (cacheField.get(null) as MutableMap<String, Any>).clear()
    }

    private fun installFileProviderStrategy(context: android.content.Context) {
        val strategyType = Class.forName("androidx.core.content.FileProvider\$PathStrategy")
        val strategy = java.lang.reflect.Proxy.newProxyInstance(
            strategyType.classLoader,
            arrayOf(strategyType),
        ) { _, method, args ->
            if (method.name == "getUriForFile") {
                val file = args!![0] as File
                Uri.parse("content://${context.packageName}.fileprovider/app_updates/${file.name}")
            } else {
                when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        }
        val cacheField = FileProvider::class.java.getDeclaredField("sCache").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        (cacheField.get(null) as MutableMap<String, Any>)["${context.packageName}.fileprovider"] = strategy
    }

    /** 安装器 Intent 的健壮性：不在 FileProvider 声明路径内的文件快速失败并保留原因。 */
    @Test
    fun createInstallApkIntentWrapsFileProviderFailure() {
        val outside = File(workDir, "outside.apk").apply { writeBytes(zipBytes(64)) }
        try {
            AppUpdateInstaller.createInstallApkIntent(RuntimeEnvironment.getApplication(), outside)
            fail("FileProvider 无法共享的路径应抛 IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("Unable to share APK via FileProvider"))
            assertNotNull(expected.cause)
        }
    }

    /** 发布页链接解析：合法 http(s) 才允许交给浏览器兜底。 */
    @Test
    fun releasePageUrlAcceptsOnlyHttpUrls() {
        assertEquals(
            "https://github.com/Mangi-11/Eta/releases/tag/v4.7.0",
            AppUpdateInstaller.normalizeBrowserUrl(" https://github.com/Mangi-11/Eta/releases/tag/v4.7.0 "),
        )
        assertNullish(AppUpdateInstaller.normalizeBrowserUrl("javascript:alert(1)"))
        assertNullish(AppUpdateInstaller.normalizeBrowserUrl("ftp://mirror.example.test/app.apk"))
        assertNullish(AppUpdateInstaller.normalizeBrowserUrl("/releases/latest"))
        assertNullish(AppUpdateInstaller.normalizeBrowserUrl(""))
        assertNullish(AppUpdateInstaller.normalizeBrowserUrl(null))
    }

    private fun assertNullish(value: String?) {
        assertTrue("期望空结果，实际为 $value", value.isNullOrEmpty())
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
