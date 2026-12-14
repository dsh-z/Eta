package io.github.mangi.eta.data.update

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** 最新版本信息，[version] 已去掉 tag 的 v 前缀；[apkUrl] 为可直接下载的安装包地址。 */
internal data class AppLatestRelease(
    val version: String,
    val url: String,
    val apkUrl: String? = null,
    val releaseNotes: String? = null,
    val publishedAt: String? = null,
    val apkSizeBytes: Long? = null,
)

/**
 * 应用更新检查：读取更新源 JSON 并与当前版本比较。
 *
 * 同时兼容 GitHub Release（tag_name/html_url/body/assets[].browser_download_url）与自定义更新源
 * （version/url/apkUrl/notes）。版本号遵循发版流程的 v 前缀 + 点分数字约定（v3.0.6），比较按段进行：
 * 两段都是数字时按数值比较，否则按字符串比较。当前版本的构建类型后缀（-debug）与 CI 构建元数据
 * （+提交号）不参与比较。所有网络与响应错误统一抛 [IOException]，由调用方提示。
 */
internal object AppUpdateChecker {

    /**
     * 拉取最新版本信息。直连 `api.github.com` 失败且 [mirrorEnabled] 为 true 时，
     * 按内置镜像前缀顺序兜底一次，避免 GitHub API 在受限网络下不可达导致检查直接失败。
     */
    fun fetchLatest(
        feedUrl: String = LATEST_RELEASE_URL,
        mirrorEnabled: Boolean = true,
    ): AppLatestRelease {
        val target = feedUrl.trim().ifEmpty { LATEST_RELEASE_URL }
        try {
            return requestLatest(target)
        } catch (error: Exception) {
            var lastError = error.asIOException()
            if (!mirrorEnabled || !isGithubApiHost(target)) throw lastError
            for (prefix in AppUpdateInstaller.GITHUB_MIRROR_PREFIXES) {
                try {
                    return requestLatest(prefix + target)
                } catch (mirrorError: Exception) {
                    lastError = mirrorError.asIOException()
                }
            }
            throw lastError
        }
    }

    private fun requestLatest(target: String): AppLatestRelease {
        val request = Request.Builder()
            .url(target)
            .header("Accept", "application/json, application/vnd.github+json")
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(
                    AppStrings.get(
                        R.string.update_err_github_release_http,
                        "GitHub Release 请求失败（HTTP %1\$d）",
                        response.code,
                    ),
                )
            }
            return parseLatestRelease(response.body.string())
        }
    }

    private fun isGithubApiHost(url: String): Boolean =
        url.toHttpUrlOrNull()?.host == "api.github.com"

    private fun Throwable.asIOException(): IOException =
        this as? IOException ?: IOException("更新检查失败", this)

    /** 解析 GitHub Release 或自定义更新源响应，两者都缺字段时抛 [IOException]。 */
    internal fun parseLatestRelease(rawJson: String): AppLatestRelease {
        val json = runCatching { JSONObject(rawJson) }
            .getOrElse {
                throw IOException(
                    AppStrings.get(
                        R.string.update_err_github_release_invalid_json,
                        "GitHub Release 响应不是有效 JSON",
                    ),
                    it,
                )
            }
        val version = json.optString("tag_name").ifBlank { json.optString("version") }
            .trim()
            .trimStart('v', 'V')
            .trim()
        val apkAsset = extractApkAsset(json)
        val apkUrl = apkAsset?.url
        val url = json.optString("html_url").trim()
            .ifBlank { json.optString("url").trim() }
            .ifBlank { apkUrl.orEmpty() }
        if (version.isEmpty() || url.isEmpty()) {
            throw IOException(
                AppStrings.get(
                    R.string.update_err_github_release_missing_fields,
                    "GitHub Release 响应缺少 tag_name/html_url",
                ),
            )
        }
        val notes = json.optString("body").ifBlank { json.optString("notes") }.takeIf { it.isNotBlank() }
        val publishedAt = extractPublishedAt(json)
        val topLevelSize = json.optLong("apkSize", -1L)
            .takeIf { it > 0L }
            ?: json.optLong("size", -1L).takeIf { it > 0L }
        val apkSizeBytes = topLevelSize ?: apkAsset?.sizeBytes
        return AppLatestRelease(
            version = version,
            url = url,
            apkUrl = apkUrl,
            releaseNotes = notes,
            publishedAt = publishedAt,
            apkSizeBytes = apkSizeBytes,
        )
    }

    private data class ApkAsset(val url: String, val sizeBytes: Long?)

    private fun extractApkAsset(json: JSONObject): ApkAsset? {
        for (key in APK_URL_KEYS) {
            val direct = json.optString(key).trim()
            if (direct.isNotEmpty()) return ApkAsset(direct, null)
        }
        val assets = json.optJSONArray("assets") ?: return null
        var firstApk: ApkAsset? = null
        var arm64Apk: ApkAsset? = null
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val downloadUrl = asset.optString("browser_download_url").trim()
            if (downloadUrl.isEmpty()) continue
            val name = asset.optString("name").trim().ifEmpty { downloadUrl }
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val sizeBytes = asset.optLong("size", -1L).takeIf { it > 0L }
            val candidate = ApkAsset(downloadUrl, sizeBytes)
            if (firstApk == null) firstApk = candidate
            if (arm64Apk == null && downloadUrl.contains("arm64", ignoreCase = true)) {
                arm64Apk = candidate
            }
        }
        return arm64Apk ?: firstApk
    }

    private fun extractPublishedAt(json: JSONObject): String? {
        val raw = json.optString("published_at").trim()
            .ifBlank { json.optString("publishedAt").trim() }
        if (raw.isEmpty()) return null
        return if (raw.length >= 10 && raw.contains('T')) raw.substring(0, 10) else raw
    }

    fun isNewer(latest: String, current: String): Boolean {
        val latestParts = latest.removePrefix("v").split('.')
        val currentParts =
            current.removePrefix("v").substringBefore('+').substringBefore('-').split('.')
        for (index in 0 until maxOf(latestParts.size, currentParts.size)) {
            val latestPart = latestParts.getOrNull(index) ?: "0"
            val currentPart = currentParts.getOrNull(index) ?: "0"
            val latestNumber = latestPart.toIntOrNull()
            val currentNumber = currentPart.toIntOrNull()
            if (latestNumber != null && currentNumber != null) {
                if (latestNumber != currentNumber) return latestNumber > currentNumber
            } else {
                val compared = latestPart.compareTo(currentPart)
                if (compared != 0) return compared > 0
            }
        }
        return false
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val APK_URL_KEYS = arrayOf("apkUrl", "apk_url", "download_url")

    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/dsh-z/Eta/releases/latest"
    private const val USER_AGENT = "Eta-Update-Checker"
}
