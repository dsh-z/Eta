package io.github.mangi.eta.ui.screens.terminal

import android.content.Context
import android.text.format.Formatter
import androidx.annotation.StringRes
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentInstaller
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentState
import io.github.mangi.eta.agent.terminal.linux.AlpineInstallProgress
import io.github.mangi.eta.agent.terminal.linux.AlpineInstallResult
import io.github.mangi.eta.agent.terminal.linux.AlpineInstallStage
import io.github.mangi.eta.agent.terminal.linux.ApkAnalysisInstallProgress
import io.github.mangi.eta.agent.terminal.linux.ApkAnalysisInstallResult
import io.github.mangi.eta.agent.terminal.linux.ApkAnalysisInstallStage
import io.github.mangi.eta.agent.terminal.linux.DebianEnvironmentInstaller
import io.github.mangi.eta.agent.terminal.linux.DebianEnvironmentState
import io.github.mangi.eta.agent.terminal.linux.DebianInstallProgress
import io.github.mangi.eta.agent.terminal.linux.DebianInstallResult
import io.github.mangi.eta.agent.terminal.linux.DebianInstallStage
import io.github.mangi.eta.agent.terminal.linux.LinuxApkAnalysisInstaller
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfile
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfileInstaller
import io.github.mangi.eta.agent.terminal.linux.LinuxPackageProfiles
import io.github.mangi.eta.agent.terminal.linux.PackageProfileInstallProgress
import io.github.mangi.eta.agent.terminal.linux.PackageProfileInstallResult
import io.github.mangi.eta.agent.terminal.linux.PackageProfileInstallStage
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.linux.LinuxSnapshotManager
import io.github.mangi.eta.agent.terminal.linux.RootlessLinuxInstaller
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import io.github.mangi.eta.ui.app.TerminalSessionHost
import io.github.mangi.eta.ui.app.launchForegroundExecution
import io.github.mangi.eta.ui.state.rememberDeviceCapabilities
import io.github.mangi.eta.ui.app.rememberExecutionNotificationRequest
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.navigation.AppRoute
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference

private enum class InstallTarget {
    BASE,
    TOOLS,
    APK_ANALYSIS,
    PYTHON,
    NODE,
    SSH,
}

private data class PackageProfileUi(
    val target: InstallTarget,
    val profile: LinuxPackageProfile,
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
    @param:StringRes val readyRes: Int,
    @param:StringRes val debianSummaryRes: Int = summaryRes,
    @param:StringRes val debianReadyRes: Int = readyRes,
)

private val packageProfileUis = listOf(
    PackageProfileUi(
        target = InstallTarget.PYTHON,
        profile = LinuxPackageProfiles.PYTHON,
        titleRes = R.string.linux_python_tools,
        summaryRes = R.string.linux_python_tools_summary,
        readyRes = R.string.linux_python_tools_ready,
        debianSummaryRes = R.string.linux_python_tools_summary_debian,
        debianReadyRes = R.string.linux_python_tools_ready_debian,
    ),
    PackageProfileUi(
        target = InstallTarget.NODE,
        profile = LinuxPackageProfiles.NODE,
        titleRes = R.string.linux_node_tools,
        summaryRes = R.string.linux_node_tools_summary,
        readyRes = R.string.linux_node_tools_ready,
    ),
    PackageProfileUi(
        target = InstallTarget.SSH,
        profile = LinuxPackageProfiles.SSH,
        titleRes = R.string.linux_ssh_tools,
        summaryRes = R.string.linux_ssh_tools_summary,
        readyRes = R.string.linux_ssh_tools_ready,
    ),
)

