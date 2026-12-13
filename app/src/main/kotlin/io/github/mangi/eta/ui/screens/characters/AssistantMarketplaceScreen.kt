package io.github.mangi.eta.ui.screens.characters

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.agent.roleplay.RoleplayBinding
import io.github.mangi.eta.data.repository.AssistantCatalogEntry
import io.github.mangi.eta.data.repository.AssistantMarketplaceRepository
import io.github.mangi.eta.data.repository.CharacterRepository
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ErrorCorrection
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val AllCategory = "全部"
private val MarketplacePadding = 12.dp

private val MarketplaceCategories = listOf("全部", "编程研发", "写作表达", "翻译语言", "效率分析", "学习面试")

/**
 * 助手市场：内置目录按分类与关键词浏览，支持一键添加到角色库、一键添加并开聊，
 * 以及单助手分享 JSON 的复制、粘贴预览与导入。安装结果就是普通角色卡，复用现有角色详情与对话链路。
 */
@Composable
internal fun AssistantMarketplaceScreen(
    onBack: () -> Unit,
    onStartCharacter: (RoleplayBinding, String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<List<AssistantCatalogEntry>>(emptyList()) }
    var installed by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf(AllCategory) }
    var busyPresetId by remember { mutableStateOf<String?>(null) }
    var showImport by rememberSaveable { mutableStateOf(false) }
    val shareState = remember { TextFieldState() }
    val shareText by remember { derivedStateOf { shareState.text.toString() } }
    val importEntry = remember(shareText) {
        AssistantMarketplaceRepository.decodeAssistantShareJson(shareText)
    }
    val visibleAssistants = remember(catalog, selectedCategory, query) {
        AssistantMarketplaceRepository.filterAssistantCatalog(
            entries = catalog,
            category = selectedCategory.takeUnless { it == AllCategory },
            query = query,
        )
    }

    LaunchedEffect(Unit) {
        try {
            catalog = AssistantMarketplaceRepository.loadCatalog(context)
            installed = AssistantMarketplaceRepository.installedPresetIds(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            loadError = error.message?.takeIf { it.isNotBlank() } ?: "助手目录读取失败，请重试"
        } finally {
            loading = false
        }
    }

    fun install(entry: AssistantCatalogEntry, startChat: Boolean, fromImport: Boolean) {
        if (busyPresetId != null) return
        scope.launch {
            busyPresetId = entry.id
            try {
                val profile = AssistantMarketplaceRepository.installAssistant(context, entry)
                installed = AssistantMarketplaceRepository.installedPresetIds(context)
                if (fromImport) {
                    showImport = false
                    shareState.clearText()
                }
                if (startChat) {
                    val binding = CharacterRepository.binding(profile.id)
                    onStartCharacter(binding, entry.greeting)
                } else {
                    Toast.makeText(context, "已添加「${entry.name}」到角色库", Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(
                    context,
                    "添加失败：${error.message?.takeIf { it.isNotBlank() } ?: "请重试"}",
                    Toast.LENGTH_SHORT,
                ).show()
            } finally {
                busyPresetId = null
            }
        }
    }

    fun copyShareJson(entry: AssistantCatalogEntry) {
        val json = AssistantMarketplaceRepository.encodeAssistantShareJson(entry)
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Eta 助手分享", json))
        Toast.makeText(context, "分享 JSON 已复制，可发送给其他设备导入", Toast.LENGTH_SHORT).show()
    }

    ScaffoldPage(
        title = "助手市场",
        onBack = onBack,
        actions = {
            TextButton(
                text = "导入 JSON",
                enabled = busyPresetId == null,
                onClick = { showImport = true },
                minWidth = 0.dp,
                minHeight = 32.dp,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            )
        },
        overlay = {
            GlassDialog(
                show = showImport,
                backdrop = currentGlassOverlayBackdrop(),
                title = "导入助手 JSON",
                summary = "粘贴助手市场里复制的分享 JSON，确认预览后即可添加为本地角色。",
                onDismissRequest = { if (busyPresetId == null) showImport = false },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassTextField(
                        state = shareState,
                        lineLimits = TextFieldLineLimits.Default,
                        label = "分享 JSON",
                        enabled = busyPresetId == null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp, max = 180.dp),
                    )
                    val preview = importEntry
                    if (preview != null) {
                        Text(
                            text = "${preview.emoji}  ${preview.name}",
                            style = MiuixTheme.textStyles.title4,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${preview.category} · ${preview.tags.joinToString(" / ")}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = preview.description,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (shareText.isNotBlank()) {
                        Text(
                            text = "无法识别为助手分享 JSON，请确认已完整复制。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.error,
                        )
                    }
                    DialogActions(
                        confirmText = if (busyPresetId != null) "安装中…" else "安装到角色库",
                        confirmEnabled = preview != null && busyPresetId == null,
                        onCancel = { if (busyPresetId == null) showImport = false },
                        onConfirm = { preview?.let { install(it, startChat = false, fromImport = true) } },
                    )
                }
            }
        },
    ) {
        item(key = "market-search") {
            SearchBar(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MarketplacePadding)
                    .padding(top = 4.dp, bottom = 12.dp),
                insideMargin = DpSize(0.dp, 0.dp),
                expanded = false,
                onExpandedChange = {},
                inputField = {
                    InputField(
                        query = query,
                        onQueryChange = { query = it },
                        onSearch = { query = it },
                        expanded = false,
                        onExpandedChange = {},
                        label = "搜索助手名称、简介或标签",
                    )
                },
                content = {},
            )
        }
        item(key = "market-categories") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = MarketplacePadding)
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MarketplaceCategories.forEach { category ->
                    ChoiceChip(
                        text = category,
                        selected = selectedCategory == category,
                        onClick = { selectedCategory = category },
                    )
                }
            }
        }
        if (loading) {
            item(key = "market-loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    InfiniteProgressIndicator(size = 28.dp)
                }
            }
        } else if (loadError != null) {
            item(key = "market-error") {
                ListEmptyState(
                    title = "助手目录读取失败",
                    summary = loadError,
                    icon = MiuixIcons.Symbol.ErrorCorrection,
                )
            }
        } else if (catalog.isEmpty()) {
            item(key = "market-empty") {
                ListEmptyState(
                    title = "内置助手目录为空",
                    summary = "请检查应用安装包是否完整，或稍后重试。",
                    icon = MiuixIcons.Symbol.ErrorCorrection,
                )
            }
        } else if (visibleAssistants.isEmpty()) {
            item(key = "market-no-match") {
                ListEmptyState(
                    title = "没有匹配的助手",
                    summary = "换个关键词，或切换到其他分类试试。",
                    icon = MiuixIcons.Symbol.ErrorCorrection,
                )
            }
        } else {
            items(visibleAssistants, key = { "assistant:${it.id}" }) { entry ->
                AssistantMarketCard(
                    entry = entry,
                    installed = installed.containsKey(entry.id),
                    busy = busyPresetId != null,
                    onInstall = { install(entry, startChat = false, fromImport = false) },
                    onStart = { install(entry, startChat = true, fromImport = false) },
                    onCopyShare = { copyShareJson(entry) },
                )
            }
        }
    }
}

@Composable
private fun AssistantMarketCard(
    entry: AssistantCatalogEntry,
    installed: Boolean,
    busy: Boolean,
    onInstall: () -> Unit,
    onStart: () -> Unit,
    onCopyShare: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MarketplacePadding)
            .padding(bottom = 12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = entry.emoji, fontSize = 28.sp)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = entry.name,
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.category,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = entry.description,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (entry.tags.isNotEmpty()) {
                Text(
                    text = entry.tags.joinToString("  ") { "#$it" },
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = if (installed) "已添加" else "添加",
                    enabled = !installed && !busy,
                    onClick = onInstall,
                    minWidth = 0.dp,
                    minHeight = 32.dp,
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                )
                TextButton(
                    text = "立即对话",
                    enabled = !busy,
                    onClick = onStart,
                    minWidth = 0.dp,
                    minHeight = 32.dp,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    text = "复制分享 JSON",
                    enabled = !busy,
                    onClick = onCopyShare,
                    minWidth = 0.dp,
                    minHeight = 32.dp,
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}
