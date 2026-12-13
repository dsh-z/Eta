package io.github.mangi.eta.ui.components.chat

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import io.github.mangi.eta.data.repository.ContextSnippetsRepository
import io.github.mangi.eta.data.repository.LocalRagRepository
import io.github.mangi.eta.data.repository.SlashActionType
import io.github.mangi.eta.data.repository.SlashCommandItem
import io.github.mangi.eta.data.repository.SlashCommandRepository
import io.github.mangi.eta.data.repository.SlashPromptSnippet
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SlashCommandSuggestionOverlay(
    visible: Boolean,
    commands: List<SlashCommandItem>,
    onSelectCommand: (SlashCommandItem) -> Unit,
    onManageSnippets: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible && commands.isNotEmpty(),
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
        modifier = modifier,
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            cornerRadius = 22.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "提示词预设",
                        style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Text(
                        text = "管理预设",
                        style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onManageSnippets)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(commands, key = { it.id }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f),
                                )
                                .clickable(role = Role.Button) { onSelectCommand(item) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = item.title,
                                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.description.isNotBlank()) {
                                    Text(
                                        text = item.description,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (!item.isBuiltIn) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
                                        else MiuixTheme.colorScheme.surfaceContainerHigh,
                                    )
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = item.command,
                                    style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (!item.isBuiltIn) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SlashSnippetManagerDialog(
    show: Boolean,
    backdrop: Backdrop?,
    customSnippets: List<SlashPromptSnippet>,
    onSnippetsChanged: (List<SlashPromptSnippet>) -> Unit,
    onDismiss: () -> Unit,
) {
    val cmdField = rememberTextFieldState("")
    val titleField = rememberTextFieldState("")
    val bodyField = rememberTextFieldState("")
    var aiAutoManage by remember(show) { mutableStateOf(SlashCommandRepository.isAiAutoManageEnabled()) }

    GlassDialog(
        show = show,
        backdrop = backdrop,
        title = "管理提示词预设",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "允许 AI 自动添加预设",
                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "开启后，在对话中让 AI “存成 /xxx 预设”即可自动写入",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = aiAutoManage,
                    onCheckedChange = { enabled ->
                        aiAutoManage = enabled
                        SlashCommandRepository.setAiAutoManageEnabled(enabled)
                    },
                )
            }
            GlassTextField(
                state = cmdField,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "指令名（如 /weekly）",
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = titleField,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "标题（如 周报整理）",
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = bodyField,
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 4),
                label = "提示词内容",
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    text = "添加预设",
                    enabled = cmdField.text.isNotBlank() && bodyField.text.isNotBlank(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        val updated = SlashCommandRepository.saveCustomSnippet(
                            command = cmdField.text.toString(),
                            title = titleField.text.toString(),
                            promptBody = bodyField.text.toString(),
                        )
                        onSnippetsChanged(updated)
                        cmdField.edit { replace(0, length, "") }
                        titleField.edit { replace(0, length, "") }
                        bodyField.edit { replace(0, length, "") }
                    },
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                )
            }

            if (customSnippets.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(customSnippets, key = { it.id }) { snip ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${snip.command} · ${snip.title}",
                                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = snip.promptBody.replace('\n', ' ').trim(),
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "删除",
                                style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
                                color = StatusError,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        onSnippetsChanged(SlashCommandRepository.deleteCustomSnippet(snip.id))
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    text = "完成",
                    onClick = onDismiss,
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
internal fun LocalRagManagerDialog(
    show: Boolean,
    context: Context,
    backdrop: Backdrop?,
    onDismiss: () -> Unit,
    conversationId: String? = null,
) {
    val scope = rememberCoroutineScope()
    val documents by LocalRagRepository.documentsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var statusText by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var pasteMode by remember { mutableStateOf(false) }
    var previewExpanded by remember { mutableStateOf(false) }
    var previews by remember { mutableStateOf(emptyList<io.github.mangi.eta.data.repository.RagMatchPreview>()) }
    val previewQuery = rememberTextFieldState("")
    val pasteTitle = rememberTextFieldState("")
    val pasteBody = rememberTextFieldState("")

    LaunchedEffect(show) {
        if (show) {
            LocalRagRepository.refreshDocuments(context)
            statusText = null
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = LocalRagRepository.importFromUri(context, uri)
            statusText = result.fold(
                onSuccess = { doc -> "已导入「${doc.title}」（${doc.chunkCount} 个检索片段）" to true },
                onFailure = { err -> (err.message ?: "导入失败") to false },
            )
        }
    }

    GlassDialog(
        show = show,
        backdrop = backdrop,
        title = "本地文档知识库 (RAG)",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "启用文档后，发消息时将在本地通过 BM25 自动检索最相关片段注入上下文，省 Token 且完全离线。支持导入 TXT / Markdown / PDF / Word(.docx) 等文档。",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = "导入文件",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        filePicker.launch(
                            arrayOf(
                                "text/*",
                                "application/json",
                                "application/xml",
                                "application/javascript",
                                "application/pdf",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            ),
                        )
                    },
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = if (pasteMode) "收起粘贴" else "粘贴文本",
                    onClick = { pasteMode = !pasteMode },
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f),
                )
            }

            if (pasteMode) {
                GlassTextField(
                    state = pasteTitle,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "文档标题",
                    modifier = Modifier.fillMaxWidth(),
                )
                GlassTextField(
                    state = pasteBody,
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 5),
                    label = "粘贴笔记、规范或资料正文",
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        text = "建立索引",
                        enabled = pasteBody.text.isNotBlank(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            val title = pasteTitle.text.toString().ifBlank { "笔记片段" }
                            val body = pasteBody.text.toString()
                            scope.launch {
                                val res = LocalRagRepository.importTextDocument(context, title, body)
                                statusText = res.fold(
                                    onSuccess = { doc ->
                                        pasteMode = false
                                        pasteTitle.edit { replace(0, length, "") }
                                        pasteBody.edit { replace(0, length, "") }
                                        "已索引「${doc.title}」（${doc.chunkCount} 段）" to true
                                    },
                                    onFailure = { err -> (err.message ?: "索引失败") to false },
                                )
                            }
                        },
                        minHeight = 32.dp,
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }

            statusText?.let { (msg, ok) ->
                Text(
                    text = msg,
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (ok) StatusSuccess else StatusError,
                )
            }

            TextButton(
                text = if (previewExpanded) "收起检索试测" else "检索试测 / 命中预览",
                onClick = { previewExpanded = !previewExpanded },
                minHeight = 32.dp,
                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            )
            if (previewExpanded) {
                GlassTextField(
                    state = previewQuery,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "输入关键词，实时预览命中片段",
                    modifier = Modifier.fillMaxWidth(),
                )
                LaunchedEffect(previewQuery.text.toString(), documents, conversationId) {
                    delay(180)
                    previews = withContext(Dispatchers.IO) {
                        LocalRagRepository.previewMatches(
                            context,
                            previewQuery.text.toString(),
                            conversationId,
                        )
                    }
                }
                previews.forEach { match ->
                    Column(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f))
                            .padding(9.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(match.docTitle, style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold))
                        Text(match.snippet, style = MiuixTheme.textStyles.footnote2, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (match.matchedTerms.isNotEmpty()) Text(
                            "命中词：${match.matchedTerms.joinToString("、")}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = StatusSuccess,
                        )
                    }
                }
            }

            if (documents.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f))
                        .padding(14.dp),
                ) {
                    Text(
                        text = "暂无已导入文档。支持 TXT、Markdown、CSV、JSON、PDF 及 Word(.docx) 文档。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(documents, key = { it.id }) { doc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = doc.title,
                                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${doc.chunkCount} 片段 · ${doc.charCount} 字",
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                Text(
                                    text = when {
                                        !doc.enabled -> "已暂停"
                                        doc.scopedConversationId == null -> "全局"
                                        else -> "仅当前对话"
                                    },
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = if (doc.enabled) StatusSuccess else StatusError,
                                    modifier = Modifier.clickable {
                                        scope.launch {
                                            if (conversationId != null) {
                                                val nextScope = if (doc.scopedConversationId == null) conversationId else null
                                                LocalRagRepository.setDocumentScope(context, doc.id, nextScope)
                                            } else {
                                                statusText = "打开具体对话后可设为仅当前对话生效" to false
                                            }
                                        }
                                    },
                                )
                            }
                            Switch(
                                checked = doc.enabled,
                                onCheckedChange = { checked ->
                                    scope.launch { LocalRagRepository.toggleDocumentEnabled(context, doc.id, checked) }
                                },
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "删除",
                                style = MiuixTheme.textStyles.footnote2,
                                color = StatusError,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        scope.launch { LocalRagRepository.deleteDocument(context, doc.id) }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    text = "关闭",
                    onClick = onDismiss,
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** 按需挂载的轻量上下文片段胶囊（Context Chips）管理弹窗。 */
@Composable
internal fun ContextSnippetsManagerDialog(
    show: Boolean,
    context: Context,
    backdrop: Backdrop?,
    onDismiss: () -> Unit,
) {
    val snippets by ContextSnippetsRepository.snippetsFlow.collectAsStateWithLifecycle()
    val titleField = rememberTextFieldState("")
    val contentField = rememberTextFieldState("")
    LaunchedEffect(show) {
        if (show) ContextSnippetsRepository.ensureLoaded(context)
    }

    GlassDialog(
        show = show,
        backdrop = backdrop,
        title = "按需上下文片段（Context Chips）",
        summary = "开启后才在本轮随对话注入，关闭即零 Token 消耗",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(snippets, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f))
                            .clickable {
                                ContextSnippetsRepository.toggleEnabled(context, item.id, !item.enabled)
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                color = if (item.enabled) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = item.content,
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        if (!item.id.startsWith("builtin_")) {
                            Text(
                                text = "删除",
                                style = MiuixTheme.textStyles.footnote2,
                                color = StatusError,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { ContextSnippetsRepository.deleteSnippet(context, item.id) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Switch(
                            checked = item.enabled,
                            onCheckedChange = { checked ->
                                ContextSnippetsRepository.toggleEnabled(context, item.id, checked)
                            },
                        )
                    }
                }
            }

            GlassTextField(
                state = titleField,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "新片段标题（如：代码审查原则）",
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextField(
                state = contentField,
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 3),
                label = "注入内容（仅开启时发给模型）",
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = "添加并启用",
                    enabled = titleField.text.isNotBlank() && contentField.text.isNotBlank(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        if (ContextSnippetsRepository.addSnippet(context, titleField.text.toString(), contentField.text.toString())) {
                            titleField.edit { replace(0, length, "") }
                            contentField.edit { replace(0, length, "") }
                        }
                    },
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                )
                TextButton(
                    text = "完成",
                    onClick = onDismiss,
                    minHeight = 34.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}
