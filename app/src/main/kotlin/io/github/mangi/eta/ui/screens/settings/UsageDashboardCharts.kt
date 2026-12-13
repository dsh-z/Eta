package io.github.mangi.eta.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import io.github.mangi.eta.data.repository.UsageDashboardSnapshot
import io.github.mangi.eta.data.repository.UsageHeatmapCell
import io.github.mangi.eta.data.repository.UsageModelBreakdown
import io.github.mangi.eta.data.repository.UsageProjectBreakdown
import io.github.mangi.eta.data.repository.UsageSkillStat
import io.github.mangi.eta.data.repository.UsageTimeRange
import io.github.mangi.eta.data.repository.UsageTimingSummary
import io.github.mangi.eta.data.repository.UsageToolStat
import io.github.mangi.eta.data.repository.UsageTrendBucket
import io.github.mangi.eta.data.repository.UsageDailyBucket
import io.github.mangi.eta.data.repository.UsageChartGranularity
import io.github.mangi.eta.ui.components.DshBarSlice
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSegmentedBar
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Maintenance
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.icon.symbol.Router
import top.yukonga.miuix.kmp.icon.symbol.Waiting
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class HeatmapMetricMode {
    SESSIONS,
    TOKENS,
}

internal enum class UsageChartStyle {
    DUAL_BAR,
    SMOOTH_CURVE,
}

internal data class DonutSegmentData(
    val key: String,
    val label: String,
    val subLabel: String,
    val value: Float,
    val color: Color,
)

internal fun formatTokenCompact(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(Locale.US, "%.2fM", tokens / 1_000_000.0)
    tokens >= 10_000L -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
    tokens >= 1_000L -> String.format(Locale.US, "%.1fk", tokens / 1_000.0)
    else -> NumberFormat.getIntegerInstance(Locale.US).format(tokens)
}

internal fun formatCurrency(usd: Double, useCny: Boolean): String {
    val amount = if (useCny) usd * TokenUsageAnalyticsRepository.USD_TO_CNY_RATE else usd
    val symbol = if (useCny) "¥" else "$"
    return when {
        amount <= 0.0 -> "${symbol}0.00"
        amount < 0.01 -> String.format(Locale.US, "%s%.4f", symbol, amount)
        else -> String.format(Locale.US, "%s%.2f", symbol, amount)
    }
}

internal fun formatUnitRatePerMillion(usdPerMillion: Double, useCny: Boolean): String {
    val valCurrency = if (useCny) usdPerMillion * TokenUsageAnalyticsRepository.USD_TO_CNY_RATE else usdPerMillion
    val symbol = if (useCny) "¥" else "$"
    return String.format(Locale.US, "%s%.2f/M", symbol, valCurrency)
}

internal fun formatCompactDuration(ms: Long): String {
    if (ms <= 0L) return "0s"
    val totalSec = (ms / 1_000L).coerceAtLeast(1L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return when {
        hours > 0L -> "${hours}h${mins}m"
        mins > 0L -> "${mins}m${secs}s"
        ms < 1_000L -> "${ms}ms"
        else -> "${secs}s"
    }
}

internal fun formatRelativeTime(timestampMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
    if (timestampMillis <= 0L) return "—"
    val diffSec = ((nowMillis - timestampMillis) / 1_000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "刚刚"
        diffSec < 3600L -> "${diffSec / 60L} 分钟前"
        diffSec < 86_400L -> "${diffSec / 3600L} 小时前"
        diffSec < 86_400L * 30L -> "${diffSec / 86_400L} 天前"
        else -> "${diffSec / (86_400L * 30L)} 个月前"
    }
}

internal fun dshElectricBlue(isDark: Boolean): Color =
    if (isDark) Color(0xFF3B82F6) else Color(0xFF2563EB)

internal fun dshCostGreen(isDark: Boolean): Color =
    if (isDark) Color(0xFF22C55E) else Color(0xFF16A34A)

internal fun stableNameColor(name: String, palette: List<Color>): Color {
    val hash = name.fold(0) { acc, ch -> (acc * 31 + ch.code) }
    val idx = (hash and Int.MAX_VALUE) % palette.size
    return palette[idx]
}

/**
 * 仿写 bowenliang123/dsh-context 左上角 6 宫格 KPI 矩阵（手机 3x2），叠加 7 日微折线 Sparkline。
 */
/**
 * 仿写并融合 dsh-context 双轴图 + ComposeCharts 横滑手势 & 贝塞尔曲线 + Vico 边界避让悬浮气泡。
 */
/**
 * 仿写 dsh-context「Token 统计」与「耗时统计」可交互环形图分解卡：
 * 支持直接点击圆环扇区本身（极坐标角度判定）或右侧图例双向聚焦！
 */
/**
 * 仿写 dsh-context「技能加载」排行卡片，支持点击某个技能联动筛选会话。
 */

/**
 * 仿写 dsh-context「工具调用」卡片，含成功/失败统计与极细彩色微线。
 */

/**
 * 仿写 dsh-context 模型分布与项目分布微线卡，内置 `? 单价` 速查弹窗（每百万 Token 定价对照）。
 */

