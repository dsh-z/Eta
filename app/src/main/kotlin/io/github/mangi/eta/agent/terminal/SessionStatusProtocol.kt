package io.github.mangi.eta.agent.terminal

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID

/**
 * 持久 shell 会话的状态行协议：命令与状态 printf 合并为同一逻辑行，命令结束后由 shell 自己
 * 输出退出码与执行后的 PWD；宿主侧据此切分输出、跟踪 cwd。marker 含随机 UUID，
 * 正常命令输出不会与之混淆。
 */
internal object SessionStatusProtocol {

    private const val ESC = '\u001B'
    private const val BEL = '\u0007'

    /** OSC：ESC ] ...（BEL 或 ESC \ 终止）；终止符缺失时连同残片一起剥离。 */
    private val OSC_SEQUENCE = Regex("$ESC\\][^$BEL$ESC]*(?:$BEL|$ESC\\\\)?")

    /** CSI：ESC [ 参数 中间字节 终止字节；颜色、光标、括号粘贴开关等。 */
    private val CSI_SEQUENCE = Regex("$ESC\\[[0-9;:?]*[ -/]*[@-~]")

    /** 其余 ESC 序列：带中间字节的两/三字节序列（如 ESC ( B）与常见单字符序列。 */
    private val SINGLE_ESCAPE = Regex("$ESC(?:[()#%*+./-][0-9A-Za-z@-~]|[@-Z^_`=><0-9])")

    fun newMarker(): String = "__ETA_STATUS_${UUID.randomUUID().toString().replace("-", "")}"

    /**
     * 独立状态行：仅保留给不经过 [commandLine] 的旧调用方/自检使用。
     * 会话内执行不要再用它——独立行会被交互式命令当作 stdin 吞掉。
     */
    fun statusCommand(marker: String): String =
        "printf '\\n$marker:%s:%s\\n' \"\$?\" \"\$PWD\""

    /**
     * 单逻辑行协议：命令经 eval 执行，状态 printf 与命令在同一逻辑行，由 shell 在命令退出后自己输出。
     * 状态行不作为独立行进入 stdin——交互式命令（read、top、vim、less、REPL 等）读 stdin 时不会吃掉
     * 标记，会话运行期间写入的用户输入也完整留给前台进程。
     */
    fun commandLine(marker: String, command: String): String =
        "eval ${shellQuote(command)}; eta_ec=\$?; printf '\\n$marker:%s:%s\\n' \"\$eta_ec\" \"\$PWD\""

    /** 写入会话 stdin 的命令块：只补一个结尾换行，状态 printf 始终在同一逻辑行内。 */
    fun commandBlock(marker: String, command: String): String = commandLine(marker, command) + "\n"

    /**
     * 终端可见行：剥掉 ANSI CSI/OSC 与单字符 ESC 序列，再按回车覆盖语义只保留最后一次 `\r` 之后的片段
     * （行尾 `\r` 只是回到行首，不覆盖任何内容）。全屏重绘或提示符控制符附着在 marker 前后时，
     * 清洗后才能正确判断状态行。
     */
    fun visibleLine(rawLine: String): String {
        var line = rawLine
        if (line.indexOf(ESC) >= 0) {
            line = OSC_SEQUENCE.replace(line, "")
            line = CSI_SEQUENCE.replace(line, "")
            line = SINGLE_ESCAPE.replace(line, "")
        }
        if (line.indexOf(BEL) >= 0) {
            line = line.replace(BEL.toString(), "")
        }
        if (line.indexOf('\r') >= 0) {
            // 行尾 \r 只是回到行首，保留其前内容；行中 \r 之后的片段覆盖行首内容。
            val withoutTrailingReturn = line.trimEnd('\r')
            val lastReturn = withoutTrailingReturn.lastIndexOf('\r')
            line = if (lastReturn >= 0) withoutTrailingReturn.substring(lastReturn + 1) else withoutTrailingReturn
        }
        return line
    }

    /** 兼容 CRLF 与 ANSI/OSC 包裹的状态行判断。 */
    fun isStatusLine(line: String, marker: String): Boolean =
        visibleLine(line).startsWith("$marker:")

