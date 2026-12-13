package io.github.mangi.eta.ui.components.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.UserMessageUi
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class ExportableMessageItem(
    val id: String,
    val roleLabel: String,
    val isUser: Boolean,
    val isThinking: Boolean,
    val content: String,
    val preview: String,
)

/** 从会话消息列表提取适合导出的问答节点（用户提问、助手回复、可选思维链）。 */
internal fun extractExportableMessages(messages: List<AgentChatMessageUi>): List<ExportableMessageItem> =
    messages.mapNotNull { message ->
        when (message) {
            is UserMessageUi -> if (message.content.isNotBlank()) {
                ExportableMessageItem(
                    id = message.id,
                    roleLabel = "提问",
                    isUser = true,
                    isThinking = false,
                    content = message.content.trim(),
                    preview = message.content.replace(Regex("\\s+"), " ").trim().take(64),
                )
            } else null

            is ThinkingMessageUi -> if (message.content.isNotBlank()) {
                ExportableMessageItem(
                    id = message.id,
                    roleLabel = "深度思考",
                    isUser = false,
                    isThinking = true,
                    content = message.content.trim(),
                    preview = message.content.replace(Regex("\\s+"), " ").trim().take(64),
                )
            } else null

            is AgentMessageUi -> if (message.content.isNotBlank()) {
                ExportableMessageItem(
                    id = message.id,
                    roleLabel = "AI 回复",
                    isUser = false,
                    isThinking = false,
                    content = message.content.trim(),
                    preview = message.content.replace(Regex("\\s+"), " ").trim().take(64),
                )
            } else null

            else -> null
        }
    }

/** 格式化精选消息为可分享的纯净 Markdown 文档（纯函数，可直接单测）。 */
internal fun formatConversationExportMarkdown(
    title: String,
    modelName: String,
    items: List<ExportableMessageItem>,
    includeThinking: Boolean,
    timestampMillis: Long = System.currentTimeMillis(),
): String {
    val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestampMillis))
    val filtered = items.filter { includeThinking || !it.isThinking }
    return buildString {
        appendLine("# ${title.ifBlank { "Eta 对话精选" }}")
        appendLine()
        val modelTag = modelName.ifBlank { "默认模型" }
        appendLine("> 模型：`$modelTag` · 导出时间：$dateStr · 共 ${filtered.size} 条")
        appendLine()
        filtered.forEachIndexed { index, item ->
            when {
                item.isUser -> appendLine("### 🧑 提问")
                item.isThinking -> appendLine("### 💡 深度思考")
                else -> appendLine("### 🤖 AI 回复")
            }
            appendLine()
            if (item.isThinking) {
                item.content.lines().forEach { line -> appendLine("> $line") }
            } else {
                appendLine(item.content)
            }
            if (index != filtered.lastIndex) {
                appendLine()
                appendLine("---")
                appendLine()
            }
        }
    }
}

internal object ConversationLongImageExporter {
    private const val WIDTH_PX = 1080
    private const val MAX_BITMAP_HEIGHT = 14_000
    private const val SHARED_CACHE_DIR = "shared_images"