@Composable
internal fun LinuxEnvironmentScreen(
    context: Context,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
) {
    val appContext = context.applicationContext
    val capabilities = rememberDeviceCapabilities()
    val requestExecutionNotifications = rememberExecutionNotificationRequest()
    val coroutineScope = rememberCoroutineScope()
    val selectionFlow = remember(appContext) {
        LinuxEnvironmentSettingsRepository.selectedFlow(appContext)
    }
    val selectedDistribution by selectionFlow.collectAsStateWithLifecycle(initialValue = LinuxEnvironmentSettingsRepository.current(appContext),
    )
    val backendFlow = remember(appContext, selectedDistribution, capabilities.root.isGranted) {
        LinuxEnvironmentSettingsRepository.backendFlow(appContext, selectedDistribution)
    }
    val backend by backendFlow.collectAsStateWithLifecycle(initialValue = LinuxEnvironmentSettingsRepository.backend(appContext, selectedDistribution),
    )
    val dnsFlow = remember { LinuxEnvironmentSettingsRepository.customDnsFlow() }
    val customDns by dnsFlow.collectAsStateWithLifecycle(LinuxEnvironmentSettingsRepository.customDns())
    val customMirror = key(selectedDistribution) {
        val mirrorFlow = remember { LinuxEnvironmentSettingsRepository.customMirrorFlow(selectedDistribution) }
        mirrorFlow.collectAsStateWithLifecycle(LinuxEnvironmentSettingsRepository.customMirror(selectedDistribution)).value
    }

    var savingNetworkSettings by remember { mutableStateOf(false) }
    fun saveNetworkSettings(save: suspend () -> Unit) {
        if (savingNetworkSettings) return
        val distribution = selectedDistribution
        val targetBackend = backend
        savingNetworkSettings = true
        coroutineScope.launch {
            try {
                save()
                withContext(Dispatchers.IO) {
                    val rootfs = LinuxEnvironmentPaths.rootfsDir(appContext, distribution, targetBackend)
                    RootlessLinuxInstaller.syncNetworkConfigToRootfs(rootfs, distribution)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(appContext, R.string.linux_network_update_failed, Toast.LENGTH_LONG).show()
            } finally {
                savingNetworkSettings = false
            }
        }
    }

    val requiresRoot = backend == LinuxExecutionBackend.CHROOT && !capabilities.root.isGranted
    val installer = remember(appContext, backend) { AlpineEnvironmentInstaller(appContext) }
    val debianInstaller = remember(appContext, backend) { DebianEnvironmentInstaller(appContext) }
    val apkAnalysisInstaller = remember(appContext, selectedDistribution, backend) {
        LinuxApkAnalysisInstaller(appContext, selectedDistribution)
    }
    val profileInstallers = remember(appContext, selectedDistribution, backend) {
        packageProfileUis.associate { profileUi ->
            profileUi.target to LinuxPackageProfileInstaller(
                context = appContext,
                distribution = selectedDistribution,
                profile = profileUi.profile,
            )
        }
    }
    var status by remember(installer) { mutableStateOf(installer.status()) }
    var debianStatus by remember(debianInstaller) { mutableStateOf(debianInstaller.status()) }
    var busyTarget by remember { mutableStateOf<InstallTarget?>(null) }
    var snapshotBusy by remember { mutableStateOf(false) }
    var activeInstallJob by remember { mutableStateOf<Job?>(null) }
    var cancelRequested by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<AlpineInstallProgress?>(null) }
    var debianProgress by remember { mutableStateOf<DebianInstallProgress?>(null) }
    var profileProgressSummary by remember { mutableStateOf<String?>(null) }
    var resultMessage by remember { mutableStateOf<String?>(null) }
    var resultDetailLog by remember { mutableStateOf<String?>(null) }
    var profileReady by remember(selectedDistribution, backend) {
        mutableStateOf(packageProfileUis.associate { it.target to profileInstallers.getValue(it.target).isReady() })
    }
    var apkAnalysisReady by remember(selectedDistribution, backend) {
        mutableStateOf(apkAnalysisInstaller.isReady())
    }
    var apkAnalysisProgress by remember { mutableStateOf<ApkAnalysisInstallProgress?>(null) }
    val downloadRateTracker = remember { DownloadRateTracker() }
    var downloadMetrics by remember { mutableStateOf<DownloadTransferMetrics?>(null) }
    var trackedStage by remember { mutableStateOf<Any?>(null) }
    fun trackDownload(stage: Any, downloaded: Long, total: Long) {
        if (stage != trackedStage || total <= 0L) {
            downloadRateTracker.reset()
            trackedStage = stage
            downloadMetrics = null
        }
        downloadMetrics = downloadRateTracker.update(downloaded, total)
    }
    val selectedBaseReady = when (selectedDistribution) {
        LinuxDistribution.ALPINE -> status.state != AlpineEnvironmentState.NOT_INSTALLED
        LinuxDistribution.DEBIAN -> debianStatus.state != DebianEnvironmentState.NOT_INSTALLED
    }
    val selectedToolsReady = when (selectedDistribution) {
        LinuxDistribution.ALPINE -> status.state == AlpineEnvironmentState.READY
        LinuxDistribution.DEBIAN -> debianStatus.state == DebianEnvironmentState.READY
    }

    fun runSnapshot(@StringRes success: Int, @StringRes failure: Int, operation: suspend () -> Unit) {
        snapshotBusy = true
        coroutineScope.launch {
            try {
                val message = try {
                    withContext(Dispatchers.IO, block = { operation() })
                    success
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failure
                }
                status = installer.status()
                debianStatus = debianInstaller.status()
                profileReady = profileInstallers.mapValues { it.value.isReady() }
                apkAnalysisReady = apkAnalysisInstaller.isReady()
                Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
            } finally {
                snapshotBusy = false
            }
        }
    }

    val exportSnapshot = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        if (uri != null && busyTarget == null && !snapshotBusy && selectedBaseReady) {
            val rootfs = LinuxEnvironmentPaths.rootfsDir(appContext, selectedDistribution, backend)
            runSnapshot(R.string.linux_snapshot_export_success, R.string.linux_snapshot_export_failure) {
                val stream = appContext.contentResolver.openOutputStream(uri) ?: throw IOException()
                stream.use { LinuxSnapshotManager.exportSnapshot(rootfs, it).getOrThrow() }
            }
        }
    }
    fun canRestoreSnapshot(): Boolean {
        val host = TerminalSessionHost.get(appContext)
        val terminal = host.terminal.uiState.value
        if (host.console.uiState.value.sessions.any { !it.exited } ||
            terminal.sessions.any { it.alive || it.running } ||
            terminal.daemonTasks.any { it.running }
        ) {
            Toast.makeText(appContext, R.string.linux_snapshot_restore_terminal_active, Toast.LENGTH_LONG).show()
            return false
        }
        return true
    }

    val restoreSnapshot = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && busyTarget == null && !snapshotBusy && canRestoreSnapshot()) {
            val environment = LinuxEnvironmentPaths.environmentDir(appContext, selectedDistribution, backend)
            runSnapshot(R.string.linux_snapshot_restore_success, R.string.linux_snapshot_restore_failure) {
                val stream = appContext.contentResolver.openInputStream(uri) ?: throw IOException()
                stream.use { LinuxSnapshotManager.restoreSnapshot(environment, it).getOrThrow() }
            }
        }
    }

    fun launchInstallation(block: suspend () -> Unit) {
        val operation: suspend () -> Unit = {
            try {
                block()
            } catch (e: CancellationException) {
                // 任务已取消：清理必须在 NonCancellable 中执行，否则会立刻被中断而留下残留。
                withContext(Dispatchers.IO + NonCancellable) {
                    runCatching { cleanupLinuxInstallArtifacts(appContext.filesDir, appContext.cacheDir) }
                }
                withContext(NonCancellable) {
                    downloadRateTracker.reset()
                    downloadMetrics = null
                    progress = null
                    debianProgress = null
                    profileProgressSummary = null
                    apkAnalysisProgress = null
                    // 取消属于用户预期操作，提示为已取消而不是异常报错。
                    resultMessage = appContext.getString(R.string.linux_installation_cancelled)
                    resultDetailLog = null
                }
                throw e
            } catch (e: Throwable) {
                val feedback = e.toUiFeedback(appContext)
                resultMessage = feedback.message
                resultDetailLog = feedback.detailLog
            } finally {
                progress = null
                debianProgress = null
                profileProgressSummary = null
                apkAnalysisProgress = null
                busyTarget = null
                downloadRateTracker.reset()
                trackedStage = null
                downloadMetrics = null
                activeInstallJob = null
                cancelRequested = false
            }
        }
        downloadRateTracker.reset()
        trackedStage = null
        downloadMetrics = null
        resultMessage = null
        resultDetailLog = null
        if (backend == LinuxExecutionBackend.PROOT) {
            requestExecutionNotifications()
            activeInstallJob = coroutineScope.launchForegroundExecution(
                context = appContext,
                onUnavailable = {
                    busyTarget = null
                    activeInstallJob = null
                    cancelRequested = false
                    resultMessage = context.getString(R.string.capability_background_failed)
                },
                block = operation,
            )
        } else {
            activeInstallJob = coroutineScope.launch { operation() }
        }
    }

    fun installBase() {
        if (busyTarget != null || snapshotBusy || requiresRoot) return
        busyTarget = InstallTarget.BASE
        resultMessage = null
        resultDetailLog = null
        launchInstallation {
            val feedback = when (selectedDistribution) {
                LinuxDistribution.ALPINE -> installer.installBase { update ->
                    withContext(Dispatchers.Main.immediate) { trackDownload(update.stage, update.downloadedBytes, update.totalBytes); progress = update }
                }.toFeedback(context)
                LinuxDistribution.DEBIAN -> debianInstaller.installBase { update ->
                    withContext(Dispatchers.Main.immediate) { trackDownload(update.stage, update.downloadedBytes, update.totalBytes); debianProgress = update }
                }.toFeedback(context)
            }
            resultMessage = feedback.message
            resultDetailLog = feedback.detailLog
            status = installer.status()
            debianStatus = debianInstaller.status()
            progress = null
            debianProgress = null
            busyTarget = null
        }
    }

    fun installTools() {
        if (busyTarget != null || snapshotBusy || requiresRoot) return
        busyTarget = InstallTarget.TOOLS
        resultMessage = null
        resultDetailLog = null
        launchInstallation {
            val feedback = when (selectedDistribution) {
                LinuxDistribution.ALPINE -> installer.installTools { update ->
                    withContext(Dispatchers.Main.immediate) { trackDownload(update.stage, update.downloadedBytes, update.totalBytes); progress = update }
                }.toFeedback(context)
                LinuxDistribution.DEBIAN -> debianInstaller.installTools { update ->
                    withContext(Dispatchers.Main.immediate) { trackDownload(update.stage, update.downloadedBytes, update.totalBytes); debianProgress = update }
                }.toFeedback(context)
            }
            resultMessage = feedback.message
            resultDetailLog = feedback.detailLog
            status = installer.status()
            debianStatus = debianInstaller.status()
            profileReady = packageProfileUis.associate {
                it.target to profileInstallers.getValue(it.target).isReady()
            }
            apkAnalysisReady = apkAnalysisInstaller.isReady()
            progress = null
            debianProgress = null
            busyTarget = null
        }
    }

    ScaffoldPage(
        title = stringResource(R.string.ui_linux_tool_environment_314d22),
        onBack = onBack,
    ) {
        item(key = "status-card") {
            val version = when (selectedDistribution) {
                LinuxDistribution.ALPINE -> status.version
                LinuxDistribution.DEBIAN -> debianStatus.version
            }
            val activeProgress = when (busyTarget) {
                InstallTarget.BASE, InstallTarget.TOOLS -> when (selectedDistribution) {
                    LinuxDistribution.ALPINE -> progress?.summary(context, downloadMetrics)
                    LinuxDistribution.DEBIAN -> debianProgress?.summary(context, downloadMetrics)
                }
                InstallTarget.APK_ANALYSIS -> apkAnalysisProgress?.summary(context, downloadMetrics)
                else -> profileProgressSummary
            }
            LinuxEnvironmentStatusCard(
                title = listOfNotNull(selectedDistribution.displayName(), version?.takeIf { it.isNotBlank() })
                    .joinToString(" "),
                mode = backend.displayName(),
                summary = when {
                    requiresRoot -> stringResource(R.string.capability_linux_root_lost)
                    busyTarget != null -> activeProgress ?: stringResource(R.string.linux_installing)
                    selectedToolsReady -> stringResource(R.string.linux_environment_tools_ready)
                    selectedBaseReady -> stringResource(R.string.linux_environment_base_ready)
                    else -> stringResource(R.string.linux_not_installed) + "\n" + stringResource(
                        when {
                            backend == LinuxExecutionBackend.PROOT -> R.string.capability_linux_proot_requirements
                            selectedDistribution == LinuxDistribution.ALPINE -> R.string.linux_requirements
                            else -> R.string.linux_debian_requirements
                        },
                    )
                },
                busy = busyTarget != null,
                message = resultMessage,
                errorDetail = resultDetailLog,
                actionText = when {
                    requiresRoot -> stringResource(R.string.capability_enhancements)
                    selectedToolsReady -> null
                    busyTarget != null -> stringResource(R.string.linux_installing)
                    selectedBaseReady -> stringResource(R.string.linux_install_base_tools)
                    else -> stringResource(R.string.linux_install_base)
                },
                actionEnabled = busyTarget == null && !snapshotBusy,
                onAction = {
                    if (requiresRoot) onNavigate(AppRoute.SystemEnhance)
                    else if (selectedBaseReady) installTools() else installBase()
                },
                cancelText = stringResource(R.string.linux_cancel_installation),
                onCancel = {
                    if (busyTarget != null && !cancelRequested) {
                        cancelRequested = true
                        activeInstallJob?.cancel()
                    }
                },
            )
        }
        item(key = "configuration-title") {
            SmallTitle(stringResource(R.string.linux_environment_configuration))
        }
        item(key = "configuration-card") {
            LinuxEnvironmentConfiguration(
                distribution = selectedDistribution,
                backend = backend,
                rootGranted = capabilities.root.isGranted,
                enabled = busyTarget == null && !savingNetworkSettings,
                customDns = customDns,
                customMirror = customMirror,
                onSaveDns = { raw ->
                    saveNetworkSettings { LinuxEnvironmentSettingsRepository.setCustomDns(raw) }
                },
                onSaveMirror = { raw ->
                    val distribution = selectedDistribution
                    saveNetworkSettings { LinuxEnvironmentSettingsRepository.setCustomMirror(distribution, raw) }
                },
                onDistributionSelected = { distribution ->
                    if (busyTarget == null && !snapshotBusy && distribution != selectedDistribution) {
                        resultMessage = null
                        resultDetailLog = null
                        coroutineScope.launch { LinuxEnvironmentSettingsRepository.select(distribution) }
                    }
                },
                onBackendSelected = { selectedBackend ->
                    if (busyTarget == null && !snapshotBusy && selectedBackend != backend &&
                        (selectedBackend == LinuxExecutionBackend.PROOT || capabilities.root.isGranted)
                    ) {
                        resultMessage = null
                        resultDetailLog = null
                        coroutineScope.launch {
                            LinuxEnvironmentSettingsRepository.selectBackend(selectedDistribution, selectedBackend)
                        }
                    }
                },
            )
        }
        item(key = "files-title") {
            SmallTitle(stringResource(R.string.linux_environment_files))
        }
        item(key = "files-card") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                ArrowPreference(
                    title = stringResource(R.string.capability_workspace),
                    summary = stringResource(R.string.capability_workspace_summary),
                    onClick = { onNavigate(AppRoute.Workspace) },
                )
                ArrowPreference(
                    title = stringResource(R.string.linux_snapshot_export),
                    enabled = selectedBaseReady && busyTarget == null && !snapshotBusy,
                    onClick = { exportSnapshot.launch("eta-${selectedDistribution.wireName}-snapshot.tar.gz") },
                )
                ArrowPreference(
                    title = stringResource(R.string.linux_snapshot_restore),
                    enabled = busyTarget == null && !snapshotBusy,
                    onClick = {
                        if (canRestoreSnapshot()) {
                            restoreSnapshot.launch(arrayOf("application/gzip", "application/x-gzip", "*/*"))
                        }
                    },
                )
                if (selectedBaseReady) {
                    ArrowPreference(
                        title = stringResource(R.string.shared_folders_entry_title),
                        summary = stringResource(R.string.linux_environment_shared_folders_summary),
                        onClick = { onNavigate(AppRoute.SharedFolders) },
                    )
                    ArrowPreference(
                        title = stringResource(R.string.linux_files_entry_title),
                        summary = stringResource(R.string.linux_files_entry_summary),
                        onClick = { onNavigate(AppRoute.LinuxFiles(selectedDistribution.wireName)) },
                    )
                }
            }
        }

        if (selectedToolsReady) {
            item(key = "optional-tools-title") {
                SmallTitle(stringResource(R.string.ui_optional_tools_3097d6), modifier = Modifier.animateItem())
            }
            item(key = "optional-tools-card") {
                Card(
                    modifier = Modifier
                        .animateItem()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    packageProfileUis.forEach { profileUi ->
                        val ready = profileReady[profileUi.target] == true
                        val summaryRes = if (selectedDistribution == LinuxDistribution.DEBIAN) {
                            profileUi.debianSummaryRes
                        } else {
                            profileUi.summaryRes
                        }
                        val readyRes = if (selectedDistribution == LinuxDistribution.DEBIAN) {
                            profileUi.debianReadyRes
                        } else {
                            profileUi.readyRes
                        }
                        val rowTitle = stringResource(profileUi.titleRes)
                        val rowSummary = if (busyTarget == profileUi.target) {
                            profileProgressSummary ?: stringResource(summaryRes)
                        } else if (ready) {
                            stringResource(readyRes)
                        } else {
                            stringResource(summaryRes)
                        }
                        val primaryText = when {
                            ready -> stringResource(R.string.linux_installed)
                            busyTarget == profileUi.target -> stringResource(R.string.linux_installing)
                            else -> stringResource(R.string.linux_install)
                        }
                        val primaryEnabled = !requiresRoot && busyTarget == null && !snapshotBusy && !ready
                        val onPrimaryClick: () -> Unit = {
                            if (busyTarget == null && !snapshotBusy && !ready) {
                                busyTarget = profileUi.target
                                resultMessage = null
                                resultDetailLog = null
                                val profileTitle = context.getString(profileUi.titleRes)
                                launchInstallation {
                                    val profileInstaller = profileInstallers.getValue(profileUi.target)
                                    val result = profileInstaller.install { update ->
                                        withContext(Dispatchers.Main.immediate) {
                                            trackDownload(update.stage, update.downloadedBytes, update.totalBytes)
                                            profileProgressSummary = update.summary(context, profileTitle, downloadMetrics)
                                        }
                                    }
                                    profileReady = profileReady +
                                        (profileUi.target to profileInstaller.isReady())
                                    profileProgressSummary = null
                                    busyTarget = null
                                    val feedback = result.toFeedback(context, profileTitle)
                                    resultMessage = feedback.message
                                    resultDetailLog = feedback.detailLog
                                }
                            }
                        }
                        BasicComponent(
                            title = rowTitle,
                            summary = rowSummary,
                            endActions = {
                                TextButton(
                                    text = primaryText,
                                    enabled = primaryEnabled,
                                    minWidth = 0.dp,
                                    minHeight = 32.dp,
                                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    onClick = onPrimaryClick,
                                )
                            },
                        )
                    }

                    val apkSummary = apkAnalysisProgress?.summary(context, downloadMetrics) ?: if (apkAnalysisReady) {
                        context.getString(R.string.linux_apk_tools_ready)
                    } else {
                        context.getString(R.string.linux_apk_tools_summary)
                    }
                    val apkButtonText = when {
                        apkAnalysisReady -> context.getString(R.string.linux_installed)
                        busyTarget == InstallTarget.APK_ANALYSIS -> context.getString(R.string.linux_installing)
                        else -> context.getString(R.string.linux_install)
                    }
                    val apkEnabled = busyTarget == null && !snapshotBusy && !requiresRoot && !apkAnalysisReady
                    val onApkInstall: () -> Unit = {
                        if (busyTarget == null && !snapshotBusy && !apkAnalysisReady) {
                            busyTarget = InstallTarget.APK_ANALYSIS
                            resultMessage = null
                            resultDetailLog = null
                            launchInstallation {
                                val result = apkAnalysisInstaller.install { update ->
                                    withContext(Dispatchers.Main.immediate) {
                                        trackDownload(update.stage, update.downloadedBytes, update.totalBytes)
                                        apkAnalysisProgress = update
                                    }
                                }
                                apkAnalysisReady = apkAnalysisInstaller.isReady()
                                apkAnalysisProgress = null
                                busyTarget = null
                                val feedback = result.toFeedback(context)
                                resultMessage = feedback.message
                                resultDetailLog = feedback.detailLog
                            }
                        }
                    }
                    BasicComponent(
                        title = stringResource(R.string.ui_apk_analysis_95ad17),
                        summary = apkSummary,
                        endActions = {
                            TextButton(
                                text = apkButtonText,
                                enabled = apkEnabled,
                                minWidth = 0.dp,
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                onClick = onApkInstall,
                            )
                        },
                    )
                }
            }
        }
    }
}

