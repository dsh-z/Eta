package io.github.mangi.eta.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import io.github.mangi.eta.data.repository.UsageDashboardSnapshot
import io.github.mangi.eta.data.repository.UsageTimeRange
import io.github.mangi.eta.data.repository.UsageCurrency
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.ScaffoldPage
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 本文件承载看板的月历区间与预算设置弹窗。

@Composable
internal fun DshBudgetDialog(
    currentBudgetUsd: Double,
    useCny: Boolean,
    onDismiss: () -> Unit,
    onSave: (Double) -> Unit,
) {
    val fieldState = rememberTextFieldState(
        initialText = if (currentBudgetUsd > 0.0) String.format(Locale.US, "%.2f", if (useCny) currentBudgetUsd * TokenUsageAnalyticsRepository.USD_TO_CNY_RATE else currentBudgetUsd) else "",
    )
    val input = fieldState.text.toString()
    LaunchedEffect(fieldState) {
        snapshotFlow { fieldState.text.toString() }
            .distinctUntilChanged()
            .collect { raw ->
                val sanitized = raw.filter { it.isDigit() || it == '.' }.take(10)
                if (sanitized != raw) fieldState.setTextAndPlaceCursorAtEnd(sanitized)
            }
    }
    val presets = if (useCny) listOf(0.0, 30.0, 50.0, 100.0, 200.0) else listOf(0.0, 4.0, 7.0, 14.0, 28.0)
    Dialog(onDismissRequest = onDismiss) {
        DshSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp), cornerRadius = 12.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
                Text("设置月度预算", style = MiuixTheme.textStyles.title4.copy(fontWeight = FontWeight.Bold), color = MiuixTheme.colorScheme.onSurface)
                Text("预算仅保存在本机，用于显示本月消费节奏。", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    presets.forEach { value ->
                        DshTagBadge(
                            text = if (value == 0.0) "不限" else String.format(Locale.US, "%s%.0f", if (useCny) "¥" else "$", value),
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable { fieldState.setTextAndPlaceCursorAtEnd(if (value == 0.0) "" else String.format(Locale.US, "%.2f", value)) },
                        )
                    }
                }
                BasicTextField(
                    state = fieldState,
                    lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                    textStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface, fontFeatureSettings = "tnum"),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 11.dp),
                    decorator = { field ->
                        Box {
                            if (input.isBlank()) Text(if (useCny) "自定义金额（元）" else "自定义金额（美元）", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            field()
                        }
                    },
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DshTagBadge(text = "取消", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.clickable(onClick = onDismiss))
                    Spacer(Modifier.size(8.dp))
                    DshTagBadge(text = "保存", color = MiuixTheme.colorScheme.primary, modifier = Modifier.clickable {
                        val typed = input.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                        onSave(if (useCny) typed / TokenUsageAnalyticsRepository.USD_TO_CNY_RATE else typed)
                    })
                }
            }
        }
    }
}