    fun renderLongImageBitmap(
        title: String,
        modelName: String,
        items: List<ExportableMessageItem>,
        isDark: Boolean,
    ): Bitmap {
        val bgColor = if (isDark) Color.parseColor("#111318") else Color.parseColor("#F5F7FA")
        val cardBg = if (isDark) Color.parseColor("#1B1E25") else Color.WHITE
        val userCardBg = if (isDark) Color.parseColor("#182842") else Color.parseColor("#EEF4FF")
        val thinkCardBg = if (isDark) Color.parseColor("#241F33") else Color.parseColor("#F5F2FF")
        val borderCol = if (isDark) Color.parseColor("#2D323E") else Color.parseColor("#E3E7EF")
        val textCol = if (isDark) Color.parseColor("#E6EAF2") else Color.parseColor("#161922")
        val subTextCol = if (isDark) Color.parseColor("#9BA3B4") else Color.parseColor("#646D80")
        val accentBlue = if (isDark) Color.parseColor("#60A5FA") else Color.parseColor("#2563EB")
        val accentPurple = if (isDark) Color.parseColor("#A78BFA") else Color.parseColor("#7C3AED")

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textCol
            textSize = 42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = subTextCol
            textSize = 26f
        }
        val rolePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentBlue
            textSize = 27f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textCol
            textSize = 31f
        }

        val outerPad = 44
        val cardInnerPad = 32
        val textMaxWidth = WIDTH_PX - outerPad * 2 - cardInnerPad * 2

        val titleLayout = StaticLayout.Builder.obtain(
            title.ifBlank { "Eta 对话精选" }, 0, title.ifBlank { "Eta 对话精选" }.length, titlePaint, WIDTH_PX - outerPad * 2,
        ).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(6f, 1.0f).build()

        val layouts = items.map { item ->
            val clipped = if (item.content.length > 6000) "${item.content.take(6000)}\n...(内容过长已截断)" else item.content
            val bodyLayout = StaticLayout.Builder.obtain(clipped, 0, clipped.length, bodyPaint, textMaxWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(8f, 1.05f)
                .build()
            item to bodyLayout
        }

        val headerHeight = 56 + titleLayout.height + 54
        val footerHeight = 96
        var contentHeight = 0
        val drawnEntries = mutableListOf<Pair<ExportableMessageItem, StaticLayout>>()
        for (pair in layouts) {
            val blockHeight = cardInnerPad * 2 + 44 + pair.second.height + 24
            if (headerHeight + contentHeight + blockHeight + footerHeight > MAX_BITMAP_HEIGHT && drawnEntries.isNotEmpty()) {
                break
            }
            contentHeight += blockHeight
            drawnEntries += pair
        }
        val totalHeight = (headerHeight + contentHeight + footerHeight).coerceAtLeast(360)

        val bitmap = Bitmap.createBitmap(WIDTH_PX, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(bgColor)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = borderCol
        }

        // 顶部强调条
        fillPaint.color = accentBlue
        canvas.drawRoundRect(RectF(outerPad.toFloat(), 32f, (outerPad + 92).toFloat(), 40f), 4f, 4f, fillPaint)

        var y = 56f
        canvas.save()
        canvas.translate(outerPad.toFloat(), y)
        titleLayout.draw(canvas)
        canvas.restore()
        y += titleLayout.height + 16f

        val dateText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val metaText = "${modelName.ifBlank { "默认模型" }}  ·  $dateText  ·  ${drawnEntries.size} 条精选"
        canvas.drawText(metaText, outerPad.toFloat(), y + 24f, metaPaint)
        y += 52f

        drawnEntries.forEach { (item, layout) ->
            val cardHeight = cardInnerPad * 2 + 42 + layout.height
            val rect = RectF(outerPad.toFloat(), y, (WIDTH_PX - outerPad).toFloat(), y + cardHeight)
            fillPaint.color = when {
                item.isUser -> userCardBg
                item.isThinking -> thinkCardBg
                else -> cardBg
            }
            canvas.drawRoundRect(rect, 24f, 24f, fillPaint)
            canvas.drawRoundRect(rect, 24f, 24f, strokePaint)

            rolePaint.color = when {
                item.isUser -> accentBlue
                item.isThinking -> accentPurple
                else -> accentBlue
            }
            val roleHeader = when {
                item.isUser -> "提问"
                item.isThinking -> "深度思考"
                else -> "AI 回复"
            }
            canvas.drawText(roleHeader, (outerPad + cardInnerPad).toFloat(), y + cardInnerPad + 24f, rolePaint)

            canvas.save()
            canvas.translate((outerPad + cardInnerPad).toFloat(), y + cardInnerPad + 46f)
            layout.draw(canvas)
            canvas.restore()

            y += cardHeight + 24f
        }

        // 页脚
        val footerText = "Generated by Eta · ${if (drawnEntries.size < items.size) "部分超长内容已截断 · " else ""}${modelName.ifBlank { "AI" }}"
        canvas.drawText(footerText, outerPad.toFloat(), (totalHeight - 38).toFloat(), metaPaint)
        return bitmap
    }

    fun sharePng(context: Context, bitmap: Bitmap): Result<Unit> = runCatching {
        val appContext = context.applicationContext
        val cacheDir = File(appContext.cacheDir, SHARED_CACHE_DIR).apply { mkdirs() }
        cacheDir.listFiles()?.filter { it.name.startsWith("eta_chat_share_") }?.forEach { it.delete() }
        val file = File(cacheDir, "eta_chat_share_${System.currentTimeMillis()}.png")
        file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        val authority = "${appContext.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(appContext, authority, file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享对话长图").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(chooser)
    }

    fun savePngToGallery(context: Context, bitmap: Bitmap): Result<Unit> = runCatching {
        val appContext = context.applicationContext
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
        val bytes = baos.toByteArray()
        val displayName = "Eta_Share_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}_${UUID.randomUUID().toString().take(4)}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Eta")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = appContext.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("无法写入相册")
        resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("无法打开输出流")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
}