private fun Long.toReadableSize(context: Context): String = Formatter.formatShortFileSize(context, this)

/**
 * 取消安装后清理暂存目录与孤立缓存。
 *
 * 覆盖真实生产布局：
 * - 普通模式 `terminal-user/proot/<distro>/rootfs.installing`（旧版 `terminal/proot/<distro>` 一并兼容）；
 * - Root 模式 `terminal/<distro>/rootfs.installing`；
 * - 历史布局 `linux/rootfs.installing` 与各级 `profiles／*.installing`；
 * - `linux-installer/profiles／*.installing` 暂存与 `.part`/`.download`/`.tmp` 未完成缓存。
 *
 * 只删除 `.installing` 暂存与未完成下载文件；所有真实 `rootfs` 目录（含其内部文件）与
 * 已校验完成的缓存保持原样，删除过程不跟随符号链接，也不触碰 `rootfs.previous` 备份。
 *
 * 符号链接语义（与实现一致）：
 * - 访问 `terminal-user`、`proot`、`terminal`、`linux`、`linux-installer`、`profiles`、
 *   `artifacts` 等路径层级时，任意一级自身是符号链接即整体跳过该路径，不进入、不遍历其目标；
 * - 对确实进入的暂存目录或清理树，树内的符号链接只作为叶子处理：仅删除链接自身（或按守卫跳过），
 *   绝不跟随链接进入其指向的目标目录，也绝不删除链接目标中的内容；
 * - 链接指向的目标内容在任何情况下都不会被本次清理读取或删除。
 */
