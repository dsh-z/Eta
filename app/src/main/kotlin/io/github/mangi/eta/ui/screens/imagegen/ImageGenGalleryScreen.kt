package io.github.mangi.eta.ui.screens.imagegen

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.imagegen.GeneratedImageRecord
import io.github.mangi.eta.agent.imagegen.GeneratedImageStore
import io.github.mangi.eta.data.model.ImageGenBackend
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.chat.rememberChatImageBitmap
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Favorites
import top.yukonga.miuix.kmp.icon.symbol.FavoritesFill
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun ImageGenGalleryScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val previewer = LocalChatImagePreviewer.current
    var records by remember { mutableStateOf<List<GeneratedImageRecord>>(emptyList()) }
    var totalBytes by remember { mutableStateOf(0L) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<GeneratedImageRecord?>(null) }
    var retainedDelete by remember { mutableStateOf<GeneratedImageRecord?>(null) }
    if (pendingDelete != null) retainedDelete = pendingDelete
    var favoriteOnly by remember { mutableStateOf(false) }
    var backendFilter by remember { mutableStateOf<String?>(null) }
    var promptPreview by remember { mutableStateOf<GeneratedImageRecord?>(null) }
    var retainedPromptPreview by remember { mutableStateOf<GeneratedImageRecord?>(null) }
    if (promptPreview != null) retainedPromptPreview = promptPreview
    val itemBounds = remember { mutableStateMapOf<Int, Rect>() }

    fun reload() {
        scope.launch {
            val (list, bytes) = withContext(Dispatchers.IO) {
                GeneratedImageStore.listRecords(context) to GeneratedImageStore.totalStorageBytes(context)
            }
            records = list
            totalBytes = bytes
        }
    }

    LaunchedEffect(Unit) { reload() }

    val deleteSingle: (GeneratedImageRecord) -> Unit = { rec ->
        scope.launch {
            val ok = withContext(Dispatchers.IO) { GeneratedImageStore.deleteRecord(context, rec.filePath) }
            pendingDelete = null
            reload()
            val msg = resources.getString(
                if (ok) R.string.imagegen_gallery_deleted else R.string.imagegen_gallery_delete_failed,
            )
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    val toggleFavorite: (GeneratedImageRecord) -> Unit = { rec ->
        scope.launch {
            val ok = withContext(Dispatchers.IO) { GeneratedImageStore.toggleFavorite(context, rec.id) }
            reload()
            if (!ok) {
                Toast.makeText(context, "操作失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val copyPrompt: (GeneratedImageRecord) -> Unit = { rec ->
        val prompt = rec.prompt.trim()
        if (prompt.isEmpty()) {
            Toast.makeText(context, resources.getString(R.string.imagegen_gallery_no_prompt), Toast.LENGTH_SHORT).show()
        } else {
            clipboard.setText(AnnotatedString(prompt))
            Toast.makeText(context, "提示词已复制", Toast.LENGTH_SHORT).show()
        }
    }

    val clearAll: () -> Unit = {
        scope.launch {
            val count = withContext(Dispatchers.IO) { GeneratedImageStore.clearAll(context) }
            confirmClearAll = false
            reload()
            val msg = if (count > 0) {
                resources.getQuantityString(R.plurals.imagegen_gallery_cleared, count, count)
            } else {
                resources.getString(R.string.imagegen_gallery_nothing_to_clear)
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    // 顶部筛选 Chip 的后端候选：仅列出图库里真实出现过的后端，避免空筛选项。
    val backendOptions = remember(records) {
        records.map { it.backend.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
    }
    val visibleRecords = remember(records, favoriteOnly, backendFilter) {
        records.filter { rec ->
            (!favoriteOnly || rec.favorite) &&
                (backendFilter == null || rec.backend.trim() == backendFilter)
        }
    }
    val rows = remember(visibleRecords) { visibleRecords.chunked(2) }
    // 预览只走当前可见列表，保证点击第 N 张打开的就是屏幕上的第 N 张（筛选后索引仍连续）。
    val visibleImagePaths = remember(visibleRecords) { visibleRecords.map { it.filePath } }
    // 筛选变化后可见索引会整体平移，清掉旧缩略图矩形，避免全屏预览飞回错位卡片。
    LaunchedEffect(visibleImagePaths) { itemBounds.clear() }
    val openAt: (Int) -> Unit = { idx ->
        previewer?.open(
            images = visibleImagePaths,
            initialIndex = idx,
            groupKey = "image_gen_gallery",
            sourceBoundsProvider = { page -> itemBounds[page] },
            sourceCornerRadius = 14.dp,
        )
    }

    ScaffoldPage(
        title = stringResource(R.string.image_gen_gallery_title),
        onBack = onBack,
        actions = {
            if (records.isNotEmpty()) {
                TopBarActionButton(
                    icon = MiuixIcons.Symbol.Delete,
                    contentDescription = stringResource(R.string.imagegen_gallery_clear_all_desc),
                    onClick = { confirmClearAll = true },
                )
            }
        },
        overlay = {
            val backdrop = currentGlassOverlayBackdrop()
            GlassDialog(
                show = confirmClearAll,
                title = stringResource(R.string.imagegen_gallery_clear_title),
                summary = pluralStringResource(
                    R.plurals.imagegen_gallery_clear_message,
                    records.size,
                    records.size,
                    formatImageStorageSize(totalBytes),
                ),
                backdrop = backdrop,
                onDismissRequest = { confirmClearAll = false },
            ) {
                DialogActions(
                    cancelText = stringResource(R.string.action_cancel),
                    confirmText = stringResource(R.string.imagegen_action_clear),
                    destructive = true,
                    onCancel = { confirmClearAll = false },
                    onConfirm = clearAll,
                )
            }
            val activeDelete = pendingDelete ?: retainedDelete
            GlassDialog(
                show = pendingDelete != null,
                title = stringResource(R.string.imagegen_gallery_delete_title),
                summary = stringResource(R.string.imagegen_gallery_delete_message),
                backdrop = backdrop,
                onDismissRequest = { pendingDelete = null },
                onDismissFinished = { if (pendingDelete == null) retainedDelete = null },
            ) {
                DialogActions(
                    cancelText = stringResource(R.string.action_cancel),
                    confirmText = stringResource(R.string.action_delete),
                    destructive = true,
                    confirmEnabled = activeDelete != null,
                    onCancel = { pendingDelete = null },
                    onConfirm = { activeDelete?.let(deleteSingle) },
                )
            }
            // 图块提示词太长时用弹窗展示全文，并提供「复制提示词」复用入口。
            // 从最新 records 回查一次，保证收藏状态与列表实时一致（弹窗内切换后不会读到旧快照）。
            val activePrompt = (promptPreview ?: retainedPromptPreview)?.let { snapshot ->
                records.firstOrNull { it.id == snapshot.id } ?: snapshot
            }
            GlassDialog(
                show = promptPreview != null,
                title = "提示词",
                backdrop = backdrop,
                onDismissRequest = { promptPreview = null },
                onDismissFinished = { if (promptPreview == null) retainedPromptPreview = null },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = activePrompt?.prompt?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.imagegen_gallery_no_prompt),
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TextButton(
                            text = if (activePrompt?.favorite == true) "取消收藏" else "收藏",
                            onClick = {
                                activePrompt?.let(toggleFavorite)
                                promptPreview = null
                            },
                            enabled = activePrompt != null,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = "复制提示词",
                            onClick = {
                                activePrompt?.let(copyPrompt)
                                promptPreview = null
                            },
                            enabled = activePrompt?.prompt?.isNotBlank() == true,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    TextButton(
                        text = stringResource(R.string.action_close),
                        onClick = { promptPreview = null },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    ) {
        if (records.isEmpty()) {
            item(key = "empty") {
                ListEmptyState(
                    icon = MiuixIcons.Symbol.Image,
                    title = stringResource(R.string.imagegen_gallery_empty_title),
                    summary = stringResource(R.string.imagegen_gallery_empty_summary),
                )
            }
        } else {
            item(key = "gallery_filters") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GalleryFilterChip(
                        label = "仅收藏",
                        selected = favoriteOnly,
                        onClick = { favoriteOnly = !favoriteOnly },
                    )
                    if (backendOptions.isNotEmpty()) {
                        GalleryFilterChip(
                            label = "全部后端",
                            selected = backendFilter == null,
                            onClick = { backendFilter = null },
                        )
                        backendOptions.forEach { backend ->
                            GalleryFilterChip(
                                label = backendLabel(backend),
                                selected = backendFilter == backend,
                                onClick = { backendFilter = if (backendFilter == backend) null else backend },
                            )
                        }
                    }
                }
            }
            item(key = "summary") {
                Text(
                    text = pluralStringResource(
                        R.plurals.imagegen_gallery_header_summary,
                        visibleRecords.size,
                        visibleRecords.size,
                        formatImageStorageSize(totalBytes),
                    ),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (visibleRecords.isEmpty()) {
                item(key = "filtered_empty") {
                    Text(
                        text = "没有匹配当前筛选条件的图片",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 24.dp),
                    )
                }
            } else {
                items(rows.size, key = { idx -> rows[idx].first().id }) { rowIdx ->
                    val rowItems = rows[rowIdx]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowItems.forEachIndexed { colIdx, item ->
                            val globalIdx = rowIdx * 2 + colIdx
                            GalleryImageTile(
                                record = item,
                                index = globalIdx,
                                modifier = Modifier.weight(1f),
                                onBoundsChanged = { itemBounds[globalIdx] = it },
                                onClick = { openAt(globalIdx) },
                                onDelete = { pendingDelete = item },
                                onToggleFavorite = { toggleFavorite(item) },
                                onCopyPrompt = { copyPrompt(item) },
                                onShowPrompt = { promptPreview = item },
                            )
                        }
                        if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryImageTile(
    record: GeneratedImageRecord,
    index: Int,
    modifier: Modifier = Modifier,
    onBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCopyPrompt: () -> Unit,
    onShowPrompt: () -> Unit,
) {
    val previewer = LocalChatImagePreviewer.current
    val bitmap = rememberChatImageBitmap(record.filePath, maxDimensionPx = 560)
    val dateLabel = remember(record.createdAt) {
        SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date(record.createdAt))
    }
    val cardBg = MiuixTheme.colorScheme.surfaceContainerHigh
    val titleColor = MiuixTheme.colorScheme.onSurface
    val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val favoriteColor = Color(0xFFFFC53D)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) onBoundsChanged(coords.boundsInWindow())
                }
                .graphicsLayer {
                    alpha = if (previewer?.isPresenting("image_gen_gallery", index) == true) 0f else 1f
                }
                .clickable(onClick = onClick),
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = record.prompt.ifBlank { stringResource(R.string.imagegen_generated_image_desc) },
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                val deleteImageDesc = stringResource(R.string.imagegen_gallery_delete_image_desc)
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                    contentDescription = deleteImageDesc,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = if (record.favorite) 0.28f else 0.45f))
                    .clickable(onClick = onToggleFavorite),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = rememberSymbolPainter(
                        if (record.favorite) MiuixIcons.Symbol.FavoritesFill else MiuixIcons.Symbol.Favorites,
                    ),
                    contentDescription = "收藏",
                    tint = if (record.favorite) favoriteColor else Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = record.prompt.ifBlank { stringResource(R.string.imagegen_gallery_no_prompt) },
                    fontSize = 12.sp,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onShowPrompt),
                )
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Copy),
                    contentDescription = "复制提示词",
                    tint = summaryColor,
                    modifier = Modifier
                        .size(15.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onCopyPrompt),
                )
            }
            Text(
                text = listOfNotNull(
                    record.model.takeIf { it.isNotBlank() },
                    dateLabel,
                ).joinToString(" · "),
                fontSize = 10.sp,
                color = summaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 图库顶部筛选 Chip：选中态用主色描边+淡底，未选中保持中性色，零额外动效。 */
@Composable
private fun GalleryFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val accent = MiuixTheme.colorScheme.primary
    val shape = RoundedCornerShape(9.dp)
    Text(
        text = label,
        fontSize = 11.sp,
        color = if (selected) accent else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(
                width = 0.7.dp,
                color = if (selected) accent.copy(alpha = 0.55f) else accent.copy(alpha = 0.18f),
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    )
}

/** 后端 wireValue → 展示名；未收录的取值直接回显，避免旧记录被隐藏。 */
@Composable
private fun backendLabel(wireValue: String): String {
    val backend = ImageGenBackend.entries.firstOrNull { it.wireValue == wireValue }
    return backend?.shortName() ?: wireValue
}
