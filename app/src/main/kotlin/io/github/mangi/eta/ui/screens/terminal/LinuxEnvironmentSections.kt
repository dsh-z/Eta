package io.github.mangi.eta.ui.screens.terminal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import android.widget.Toast
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.window.Dialog
import io.github.mangi.eta.agent.terminal.linux.RootlessLinuxInstaller
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import top.yukonga.miuix.kmp.preference.ArrowPreference
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.ui.components.GlassSpinnerPreference
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun LinuxEnvironmentStatusCard(
    title: String,
    mode: String,
    summary: String,
    busy: Boolean,
    message: String?,
    actionText: String?,
    actionEnabled: Boolean,
    onAction: () -> Unit,
    cancelText: String? = null,
    onCancel: (() -> Unit)? = null,
    errorDetail: String? = null,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Card(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .padding(top = 8.dp, bottom = 12.dp),
        insideMargin = PaddingValues(16.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = title, style = MiuixTheme.textStyles.headline1)
                Text(
                    text = mode,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (busy) InfiniteProgressIndicator(size = 20.dp)
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
            }
            message?.let {
                Text(
                    text = it,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            errorDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(text = stringResource(R.string.linux_install_error_detail_title), style = MiuixTheme.textStyles.footnote1)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant),
                    ) {
                        SelectionContainer {
                            Text(
                                text = detail,
                                style = MiuixTheme.textStyles.footnote1,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .heightIn(max = 140.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(10.dp),
                            )
                        }
                    }
                    TextButton(
                        text = stringResource(R.string.linux_copy_error_detail),
                        onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(detail))
                            Toast.makeText(context, context.getString(R.string.linux_error_detail_copied), Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColors(),
                    )
                }
            }
            if (busy && cancelText != null && onCancel != null) {
                TextButton(
                    text = cancelText,
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(),
                )
            }
            actionText?.let {
                TextButton(
                    text = it,
                    enabled = actionEnabled,
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
internal fun LinuxEnvironmentConfiguration(
    distribution: LinuxDistribution,
    backend: LinuxExecutionBackend,
    rootGranted: Boolean,
    enabled: Boolean,
    customDns: String,
    customMirror: String,
    onSaveDns: (String) -> Unit,
    onSaveMirror: (String) -> Unit,
    onDistributionSelected: (LinuxDistribution) -> Unit,
    onBackendSelected: (LinuxExecutionBackend) -> Unit,
) {
    val distributions = LinuxDistribution.entries
    val backends = listOf(LinuxExecutionBackend.PROOT, LinuxExecutionBackend.CHROOT)
    Card(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
    ) {
        GlassSpinnerPreference(
            title = stringResource(R.string.linux_distribution_title),
            items = distributions.map {
                DropdownItem(
                    text = it.displayName(),
                    summary = stringResource(
                        when (it) {
                            LinuxDistribution.ALPINE -> R.string.linux_distribution_alpine_summary
                            LinuxDistribution.DEBIAN -> R.string.linux_distribution_debian_summary
                        },
                    ),
                )
            },
            selectedIndex = distributions.indexOf(distribution),
            enabled = enabled,
            onSelectedIndexChange = { onDistributionSelected(distributions[it]) },
        )
        if (rootGranted || backend == LinuxExecutionBackend.CHROOT) {
            GlassSpinnerPreference(
                title = stringResource(R.string.capability_linux_backend),
                items = backends.map {
                    DropdownItem(
                        text = it.displayName(),
                        summary = stringResource(
                            when (it) {
                                LinuxExecutionBackend.PROOT -> R.string.capability_linux_proot_summary
                                LinuxExecutionBackend.CHROOT -> R.string.capability_linux_chroot_summary
                            },
                        ),
                        enabled = it == LinuxExecutionBackend.PROOT || rootGranted,
                    )
                },
                selectedIndex = backends.indexOf(backend),
                enabled = enabled,
                onSelectedIndexChange = { onBackendSelected(backends[it]) },
            )
        } else {
            BasicComponent(
                title = stringResource(R.string.capability_linux_backend),
                endActions = {
                    Text(
                        text = backend.displayName(),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    )
                },
            )
        }
        LinuxNetworkPreference(
            title = stringResource(R.string.linux_custom_dns),
            value = customDns,
            hint = stringResource(R.string.linux_custom_dns_hint),
            validationError = stringResource(R.string.linux_custom_dns_invalid),
            enabled = enabled,
            isValid = { LinuxEnvironmentSettingsRepository.parseDnsServers(it).isNotEmpty() },
            onSave = onSaveDns,
        )
        key(distribution) {
            val defaultMirror = when (distribution) {
                LinuxDistribution.ALPINE -> RootlessLinuxInstaller.effectiveApkMirrorUrls("").first()
                LinuxDistribution.DEBIAN -> RootlessLinuxInstaller.effectiveAptMirrors("").first().archiveBaseUrl
            }
            LinuxNetworkPreference(
                title = stringResource(R.string.linux_custom_mirror),
                value = customMirror,
                hint = stringResource(
                    R.string.linux_custom_mirror_hint,
                    distribution.displayName(),
                    customMirror.ifBlank { defaultMirror },
                ),
                validationError = stringResource(R.string.linux_custom_mirror_invalid),
                enabled = enabled,
                isValid = { LinuxEnvironmentSettingsRepository.normalizeMirrorUrl(it) != null },
                onSave = onSaveMirror,
            )
        }
    }
}

@Composable
private fun LinuxNetworkPreference(
    title: String,
    value: String,
    hint: String,
    validationError: String,
    enabled: Boolean,
    isValid: (String) -> Boolean,
    onSave: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    val defaultValue = stringResource(R.string.linux_network_default)
    ArrowPreference(
        title = title,
        summary = value.ifBlank { defaultValue },
        enabled = enabled,
        onClick = { editing = true },
    )
    if (editing) {
        val input = rememberTextFieldState(value)
        var invalidValue by remember { mutableStateOf<String?>(null) }
        val textColor = MiuixTheme.colorScheme.onSurface
        Dialog(onDismissRequest = { editing = false }) {
            Card(insideMargin = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text = title, style = MiuixTheme.textStyles.headline1)
                    Text(text = hint, style = MiuixTheme.textStyles.footnote1)
                    BasicTextField(
                        state = input,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MiuixTheme.textStyles.body1.copy(color = textColor),
                        cursorBrush = SolidColor(textColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                    )
                    if (invalidValue == input.text.toString()) {
                        Text(text = validationError, style = MiuixTheme.textStyles.footnote1)
                    }
                    TextButton(
                        text = stringResource(R.string.linux_network_restore_default),
                        enabled = enabled,
                        onClick = {
                            onSave("")
                            editing = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            text = stringResource(R.string.action_cancel),
                            onClick = { editing = false },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = stringResource(R.string.action_save),
                            enabled = enabled,
                            onClick = {
                                val raw = input.text.toString()
                                if (raw.isBlank() || isValid(raw)) {
                                    onSave(raw)
                                    editing = false
                                } else {
                                    invalidValue = raw
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LinuxDistribution.displayName(): String = stringResource(
    when (this) {
        LinuxDistribution.ALPINE -> R.string.linux_distribution_alpine
        LinuxDistribution.DEBIAN -> R.string.linux_distribution_debian
    },
)

@Composable
internal fun LinuxExecutionBackend.displayName(): String = stringResource(
    when (this) {
        LinuxExecutionBackend.PROOT -> R.string.capability_linux_proot
        LinuxExecutionBackend.CHROOT -> R.string.capability_linux_chroot
    },
)
