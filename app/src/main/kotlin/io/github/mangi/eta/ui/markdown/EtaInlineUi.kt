package io.github.mangi.eta.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.data.repository.InlineUiStateRepository
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.StatusWarning
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.dropWhile
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * ` ```eta-ui ` 代码块的点击回传通道。
 *
 * 卡片内的按钮与表单不直接持有聊天状态，只把要发送的文本交给最近的提供者：
 * 聊天消息层提供该回调并复用现有的“建议点击即发送”链路。默认空实现让卡片在
 * 预览、导出等没有发送能力的场景中安全降级为只读展示。
 */
internal val LocalOnInlineUiAction = staticCompositionLocalOf<(String) -> Unit> { {} }

/**
 * 当前消息内联卡片的持久化键前缀（`"${conversationId}:${messageId}"`）。
 *
 * 为 `null` 时（预览、导出等无会话场景）卡片保持纯内存状态；非空时由 [EtaUiCard]
 * 追加基于 spec 内容的稳定哈希后交给 [InlineUiStateRepository] 读写。
 */
internal val LocalInlineUiStorageKeyPrefix = staticCompositionLocalOf<String?> { null }

/** 一份内联界面描述；[blocks] 至少一项，否则解析返回 `null` 回退普通代码块。 */
internal data class EtaUiSpec(
    val title: String?,
    val subtitle: String?,
    val blocks: List<EtaUiBlock>,
)

/** 内联界面支持的 6 种块。 */
internal sealed interface EtaUiBlock {
    data class Metrics(val items: List<MetricItem>) : EtaUiBlock

    data class BarChart(val items: List<BarItem>) : EtaUiBlock

    data class Progress(
        val label: String,
        val value: Float,
        val detail: String?,
    ) : EtaUiBlock

    data class Actions(
        val promptPrefix: String?,
        val buttons: List<ActionButton>,
    ) : EtaUiBlock

    data class Form(
        val submitLabel: String,
        val fields: List<FormField>,
    ) : EtaUiBlock

    data class Checklist(
        val title: String?,
        val submitLabel: String,
        val items: List<ChecklistItem>,
    ) : EtaUiBlock
}

internal data class MetricItem(
    val label: String,
    val value: String,
    val delta: String? = null,
    val tone: String? = null,
)

internal data class BarItem(
    val label: String,
    val value: Float,
    val displayValue: String? = null,
)

internal data class ActionButton(
    val label: String,
    val message: String,
    val primary: Boolean = false,
)

internal data class FormField(
    val key: String,
    val label: String,
    val placeholder: String? = null,
    val options: List<String> = emptyList(),
    /** 预填文本；当它恰好是 [options] 中的某一项时作为默认高亮的单选项。 */
    val defaultValue: String? = null,
)

internal data class ChecklistItem(
    val label: String,
    val checked: Boolean = false,
)

// ── 解析 ────────────────────────────────────────────────────────────────

/**
 * 把模型输出的 JSON 文本解析为 [EtaUiSpec]。
 *
 * 该函数只依赖 `org.json`，可在 JVM 单测中直接调用。任何无法安全渲染的输入都返回
 * `null`：非法 JSON、缺少 `blocks`、`blocks` 为空，或所有块都无法识别。单个损坏的块
 * 会被跳过，其余合法块仍可展示，避免流式输出尾部残缺时整张卡片消失。
 */
internal fun parseEtaUiSpec(rawJson: String): EtaUiSpec? {
    if (rawJson.isBlank()) return null
    val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    val blocksJson = root.optJSONArray("blocks") ?: return null
    if (blocksJson.length() == 0) return null
    val blocks = buildList {
        for (index in 0 until blocksJson.length()) {
            val blockJson = blocksJson.optJSONObject(index) ?: continue
            parseBlock(blockJson)?.let { add(it) }
        }
    }
    if (blocks.isEmpty()) return null
    return EtaUiSpec(
        title = root.optText("title"),
        subtitle = root.optText("subtitle"),
        blocks = blocks,
    )
}

private fun parseBlock(json: JSONObject): EtaUiBlock? {
    val type = json.optText("type", "kind")?.lowercase(Locale.ROOT) ?: return null
    return when (type) {
        "metrics", "metric", "stats" -> parseMetrics(json)
        "bars", "bar", "bar_chart", "bar-chart", "barchart", "chart" -> parseBarChart(json)
        "progress", "progress_bar", "progress-bar" -> parseProgress(json)
        "actions", "buttons", "action" -> parseActions(json)
        "form" -> parseForm(json)
        "checklist", "check_list", "todo" -> parseChecklist(json)
        else -> null
    }
}

private fun parseMetrics(json: JSONObject): EtaUiBlock? {
    val itemsJson = json.optJSONArray("items") ?: return null
    val items = buildList {
        for (index in 0 until itemsJson.length()) {
            val item = itemsJson.optJSONObject(index) ?: continue
            val label = item.optText("label", "name") ?: continue
            val value = item.optText("value") ?: continue
            add(
                MetricItem(
                    label = label,
                    value = value,
                    delta = item.optText("delta"),
                    tone = item.optText("tone"),
                ),
            )
        }
    }
    return items.takeIf { it.isNotEmpty() }?.let { EtaUiBlock.Metrics(it) }
}

private fun parseBarChart(json: JSONObject): EtaUiBlock? {
    val itemsJson = json.optJSONArray("items") ?: return null
    val items = buildList {
        for (index in 0 until itemsJson.length()) {
            val item = itemsJson.optJSONObject(index) ?: continue
            val label = item.optText("label", "name") ?: continue
            val value = item.optDouble("value", Double.NaN)
            if (!value.isFinite()) continue
            add(
                BarItem(
                    label = label,
                    value = value.toFloat(),
                    displayValue = item.optText("displayValue", "display_value", "display"),
                ),
            )
        }
    }
    return items.takeIf { it.isNotEmpty() }?.let { EtaUiBlock.BarChart(it) }
}

private fun parseProgress(json: JSONObject): EtaUiBlock? {
    val label = json.optText("label", "title") ?: return null
    val raw = json.optDouble("value", Double.NaN)
    if (!raw.isFinite()) return null
    // 模型偶尔把进度写成百分数（62），这里统一折算到 0f..1f，越界值钳制。
    val normalized = if (raw > 1.0 && raw <= 100.0) raw / 100.0 else raw
    return EtaUiBlock.Progress(
        label = label,
        value = normalized.toFloat().coerceIn(0f, 1f),
        detail = json.optText("detail"),
    )
}

private fun parseActions(json: JSONObject): EtaUiBlock? {
    val buttonsJson = json.optJSONArray("buttons") ?: return null
    val buttons = buildList {
        for (index in 0 until buttonsJson.length()) {
            val button = buttonsJson.optJSONObject(index) ?: continue
            val label = button.optText("label", "title") ?: continue
            val message = button.optText("message", "prompt", "value") ?: continue
            add(
                ActionButton(
                    label = label,
                    message = message,
                    primary = button.optBoolean("primary", false),
                ),
            )
        }
    }
    return buttons.takeIf { it.isNotEmpty() }?.let {
        EtaUiBlock.Actions(
            promptPrefix = json.optText("promptPrefix", "prompt_prefix", "prefix"),
            buttons = it,
        )
    }
}

private fun parseForm(json: JSONObject): EtaUiBlock? {
    val fieldsJson = json.optJSONArray("fields") ?: return null
    val fields = buildList {
        for (index in 0 until fieldsJson.length()) {
            val field = fieldsJson.optJSONObject(index) ?: continue
            val label = field.optText("label", "title") ?: continue
            val key = field.optText("key", "id", "name") ?: label
            add(
                FormField(
                    key = key,
                    label = label,
                    placeholder = field.optText("placeholder", "hint"),
                    options = field.optStringList("options"),
                    defaultValue = field.optText("defaultValue", "default_value", "default"),
                ),
            )
        }
    }
    return fields.takeIf { it.isNotEmpty() }?.let {
        EtaUiBlock.Form(
            submitLabel = json.optText("submitLabel", "submit_label", "submit") ?: "提交",
            fields = it,
        )
    }
}

/**
 * 解析确认清单：`items` 既接受 `{"label":"...","checked":false}` 对象，也接受纯字符串。
 * 无法得到任何有效条目的清单返回 `null`，卡片继续按普通代码块展示。
 */
private fun parseChecklist(json: JSONObject): EtaUiBlock? {
    val itemsJson = json.optJSONArray("items") ?: return null
    val items = buildList {
        for (index in 0 until itemsJson.length()) {
            val itemJson = itemsJson.optJSONObject(index)
            if (itemJson != null) {
                val label = itemJson.optText("label", "text", "title") ?: continue
                add(
                    ChecklistItem(
                        label = label,
                        checked = itemJson.optBoolean("checked", itemJson.optBoolean("done", false)),
                    ),
                )
            } else {
                val label = itemsJson.optString(index, "").trim()
                if (label.isNotEmpty() && label != "null") add(ChecklistItem(label = label))
            }
        }
    }
    return items.takeIf { it.isNotEmpty() }?.let {
        EtaUiBlock.Checklist(
            title = json.optText("title", "label"),
            submitLabel = json.optText("submitLabel", "submit_label", "submit") ?: "确认选中",
            items = it,
        )
    }
}

/** 依次尝试多个别名，返回首个非空白文本；数字会被转成其字符串形式。 */
private fun JSONObject.optText(vararg keys: String): String? {
    for (key in keys) {
        val value = optString(key, "").trim()
        if (value.isNotEmpty() && value != "null") return value
    }
    return null
}

private fun JSONObject.optStringList(key: String): List<String> {
    val array: JSONArray = optJSONArray(key) ?: return emptyList()
    return buildList {
        for (index in 0 until array.length()) {
            val value = array.optString(index, "").trim()
            if (value.isNotEmpty() && value != "null") add(value)
        }
    }
}

// ── 卡片 ────────────────────────────────────────────────────────────────

/**
 * 绘制一份 [EtaUiSpec]。外观与 Markdown 代码块、提示块共用 Miuix 主题色和 squircle
 * 圆角边框，不引入任何外部图表依赖；柱状图与进度条均由基础布局绘制。
 */
@Composable
internal fun EtaUiCard(
    spec: EtaUiSpec,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val storageKeyPrefix = LocalInlineUiStorageKeyPrefix.current
    val storageKey = remember(storageKeyPrefix, spec) {
        storageKeyPrefix?.takeIf(String::isNotBlank)?.let { prefix ->
            "$prefix:${etaUiSpecHash(spec)}"
        }
    }
    val context = LocalContext.current
    val repository = remember(context) { InlineUiStateRepository(context) }
    val cornerRadius = 16.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = MiuixTheme.colorScheme.surfaceContainer, cornerRadius = cornerRadius)
            .squircleBorder(
                width = 0.5.dp,
                color = MiuixTheme.colorScheme.outline.copy(alpha = 0.45f),
                cornerRadius = cornerRadius,
            )
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val title = spec.title?.takeIf(String::isNotBlank)
        val subtitle = spec.subtitle?.takeIf(String::isNotBlank)
        if (title != null || subtitle != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (title != null) {
                    Text(
                        text = title,
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurfaceContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        spec.blocks.forEach { block ->
            EtaUiBlockView(
                block = block,
                onAction = onAction,
                repository = repository,
                storageKey = storageKey,
            )
        }
    }
}

/** 基于 spec 内容生成稳定 SHA-256 哈希，用作同一条消息内卡片的持久化块标识。 */
internal fun etaUiSpecHash(spec: EtaUiSpec): String {
    val canonical = buildString {
        append("eta-ui-v1\u001f").append(spec.title.orEmpty()).append('\u001e')
        append(spec.subtitle.orEmpty()).append('\u001e')
        spec.blocks.forEach { block ->
            when (block) {
                is EtaUiBlock.Metrics -> {
                    append("metrics")
                    block.items.forEach { item ->
                        append('\u001f').append(item.label)
                        append('\u001d').append(item.value)
                        append('\u001d').append(item.delta.orEmpty())
                        append('\u001d').append(item.tone.orEmpty())
                    }
                }
                is EtaUiBlock.BarChart -> {
                    append("bars")
                    block.items.forEach { item ->
                        append('\u001f').append(item.label)
                        append('\u001d').append(item.value.toString())
                        append('\u001d').append(item.displayValue.orEmpty())
                    }
                }
                is EtaUiBlock.Progress -> {
                    append("progress\u001f").append(block.label)
                    append('\u001d').append(block.value.toString())
                    append('\u001d').append(block.detail.orEmpty())
                }
                is EtaUiBlock.Actions -> {
                    append("actions\u001f").append(block.promptPrefix.orEmpty())
                    block.buttons.forEach { button ->
                        append('\u001d').append(button.label)
                        append('\u001d').append(button.message)
                        append('\u001d').append(button.primary)
                    }
                }
                is EtaUiBlock.Form -> {
                    append("form\u001f").append(block.submitLabel)
                    block.fields.forEach { field ->
                        append('\u001d').append(field.key)
                        append('\u001d').append(field.label)
                        append('\u001d').append(field.placeholder.orEmpty())
                        append('\u001d').append(field.defaultValue.orEmpty())
                        field.options.forEach { option ->
                            append('\u001d').append("opt:").append(option)
                        }
                    }
                }
                is EtaUiBlock.Checklist -> {
                    append("checklist\u001f").append(block.title.orEmpty())
                    append('\u001d').append(block.submitLabel)
                    block.items.forEach { item ->
                        append('\u001d').append(item.label)
                        append('\u001d').append(item.checked)
                    }
                }
            }
            append('\u001e')
        }
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        digest.forEach { byte ->
            val value = byte.toInt() and 0xFF
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0F])
        }
    }
}

private const val HEX_DIGITS = "0123456789abcdef"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EtaUiBlockView(
    block: EtaUiBlock,
    onAction: (String) -> Unit,
    repository: InlineUiStateRepository,
    storageKey: String?,
) {
    when (block) {
        is EtaUiBlock.Metrics -> EtaMetricsBlock(block)
        is EtaUiBlock.BarChart -> EtaBarChartBlock(block)
        is EtaUiBlock.Progress -> EtaProgressBlock(block)
        is EtaUiBlock.Actions -> EtaActionsBlock(block, onAction)
        is EtaUiBlock.Form -> EtaFormBlock(block, onAction, repository, storageKey)
        is EtaUiBlock.Checklist -> EtaChecklistBlock(block, onAction, repository, storageKey)
    }
}

@Composable
private fun EtaMetricsBlock(block: EtaUiBlock.Metrics) {
    val cellShape = RoundedCornerShape(10.dp)
    val cellBackground = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.045f)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        block.items.chunked(2).forEach { rowItems ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowItems.forEach { item ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(cellShape)
                            .background(cellBackground, cellShape)
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = item.label,
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = item.value,
                                style = MiuixTheme.textStyles.title4,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            val delta = item.delta?.takeIf(String::isNotBlank)
                            if (delta != null) {
                                Text(
                                    text = delta,
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = EtaUiToneColor(item.tone, delta),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 5.dp),
                                )
                            }
                        }
                    }
                }
                if (rowItems.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun EtaBarChartBlock(block: EtaUiBlock.BarChart) {
    val maxValue = block.items.maxOf { it.value }.takeIf { it > 0f } ?: 1f
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        block.items.forEach { item ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.label,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = item.displayValue ?: formatEtaUiNumber(item.value),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
                EtaUiTrack(
                    fraction = (item.value / maxValue).coerceIn(0f, 1f),
                    height = 8.dp,
                )
            }
        }
    }
}

@Composable
private fun EtaProgressBlock(block: EtaUiBlock.Progress) {
    val value = block.value.coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = block.label,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${(value * 100f).roundToInt()}%",
                style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                color = MiuixTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        EtaUiTrack(fraction = value, height = 7.dp)
        block.detail?.takeIf(String::isNotBlank)?.let { detail ->
            Text(
                text = detail,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun EtaUiTrack(fraction: Float, height: Dp) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f), shape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(shape)
                .background(MiuixTheme.colorScheme.primary, shape),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EtaActionsBlock(block: EtaUiBlock.Actions, onAction: (String) -> Unit) {
    // 回显只提示“刚刚发送了什么”，不禁用按钮，用户仍可再次发送。
    var lastFeedback by remember(block) { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // promptPrefix 只作为按钮组上方的引导文案；发送内容严格使用按钮自身的 message。
        block.promptPrefix?.takeIf(String::isNotBlank)?.let { prefix ->
            Text(
                text = prefix,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            block.buttons.forEach { button ->
                EtaUiPillButton(
                    label = button.label,
                    primary = button.primary,
                    onClick = {
                        lastFeedback = "已发送：${button.label}"
                        onAction(button.message)
                    },
                )
            }
        }
        lastFeedback?.let { EtaUiFeedbackPill(it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EtaFormBlock(
    block: EtaUiBlock.Form,
    onAction: (String) -> Unit,
    repository: InlineUiStateRepository,
    storageKey: String?,
) {
    // 表单草稿优先从持久化恢复（覆盖模型默认值）；无持久化记录或卡片内容变化时回落到默认值。
    val savedState = remember(storageKey, block) {
        storageKey?.let(repository::loadState)
    }
    val states = remember(block, storageKey) {
        val savedValues = savedState?.formValues.orEmpty()
        block.fields.associate { field ->
            field.key to TextFieldState(savedValues[field.key] ?: field.defaultValue.orEmpty())
        }
    }
    val selections = remember(block, storageKey) {
        mutableStateMapOf<String, String>().apply {
            val savedValues = savedState?.formValues.orEmpty()
            block.fields.forEach { field ->
                if (field.options.isEmpty()) return@forEach
                val restored = savedValues[field.key]
                val preset = field.defaultValue
                when {
                    restored != null && restored in field.options -> put(field.key, restored)
                    preset != null && preset in field.options -> put(field.key, preset)
                }
            }
        }
    }
    var lastFeedback by remember(block) { mutableStateOf<String?>(null) }
    val currentValues = {
        block.fields.associate { field ->
            field.key to if (field.options.isNotEmpty()) {
                selections[field.key].orEmpty()
            } else {
                states[field.key]?.text?.toString().orEmpty()
            }
        }
    }
    val persistForm = {
        val key = storageKey
        if (key != null) repository.saveFormValues(key, currentValues())
    }
    LaunchedEffect(block, storageKey, repository) {
        if (storageKey == null) return@LaunchedEffect
        val initial = currentValues()
        snapshotFlow { currentValues() }
            .dropWhile { it == initial }
            .collect { values -> repository.saveFormValues(storageKey, values) }
    }
    val submitEnabled = block.fields.any { field ->
        if (field.options.isNotEmpty()) {
            !selections[field.key].isNullOrBlank()
        } else {
            !states[field.key]?.text?.toString().isNullOrBlank()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        block.fields.forEach { field ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = field.label,
                    style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (field.options.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        field.options.forEach { option ->
                            EtaUiChoiceChip(
                                label = option,
                                selected = selections[field.key] == option,
                                onClick = {
                                    selections[field.key] = option
                                    persistForm()
                                },
                            )
                        }
                    }
                } else {
                    val state = states[field.key]
                    if (state != null) {
                        TextField(
                            state = state,
                            label = field.placeholder ?: field.label,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        EtaUiSubmitPill(label = block.submitLabel, enabled = submitEnabled) {
            val values = currentValues()
            if (storageKey != null) {
                repository.saveFormValues(storageKey, values)
                repository.markSubmitted(storageKey)
            }
            lastFeedback = "已提交表单"
            onAction(buildEtaUiFormMessage(block, values))
        }
        lastFeedback?.let { EtaUiFeedbackPill(it) }
    }
}

@Composable
private fun EtaChecklistBlock(
    block: EtaUiBlock.Checklist,
    onAction: (String) -> Unit,
    repository: InlineUiStateRepository,
    storageKey: String?,
) {
    val savedState = remember(storageKey, block) {
        storageKey?.let(repository::loadState)
    }
    // 勾选状态按条目下标保存，避免模型给出重复文案时互相覆盖；恢复值优先于默认 checked。
    val marks = remember(block, storageKey) {
        mutableStateMapOf<Int, Boolean>().apply {
            val saved = savedState?.checklistStates.orEmpty()
            block.items.forEachIndexed { index, item ->
                val checked = saved[index.toString()] ?: item.checked
                if (checked) put(index, true)
            }
        }
    }
    val currentChecklistStates = {
        block.items.indices.associate { index -> index.toString() to (marks[index] == true) }
    }
    var lastFeedback by remember(block) { mutableStateOf<String?>(null) }
    val selected = block.items.filterIndexed { index, _ -> marks[index] == true }.map { it.label }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        block.title?.takeIf(String::isNotBlank)?.let { title ->
            Text(
                text = title,
                style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.items.forEachIndexed { index, item ->
                EtaUiCheckRow(
                    label = item.label,
                    checked = marks[index] == true,
                    onClick = {
                        marks[index] = marks[index] != true
                        if (storageKey != null) {
                            repository.saveChecklistStates(storageKey, currentChecklistStates())
                        }
                    },
                )
            }
        }
        EtaUiSubmitPill(label = block.submitLabel, enabled = selected.isNotEmpty()) {
            if (storageKey != null) {
                repository.saveChecklistStates(storageKey, currentChecklistStates())
                repository.markSubmitted(storageKey)
            }
            lastFeedback = "已确认 ${selected.size} 项"
            onAction(buildEtaUiChecklistMessage(selected))
        }
        lastFeedback?.let { EtaUiFeedbackPill(it) }
    }
}

@Composable
private fun EtaUiCheckRow(label: String, checked: Boolean, onClick: () -> Unit) {
    val rowShape = RoundedCornerShape(10.dp)
    val boxShape = RoundedCornerShape(6.dp)
    val rowFill = if (checked) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.035f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(rowFill, rowShape)
            .clickable(role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(boxShape)
                .background(
                    color = if (checked) MiuixTheme.colorScheme.primary else Color.Transparent,
                    shape = boxShape,
                )
                .then(
                    if (checked) {
                        Modifier
                    } else {
                        Modifier.border(
                            width = 1.dp,
                            color = MiuixTheme.colorScheme.outline.copy(alpha = 0.6f),
                            shape = boxShape,
                        )
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Text(
                    text = "✓",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onPrimary,
                )
            }
        }
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun EtaUiSubmitPill(label: String, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    val fill = if (enabled) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fill, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
            color = if (enabled) {
                MiuixTheme.colorScheme.onPrimary
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
        )
    }
}

@Composable
private fun EtaUiFeedbackPill(text: String) {
    val shape = RoundedCornerShape(999.dp)
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(shape)
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun EtaUiPillButton(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    val fill = if (primary) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.055f)
    }
    val border = if (primary) {
        Modifier
    } else {
        Modifier.border(0.5.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.55f), shape)
    }
    Text(
        text = label,
        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
        color = if (primary) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(shape)
            .background(fill, shape)
            .then(border)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun EtaUiChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    val fill = if (selected) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.045f)
    }
    val border = if (selected) {
        Modifier
    } else {
        Modifier.border(0.5.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.45f), shape)
    }
    Text(
        text = label,
        style = MiuixTheme.textStyles.footnote1,
        color = if (selected) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(shape)
            .background(fill, shape)
            .then(border)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
    )
}

private fun buildEtaUiFormMessage(block: EtaUiBlock.Form, values: Map<String, String>): String =
    buildString {
        append("请根据以下信息继续处理：")
        block.fields.forEach { field ->
            val value = values[field.key].orEmpty().trim()
            append("\n- ")
            append(field.label)
            append("：")
            append(value.ifBlank { "未填写" })
        }
    }

private fun buildEtaUiChecklistMessage(selected: List<String>): String =
    "我已确认以下项目：\n" + selected.joinToString("\n") { "- $it" }

@Composable
private fun EtaUiToneColor(tone: String?, delta: String): Color {
    val normalized = tone?.lowercase(Locale.ROOT)
    return when {
        normalized == "positive" || normalized == "success" || normalized == "good" -> StatusSuccess
        normalized == "negative" || normalized == "danger" || normalized == "error" -> MiuixTheme.colorScheme.error
        normalized == "warning" || normalized == "warn" -> StatusWarning
        normalized != null -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        delta.startsWith("-") -> MiuixTheme.colorScheme.error
        delta.startsWith("+") -> StatusSuccess
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
}

private fun formatEtaUiNumber(value: Float): String = if (abs(value - value.roundToInt()) < 0.001f) {
    value.roundToInt().toString()
} else {
    String.format(Locale.US, "%.1f", value)
}

/**
 * 注入给 Agent 的轻量系统说明；只在设置开关打开时附加到系统上下文。
 *
 * 说明保持精简：它只教模型“什么时候用、格式长什么样”，具体内容仍由模型按对话生成。
 */
internal const val ETA_INLINE_UI_SYSTEM_PROMPT: String = """当用户需要数据概览、对比图表、下一步操作选项、确认清单，或你需要用轻量表单收集少量信息时，可以在回复中附加内联界面卡片。
写法：单独输出一个 ```eta-ui 代码块，代码块内必须是合法 JSON 对象，不要加注释、Markdown 或多余文字。
结构：{"title":"可选标题","subtitle":"可选副标题","blocks":[...]}，blocks 至少一项。
可用块：
- {"type":"metrics","items":[{"label":"任务","value":"12","delta":"+3","tone":"positive"}]}：2 列指标卡，tone 可选 positive / warning / negative。
- {"type":"bars","items":[{"label":"周一","value":8,"displayValue":"8 次"}]}：水平柱状对比，按最大值自动归一化。
- {"type":"progress","label":"进度","value":0.62,"detail":"可选说明"}：value 取 0~1。
- {"type":"actions","promptPrefix":"可选引导语","buttons":[{"label":"继续","message":"继续处理","primary":true}]}：点击按钮会把 message 作为下一条用户消息发送。
- {"type":"form","submitLabel":"提交","fields":[{"key":"name","label":"名称","placeholder":"请输入","defaultValue":"可选预填值","options":["A","B"]}]}：有 options 时是单选胶囊，否则是文本输入；defaultValue 预填文本，若等于某个 option 则默认选中该选项。
- {"type":"checklist","title":"可选标题","submitLabel":"确认选中","items":[{"label":"已备份数据","checked":false},"已更新文档"]}：可勾选清单，至少勾选一项才能提交所选条目；items 支持对象或纯字符串。
示例：
```eta-ui
{"title":"本周概览","blocks":[{"type":"metrics","items":[{"label":"任务","value":"12"}]},{"type":"actions","buttons":[{"label":"查看详情","message":"查看本周任务详情","primary":true}]}]}
```
只在确实能提升可读性时使用；一次回复最多一个卡片，块内容保持精简，不要重复正文。"""