@Composable
internal fun DshMonthRangeDialog(
    month: Calendar,
    startMillis: Long?,
    endMillis: Long?,
    onMonthChange: (Int) -> Unit,
    onSelectDay: (Calendar) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    onApply: () -> Unit,
) {
    val monthTitle = String.format(Locale.US, "%04d 年 %02d 月", month.get(Calendar.YEAR), month.get(Calendar.MONTH) + 1)
    val first = (month.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
    val leading = first.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY
    val days = first.getActualMaximum(Calendar.DAY_OF_MONTH)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("‹", style = MiuixTheme.textStyles.footnote1.copy(fontSize = 28.sp), color = MiuixTheme.colorScheme.primary, modifier = Modifier.clickable { onMonthChange(-1) }.padding(horizontal = 10.dp))
                Text(monthTitle, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                Text("›", style = MiuixTheme.textStyles.footnote1.copy(fontSize = 28.sp), color = MiuixTheme.colorScheme.primary, modifier = Modifier.clickable { onMonthChange(1) }.padding(horizontal = 10.dp))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("日", "一", "二", "三", "四", "五", "六").forEach { Text(it, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp) }
            }
            for (week in 0 until 6) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for (column in 0 until 7) {
                        val number = week * 7 + column - leading + 1
                        if (number !in 1..days) {
                            Box(modifier = Modifier.size(38.dp))
                        } else {
                            val day = (month.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, number); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
                            val value = day.timeInMillis
                            val inRange = startMillis != null && endMillis != null && value in startMillis..endMillis
                            val selected = value == startMillis || value == endMillis
                            Box(
                                modifier = Modifier.size(38.dp).clip(CircleShape).background(if (selected) MiuixTheme.colorScheme.primary else if (inRange) MiuixTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent).clickable { onSelectDay(day) },
                                contentAlignment = Alignment.Center,
                            ) { Text(number.toString(), color = if (selected) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface, fontSize = 13.sp) }
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Text("清空/重置", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.clickable { onReset() }.padding(10.dp))
                Text("应用区间", color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onApply() }.padding(10.dp))
            }
        }
    }
}



