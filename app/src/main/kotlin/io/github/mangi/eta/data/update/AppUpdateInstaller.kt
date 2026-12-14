package io.github.mangi.eta.data.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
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
 *
 * 失败原因统一为资源化文案（见 `update_err_*` 字符串）并带上下文（HTTP 状态码 / 候选地址），
 * 由更新弹窗展示；纯 JVM 单测未绑定 Android Context 时经 [AppStrings] 回退到英文模板。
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
        val preferences = resolveDownloadPreferences()
        val mirrorEnabled = readMirrorEnabled(preferences)
        val customMirrorPrefix = readCustomMirrorPrefix(preferences)
        downloadApkToFile(
            candidates = buildDownloadCandidates(apkUrl, mirrorEnabled, customMirrorPrefix),
            targetFile = File(directory, APK_FILE_NAME),
            onProgress = onProgress,
        )
    }

    /** 读取 GitHub 下载镜像开关；偏好缺失或异常时按默认值处理。 */
    internal fun readMirrorEnabled(preferences: SharedPreferences?): Boolean = runCatching {
        preferences?.getBoolean(Prefs.Keys.UPDATE_GITHUB_MIRROR_ENABLED, DEFAULT_MIRROR_ENABLED)
    }.getOrNull() ?: DEFAULT_MIRROR_ENABLED

    /** 读取自定义镜像前缀；偏好缺失或异常时视为未配置。 */
    internal fun readCustomMirrorPrefix(preferences: SharedPreferences?): String = runCatching {
        preferences?.getString(Prefs.Keys.UPDATE_CUSTOM_MIRROR_PREFIX, "")
    }.getOrNull().orEmpty()

    /** 更新弹窗「切换镜像并重试」使用的当前开关状态（与设置页同源，缺省视为开启）。 */
    fun currentMirrorEnabled(): Boolean = readMirrorEnabled(resolveDownloadPreferences())

    /**
     * 翻转 [preferences] 中的 [Prefs.Keys.UPDATE_GITHUB_MIRROR_ENABLED] 并以 `commit()` 落盘，
     * 返回写回后读到的值；[preferences] 为 null 或读写异常时返回 null（调用方保持原样重试）。
     */
    internal fun applyMirrorToggle(preferences: SharedPreferences?): Boolean? {
        preferences ?: return null
        val next = !readMirrorEnabled(preferences)
        return runCatching {
            preferences.edit()
                .putBoolean(Prefs.Keys.UPDATE_GITHUB_MIRROR_ENABLED, next)
                .commit()
            readMirrorEnabled(preferences)
        }.getOrNull()
    }

    /** 更新弹窗「切换镜像并重试」入口：翻转下载偏好的 GitHub 镜像开关。 */
    fun toggleMirrorPreference(): Boolean? = applyMirrorToggle(resolveDownloadPreferences())

    /**
     * 校验可交给浏览器打开的发布页地址：仅接受 `http` / `https` scheme 的绝对 URL；
     * 空串、相对地址与 `javascript:` 等危险 scheme 一律返回 null，由调用方提示失败。
     */
    internal fun normalizeBrowserUrl(raw: String?): String? {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isEmpty()) return null
        return candidate.takeIf { it.toHttpUrlOrNull() != null }
    }

    /**
     * 下载偏好的事实源：本地 Agent 配置（与设置页 `updateFeedPrefs` 同源）。
     * 未初始化时返回 null，由 [readMirrorEnabled] / [readCustomMirrorPrefix] 走默认值。
     */
    private fun resolveDownloadPreferences(): SharedPreferences? =
        Prefs.localAgentPreferences()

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
                    throw IOException(
                        AppStrings.get(R.string.update_err_apk_overwrite_failed, FALLBACK_APK_OVERWRITE_FAILED),
                    )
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
                    ?: IOException(
                        AppStrings.get(
                            R.string.update_err_apk_transport_failed,
                            FALLBACK_APK_TRANSPORT_FAILED,
                            candidate,
                        ),
                        error,
                    )
            }
        }
        throw lastError ?: IOException(
            AppStrings.get(R.string.update_err_apk_no_candidates, FALLBACK_APK_NO_CANDIDATES),
        )
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /**
     * 「安装未知应用」授权页 Intent。个别 ROM 缺少该系统页面，调用方应捕获
     * [android.content.ActivityNotFoundException] 并回落到浏览器发布页兜底。
     */
    fun createManageUnknownSourcesIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
            // 非 Activity 的 Context（Application / Composable 注入）拉起系统页需要新任务栈。
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /**
     * 系统安装器 Intent。[apkFile] 缺失或不在本应用 FileProvider 可共享路径内时抛
     * [IllegalArgumentException]，由调用方记录 `installError` 并展示重试 / 浏览器兜底入口。
     */
    fun createInstallApkIntent(context: Context, apkFile: File): Intent {
        require(apkFile.isFile) { "APK file not found: ${apkFile.absolutePath}" }
        val uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
        }.getOrElse { cause ->
            throw IllegalArgumentException(
                "Unable to share APK via FileProvider: ${apkFile.absolutePath}",
                cause,
            )
        }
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
                throw IOException(
                    AppStrings.get(
                        R.string.update_err_apk_http_status,
                        FALLBACK_APK_HTTP_STATUS,
                        response.code,
                        url,
                    ),
                )
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.contains("text/html", ignoreCase = true)) {
                throw IOException(
                    AppStrings.get(
                        R.string.update_err_apk_html_page,
                        FALLBACK_APK_HTML_PAGE,
                        url,
                    ),
                )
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
                throw IOException(
                    AppStrings.get(
                        R.string.update_err_apk_empty_body,
                        FALLBACK_APK_EMPTY_BODY,
                        url,
                    ),
                )
            }
            onProgress(downloadedBytes, totalBytes)
        }
    }

    /** ZIP/APK 文件以 0x50 0x4B（'P' 'K'）开头；HTML 拦截页与截断包都会在此被拒绝。 */
    private fun requireApkSignature(signature: ByteArray) {
        if (signature[0] != 'P'.code.toByte() || signature[1] != 'K'.code.toByte()) {
            throw IOException(
                AppStrings.get(
                    R.string.update_err_apk_bad_signature,
                    FALLBACK_APK_BAD_SIGNATURE,
                    signature[0].toInt() and 0xFF,
                    signature[1].toInt() and 0xFF,
                ),
            )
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

    /** 纯 JVM 单测（无 Android Context）下 [AppStrings] 使用的英文回退模板。 */
    private const val FALLBACK_APK_OVERWRITE_FAILED = "APK download failed: cannot replace the existing package file"
    private const val FALLBACK_APK_TRANSPORT_FAILED = "APK download failed while transferring %1\$s"
    private const val FALLBACK_APK_NO_CANDIDATES = "APK download failed: no download URL available"
    private const val FALLBACK_APK_HTTP_STATUS = "APK download failed: HTTP %1\$d from %2\$s"
    private const val FALLBACK_APK_HTML_PAGE = "APK download failed: %1\$s returned an HTML page instead of a package"
    private const val FALLBACK_APK_EMPTY_BODY = "APK download failed: %1\$s returned an empty response"
    private const val FALLBACK_APK_BAD_SIGNATURE = "APK download failed: invalid package header 0x%02X%02X (expected PK)"
}