internal fun cleanupLinuxInstallArtifacts(filesDir: File, cacheDir: File) {
    // 防误删守卫绑定真实生产 rootfs：普通模式（新/旧布局）、Root 模式与历史 linux 布局。
    val guard = RootfsGuard(linuxRootfsDirs(filesDir))

    fun deleteStaging(target: File) {
        if (guard.isProtected(target)) return
        deleteTreeWithoutFollowingLinks(target, guard::isProtected)
    }

    // 只清理 .installing 暂存；rootfs 与 rootfs.previous（唯一可恢复的旧环境）绝不触碰。
    // 逐级下钻前先做符号链接检查，避免链接把清理引到 rootfs 或用户目录。
    for (segments in linuxEnvironmentParentSegments()) {
        val parent = filesDir.resolveWithoutFollowingLinks(*segments.toTypedArray()) ?: continue
        deleteStaging(File(parent, STAGING_DIRECTORY_NAME))
        parent.resolveWithoutFollowingLinks("profiles")?.listFiles()?.forEach { child ->
            if (child.name.endsWith(STAGING_SUFFIX)) deleteStaging(child)
        }
    }

    val installerCacheDir = cacheDir.resolveWithoutFollowingLinks("linux-installer")
    installerCacheDir?.resolveWithoutFollowingLinks("profiles")?.listFiles()?.forEach { child ->
        when {
            child.name.endsWith(STAGING_SUFFIX) -> deleteStaging(child)
            child.isRegularFileSafely() && child.name.isIncompleteCacheName() ->
                runCatching { child.delete() }
            else -> Unit
        }
    }

    val artifactDir = installerCacheDir?.resolveWithoutFollowingLinks("artifacts")
    artifactDir?.listFiles()?.forEach { child ->
        if (child.isRegularFileSafely() && child.name.isIncompleteCacheName()) runCatching { child.delete() }
    }
    // 临时文件清完且目录已空才移除空壳；仍有已校验缓存时保留目录。
    if (artifactDir != null && artifactDir.isDirectory && artifactDir.listFiles().isNullOrEmpty()) {
        runCatching { artifactDir.delete() }
    }
    val safeCacheDir = cacheDir.takeUnless { it.isSymlink() }
    safeCacheDir?.listFiles()?.forEach { child ->
        if (child.isRegularFileSafely() && child.name.isIncompleteCacheName()) runCatching { child.delete() }
    }
}