@Composable
internal fun UsageTopActionPill(
    text: String? = null,
    active: Boolean,
    onClick: () -> Unit,
    content: @Composable (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.surfaceContainer,
            )
            .border(
                width = 0.7.dp,
                color = MiuixTheme.colorScheme.outline.copy(alpha = 0.28f),
                shape = RoundedCornerShape(8.dp),
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (content != null) content() else Text(
            text = text.orEmpty(),
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp, fontFeatureSettings = "tnum"),
            color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}



@Composable
internal fun DshRangeSelectorBar(
    selectedRange: UsageTimeRange?,
    onSelectRange: (UsageTimeRange) -> Unit,
) {
    val isDark = DshPalette.isDark()
    val borderColor = if (isDark) Color(0xFF2E3036) else Color(0xFFE5E7EB)
    val ranges = listOf(
        UsageTimeRange.TODAY to stringResource(R.string.usage_range_today),
        UsageTimeRange.LAST_7_DAYS to stringResource(R.string.usage_range_7d),
        UsageTimeRange.LAST_30_DAYS to "近 30 天",
        UsageTimeRange.ALL to stringResource(R.string.usage_range_all),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 4.dp, bottom = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isDark) Color(0xFF1B1C1F) else Color(0xFFFFFFFF))
            .border(0.7.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ranges.forEach { (range, label) ->
            val active = selectedRange == range
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) MiuixTheme.colorScheme.primary else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelectRange(range) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (active) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}



@Composable
internal fun ExportActionChip(
    label: String,
    symbol: VariableSymbol,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .border(
                width = 0.7.dp,
                color = MiuixTheme.colorScheme.primary.copy(alpha = 0.22f),
                shape = RoundedCornerShape(13.dp),
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(symbol),
            contentDescription = null,
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}



@Composable
internal fun DshCustomDatePresetStrip(
    activeLabel: String?,
    onPickPreset: (String, Pair<Long, Long>) -> Unit,
    onClear: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val presets = remember {
        fun dayStart(offsetDays: Int): Long = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, offsetDays)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val yesterdayStart = dayStart(-1)
        val yesterdayEnd = dayStart(0) - 1L
        val last14Start = dayStart(-13)
        val monthStart = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val prevMonthStart = Calendar.getInstance().apply {
            add(Calendar.MONTH, -1)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val prevMonthEnd = monthStart - 1L

        listOf(
            "昨日" to (yesterdayStart to yesterdayEnd),
            "近 14 天" to (last14Start to Long.MAX_VALUE),
            "本月至今" to (monthStart to Long.MAX_VALUE),
            "上月全月" to (prevMonthStart to prevMonthEnd),
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 10.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        presets.forEach { (label, bounds) ->
            val selected = activeLabel == label
            DshTagBadge(
                text = label,
                color = if (selected) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.clickable(role = Role.Button) { onPickPreset(label, bounds) },
            )
        }
        if (activeLabel != null) {
            DshTagBadge(
                text = "清除区间",
                color = io.github.mangi.eta.ui.components.StatusError,
                modifier = Modifier.clickable(role = Role.Button, onClick = onClear),
            )
        }
    }
}


internal fun formatCalendarRangeLabel(startMillis: Long, endMillis: Long): String {
    val start = Calendar.getInstance().apply { timeInMillis = startMillis }
    val end = Calendar.getInstance().apply { timeInMillis = endMillis }
    return if (start.get(Calendar.YEAR) == end.get(Calendar.YEAR)) {
        "${formatCalendarLabel(startMillis)}~${formatCalendarLabel(endMillis)}"
    } else {
        "${formatCalendarLabelWithYear(startMillis)}~${formatCalendarLabelWithYear(endMillis)}"
    }
}

internal fun formatCalendarLabel(millis: Long): String = Calendar.getInstance().run {
    timeInMillis = millis
    String.format(Locale.US, "%02d/%02d", get(Calendar.MONTH) + 1, get(Calendar.DAY_OF_MONTH))
}

internal fun formatCalendarLabelWithYear(millis: Long): String = Calendar.getInstance().run {
    timeInMillis = millis
    String.format(Locale.US, "%04d/%02d/%02d", get(Calendar.YEAR), get(Calendar.MONTH) + 1, get(Calendar.DAY_OF_MONTH))
}

@Composable
internal fun DshQuotaLimitDialog(
    currentLimitTokens: Long,
    onDismiss: () -> Unit,
    onSave: (Long) -> Unit,
) {
    val initialMillionText = if (currentLimitTokens > 0L) {
        String.format(Locale.US, "%.2f", currentLimitTokens / 1_000_000.0).trimEnd('0').trimEnd('.')
    } else ""
    val inputState = rememberTextFieldState(initialMillionText)
    val theme = io.github.mangi.eta.ui.components.DshPalette.currentTheme()
    val onSurface = MiuixTheme.colorScheme.onSurface
    val subtle = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val shape = RoundedCornerShape(16.dp)
    val presets = listOf(0L to "不限", 500_000L to "500K", 1_000_000L to "1M", 2_000_000L to "2M", 5_000_000L to "5M")

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(MiuixTheme.colorScheme.surface)
                .border(1.dp, theme.cardBorder, shape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "设置 5 小时限流配额",
                style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = onSurface,
            )
            Text(
                text = "单位：百万 Tokens（M），开启后按当前速率预测触顶时间",
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                color = subtle,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                presets.forEach { (tokens, label) ->
                    DshTagBadge(
                        text = label,
                        color = theme.blue,
                        selected = tokens == currentLimitTokens,
                        onClick = { onSave(tokens) },
                    )
                }
            }
            BasicTextField(
                state = inputState,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                textStyle = MiuixTheme.textStyles.body2.copy(fontFamily = FontFamily.Monospace, color = onSurface),
                cursorBrush = SolidColor(theme.blue),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.cardSubtleBackground)
                    .border(0.8.dp, theme.cardBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                decorator = { inner ->
                    if (inputState.text.isEmpty()) {
                        Text("自定义百万 Token 数（如 2.5，留空为不限）", style = MiuixTheme.textStyles.footnote2, color = subtle)
                    }
                    inner()
                },
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshTagBadge(text = "取消", color = subtle, onClick = onDismiss)
                Spacer(Modifier.width(8.dp))
                DshTagBadge(
                    text = "保存",
                    color = theme.blue,
                    selected = true,
                    onClick = {
                        val million = inputState.text.toString().trim().toDoubleOrNull()
                        val tokens = if (million != null && million > 0.0) (million * 1_000_000.0).toLong() else 0L
                        onSave(tokens)
                    },
                )
            }
        }
    }
}
