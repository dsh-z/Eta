package io.github.mangi.eta.ui.screens.backup

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.core.safeStackTrace
import io.github.mangi.eta.data.repository.backup.EtaBackupRepository
import io.github.mangi.eta.data.repository.backup.EtaBackupSummary
import io.github.mangi.eta.data.repository.backup.WebDavBackupConfig
import io.github.mangi.eta.data.repository.backup.WebDavBackupRepository
import io.github.mangi.eta.data.repository.backup.WebDavRemoteBackup
import io.github.mangi.eta.data.repository.backup.shouldRunAutoBackup
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SettingsTextField
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun DataBackupScreen(
    context: Context,
    onBack: () -> Unit,
    onExport: suspend (OutputStream) -> EtaBackupSummary,
    onImport: suspend (InputStream) -> EtaBackupSummary,
    onExportWithApiKeys: (suspend (OutputStream, Boolean) -> EtaBackupSummary)? = null,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportSummary by remember { mutableStateOf<EtaBackupSummary?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    // 默认脱敏：本地导出与云端上传各自独立开关，互不串用，必须由用户显式打开才会保留 API Key。
    var localIncludeApiKeys by remember { mutableStateOf(false) }
    var webdavIncludeApiKeys by remember { mutableStateOf(false) }

    // WebDAV 云端同步状态
    var webDavConfig by remember { mutableStateOf(WebDavBackupConfig()) }
    var webDavLoaded by remember { mutableStateOf(false) }
    var showWebDavListDialog by remember { mutableStateOf(false) }
    var remoteBackups by remember { mutableStateOf<List<WebDavRemoteBackup>>(emptyList()) }
    var pendingWebDavRestore by remember { mutableStateOf<WebDavRemoteBackup?>(null) }
    var forceUploadNext by remember { mutableStateOf(false) }

    LaunchedEffect(context) {
        webDavConfig = WebDavBackupRepository.loadConfig(context)
        webDavLoaded = true
    }

    fun showFailure(throwable: Throwable) {
        if (throwable is CancellationException) throw throwable
        AndroidAgentLogger.error("Agent backup UI failed: type=${throwable.safeLogType()}\n${throwable.safeStackTrace()}")
        Toast.makeText(
            context,
            throwable.message ?: context.getString(R.string.data_backup_failed),
            Toast.LENGTH_LONG,
        ).show()
    }

    /**
     * 导出入口：默认走脱敏回调；只有用户显式打开开关时才请求保留 API Key。
     *
     * [onExportWithApiKeys] 为空时按同一实现（[EtaBackupRepository.export]）兜底，
     * 保证既有调用方无需改动即可支持开关。
     */
    val exportBackup: suspend (OutputStream, Boolean) -> EtaBackupSummary = { output, includeKeys ->
        val keyAware = onExportWithApiKeys
        when {
            keyAware != null -> keyAware(output, includeKeys)
            includeKeys -> EtaBackupRepository.export(context.applicationContext, output, includeApiKeys = true)
            else -> onExport(output)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: error(context.getString(R.string.data_backup_file_open_failed))
                val summary = output.use { exportBackup(it, localIncludeApiKeys) }
                Toast.makeText(
                    context,
                    context.getString(
                        R.string.data_backup_exported,
                        summary.conversationCount,
                        summary.providerCount,
                    ),
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (throwable: Throwable) {
                showFailure(throwable)
            } finally {
                busy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 导入前先做流式预检：失败直接报错并阻止导入，成功才弹摘要确认框。
        scope.launch {
            busy = true
            try {
                val summary = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error(context.getString(R.string.data_backup_file_open_failed))
                    input.use { EtaBackupRepository.inspect(context, it) }
                }
                pendingImportUri = uri
                pendingImportSummary = summary
                showImportDialog = true
            } catch (throwable: Throwable) {
                pendingImportUri = null
                pendingImportSummary = null
                showFailure(throwable)
            } finally {
                busy = false
            }
        }
    }

    val importPreview = pendingImportSummary
    val confirmImportText = if (busy) {
        stringResource(R.string.data_backup_working)
    } else {
        stringResource(R.string.action_import)
    }
    val importDialogSummary = importPreview?.let { preview ->
        buildString {
            append("供应商 ${preview.providerCount} · 模型 ${preview.modelCount}\n")
            append("对话 ${preview.conversationCount} · 消息 ${preview.messageCount}\n")
            append("角色 ${preview.characterCount} · 项目 ${preview.projectCount}\n")
            if (preview.workflowCount > 0) {
                append("工作流 ${preview.workflowCount}\n")
            }
            append("记忆 ${Formatter.formatShortFileSize(context, preview.memoryBytes.toLong())}\n")
            append(
                if (preview.includesApiKeys) {
                    "API Key：包含（备份未脱敏）"
                } else {
                    "API Key：不含（已脱敏）"
                },
            )
        }
    } ?: stringResource(R.string.data_backup_import_confirm_summary)
    val onDismissImport: () -> Unit = {
        if (!busy) {
            showImportDialog = false
            pendingImportUri = null
            pendingImportSummary = null
        }
    }
    val onConfirmImport: () -> Unit = {
        val uri = pendingImportUri
        if (uri != null) {
            showImportDialog = false
            scope.launch {
                busy = true
                try {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error(context.getString(R.string.data_backup_file_open_failed))
                    val summary = input.use { onImport(it) }
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.data_backup_imported,
                            summary.conversationCount,
                            summary.providerCount,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (throwable: Throwable) {
                    showFailure(throwable)
                } finally {
                    pendingImportUri = null
                    pendingImportSummary = null
                    busy = false
                }
            }
        }
    }

    val onDismissWebDavRestore: () -> Unit = {
        if (!busy) pendingWebDavRestore = null
    }
    val onConfirmWebDavRestore: () -> Unit = {
        val target = pendingWebDavRestore
        if (target != null) {
            pendingWebDavRestore = null
            scope.launch {
                busy = true
                try {
                    WebDavBackupRepository.saveConfig(context, webDavConfig)
                    val summary = WebDavBackupRepository.downloadAndImport(
                        config = webDavConfig,
                        remoteBackup = target,
                        onImport = onImport,
                    )
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.data_backup_imported,
                            summary.conversationCount,
                            summary.providerCount,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (throwable: Throwable) {
                    showFailure(throwable)
                } finally {
                    busy = false
                }
            }
        }
    }

    fun startWebDavUpload(forceUpload: Boolean) {
        scope.launch {
            busy = true
            try {
                WebDavBackupRepository.saveConfig(context, webDavConfig)
                val result = WebDavBackupRepository.uploadBackup(
                    context = context,
                    config = webDavConfig,
                    includeApiKeys = webdavIncludeApiKeys,
                    onExport = exportBackup,
                    forceUpload = forceUpload,
                )
                webDavConfig = result.updatedConfig
                val fileName = result.fileName
                val summary = result.summary
                if (fileName.isEmpty()) {
                    forceUploadNext = true
                    Toast.makeText(context, "数据无变化，已跳过上传；可点击“强制上传”覆盖备份", Toast.LENGTH_LONG).show()
                } else {
                    forceUploadNext = false
                    Toast.makeText(context, "云端备份成功：$fileName（${summary.conversationCount} 条对话）", Toast.LENGTH_LONG).show()
                }
            } catch (throwable: Throwable) {
                showFailure(throwable)
            } finally {
                busy = false
            }
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.data_backup_title),
        onBack = onBack,
        overlay = {
            GlassDialog(
                show = showImportDialog,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.data_backup_import_confirm_title),
                summary = importDialogSummary,
                onDismissRequest = onDismissImport,
            ) {
                DialogActions(
                    confirmText = confirmImportText,
                    destructive = true,
                    cancelEnabled = !busy,
                    confirmEnabled = !busy,
                    onCancel = onDismissImport,
                    onConfirm = onConfirmImport,
                )
            }

            GlassDialog(
                show = showWebDavListDialog,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.webdav_restore_list_title),
                summary = if (remoteBackups.isEmpty()) {
                    stringResource(R.string.webdav_restore_list_empty)
                } else {
                    stringResource(R.string.webdav_restore_list_summary, remoteBackups.size)
                },
                onDismissRequest = { showWebDavListDialog = false },
            ) {
                if (remoteBackups.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        remoteBackups.forEach { backup ->
                            val sizeLabel = if (backup.sizeBytes > 0L) {
                                Formatter.formatShortFileSize(context, backup.sizeBytes)
                            } else {
                                ""
                            }
                            val meta = listOf(sizeLabel, backup.lastModified)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                            val displayMeta = if (backup.isEncrypted) {
                                "已加密" + if (meta.isNotBlank()) " · $meta" else ""
                            } else meta
                            ArrowPreference(
                                title = backup.fileName,
                                summary = displayMeta.ifBlank { null },
                                onClick = {
                                    showWebDavListDialog = false
                                    pendingWebDavRestore = backup
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                TextButton(
                    text = stringResource(R.string.action_close),
                    onClick = { showWebDavListDialog = false },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            GlassDialog(
                show = pendingWebDavRestore != null,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.data_backup_import_confirm_title),
                summary = pendingWebDavRestore?.let {
                    stringResource(R.string.webdav_restore_confirm_summary, it.fileName)
                } ?: stringResource(R.string.data_backup_import_confirm_summary),
                onDismissRequest = onDismissWebDavRestore,
            ) {
                DialogActions(
                    confirmText = confirmImportText,
                    destructive = true,
                    cancelEnabled = !busy,
                    confirmEnabled = !busy,
                    onCancel = onDismissWebDavRestore,
                    onConfirm = onConfirmWebDavRestore,
                )
            }
        },
    ) {
        item(key = "auto-backup-notice") {
            if (webDavLoaded && webDavConfig.isConfigured && shouldRunAutoBackup(webDavConfig)) {
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("已到达定期备份提醒周期", modifier = Modifier.weight(1f))
                        TextButton(text = "立即备份", enabled = !busy, onClick = { startWebDavUpload(false) })
                    }
                }
            }
        }
        item(key = "warning") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 12.dp),
            ) {
                BasicComponent(
                    title = stringResource(R.string.data_backup_warning_title),
                    summary = stringResource(R.string.data_backup_warning_summary),
                )
            }
        }
        item(key = "actions") {
            SmallTitle(stringResource(R.string.data_backup_actions))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(
                    title = stringResource(R.string.data_backup_export),
                    summary = if (busy) stringResource(R.string.data_backup_working) else null,
                    enabled = !busy,
                    endActions = {
                        if (busy) {
                            InfiniteProgressIndicator(size = 20.dp)
                        }
                    },
                    onClick = {
                        exportLauncher.launch(defaultBackupFileName())
                    },
                )
                SwitchPreference(
                    title = "包含 API Key（默认脱敏）",
                    summary = "开启后本地导出保留 API Key 明文；OAuth 登录凭证始终不会导出",
                    checked = localIncludeApiKeys,
                    enabled = !busy,
                    onCheckedChange = { localIncludeApiKeys = it },
                )
                ArrowPreference(
                    title = stringResource(R.string.data_backup_import),
                    enabled = !busy,
                    onClick = {
                        importLauncher.launch(arrayOf("application/json", "text/plain"))
                    },
                )
            }
        }
        item(key = "webdav") {
            SmallTitle(stringResource(R.string.webdav_section_title))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.webdav_section_summary),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    if (webDavLoaded) {
                        SettingsTextField(
                            label = stringResource(R.string.webdav_server_url_label),
                            value = webDavConfig.serverUrl,
                            enabled = !busy,
                            onChange = { webDavConfig = webDavConfig.copy(serverUrl = it) },
                        )
                        SettingsTextField(
                            label = stringResource(R.string.webdav_remote_path_label),
                            value = webDavConfig.remotePath,
                            enabled = !busy,
                            onChange = { webDavConfig = webDavConfig.copy(remotePath = it) },
                        )
                        SettingsTextField(
                            label = stringResource(R.string.webdav_username_label),
                            value = webDavConfig.username,
                            enabled = !busy,
                            onChange = { webDavConfig = webDavConfig.copy(username = it) },
                        )
                        SettingsTextField(
                            label = stringResource(R.string.webdav_password_label),
                            value = webDavConfig.password,
                            secret = true,
                            enabled = !busy,
                            onChange = { webDavConfig = webDavConfig.copy(password = it) },
                        )
                        SettingsTextField(
                            label = "端到端加密口令（可选）",
                            value = webDavConfig.encryptionPassphrase,
                            secret = true,
                            enabled = !busy,
                            onChange = { webDavConfig = webDavConfig.copy(encryptionPassphrase = it) },
                        )
                        Text(
                            text = "留空不加密；填写后将使用 AES-256-GCM 加密上传 .etae 文件",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text("定期备份提醒周期")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf("关闭" to 0, "每日提醒" to 24, "每周提醒" to 168).forEach { (label, hours) ->
                                TextButton(
                                    text = if (webDavConfig.autoBackupIntervalHours == hours) "✓ $label" else label,
                                    enabled = !busy,
                                    onClick = { webDavConfig = webDavConfig.copy(autoBackupIntervalHours = hours) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        Text(
                            text = if (webDavConfig.lastBackupEpochMs > 0L) {
                                "上次云端备份：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(webDavConfig.lastBackupEpochMs))}\n摘要：${webDavConfig.lastBackupSha256.ifBlank { "暂无" }}"
                            } else "上次云端备份：暂无\n摘要：暂无",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TextButton(
                            text = stringResource(R.string.webdav_save_config),
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        WebDavBackupRepository.saveConfig(context, webDavConfig)
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.webdav_config_saved),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    } catch (throwable: Throwable) {
                                        showFailure(throwable)
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = stringResource(R.string.webdav_test_connection),
                            enabled = !busy && webDavConfig.isConfigured,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        WebDavBackupRepository.saveConfig(context, webDavConfig)
                                        WebDavBackupRepository.testConnection(webDavConfig)
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.webdav_connection_ok),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    } catch (throwable: Throwable) {
                                        showFailure(throwable)
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 16.dp),
            ) {
                SwitchPreference(
                    title = "包含 API Key（默认脱敏）",
                    summary = "开启后上传的云端备份保留 API Key 明文；后台定时自动备份始终脱敏",
                    checked = webdavIncludeApiKeys,
                    enabled = !busy,
                    onCheckedChange = { webdavIncludeApiKeys = it },
                )
                ArrowPreference(
                    title = stringResource(R.string.webdav_upload_backup),
                    summary = stringResource(R.string.webdav_upload_backup_summary),
                    enabled = !busy && webDavConfig.isConfigured,
                    endActions = {
                        if (busy) {
                            InfiniteProgressIndicator(size = 20.dp)
                        }
                    },
                    onClick = { startWebDavUpload(false) },
                )
                if (forceUploadNext) {
                    TextButton(
                        text = "强制上传",
                        enabled = !busy && webDavConfig.isConfigured,
                        onClick = { startWebDavUpload(true) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                ArrowPreference(
                    title = stringResource(R.string.webdav_restore_backup),
                    summary = stringResource(R.string.webdav_restore_backup_summary),
                    enabled = !busy && webDavConfig.isConfigured,
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                WebDavBackupRepository.saveConfig(context, webDavConfig)
                                remoteBackups = WebDavBackupRepository.listBackups(webDavConfig)
                                showWebDavListDialog = true
                            } catch (throwable: Throwable) {
                                showFailure(throwable)
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
            }
        }
    }
}

private fun defaultBackupFileName(): String =
    "Eta-backup-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.eta-backup.json"