private const val STAGING_DIRECTORY_NAME = "rootfs.installing"
private const val STAGING_SUFFIX = ".installing"

/** 各发行版真实环境目录：普通模式优先 `terminal-user/proot`，并兼容旧版 `terminal/proot` 与 Root 模式。 */
private fun linuxEnvironmentParentSegments(): List<List<String>> = buildList {
    LinuxDistribution.entries.forEach { distribution ->
        val name = distribution.wireName
        add(listOf("terminal-user", "proot", name))
        add(listOf("terminal", "proot", name))
        add(listOf("terminal", name))
    }
    // 历史布局，仅作兼容。
    add(listOf("linux"))
}

private fun linuxEnvironmentParents(filesDir: File): List<File> =
    linuxEnvironmentParentSegments().map { segments ->
        segments.fold(filesDir) { dir, segment -> File(dir, segment) }
    }

/**
 * 枚举需要保护的真实 rootfs 目录：已知发行版路径，外加 `proot` 下任意发行版目录中的
 * `rootfs`，避免将来新增发行版时守卫漏掉。
 */
private fun linuxRootfsDirs(filesDir: File): List<File> = buildList {
    linuxEnvironmentParents(filesDir).forEach { parent -> add(File(parent, "rootfs")) }
    listOf("terminal-user/proot", "terminal/proot").forEach { prootRoot ->
        val segments = prootRoot.split('/')
        filesDir.resolveWithoutFollowingLinks(*segments.toTypedArray())?.listFiles()?.forEach { distroDir ->
            if (!distroDir.isSymlink() && distroDir.isDirectory) add(File(distroDir, "rootfs"))
        }
    }
}

