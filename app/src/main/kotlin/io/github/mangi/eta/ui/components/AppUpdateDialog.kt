package io.github.mangi.eta.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.mangi.eta.R
import io.github.mangi.eta.data.update.AppLatestRelease
import io.github.mangi.eta.data.update.AppUpdateChecker
import io.github.mangi.eta.data.update.AppUpdateInstaller
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 应用更新状态机：统一管理手动/自动检查、下载进度、APK 就绪与权限授权后的续装。
 *
 * 由 [rememberAppUpdateController] 在页面级作用域持有，供 `AgentAppRoot` 的启动自动检查
 * 与 `SettingsScreen` 的手动检查共用同一个弹窗与下载任务。
 */
@Stable
internal class AppUpdateController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var availableUpdate by mutableStateOf<AppLatestRelease?>(null)
        private set

    /** 弹窗关闭动画期间保留最近一次版本信息，避免内容瞬间清空。 */
    var retainedUpdate by mutableStateOf<AppLatestRelease?>(null)
        private set

    var downloadJob by mutableStateOf<Job?>(null)
        private set

    var downloadedBytes by mutableStateOf(0L)
        private set

    var totalBytes by mutableStateOf(-1L)
        private set

    var downloadError by mutableStateOf<String?>(null)
        private set

    var downloadedApkFile by mutableStateOf<File?>(null)
        private set

    var pendingInstallApk by mutableStateOf<File?>(null)
        private set

    var checkingUpdate by mutableStateOf(false)
        private set

    /** 展示指定版本的新版弹窗，并重置上一次下载状态。 */
    fun presentUpdate(release: AppLatestRelease) {
        clearDownloadState()
        availableUpdate = release
        retainedUpdate = release
    }

    /** 手动检查更新：网络失败与已是最新版本通过 Toast 提示，发现新版本时弹窗。 */
    fun checkManual(feedUrl: String, currentVersion: String) {
        if (checkingUpdate) return
        checkingUpdate = true
        scope.launch {
            val release = fetchLatestOrNull(feedUrl)
            checkingUpdate = false
            when {
                release == null -> showToast(R.string.ui_update_check_failed)
                AppUpdateChecker.isNewer(release.version, currentVersion) -> presentUpdate(release)
                else -> showToast(R.string.ui_update_already_latest)
            }
        }
    }

    /**
     * 启动时静默检查更新：网络异常不弹 Toast；若最新版本等于 [ignoredVersion] 则不弹窗。
     * 距上次成功检查不足 [minIntervalMs] 时直接跳过。
     */
    fun checkAutoIfNeeded(
        feedUrl: String,
        currentVersion: String,
        ignoredVersion: String?,
        lastCheckMs: Long,
        minIntervalMs: Long = 4 * 3600_000L,
        onChecked: (Long) -> Unit,
    ) {
        if (checkingUpdate) return
        val now = System.currentTimeMillis()
        if (lastCheckMs > 0L && now >= lastCheckMs && now - lastCheckMs < minIntervalMs) return
        checkingUpdate = true
        scope.launch {
            val release = fetchLatestOrNull(feedUrl)
            checkingUpdate = false
            if (release == null) return@launch
            onChecked(System.currentTimeMillis())
            val ignored = ignoredVersion?.trim().orEmpty().trimStart('v', 'V', ' ')
            val isNewer = AppUpdateChecker.isNewer(release.version, currentVersion)
            if (isNewer && release.version != ignored) {
                presentUpdate(release)
            }
        }
    }

    /** 从「安装未知应用」授权页返回后，自动继续拉起系统安装器。 */
    fun onLifecycleResume() {
        val pendingApk = pendingInstallApk ?: return
        if (AppUpdateInstaller.canRequestPackageInstalls(context)) {
            pendingInstallApk = null
            launchInstall(pendingApk)
        }
    }

    /** 开始下载 [release] 的安装包，完成后自动拉起安装流程。 */
    fun startDownload(release: AppLatestRelease) {
        val apkUrl = release.apkUrl?.trim().orEmpty()
        if (apkUrl.isEmpty() || downloadJob != null) return
        downloadError = null
        downloadedBytes = 0L
        totalBytes = -1L
        downloadedApkFile = null
        downloadJob = scope.launch {
            try {
                val file = AppUpdateInstaller.downloadApk(
                    context = context,
                    apkUrl = apkUrl,
                    onProgress = { downloaded, total ->
                        downloadedBytes = downloaded
                        totalBytes = total
                    },
                )
                downloadedApkFile = file
                downloadJob = null
                launchInstall(file)
            } catch (cancelled: CancellationException) {
                downloadJob = null
                throw cancelled
            } catch (error: Exception) {
                downloadJob = null
                downloadError = error.message ?: error.javaClass.simpleName
            }
        }
    }

    /** 拉起系统安装器；未授予「安装未知应用」权限时先跳转授权页并记录待安装包。 */
    fun launchInstall(apkFile: File) {
        if (AppUpdateInstaller.canRequestPackageInstalls(context)) {
            pendingInstallApk = null
            runCatching {
                context.startActivity(AppUpdateInstaller.createInstallApkIntent(context, apkFile))
            }.onFailure {
                showToast(R.string.ui_update_install_failed)
            }
        } else {
            pendingInstallApk = apkFile
            showToast(R.string.ui_update_need_install_permission)
            runCatching {
                val intent = AppUpdateInstaller.createManageUnknownSourcesIntent(context)
                if (context !is Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.onFailure {
                showToast(R.string.ui_update_install_failed)
            }
        }
    }

    /** 取消进行中的下载并关闭弹窗。 */
    fun dismiss() {
        downloadJob?.cancel()
        downloadJob = null
        downloadedBytes = 0L
        totalBytes = -1L
        availableUpdate = null
    }

    /** 弹窗退场动画结束后清理保留的版本信息。 */
    fun onDismissFinished() {
        if (availableUpdate == null) retainedUpdate = null
    }

    private suspend fun fetchLatestOrNull(feedUrl: String): AppLatestRelease? = try {
        withContext(Dispatchers.IO) { AppUpdateChecker.fetchLatest(feedUrl) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun clearDownloadState() {
        downloadJob?.cancel()
        downloadJob = null
        downloadedBytes = 0L
        totalBytes = -1L
        downloadError = null
        downloadedApkFile = null
        pendingInstallApk = null
    }

    private fun showToast(messageRes: Int) {
        Toast.makeText(
            context.applicationContext,
            context.getString(messageRes),
            Toast.LENGTH_SHORT,
        ).show()
    }
}

@Composable
internal fun rememberAppUpdateController(context: Context): AppUpdateController {
    val scope = rememberCoroutineScope()
    val controller = remember(context, scope) { AppUpdateController(context, scope) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                controller.onLifecycleResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return controller
}

/**
 * 共享更新弹窗：版本对比、体积/发布时间元信息、可滚动更新日志、下载进度与忽略版本操作。
 *
 * @param controller 由 [rememberAppUpdateController] 持有的状态机。
 * @param backdrop 与 `GlassDialog` 一致的玻璃背景（可为 null）。
 * @param currentVersionName 当前应用版本名。
 * @param showIgnoreOption 是否展示「忽略此版本」；通常仅启动自动检查弹窗开启。
 * @param onIgnoreVersion 用户点击忽略时回传最新版本号。
 */
@Composable
internal fun AppUpdateDialog(
    controller: AppUpdateController,
    backdrop: Backdrop?,
    currentVersionName: String,
    showIgnoreOption: Boolean = false,
    onIgnoreVersion: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val activeUpdate = controller.availableUpdate ?: controller.retainedUpdate
    val downloadedMb = controller.downloadedBytes / (1024.0 * 1024.0)
    val totalMb = controller.totalBytes / (1024.0 * 1024.0)
    val downloadProgressText = when {
        controller.downloadJob == null -> null
        controller.totalBytes > 0L -> stringResource(
            R.string.ui_update_progress,
            ((controller.downloadedBytes * 100L) / controller.totalBytes).toInt(),
            downloadedMb,
            totalMb,
        )
        else -> stringResource(R.string.ui_update_downloaded, downloadedMb)
    }
    val confirmLabel = when {
        activeUpdate?.apkUrl.isNullOrBlank() -> stringResource(R.string.ui_update_go_download)
        controller.downloadedApkFile != null -> stringResource(R.string.ui_update_install_now)
        controller.downloadJob != null -> stringResource(R.string.ui_update_downloading)
        else -> stringResource(R.string.ui_update_download_install)
    }
    GlassDialog(
        show = controller.availableUpdate != null,
        backdrop = backdrop,
        title = stringResource(R.string.ui_update_available_title),
        summary = activeUpdate?.let { update ->
            stringResource(R.string.ui_update_available_message, update.version, currentVersionName)
        },
        onDismissRequest = { controller.dismiss() },
        onDismissFinished = { controller.onDismissFinished() },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            val apkSizeText = activeUpdate?.apkSizeBytes
                ?.takeIf { it > 0L }
                ?.let { bytes ->
                    String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
                }
            val publishedAtText = activeUpdate?.publishedAt?.takeIf { it.isNotBlank() }
            val metaLine = when {
                apkSizeText != null && publishedAtText != null -> stringResource(
                    R.string.ui_update_meta_line,
                    apkSizeText,
                    publishedAtText,
                )
                else -> apkSizeText ?: publishedAtText
            }
            if (metaLine != null) {
                Text(
                    text = metaLine,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            val notes = activeUpdate?.releaseNotes?.takeIf { it.isNotBlank() }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = notes ?: stringResource(R.string.ui_update_notes_empty),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = if (notes != null) {
                        MiuixTheme.colorScheme.onSurface
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                )
            }
            if (downloadProgressText != null) {
                Text(
                    text = downloadProgressText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (controller.downloadError != null) {
                Text(
                    text = stringResource(R.string.ui_update_download_failed, controller.downloadError.orEmpty()),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (controller.downloadedApkFile != null) {
                Text(
                    text = stringResource(R.string.ui_update_apk_ready),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (showIgnoreOption && controller.downloadJob == null && activeUpdate != null) {
                val ignoredVersion = activeUpdate.version
                Text(
                    text = stringResource(R.string.ui_update_ignore_version),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .clickable {
                            onIgnoreVersion(ignoredVersion)
                            controller.dismiss()
                        }
                        .padding(vertical = 8.dp),
                )
            }
            DialogActions(
                modifier = Modifier.padding(top = 16.dp),
                cancelText = stringResource(R.string.ui_update_later),
                confirmText = confirmLabel,
                confirmEnabled = activeUpdate != null && controller.downloadJob == null,
                onCancel = { controller.dismiss() },
                onConfirm = {
                    val target = activeUpdate
                    val downloadedApk = controller.downloadedApkFile
                    when {
                        target == null -> Unit
                        target.apkUrl.isNullOrBlank() -> {
                            controller.dismiss()
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target.url))
                                if (context !is Activity) {
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                        }
                        downloadedApk != null -> controller.launchInstall(downloadedApk)
                        controller.downloadJob != null -> Unit
                        else -> controller.startDownload(target)
                    }
                },
            )
        }
    }
}
