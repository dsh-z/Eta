package io.github.mangi.eta.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import io.github.mangi.eta.config.Prefs
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 安装包下载与系统安装器入口。
 *
 * 下载写入 cache/app_updates（与 eta_file_paths.xml 的 app_updates 路径对应），
 * 先落临时文件再原子改名，失败或取消时只留完整文件或什么都没有。
 *
 * GitHub 直连不稳定时按 [buildDownloadCandidates] 生成的候选顺序依次尝试镜像：
 * 自定义前缀 > 内置镜像 > 原始地址。每个候选都会校验 HTTP 状态、Content-Type 与前两字节
 * ZIP/APK 魔数（0x50 0x4B），命中 HTML 拦截页或脏包即删除临时文件并回落到下一候选。
 */
internal object AppUpdateInstaller {

    /** 内置 GitHub 下载镜像前缀，按顺序尝试；自定义前缀非空时排在最前。 */
    internal val GITHUB_MIRROR_PREFIXES = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
    )

    /**
     * 生成 APK 下载候选地址：仅在开启镜像且原始 host 属于 GitHub 下载域时生效，
     * 顺序为 自定义前缀（非空）→ 内置镜像 → 原始地址，并按完整候选去重。
     */
    internal fun buildDownloadCandidates(
        apkUrl: String,
        mirrorEnabled: Boolean,
        customMirrorPrefix: String = "",
    ): List<String> {
        val url = apkUrl.trim()
        if (url.isEmpty()) return emptyList()
        if (!mirrorEnabled || !isGithubDownloadHost(url)) return listOf(url)
        val prefixes = ArrayList<String>(GITHUB_MIRROR_PREFIXES.size + 1)
        normalizeMirrorPrefix(customMirrorPrefix)?.let(prefixes::add)
        prefixes += GITHUB_MIRROR_PREFIXES
        return (prefixes.map { it + url } + url).distinct()
    }

    suspend fun downloadApk(
        context: Context,
        apkUrl: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        directory.listFiles()?.forEach { file ->
            if (file.name.endsWith(".apk") || file.name.endsWith(".tmp")) file.delete()
        }
        val preferences = Prefs.localAgentPreferences()
        val mirrorEnabled = runCatching {
            preferences?.getBoolean(Prefs.Keys.UPDATE_GITHUB_MIRROR_ENABLED, DEFAULT_MIRROR_ENABLED)
        }.getOrNull() ?: DEFAULT_MIRROR_ENABLED
        val customMirrorPrefix = runCatching {
            preferences?.getString(Prefs.Keys.UPDATE_CUSTOM_MIRROR_PREFIX, "")
        }.getOrNull().orEmpty()
        downloadApkToFile(
            candidates = buildDownloadCandidates(apkUrl, mirrorEnabled, customMirrorPrefix),
            targetFile = File(directory, APK_FILE_NAME),
            onProgress = onProgress,
        )
    }

    /**
     * 依次尝试 [candidates]，成功即原子落盘到 [targetFile]；某个候选返回非 2xx、HTML 页面、
     * 空内容或缺少 ZIP/APK 魔数时删除临时文件并继续下一候选。全部失败抛出最后一个 [IOException]。
     */
    internal suspend fun downloadApkToFile(
        candidates: List<String>,
        targetFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        client: OkHttpClient = defaultClient,
    ): File {
        val parent = targetFile.parentFile ?: File(".").absoluteFile.apply { mkdirs() }
        val tmp = File(parent, targetFile.name + TMP_SUFFIX)
        var lastError: IOException? = null
        for (candidate in candidates.distinct()) {
            try {
                downloadCandidate(candidate, tmp, onProgress, client)
                if (targetFile.exists() && !targetFile.delete()) {
                    throw IOException("APK 下载失败（无法覆盖旧文件）")
                }
                if (!tmp.renameTo(targetFile)) {
                    tmp.copyTo(targetFile, overwrite = true)
                    tmp.delete()
                }
                return targetFile
            } catch (cancelled: CancellationException) {
                tmp.delete()
                throw cancelled
            } catch (error: Exception) {
                tmp.delete()
                lastError = error as? IOException
                    ?: IOException("APK 下载失败（$candidate）", error)
            }
        }
        throw lastError ?: IOException("APK 下载失败（没有可用的下载地址）")
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun createManageUnknownSourcesIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )

    fun createInstallApkIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private suspend fun downloadCandidate(
        url: String,
        tmp: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        client: OkHttpClient,
    ) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("APK 下载失败（HTTP ${response.code}）")
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.contains("text/html", ignoreCase = true)) {
                throw IOException("APK 下载失败（下载地址返回 HTML 页面）")
            }
            val body = response.body
            val totalBytes = body.contentLength()
            var downloadedBytes = 0L
            var lastReported = 0L
            val signature = ByteArray(APK_SIGNATURE_SIZE)
            var signatureLength = 0
            body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (signatureLength < APK_SIGNATURE_SIZE) {
                            var index = 0
                            while (signatureLength < APK_SIGNATURE_SIZE && index < read) {
                                signature[signatureLength++] = buffer[index++]
                            }
                            if (signatureLength == APK_SIGNATURE_SIZE) {
                                requireApkSignature(signature)
                            }
                        }
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (downloadedBytes - lastReported >= PROGRESS_STEP) {
                            lastReported = downloadedBytes
                            onProgress(downloadedBytes, totalBytes)
                        }
                    }
                    output.flush()
                }
            }
            if (signatureLength < APK_SIGNATURE_SIZE) {
                throw IOException("APK 下载失败（下载内容为空）")
            }
            onProgress(downloadedBytes, totalBytes)
        }
    }

    /** ZIP/APK 文件以 0x50 0x4B（'P' 'K'）开头；HTML 拦截页与截断包都会在此被拒绝。 */
    private fun requireApkSignature(signature: ByteArray) {
        if (signature[0] != 'P'.code.toByte() || signature[1] != 'K'.code.toByte()) {
            throw IOException("APK 下载失败（内容不是有效安装包，缺少 PK 魔数）")
        }
    }

    private fun normalizeMirrorPrefix(raw: String): String? {
        val prefix = raw.trim()
        if (prefix.isEmpty()) return null
        return if (prefix.endsWith('/')) prefix else "$prefix/"
    }

    private fun isGithubDownloadHost(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host ?: return false
        return host == "github.com" || host == "objects.githubusercontent.com"
    }

    private val defaultClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private const val DEFAULT_MIRROR_ENABLED = true
    private const val CACHE_DIR = "app_updates"
    private const val APK_FILE_NAME = "eta-update.apk"
    private const val TMP_SUFFIX = ".tmp"
    private const val USER_AGENT = "Eta-Update-Checker"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val APK_SIGNATURE_SIZE = 2
    private const val BUFFER_SIZE = 8192
    private const val PROGRESS_STEP = 64L * 1024L
}