/**
 * 就绪 rootfs 目录的防误删守卫。
 *
 * 只登记词法归一（[lexicalPath]：`toAbsolutePath().normalize()`）后的绝对路径，待删路径也用
 * 同一方式归一后做前缀比较。因此判定过程**纯词法**：不解析符号链接、不调用 `canonicalPath`、
 * 不触发任何文件系统 IO，链接的解析与“不进入链接目标”完全由调用方
 * [deleteTreeWithoutFollowingLinks] 负责。守卫只回答“给定路径词法上是否落在受保护 rootfs 内”，
 * 与 [isProtected] 的实现一一对应。
 */
private class RootfsGuard(rootfsDirs: List<File>) {
    private val roots: List<Path> = rootfsDirs.mapNotNull(::lexicalPath).distinct()

    fun isProtected(target: File): Boolean {
        val path = lexicalPath(target) ?: return true
        return roots.any { root -> path.startsWith(root) }
    }
}

private fun lexicalPath(file: File): Path? =
    runCatching { file.toPath().toAbsolutePath().normalize() }.getOrNull()

/** 自身即为符号链接（不解析目标）；检查失败时按链接处理，宁可跳过也不跟随。 */
private fun File.isSymlink(): Boolean = runCatching { Files.isSymbolicLink(toPath()) }.getOrDefault(true)

/** 仅在自身不是符号链接时才认为它是普通文件，避免通过链接删除或读取链接目标。 */
private fun File.isRegularFileSafely(): Boolean = !isSymlink() && isFile

/**
 * 逐级拼接并下钻目录：任意一级（含起点 `this`）是符号链接或不存在时返回 null，
 * 调用方据此跳过，绝不跟随链接进入其目标。
 */
private fun File.resolveWithoutFollowingLinks(vararg segments: String): File? {
    var current = this
    if (current.isSymlink()) return null
    segments.forEach { segment ->
        current = File(current, segment)
        if (current.isSymlink()) return null
        if (!current.isDirectory) return null
    }
    return current
}

/**
 * 删除目录树时不跟随符号链接：不进入链接指向的目标目录，也绝不删除链接目标中的内容。
 *
 * 遍历使用 [LinkOption.NOFOLLOW_LINKS] 语义（未开启 `FOLLOW_LINKS`），因此树内链接只会作为
 * 叶子文件被访问，处理方式仅为删除链接自身（或按 [isProtected] 跳过），不会穿透到其目标。
 */
private fun deleteTreeWithoutFollowingLinks(target: File, isProtected: (File) -> Boolean) {
    val root = target.toPath()
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
        runCatching { Files.deleteIfExists(root) }
        return
    }
    runCatching {
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                    when {
                        isProtected(dir.toFile()) -> FileVisitResult.SKIP_SUBTREE
                        // 未开启 FOLLOW_LINKS 时链接不会被当作目录遍历；这里显式兜底，
                        // 即便未来属性判定异常也绝不进入链接目标。
                        attrs.isSymbolicLink -> FileVisitResult.SKIP_SUBTREE
                        else -> FileVisitResult.CONTINUE
                    }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    // 符号链接作为叶子文件访问，只删除链接自身（deleteIfExists 不解析链接），
                    // 绝不跟随进入其目标目录，与 LinuxEnvironmentCleanupTest 的语义一致。
                    if (!isProtected(file.toFile())) runCatching { Files.deleteIfExists(file) }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                    FileVisitResult.CONTINUE

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (!isProtected(dir.toFile())) runCatching { Files.deleteIfExists(dir) }
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
}

private fun String.isIncompleteCacheName(): Boolean =
    endsWith(".part", ignoreCase = true) ||
        endsWith(".tmp", ignoreCase = true) ||
        endsWith(".download", ignoreCase = true)

private fun AlpineInstallProgress.summary(context: Context, metrics: DownloadTransferMetrics? = null): String {
    val stageName = stage.displayName(context)
    if (stage != AlpineInstallStage.DOWNLOADING || totalBytes <= 0L) {
        return stageName
    }
    val percent = (downloadedBytes * 100L / totalBytes).coerceIn(0L, 100L)
    val base = context.getString(R.string.linux_progress_percent, stageName, percent)
    return metrics?.let { context.getString(R.string.linux_progress_with_rate, base, formatTransferRate(it.bytesPerSec), formatEta(it.etaSeconds)) } ?: base
}