@Composable
internal fun ConversationShareExportDialog(
    visible: Boolean,
    title: String,
    modelName: String,
    messages: List<AgentChatMessageUi>,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allItems = remember(messages) { extractExportableMessages(messages) }
    var includeThinking by remember { mutableStateOf(false) }
    val displayItems = remember(allItems, includeThinking) { allItems.filter { includeThinking || !it.isThinking } }
    var selectedIds by remember(messages) { mutableStateOf(allItems.map { it.id }.toSet()) }
    var busy by remember { mutableStateOf(false) }

    val primary = MiuixTheme.colorScheme.primary
    val onSurface = MiuixTheme.colorScheme.onSurface
    val subtle = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val surface = MiuixTheme.colorScheme.surface
    val cardBg = MiuixTheme.colorScheme.surfaceContainer
    val isDark = surface.red * 0.299f + surface.green * 0.587f + surface.blue * 0.114f < 0.45f

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(18.dp))
                .background(surface)
                .border(0.8.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "精选对话导出 / 分享长图",
                        style = MiuixTheme.textStyles.body1.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                        color = onSurface,
                    )
                    val chosenCount = displayItems.count { it.id in selectedIds }
                    Text(
                        text = "已选 $chosenCount / ${displayItems.size} 条 · 可生成 PNG 长图或 Markdown",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                        color = subtle,
                    )
                }
                SharePillChip(text = "关闭", color = subtle, onClick = onDismiss)
            }

            // 快捷选择条
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SharePillChip(
                    text = "全选",
                    color = primary,
                    selected = displayItems.isNotEmpty() && displayItems.all { it.id in selectedIds },
                    onClick = { selectedIds = allItems.map { it.id }.toSet() },
                )
                SharePillChip(
                    text = "最后一轮",
                    color = primary,
                    onClick = {
                        val lastUserIdx = allItems.indexOfLast { it.isUser }
                        selectedIds = if (lastUserIdx >= 0) {
                            allItems.drop(lastUserIdx).map { it.id }.toSet()
                        } else {
                            allItems.takeLast(2).map { it.id }.toSet()
                        }
                    },
                )
                SharePillChip(
                    text = if (includeThinking) "含思考 ✓" else "含思考",
                    color = primary,
                    selected = includeThinking,
                    onClick = { includeThinking = !includeThinking },
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(displayItems, key = { it.id }) { item ->
                    val chosen = item.id in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (chosen) primary.copy(alpha = 0.10f) else cardBg)
                            .border(
                                width = if (chosen) 1.dp else 0.6.dp,
                                color = if (chosen) primary.copy(alpha = 0.5f) else MiuixTheme.colorScheme.outline.copy(alpha = 0.25f),
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable(role = Role.Checkbox) {
                                selectedIds = if (chosen) selectedIds - item.id else selectedIds + item.id
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(if (chosen) primary else subtle.copy(alpha = 0.22f)),
                        )
                        Text(
                            text = item.roleLabel,
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
                            color = primary,
                            modifier = Modifier.width(48.dp),
                        )
                        Text(
                            text = item.preview,
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp),
                            color = onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            val chosenItems = displayItems.filter { it.id in selectedIds }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ShareActionBtn(
                    text = "复制 MD",
                    enabled = chosenItems.isNotEmpty() && !busy,
                    bg = cardBg,
                    fg = onSurface,
                    modifier = Modifier.weight(1f),
                ) {
                    val md = formatConversationExportMarkdown(title, modelName, chosenItems, includeThinking)
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Eta对话Markdown", md))
                    Toast.makeText(context, "已复制 Markdown (${chosenItems.size} 条)", Toast.LENGTH_SHORT).show()
                }
                ShareActionBtn(
                    text = "存相册",
                    enabled = chosenItems.isNotEmpty() && !busy,
                    bg = cardBg,
                    fg = onSurface,
                    modifier = Modifier.weight(1f),
                ) {
                    busy = true
                    scope.launch {
                        val res = withContext(Dispatchers.Default) {
                            val bmp = ConversationLongImageExporter.renderLongImageBitmap(title, modelName, chosenItems, isDark)
                            try {
                                ConversationLongImageExporter.savePngToGallery(context, bmp)
                            } finally {
                                bmp.recycle()
                            }
                        }
                        busy = false
                        val msg = if (res.isSuccess) "长图已保存到相册 Pictures/Eta" else "保存失败"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
                ShareActionBtn(
                    text = if (busy) "生成中…" else "分享长图",
                    enabled = chosenItems.isNotEmpty() && !busy,
                    bg = primary,
                    fg = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.weight(1.2f),
                ) {
                    busy = true
                    scope.launch {
                        val res = withContext(Dispatchers.Default) {
                            val bmp = ConversationLongImageExporter.renderLongImageBitmap(title, modelName, chosenItems, isDark)
                            try {
                                ConversationLongImageExporter.sharePng(context, bmp)
                            } finally {
                                bmp.recycle()
                            }
                        }
                        busy = false
                        if (res.isFailure) {
                            Toast.makeText(context, "分享失败，请重试", Toast.LENGTH_SHORT).show()
                        } else {
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SharePillChip(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = if (selected) 0.18f else 0.08f))
            .border(0.7.dp, color.copy(alpha = if (selected) 0.55f else 0.25f), RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(text, style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium), color = color)
    }
}

@Composable
private fun ShareActionBtn(
    text: String,
    enabled: Boolean,
    bg: androidx.compose.ui.graphics.Color,
    fg: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.5f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            color = if (enabled) fg else fg.copy(alpha = 0.5f),
            maxLines = 1,
        )
    }
}
