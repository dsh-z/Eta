package io.github.mangi.eta.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 安装包下载与系统安装器入口。
 *
 * 下载写入 cache/app_updates（与 eta_file_paths.xml 的 app_updates 路径对应），
 * 先落临时文件再原子改名，失败或取消时只留完整文件或什么都没有。
 */
internal object AppUpdateInstaller {

    suspend fun downloadApk(
        context: Context,
        apkUrl: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        directory.listFiles()?.forEach { file ->
            if (file.name.endsWith(".apk") || file.name.endsWith(".tmp")) file.delete()
        }
        val target = File(directory, APK_FILE_NAME)
        val tmp = File(directory, TMP_FILE_NAME)
        try {
            val request = Request.Builder()
                .url(apkUrl)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("APK 下载失败（HTTP ${response.code}）")
                }
                val body = response.body
                val totalBytes = body.contentLength()
                var downloadedBytes = 0L
                var lastReported = 0L
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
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
                if (downloadedBytes <= 0L) throw IOException("APK 下载内容为空")
                onProgress(downloadedBytes, totalBytes)
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target
        } catch (cancelled: CancellationException) {
            tmp.delete()
            throw cancelled
        } catch (error: Exception) {
            tmp.delete()
            if (error is IOException) throw error
            throw IOException("APK 下载失败", error)
        }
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

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private const val CACHE_DIR = "app_updates"
    private const val APK_FILE_NAME = "eta-update.apk"
    private const val TMP_FILE_NAME = "eta-update.apk.tmp"
    private const val USER_AGENT = "Eta-Update-Checker"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val BUFFER_SIZE = 8192
    private const val PROGRESS_STEP = 64L * 1024L
}