private fun DebianInstallProgress.summary(context: Context, metrics: DownloadTransferMetrics? = null): String {
    val stageName = stage.displayName(context)
    if (stage != DebianInstallStage.DOWNLOADING || totalBytes <= 0L) return stageName
    val percent = (downloadedBytes * 100L / totalBytes).coerceIn(0L, 100L)
    val base = context.getString(R.string.linux_progress_percent, stageName, percent)
    return metrics?.let { context.getString(R.string.linux_progress_with_rate, base, formatTransferRate(it.bytesPerSec), formatEta(it.etaSeconds)) } ?: base
}

private fun PackageProfileInstallProgress.summary(context: Context, profileTitle: String, metrics: DownloadTransferMetrics? = null): String =
    when (stage) {
        PackageProfileInstallStage.CHECKING -> context.getString(R.string.linux_profile_stage_checking)
        PackageProfileInstallStage.DOWNLOADING -> if (totalBytes > 0L) {
            val base = context.getString(
                R.string.linux_profile_stage_downloading_percent,
                profileTitle,
                (downloadedBytes * 100L / totalBytes).coerceIn(0L, 100L),
            )
            metrics?.let { context.getString(R.string.linux_progress_with_rate, base, formatTransferRate(it.bytesPerSec), formatEta(it.etaSeconds)) } ?: base
        } else {
            context.getString(R.string.linux_profile_stage_downloading, profileTitle)
        }
        PackageProfileInstallStage.INSTALLING ->
            context.getString(R.string.linux_profile_stage_installing, profileTitle)
        PackageProfileInstallStage.COMPLETE -> context.getString(R.string.linux_profile_stage_complete)
    }

private fun ApkAnalysisInstallProgress.summary(context: Context, metrics: DownloadTransferMetrics? = null): String {
    val stageName = stage.displayName(context)
    if (stage != ApkAnalysisInstallStage.DOWNLOADING || totalBytes <= 0L) {
        return stageName
    }
    val percent = (downloadedBytes * 100L / totalBytes).coerceIn(0L, 100L)
    val name = when (artifactName) {
        "jadx" -> "JADX"
        "apktool" -> "Apktool"
        "smali" -> "smali"
        "baksmali" -> "baksmali"
        else -> context.getString(R.string.linux_tool)
    }
    val base = context.getString(R.string.linux_tool_progress_percent, stageName, name, percent)
    return metrics?.let { context.getString(R.string.linux_progress_with_rate, base, formatTransferRate(it.bytesPerSec), formatEta(it.etaSeconds)) } ?: base
}

internal data class DownloadTransferMetrics(val bytesPerSec: Double, val etaSeconds: Long)

internal class DownloadRateTracker(private val nowMsProvider: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    private var lastBytes = 0L
    private var lastTime = 0L
    private var smoothedRate: Double? = null
    private var metrics: DownloadTransferMetrics? = null
    fun reset() { lastBytes = 0L; lastTime = 0L; smoothedRate = null; metrics = null }
    fun update(downloadedBytes: Long, totalBytes: Long): DownloadTransferMetrics? {
        if (totalBytes <= 0L || downloadedBytes <= 0L || downloadedBytes >= totalBytes) { reset(); return null }
        val now = nowMsProvider()
        if (lastTime == 0L) { lastTime = now; lastBytes = downloadedBytes; return null }
        val elapsed = now - lastTime
        if (elapsed >= 300L) {
            val delta = downloadedBytes - lastBytes
            if (delta > 0L) {
                val sample = delta * 1000.0 / elapsed
                smoothedRate = smoothedRate?.let { it * 0.7 + sample * 0.3 } ?: sample
                val eta = ((totalBytes - downloadedBytes) / (smoothedRate ?: sample)).toLong().coerceAtLeast(1L)
                metrics = DownloadTransferMetrics(smoothedRate!!, eta)
                lastBytes = downloadedBytes
                lastTime = now
            }
        }
        return metrics
    }
}

internal fun formatTransferRate(bytesPerSec: Double): String {
    val divisor = if (bytesPerSec >= 1024.0 * 1024.0) 1024.0 * 1024.0 else 1024.0
    val unit = if (divisor > 1024.0) "MB/s" else "KB/s"
    return String.format(Locale.US, "%.1f %s", bytesPerSec / divisor, unit)
}

internal fun formatEta(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
}

private data class InstallUiFeedback(val message: String, val detailLog: String? = null)

/** 把安装过程中抛出的异常转成简洁的用户可见反馈。 */
private fun Throwable.toUiFeedback(context: Context): InstallUiFeedback {
    val detail = message?.trim()?.take(600)?.takeIf { it.isNotEmpty() } ?: javaClass.simpleName
    return InstallUiFeedback(
        message = context.getString(R.string.provider_error, detail),
        detailLog = detail,
    )
}

private fun AlpineInstallResult.toFeedback(context: Context): InstallUiFeedback = when (this) {
    AlpineInstallResult.AlreadyReady -> InstallUiFeedback(context.getString(R.string.linux_already_ready))
    is AlpineInstallResult.BaseInstalled -> InstallUiFeedback(context.getString(R.string.linux_base_install_complete, version))
    is AlpineInstallResult.ToolsInstalled -> InstallUiFeedback(context.getString(R.string.linux_install_complete, version))
    AlpineInstallResult.BaseNotInstalled -> InstallUiFeedback(context.getString(R.string.linux_base_required))
    is AlpineInstallResult.UnsupportedAbi -> InstallUiFeedback(context.getString(R.string.linux_unsupported_abi, abi))
    AlpineInstallResult.RootUnavailable -> InstallUiFeedback(context.getString(R.string.linux_root_unavailable))
    AlpineInstallResult.BusyBoxUnavailable -> InstallUiFeedback(context.getString(R.string.linux_busybox_unavailable))
    AlpineInstallResult.EnvironmentUnavailable -> InstallUiFeedback(context.getString(R.string.linux_environment_unavailable))
    is AlpineInstallResult.Failed -> failedFeedback(context, message ?: context.getString(R.string.linux_stage_failed, stage.displayName(context)), exitCode, detailLog)
}

