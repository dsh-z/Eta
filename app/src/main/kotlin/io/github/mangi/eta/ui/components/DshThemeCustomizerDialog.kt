package io.github.mangi.eta.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val QUICK_SWATCH_RGBS = listOf(
    0x3B82F6, // 经典蓝
    0x2563EB, // 深钴蓝
    0x0EA5E9, // 天青蓝
    0x06B6D4, // 湖水青
    0x15803D, // 森林绿
    0x22C55E, // 翡翠绿
    0xD97706, // 琥珀金
    0xEA580C, // 暖橘橙
    0x7C3AED, // 电光紫
    0xEC4899, // 玫红粉
    0xE11D48, // 朱砂红
    0x475569, // 石墨灰
)

/** 顶栏通用的紧凑调色入口胶囊（自带主色/次色双圆点提示）。 */
@Composable
internal fun DshThemeEntryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val theme = DshPalette.currentTheme()
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(theme.cardSubtleBackground)
            .border(0.8.dp, theme.cardBorder, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(theme.blue),
        )
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(theme.green),
        )
        Text(
            text = "配色",
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/** 纯净 Miuix + dsh-context 风格 DIY 主题配色弹窗（支持实时联动预览与撤销）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DshThemeCustomizerDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val initialConfig = remember(visible) { DshThemeStore.ensureLoaded(context) }
    val currentConfig by DshThemeStore.configFlow.collectAsStateWithLifecycle()
    val isDark = DshPalette.isDark()
    val previewTheme = remember(currentConfig, isDark) { resolveDshThemeTokens(currentConfig, isDark) }

    // 0 = 编辑主强调色，1 = 编辑次强调色
    var editingTarget by remember { mutableIntStateOf(0) }
    var showImportRow by remember { mutableStateOf(false) }
    var shareFeedback by remember { mutableStateOf<String?>(null) }
    val importCodeState = rememberTextFieldState("")
    val targetRgb = if (editingTarget == 0) currentConfig.accentRgb else currentConfig.secondaryRgb
    val hsv = remember(targetRgb) { DshColorMath.rgbToHsv(targetRgb) }
    var hue by remember(editingTarget) { mutableStateOf(hsv[0]) }
    var saturation by remember(editingTarget) { mutableStateOf(hsv[1]) }
    var value by remember(editingTarget) { mutableStateOf(hsv[2]) }

    // 外部点击预设/重置时同步 HSV 与 Hex 文本
    val hexState = rememberTextFieldState(DshColorMath.formatHexRgb(targetRgb))
    LaunchedEffect(targetRgb) {
        val nextHsv = DshColorMath.rgbToHsv(targetRgb)
        hue = nextHsv[0]
        saturation = nextHsv[1]
        value = nextHsv[2]
        val formatted = DshColorMath.formatHexRgb(targetRgb)
        if (!hexState.text.toString().equals(formatted, ignoreCase = true)) {
            hexState.setTextAndPlaceCursorAtEnd(formatted)
        }
    }

    LaunchedEffect(hexState, editingTarget) {
        snapshotFlow { hexState.text.toString() }
            .distinctUntilChanged()
            .collect { raw ->
                val parsed = DshColorMath.parseHexRgb(raw) ?: return@collect
                if (parsed != targetRgb) {
                    val updated = if (editingTarget == 0) {
                        currentConfig.copy(presetId = null, accentRgb = parsed)
                    } else {
                        currentConfig.copy(presetId = null, secondaryRgb = parsed)
                    }
                    DshThemeStore.save(context, updated)
                }
            }
    }

    fun applyHsv(nextH: Float, nextS: Float, nextV: Float) {
        hue = nextH.coerceIn(0f, 360f)
        saturation = nextS.coerceIn(0f, 1f)
        value = nextV.coerceIn(0f, 1f)
        val rgb = DshColorMath.hsvToRgb(hue, saturation, value)
        val updated = if (editingTarget == 0) {
            currentConfig.copy(presetId = null, accentRgb = rgb)
        } else {
            currentConfig.copy(presetId = null, secondaryRgb = rgb)
        }
        DshThemeStore.save(context, updated)
    }

    Dialog(
        onDismissRequest = {
            DshThemeStore.save(context, initialConfig)
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val surfaceBg = MiuixTheme.colorScheme.surface
        val onSurface = MiuixTheme.colorScheme.onSurface
        val subtleText = MiuixTheme.colorScheme.onSurfaceVariantSummary
        val dialogShape = RoundedCornerShape(16.dp)

        Column(
            modifier = Modifier
                .fillMaxWidth(0.93f)
                .clip(dialogShape)
                .background(surfaceBg)
                .border(1.dp, previewTheme.cardBorder, dialogShape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶部标题栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "看板与洞察 DIY 主题配色",
                        style = MiuixTheme.textStyles.body1.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
                        color = onSurface,
                    )
                    Text(
                        text = "仅作用于用量看板与上下文抽屉，主界面玻璃皮肤保持不变",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                        color = subtleText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DshTagBadge(
                    text = "重置默认",
                    color = previewTheme.red,
                    onClick = { DshThemeStore.reset(context) },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1. 实时缩略预览卡
                DshThemeMiniPreviewCard(previewTheme)

                // 2. 6 套精选预设
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "精选预设",
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DshThemePreset.entries.forEach { preset ->
                            val selected = currentConfig.presetId == preset.id
                            val pAccent = DshColorMath.rgbToColor(preset.accentRgb)
                            val pSecondary = DshColorMath.rgbToColor(preset.secondaryRgb)
                            val chipShape = RoundedCornerShape(8.dp)
                            Row(
                                modifier = Modifier
                                    .clip(chipShape)
                                    .background(
                                        if (selected) pAccent.copy(alpha = if (isDark) 0.24f else 0.13f)
                                        else previewTheme.cardSubtleBackground,
                                    )
                                    .border(
                                        width = if (selected) 1.2.dp else 0.8.dp,
                                        color = if (selected) pAccent else previewTheme.cardBorder,
                                        shape = chipShape,
                                    )
                                    .clickable(role = Role.Button) {
                                        DshThemeStore.save(context, preset.toConfig())
                                    }
                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(pAccent))
                                Box(Modifier.size(8.dp).clip(CircleShape).background(pSecondary))
                                Text(
                                    text = preset.label,
                                    style = MiuixTheme.textStyles.footnote2.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (selected) pAccent else onSurface,
                                )
                            }
                        }
                    }
                }

                // 3. 主色/次色自由手调 + HSV 三滑条 + Hex 输入
                DshSurfaceCard(
                    cornerRadius = previewTheme.cornerRadius,
                    contentPadding = PaddingValues(10.dp),
                    backgroundColor = previewTheme.cardSubtleBackground,
                    borderColor = previewTheme.cardBorder,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                DshTagBadge(
                                    text = "主强调色",
                                    color = previewTheme.blue,
                                    selected = editingTarget == 0,
                                    onClick = { editingTarget = 0 },
                                )
                                DshTagBadge(
                                    text = "次强调色",
                                    color = previewTheme.green,
                                    selected = editingTarget == 1,
                                    onClick = { editingTarget = 1 },
                                )
                            }
                            // Hex 输入框
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(previewTheme.cardBackground)
                                    .border(0.8.dp, previewTheme.cardBorder, RoundedCornerShape(7.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(11.dp)
                                        .clip(CircleShape)
                                        .background(DshColorMath.rgbToColor(targetRgb)),
                                )
                                BasicTextField(
                                    state = hexState,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    textStyle = MiuixTheme.textStyles.footnote2.copy(
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = onSurface,
                                    ),
                                    cursorBrush = SolidColor(previewTheme.blue),
                                    modifier = Modifier.width(68.dp),
                                )
                            }
                        }

                        // 常用色块速选
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            QUICK_SWATCH_RGBS.forEach { swatchRgb ->
                                val isCurrent = (targetRgb and 0xFFFFFF) == (swatchRgb and 0xFFFFFF)
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(DshColorMath.rgbToColor(swatchRgb))
                                        .border(
                                            width = if (isCurrent) 2.dp else 0.8.dp,
                                            color = if (isCurrent) onSurface else Color.White.copy(alpha = 0.55f),
                                            shape = CircleShape,
                                        )
                                        .clickable(role = Role.Button) {
                                            val updated = if (editingTarget == 0) {
                                                currentConfig.copy(presetId = null, accentRgb = swatchRgb)
                                            } else {
                                                currentConfig.copy(presetId = null, secondaryRgb = swatchRgb)
                                            }
                                            DshThemeStore.save(context, updated)
                                        },
                                )
                            }
                        }

                        // HSV 三滑条
                        DshHsvSliderRow(
                            label = "色相 H",
                            fraction = (hue / 360f).coerceIn(0f, 1f),
                            brush = Brush.horizontalGradient(
                                listOf(
                                    Color.Red, Color.Yellow, Color.Green,
                                    Color.Cyan, Color.Blue, Color.Magenta, Color.Red,
                                ),
                            ),
                            thumbBorderColor = onSurface,
                            onFractionChange = { applyHsv(it * 360f, saturation, value) },
                        )
                        DshHsvSliderRow(
                            label = "饱和 S",
                            fraction = saturation,
                            brush = Brush.horizontalGradient(
                                listOf(
                                    DshColorMath.rgbToColor(DshColorMath.hsvToRgb(hue, 0f, value)),
                                    DshColorMath.rgbToColor(DshColorMath.hsvToRgb(hue, 1f, value)),
                                ),
                            ),
                            thumbBorderColor = onSurface,
                            onFractionChange = { applyHsv(hue, it, value) },
                        )
                        DshHsvSliderRow(
                            label = "明度 V",
                            fraction = value,
                            brush = Brush.horizontalGradient(
                                listOf(
                                    Color.Black,
                                    DshColorMath.rgbToColor(DshColorMath.hsvToRgb(hue, saturation, 1f)),
                                ),
                            ),
                            thumbBorderColor = onSurface,
                            onFractionChange = { applyHsv(hue, saturation, it) },
                        )
                    }
                }

                // 4. 表面风格 / 图表色系 / 圆角档位
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DshOptionRow(
                        title = "卡片基底",
                        options = DshSurfaceStyle.entries.map { it.label to (currentConfig.surfaceStyle == it) },
                        accent = previewTheme.blue,
                        onSelect = { idx ->
                            DshThemeStore.save(
                                context,
                                currentConfig.copy(presetId = null, surfaceStyle = DshSurfaceStyle.entries[idx]),
                            )
                        },
                    )
                    DshOptionRow(
                        title = "图表色系",
                        options = DshChartColorMode.entries.map { it.label to (currentConfig.chartColorMode == it) },
                        accent = previewTheme.blue,
                        onSelect = { idx ->
                            DshThemeStore.save(
                                context,
                                currentConfig.copy(presetId = null, chartColorMode = DshChartColorMode.entries[idx]),
                            )
                        },
                    )
                    val cornerOptions = listOf(8 to "利落 8dp", 12 to "标准 12dp", 16 to "柔和 16dp")
                    DshOptionRow(
                        title = "卡片圆角",
                        options = cornerOptions.map { it.second to (currentConfig.cornerRadiusDp == it.first) },
                        accent = previewTheme.blue,
                        onSelect = { idx ->
                            DshThemeStore.save(
                                context,
                                currentConfig.copy(presetId = null, cornerRadiusDp = cornerOptions[idx].first),
                            )
                        },
                    )
                }

                // 5. 配色分享码导出 / 导入
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DshTagBadge(
                            text = "复制分享码",
                            color = previewTheme.blue,
                            onClick = {
                                val code = DshColorMath.encodeShareCode(currentConfig)
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Eta配色码", code))
                                shareFeedback = "已复制：$code"
                            },
                        )
                        DshTagBadge(
                            text = if (showImportRow) "收起导入" else "导入分享码",
                            color = previewTheme.purple,
                            selected = showImportRow,
                            onClick = { showImportRow = !showImportRow },
                        )
                        shareFeedback?.let { msg ->
                            Text(
                                text = msg,
                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp),
                                color = previewTheme.green,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (showImportRow) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicTextField(
                                state = importCodeState,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                textStyle = MiuixTheme.textStyles.footnote2.copy(
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = onSurface,
                                ),
                                cursorBrush = SolidColor(previewTheme.blue),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(previewTheme.cardSubtleBackground)
                                    .border(0.8.dp, previewTheme.cardBorder, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 9.dp, vertical = 7.dp),
                                decorator = { innerTextField ->
                                    if (importCodeState.text.isEmpty()) {
                                        Text(
                                            text = "粘贴 ETA1:#XXXXXX,... 配色码",
                                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                                            color = subtleText,
                                        )
                                    }
                                    innerTextField()
                                },
                            )
                            DshTagBadge(
                                text = "套用",
                                color = previewTheme.green,
                                selected = true,
                                onClick = {
                                    val parsed = DshColorMath.decodeShareCode(importCodeState.text.toString())
                                    if (parsed != null) {
                                        DshThemeStore.save(context, parsed)
                                        shareFeedback = "已套用分享码"
                                        showImportRow = false
                                    } else {
                                        shareFeedback = "分享码格式无效"
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // 底部确认/取消栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(previewTheme.cardSubtleBackground)
                        .border(0.8.dp, previewTheme.cardBorder, RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) {
                            DshThemeStore.save(context, initialConfig)
                            onDismiss()
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "取消还原",
                        style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = onSurface,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(previewTheme.blue)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "完成保存",
                        style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun DshThemeMiniPreviewCard(theme: DshResolvedTheme) {
    val onSurface = MiuixTheme.colorScheme.onSurface
    val subtleText = MiuixTheme.colorScheme.onSurfaceVariantSummary
    DshSurfaceCard(
        cornerRadius = theme.cornerRadius,
        backgroundColor = theme.cardBackground,
        borderColor = theme.cardBorder,
        contentPadding = PaddingValues(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "实时预览 · Token 与上下文风格",
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = onSurface,
                )
                DshTagBadge(text = "缓存 45%", color = theme.green, selected = true)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(theme.cornerRadius - 3.dp))
                        .background(theme.cardSubtleBackground)
                        .padding(8.dp),
                ) {
                    Text("Token 消耗", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp), color = subtleText)
                    Text("5.05M", style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold), color = theme.blue)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(theme.cornerRadius - 3.dp))
                        .background(theme.cardSubtleBackground)
                        .padding(8.dp),
                ) {
                    Text("预估费用", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp), color = subtleText)
                    Text("¥2.75", style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold), color = theme.green)
                }
            }
            DshSegmentedBar(
                slices = listOf(
                    DshBarSlice("输入", 40f, theme.blue),
                    DshBarSlice("缓存", 25f, theme.green),
                    DshBarSlice("思考", 16f, theme.purple),
                    DshBarSlice("工具", 12f, theme.orange),
                    DshBarSlice("系统", 7f, theme.cyan),
                ),
                height = 6.dp,
            )
        }
    }
}

@Composable
private fun DshHsvSliderRow(
    label: String,
    fraction: Float,
    brush: Brush,
    thumbBorderColor: Color,
    onFractionChange: (Float) -> Unit,
) {
    val subtleText = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val clamped = fraction.coerceIn(0f, 1f)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
            color = subtleText,
            modifier = Modifier.width(44.dp),
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
                .clip(RoundedCornerShape(999.dp))
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        onFractionChange((offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        onFractionChange((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                },
        ) {
            val trackTop = size.height * 0.28f
            val trackHeight = size.height * 0.44f
            drawRoundRect(
                brush = brush,
                topLeft = Offset(0f, trackTop),
                size = androidx.compose.ui.geometry.Size(size.width, trackHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeight / 2f, trackHeight / 2f),
            )
            val thumbX = (clamped * size.width).coerceIn(7.dp.toPx(), size.width - 7.dp.toPx())
            val center = Offset(thumbX, size.height / 2f)
            drawCircle(color = Color.White, radius = 7.dp.toPx(), center = center)
            drawCircle(color = thumbBorderColor.copy(alpha = 0.75f), radius = 7.dp.toPx(), center = center, style = Stroke(width = 1.5.dp.toPx()))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DshOptionRow(
    title: String,
    options: List<Pair<String, Boolean>>,
    accent: Color,
    onSelect: (Int) -> Unit,
) {
    val subtleText = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
            color = subtleText,
            modifier = Modifier.width(52.dp),
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEachIndexed { index, (label, selected) ->
                DshTagBadge(
                    text = label,
                    color = if (selected) accent else subtleText,
                    selected = selected,
                    onClick = { onSelect(index) },
                )
            }
        }
    }
}