    /** 解析状态行；cwd 为空（空行段）时返回 null，由调用方回退到会话当前 cwd。 */
    fun parseStatusLine(line: String, marker: String): Status? =
        parseVisibleStatusLine(visibleLine(line), marker)

    /**
     * 已提交部分的结束下标：末尾未以 `\n` 结束的半行先扣留，等后续轮询补齐后再参与匹配与正文输出。
     * 与 [UserTerminalController] 的尾部半行扣留一致，避免被 50ms 轮询窗口拆开的 marker 残片被当成完整行。
     */
    fun committedLineEnd(text: String): Int {
        if (text.isEmpty()) return 0
        val newline = text.lastIndexOf('\n')
        return if (newline < 0) 0 else newline + 1
    }

    /**
     * 在累积输出中定位已完整到达（以 `\n` 结束）的状态行。
     *
     * 只接受完整换行终止的行：marker 行在轮询窗口间被拆成两段时，尾部半行扣留到下一次轮询，
     * 避免把 `marker:0:/data/wo` 这类截断行当成完整状态（cwd 被截断、残片泄漏进下一次输出）。
     * 行内容先经 [visibleLine] 清洗，兼容 ANSI/OSC 控制序列与 `\r` 回车覆盖附着在 marker 前后；
     * marker 不在（清洗后）行首的出现位置（例如回显的命令行里 marker 的字面量）会被忽略。
     */
    fun findCompletedStatus(text: String, marker: String): LocatedStatus? {
        if (text.isEmpty()) return null
        val prefix = "$marker:"
        var searchFrom = 0
        while (true) {
            val markerIndex = text.indexOf(marker, searchFrom)
            if (markerIndex < 0) return null
            searchFrom = markerIndex + marker.length
            val lineStart = text.lastIndexOf('\n', markerIndex - 1) + 1
            val lineEnd = text.indexOf('\n', markerIndex)
            if (lineEnd < 0) return null
            val visible = visibleLine(text.substring(lineStart, lineEnd))
            if (!visible.startsWith(prefix)) continue
            val status = parseVisibleStatusLine(visible, marker) ?: continue
            return LocatedStatus(
                status = status,
                lineStart = lineStart,
                lineEndExclusive = lineEnd + 1,
            )
        }
    }

    private fun parseVisibleStatusLine(visible: String, marker: String): Status? {
        if (!visible.startsWith("$marker:")) return null
        val status = visible.removePrefix("$marker:")
        val separator = status.indexOf(':')
        if (separator <= 0) return Status(exitCode = -1, cwd = null)
        return Status(
            exitCode = status.take(separator).toIntOrNull() ?: -1,
            cwd = status.drop(separator + 1).ifBlank { null },
        )
    }

    data class Status(val exitCode: Int, val cwd: String?)

    /** 已完整到达的状态行：status、行首下标、行结束下标（不含，包含行尾换行符）。 */
    data class LocatedStatus(
        val status: Status,
        val lineStart: Int,
        val lineEndExclusive: Int,
    )
}

/** 有界输出收集器：读取线程持续排空管道，超过上限后丢弃后续内容并标记截断。 */
internal class ByteArrayOutputCollector {
    private val output = ByteArrayOutputStream()
    private var totalBytesRead = 0L
    private var truncated = false

    fun readFrom(input: java.io.InputStream, maxBytes: Int = Int.MAX_VALUE) {
        runCatching {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                synchronized(this) {
                    totalBytesRead += read.toLong()
                    val allowed = (maxBytes - output.size()).coerceAtLeast(0)
                    if (allowed > 0) {
                        output.write(buffer, 0, read.coerceAtMost(allowed))
                    }
                    if (read > allowed) {
                        truncated = true
                    }
                }
            }
        }.onFailure { throwable ->
            if (throwable !is IOException) throw throwable
        }
    }

    fun bytes(): ByteArray = synchronized(this) { output.toByteArray() }

    fun text(): String = bytes().decodeToString()

    fun totalBytesRead(): Long = synchronized(this) { totalBytesRead }

    fun isTruncated(): Boolean = synchronized(this) { truncated }

    fun clear() {
        synchronized(this) {
            output.reset()
            totalBytesRead = 0
            truncated = false
        }
    }
}