private fun failedFeedback(context: Context, message: String, exitCode: Int?, detailLog: String?) = InstallUiFeedback(
    message = if (exitCode == null) message else "$message · ${context.getString(R.string.linux_install_exit_code, exitCode)}",
    detailLog = detailLog,
)

private fun DebianInstallResult.toFeedback(context: Context): InstallUiFeedback = when (this) {
    DebianInstallResult.AlreadyReady -> InstallUiFeedback(context.getString(R.string.linux_debian_already_ready))
    is DebianInstallResult.BaseInstalled -> InstallUiFeedback(context.getString(R.string.linux_debian_base_install_complete, version))
    is DebianInstallResult.ToolsInstalled -> InstallUiFeedback(context.getString(R.string.linux_debian_install_complete, version))
    DebianInstallResult.BaseNotInstalled -> InstallUiFeedback(context.getString(R.string.linux_base_required))
    is DebianInstallResult.UnsupportedAbi -> InstallUiFeedback(context.getString(R.string.linux_unsupported_abi, abi))
    DebianInstallResult.RootUnavailable -> InstallUiFeedback(context.getString(R.string.linux_root_unavailable))
    DebianInstallResult.BusyBoxUnavailable -> InstallUiFeedback(context.getString(R.string.linux_busybox_unavailable))
    DebianInstallResult.EnvironmentUnavailable -> InstallUiFeedback(context.getString(R.string.linux_environment_unavailable))
    is DebianInstallResult.Failed -> failedFeedback(context, message ?: context.getString(R.string.linux_stage_failed, stage.displayName(context)), exitCode, detailLog)
}

private fun PackageProfileInstallResult.toFeedback(
    context: Context,
    profileTitle: String,
): InstallUiFeedback = when (this) {
    PackageProfileInstallResult.AlreadyReady ->
        InstallUiFeedback(context.getString(R.string.linux_profile_already_ready, profileTitle))
    PackageProfileInstallResult.EnvironmentNotReady -> InstallUiFeedback(context.getString(R.string.linux_base_required))
    is PackageProfileInstallResult.DependencyMissing -> {
        val dependencyTitle = packageProfileUis
            .firstOrNull { it.profile.id == profileId }
            ?.let { context.getString(it.titleRes) }
            ?: profileId
        InstallUiFeedback(context.getString(R.string.linux_profile_dependency_missing, dependencyTitle))
    }
    PackageProfileInstallResult.Installed ->
        InstallUiFeedback(context.getString(R.string.linux_profile_installed, profileTitle))
    is PackageProfileInstallResult.Failed -> failedFeedback(context, message ?: context.getString(
        R.string.linux_profile_stage_failed,
        PackageProfileInstallProgress(stage).summary(context, profileTitle),
    ), exitCode, detailLog)
}

private fun ApkAnalysisInstallResult.toFeedback(context: Context): InstallUiFeedback = when (this) {
    ApkAnalysisInstallResult.AlreadyReady -> InstallUiFeedback(context.getString(R.string.linux_apk_analysis_ready))
    ApkAnalysisInstallResult.EnvironmentNotReady -> InstallUiFeedback(context.getString(R.string.linux_base_required))
    is ApkAnalysisInstallResult.InsufficientSpace ->
        InstallUiFeedback(
            context.getString(
                R.string.linux_insufficient_space,
                requiredBytes.toReadableSize(context),
                availableBytes.toReadableSize(context),
            ),
        )
    ApkAnalysisInstallResult.Installed -> InstallUiFeedback(context.getString(R.string.linux_apk_analysis_installed))
    is ApkAnalysisInstallResult.Failed -> failedFeedback(context, message ?: context.getString(R.string.linux_apk_stage_failed, stage.displayName(context)), exitCode, detailLog)
}

private fun AlpineInstallStage.displayName(context: Context): String = context.getString(
    when (this) {
        AlpineInstallStage.CHECKING -> R.string.linux_stage_checking
        AlpineInstallStage.DOWNLOADING -> R.string.linux_stage_downloading
        AlpineInstallStage.EXTRACTING -> R.string.linux_stage_extracting
        AlpineInstallStage.INSTALLING_TOOLS -> R.string.linux_stage_installing_tools
        AlpineInstallStage.COMPLETE -> R.string.linux_stage_complete
    },
)

private fun DebianInstallStage.displayName(context: Context): String = context.getString(
    when (this) {
        DebianInstallStage.CHECKING -> R.string.linux_stage_checking
        DebianInstallStage.DOWNLOADING -> R.string.linux_stage_downloading
        DebianInstallStage.EXTRACTING -> R.string.linux_stage_extracting
        DebianInstallStage.INSTALLING_TOOLS -> R.string.linux_stage_installing_tools
        DebianInstallStage.COMPLETE -> R.string.linux_stage_complete
    },
)

private fun ApkAnalysisInstallStage.displayName(context: Context): String = context.getString(
    when (this) {
        ApkAnalysisInstallStage.CHECKING -> R.string.linux_apk_stage_checking
        ApkAnalysisInstallStage.DOWNLOADING -> R.string.linux_apk_stage_downloading
        ApkAnalysisInstallStage.PREPARING -> R.string.linux_apk_stage_preparing
        ApkAnalysisInstallStage.INSTALLING_JAVA -> R.string.linux_apk_stage_installing_java
        ApkAnalysisInstallStage.ACTIVATING -> R.string.linux_apk_stage_activating
        ApkAnalysisInstallStage.VERIFYING -> R.string.linux_apk_stage_verifying
        ApkAnalysisInstallStage.COMPLETE -> R.string.linux_apk_stage_complete
    },
)
