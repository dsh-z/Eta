package io.github.mangi.eta.ui.screens.settings

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.mangi.eta.data.repository.SecretLookupStatus
import io.github.mangi.eta.data.repository.SecretVaultEntry
import io.github.mangi.eta.data.repository.SecretVaultRepository
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Key
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.Security2
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 用户级加密密钥保险箱。
 *
 * 页面只负责索引元数据（别名 / 备注 / 更新时间）与明文的一次性显隐：
 * - 列表默认只显示掩码与长度，点击「显示」才会在 IO 线程解密；
 * - 复制的是工作流占位符 `{{secret:alias}}`，而不是明文；
 * - 密钥存储独立于常规 JSON 备份，也从不进入 AI 上下文；
 * - 只有 HTTP / SHELL 步骤会在运行时注入，MODEL_PROMPT / NOTIFY / DELAY 一律不解析。
 *
 * 导航接线由汇总阶段负责，本文件只暴露 `SecretVaultScreen(onBack)`。
 */
@Composable
internal fun SecretVaultScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    var entries by remember { mutableStateOf(emptyList<SecretVaultEntry>()) }
    var secretLengths by remember { mutableStateOf(emptyMap<String, Int>()) }
    // 索引存在但密文无法解密的别名：列表里常驻警示，避免用户误以为密钥仍然可用。
    var unreadableAliases by remember { mutableStateOf(emptySet<String>()) }
    // 仅保存用户主动点开的值；离开页面或重新加载时立即清空。
    var revealedValues by remember { mutableStateOf(emptyMap<String, String>()) }
    // 系统安全密钥库不可用时为 true：密钥只在本次运行有效，重启即失效。
    var volatileFallback by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var editorVisible by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<SecretVaultEntry?>(null) }
    var deletingEntry by remember { mutableStateOf<SecretVaultEntry?>(null) }

    suspend fun reload() {
        val snapshot = withContext(Dispatchers.IO) {
            val list = SecretVaultRepository.listEntries(context)
            // 索引里已存在的别名：即使密文条目缺失也按「无法解密」归因，而不是当作长度 0。
            val statuses = list.associate { entry ->
                entry.alias to SecretVaultRepository.lookupSecret(
                    context = context,
                    alias = entry.alias,
                    indexKnown = true,
                )
            }
            val lengths = statuses.mapValues { (_, status) ->
                (status as? SecretLookupStatus.Found)?.value?.length ?: 0
            }
            val unreadable = statuses.filterValues { it is SecretLookupStatus.Unreadable }.keys
            VaultSnapshot(
                entries = list,
                lengths = lengths,
                unreadableAliases = unreadable,
                volatileFallback = SecretVaultRepository.isUsingVolatileFallback(),
            )
        }
        entries = snapshot.entries
        secretLengths = snapshot.lengths
        unreadableAliases = snapshot.unreadableAliases
        volatileFallback = snapshot.volatileFallback
        revealedValues = emptyMap()
    }

    LaunchedEffect(Unit) {
        reload()
        loaded = true
    }

    val startCreate: () -> Unit = {
        editingEntry = null
        editorVisible = true
    }

    val toggleReveal: (SecretVaultEntry) -> Unit = { entry ->
        if (revealedValues.containsKey(entry.alias)) {
            revealedValues = revealedValues - entry.alias
        } else {
            scope.launch {
                val status = withContext(Dispatchers.IO) {
                    runCatching {
                        SecretVaultRepository.lookupSecret(
                            context = context,
                            alias = entry.alias,
                            indexKnown = true,
                        )
                    }.getOrNull()
                }
                when (status) {
                    is SecretLookupStatus.Found ->
                        revealedValues = revealedValues + (entry.alias to status.value)
                    else -> {
                        // 解密失败：明确告知「密钥已失效或无法解密」，并给出可执行的补救路径。
                        if (status is SecretLookupStatus.Unreadable || status == null) {
                            unreadableAliases = unreadableAliases + entry.alias
                        }
                        Toast.makeText(
                            context,
                            "无法显示「${entry.alias}」：密钥已失效或无法解密，请删除后重新保存",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    val copyPlaceholder: (SecretVaultEntry) -> Unit = { entry ->
        val placeholder = "{{secret:${entry.alias}}}"
        scope.launch {
            try {
                clipboard.setClipEntry(
                    ClipEntry(ClipData.newPlainText("secret placeholder", placeholder)),
                )
            } catch (_: Throwable) {
                // 剪贴板偶发不可用时仍然提示占位符，便于用户手动抄写。
            }
            Toast.makeText(context, "已复制占位符：$placeholder", Toast.LENGTH_SHORT).show()
        }
    }

    val saveEntry: suspend (String, String, String) -> String? = { alias, value, note ->
        val isEditing = editingEntry != null
        val failure = withContext(Dispatchers.IO) {
            runCatching {
                val targetValue = if (value.isBlank() && isEditing) {
                    (SecretVaultRepository.lookupSecret(context, alias, indexKnown = true)
                            as? SecretLookupStatus.Found)?.value
                        ?: throw IllegalArgumentException("无法解密现有密钥，请输入新值覆盖")
                } else {
                    value
                }
                SecretVaultRepository.putSecret(context, alias, targetValue, note)
            }.exceptionOrNull()
        }
        if (failure == null) {
            reload()
            Toast.makeText(context, "已保存密钥「$alias」", Toast.LENGTH_SHORT).show()
            null
        } else {
            failure.message?.takeIf { it.isNotBlank() } ?: "保存密钥失败"
        }
    }

    val deleteEntry: (SecretVaultEntry) -> Unit = { entry ->
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { SecretVaultRepository.deleteSecret(context, entry.alias) }
                    .exceptionOrNull()
            }
            deletingEntry = null
            if (failure == null) {
                reload()
                Toast.makeText(context, "已删除密钥「${entry.alias}」", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    context,
                    "删除失败：${failure.message?.takeIf { it.isNotBlank() } ?: "未知错误"}",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    ScaffoldPage(
        title = "密钥保险箱",
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = "新增密钥",
                onClick = startCreate,
            )
        },
    ) {
        item(key = "secret_vault_info") {
            SecretVaultInfoCard(isVolatileFallback = volatileFallback)
        }
        if (!loaded) {
            item(key = "secret_vault_loading") {
                Text(
                    text = "正在读取加密索引…",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        } else if (entries.isEmpty()) {
            item(key = "secret_vault_empty") {
                EmptySecretVaultCard(onCreate = startCreate)
            }
        }
        entries.forEach { entry ->
            item(key = entry.alias) {
                SecretEntryCard(
                    entry = entry,
                    revealedValue = revealedValues[entry.alias],
                    secretLength = secretLengths[entry.alias],
                    unreadable = entry.alias in unreadableAliases,
                    onToggleReveal = { toggleReveal(entry) },
                    onCopyPlaceholder = { copyPlaceholder(entry) },
                    onEdit = {
                        editingEntry = entry
                        editorVisible = true
                    },
                    onDelete = { deletingEntry = entry },
                )
            }
        }
        item(key = "secret_vault_footer") {
            Text(
                text = "别名只用于模板占位符，建议使用 api_token、db.password 这类可读名称；" +
                    "删除后引用它的 HTTP / SHELL 步骤会因缺少别名直接失败。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(top = 4.dp, bottom = 16.dp),
            )
        }
    }

    if (editorVisible) {
        SecretEntryEditorDialog(
            initial = editingEntry,
            existingAliases = entries.map { it.alias }.toSet(),
            onDismiss = {
                editorVisible = false
                editingEntry = null
            },
            onSave = saveEntry,
        )
    }

    deletingEntry?.let { entry ->
        SecretDeleteDialog(
            entry = entry,
            onDismiss = { deletingEntry = null },
            onConfirm = { deleteEntry(entry) },
        )
    }
}

@Composable
private fun SecretVaultInfoCard(isVolatileFallback: Boolean) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        if (isVolatileFallback) {
            DshTagBadge(text = "未使用系统安全密钥库", color = DshPalette.red())
            Spacer(Modifier.height(8.dp))
            Text(
                text = "当前设备不支持系统安全密钥库（AndroidKeyStore），保险箱已降级为进程内随机密钥：",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = DshPalette.red(),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "本次保存的密钥仅对当前运行有效，重启 App 或系统回收进程后将全部失效，" +
                    "届时必须删除并重新保存。",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = DshPalette.red(),
            )
            Spacer(Modifier.height(10.dp))
        }
        Text(
            text = "本机加密保险箱",
            style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "密钥只保存在本机加密存储中，不写入常规 JSON 备份，也不会进入 AI 上下文或模型提示词。",
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "仅 HTTP / SHELL 步骤在运行时会解析 {{secret:alias}}；" +
                "MODEL_PROMPT / NOTIFY / DELAY 一律保持字面量。步骤输出、异常与最终结果中的明文会自动替换为 ***。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        InfoBadges()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoBadges() {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DshTagBadge(
            text = "不进入常规备份",
            color = DshPalette.blue(),
            icon = MiuixIcons.Symbol.Security2,
        )
        DshTagBadge(
            text = "不进入 AI 上下文",
            color = DshPalette.purple(),
            icon = MiuixIcons.Symbol.Lock,
        )
        DshTagBadge(
            text = "运行时自动脱敏",
            color = DshPalette.green(),
            icon = MiuixIcons.Symbol.Key,
        )
    }
}

@Composable
private fun EmptySecretVaultCard(onCreate: () -> Unit) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(16.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Key),
            contentDescription = null,
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "保险箱还是空的",
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "先添加一个密钥，例如 api_token，然后在 HTTP 或 SHELL 步骤里写 " +
                "{{secret:api_token}}。模板中的其余占位符仍按 {{input}} / {{prev}} / {{stepN}} 渲染。",
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(12.dp))
        DshTagBadge(
            text = "新增密钥",
            color = MiuixTheme.colorScheme.primary,
            icon = MiuixIcons.Symbol.Add,
            onClick = onCreate,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SecretEntryCard(
    entry: SecretVaultEntry,
    revealedValue: String?,
    secretLength: Int?,
    unreadable: Boolean,
    onToggleReveal: () -> Unit,
    onCopyPlaceholder: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = entry.alias,
                    style = MiuixTheme.textStyles.body1.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "更新于 ${formatVaultTimestamp(entry.updatedAt)}",
                    fontSize = 11.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DshTagBadge(
                text = if (revealedValue == null) "显示" else "隐藏",
                color = MiuixTheme.colorScheme.primary,
                icon = if (revealedValue == null) MiuixIcons.Symbol.Show else MiuixIcons.Symbol.Hide,
                onClick = onToggleReveal,
            )
        }
        if (entry.note.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            Text(
                text = entry.note,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                .clickable { onToggleReveal() }
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "当前值",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = revealedValue ?: "••••••••",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    revealedValue != null -> "明文仅本次显示，离开页面后自动隐藏"
                    unreadable -> "无法解密：密钥已失效或无法解密，请删除后重新保存"
                    else -> "已加密 · ${secretLength?.let { "$it 个字符" } ?: "长度未知"}"
                },
                fontSize = 11.sp,
                color = if (unreadable && revealedValue == null) {
                    DshPalette.red()
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshTagBadge(
                text = "复制占位符",
                color = DshPalette.blue(),
                icon = MiuixIcons.Symbol.Copy,
                onClick = onCopyPlaceholder,
            )
            DshTagBadge(
                text = "编辑",
                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                icon = MiuixIcons.Symbol.Edit,
                onClick = onEdit,
            )
            DshTagBadge(
                text = "删除",
                color = DshPalette.red(),
                icon = MiuixIcons.Symbol.Delete,
                onClick = onDelete,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "模板引用：{{secret:${entry.alias}}}",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SecretDeleteDialog(
    entry: SecretVaultEntry,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        DshSurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
        ) {
            Text(
                text = "删除密钥？",
                style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "「${entry.alias}」将从本机加密存储中移除，且无法恢复；" +
                    "引用 {{secret:${entry.alias}}} 的 HTTP / SHELL 步骤会因缺少别名而直接失败。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshTagBadge(
                    text = "取消",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(8.dp))
                DshTagBadge(text = "删除", color = DshPalette.red(), onClick = onConfirm)
            }
        }
    }
}

@Composable
private fun SecretEntryEditorDialog(
    initial: SecretVaultEntry?,
    existingAliases: Set<String>,
    onDismiss: () -> Unit,
    onSave: suspend (alias: String, value: String, note: String) -> String?,
) {
    val scope = rememberCoroutineScope()
    val editing = initial != null
    var alias by remember(initial?.alias) { mutableStateOf(initial?.alias.orEmpty()) }
    var value by remember(initial?.alias) { mutableStateOf("") }
    var note by remember(initial?.alias) { mutableStateOf(initial?.note.orEmpty()) }
    var validationMessage by remember(initial?.alias) { mutableStateOf<String?>(null) }
    var saving by remember(initial?.alias) { mutableStateOf(false) }
    var valueVisible by remember(initial?.alias) { mutableStateOf(false) }

    val aliasState = rememberDraftTextFieldState(alias) { alias = it }
    val valueState = rememberDraftTextFieldState(value) { value = it }
    val noteState = rememberDraftTextFieldState(note) { note = it }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (editing) "编辑密钥" else "新增密钥",
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "别名用于模板占位符，不会进入 AI 上下文；值只会以密文落盘。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                TextField(
                    state = aliasState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "别名（字母/数字/_ . -，最长 48）",
                    enabled = !editing && !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                SecureTextField(
                    state = valueState,
                    label = if (editing) "新密钥值（留空则保留原值）" else "密钥值",
                    enabled = !saving,
                    visible = valueVisible,
                    modifier = Modifier.fillMaxWidth(),
                )
                DshTagBadge(
                    text = if (valueVisible) "隐藏输入" else "显示输入",
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    onClick = { if (!saving) valueVisible = !valueVisible },
                )
                TextField(
                    state = noteState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "备注（可选）",
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                validationMessage?.let { message ->
                    Text(
                        text = message,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = DshPalette.red(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DshTagBadge(
                        text = "取消",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        onClick = { if (!saving) onDismiss() },
                    )
                    Spacer(Modifier.width(8.dp))
                    DshTagBadge(
                        text = if (saving) "保存中…" else "保存",
                        color = MiuixTheme.colorScheme.primary,
                        onClick = {
                            if (!saving) {
                                val normalizedAlias = alias.trim()
                                val localError = when {
                                    !SECRET_ALIAS_PATTERN.matches(normalizedAlias) ->
                                        "别名仅允许 1-48 位字母、数字、下划线、点和连字符"
                                    !editing && normalizedAlias in existingAliases ->
                                        "别名已存在；如需更新，请点击原有密钥的「编辑」"
                                    !editing && value.isBlank() -> "请输入密钥值"
                                    else -> null
                                }
                                if (localError != null) {
                                    validationMessage = localError
                                } else {
                                    scope.launch {
                                        saving = true
                                        val error = onSave(normalizedAlias, value, note.trim())
                                        saving = false
                                        validationMessage = error
                                        if (error == null) onDismiss()
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** 一次 IO 线程读取的全部页面状态，避免逐条目回主线程刷新。 */
private data class VaultSnapshot(
    val entries: List<SecretVaultEntry>,
    val lengths: Map<String, Int>,
    val unreadableAliases: Set<String>,
    val volatileFallback: Boolean,
)

private val SECRET_ALIAS_PATTERN = Regex("[A-Za-z0-9_.-]{1,48}")

private fun formatVaultTimestamp(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
