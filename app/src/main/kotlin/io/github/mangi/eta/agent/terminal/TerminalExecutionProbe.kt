package io.github.mangi.eta.agent.terminal

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** 在实际命令 Shell 内采样；结果仅描述该进程，不作为后续调用的授权凭据。 */
internal object TerminalExecutionProbe {
    private val commands = listOf("sh", "toybox", "busybox", "cmd", "am", "pm", "dumpsys", "settings", "rg", "grep", "find", "python3")

    /**
     * 输出预算之外为探针元数据预留的字节数：正文读取上限与元数据保护解耦，即使正文输出打满预算，
     * `begin`/`end` marker 也必须完整到达，避免粗暴截断导致解析失败或元数据泄漏到 stdout。
     */
    const val RESERVE_BYTES = 8 * 1024

    fun marker(): String = "__ETA_RUNTIME_${UUID.randomUUID().toString().replace("-", "")}"

    fun script(marker: String): String = """
        printf '$marker:begin\n'
        printf 'uid=%s\n' "${'$'}(id -u 2>/dev/null)"
        printf 'executable=%s\n' "${'$'}(readlink /proc/${'$'}${'$'}/exe 2>/dev/null)"
        if [ -n "${'$'}{KSH_VERSION-}" ]; then printf 'provider=mksh\n';
        elif [ -n "${'$'}{BASH_VERSION-}" ]; then printf 'provider=bash\n';
        elif [ -n "${'$'}{ETA_BUSYBOX-}" ] && [ "${'$'}{ASH_STANDALONE-}" = 1 ]; then printf 'provider=busybox_ash\n';
        else printf 'provider=sh\n'; fi
        for eta_probe_command in ${commands.joinToString(" ")}; do
          command -v "${'$'}eta_probe_command" >/dev/null 2>&1 && printf 'command=%s\n' "${'$'}eta_probe_command"
        done
        unset eta_probe_command
        printf '$marker:end\n'
    """.trimIndent()

    /** 供一次性命令读取的 stdout 上限：正文预算 + 探针元数据预留。 */
    fun readLimit(maxBodyBytes: Int): Int =
        if (maxBodyBytes >= Int.MAX_VALUE - RESERVE_BYTES) Int.MAX_VALUE else maxBodyBytes + RESERVE_BYTES

    data class Output(
        val text: String,
        val runtime: JSONObject?,
        val metadataBytes: Int,
        /** 元数据未完整到达（被截断或仅到达 marker 前缀）：调用方应视为输出被截断。 */
        val truncated: Boolean = false,
    )

    fun extract(text: String, marker: String, identity: String, environment: TerminalEnvironment): Output {
        val beginToken = "$marker:begin"
        val endToken = "$marker:end"
        val start = text.indexOf(beginToken)
        if (start < 0) {
            // begin marker 本身被截断（头部只到达 marker 前缀）：剥离残片，不能把元数据泄漏进 stdout。
            val partial = partialTokenSuffixLength(text, beginToken)
            if (partial > 0) {
                return Output(
                    text = text.dropLast(partial),
                    runtime = null,
                    metadataBytes = partial,
                    truncated = true,
                )
            }
            return Output(text, null, 0)
        }
        var contentStart = start + beginToken.length
        // 兼容 CRLF 行尾（终端/管道重写）。
        if (text.getOrNull(contentStart) == '\r') contentStart++
        if (text.getOrNull(contentStart) == '\n') contentStart++
        val end = text.indexOf(endToken, contentStart)
        if (end < 0) {
            // 元数据被截断或尚未输出完成：从 begin 起整段都不返回，宁可丢正文也不泄漏元数据。
            return Output(
                text = text.take(start),
                runtime = null,
                metadataBytes = text.substring(start).toByteArray(Charsets.UTF_8).size,
                truncated = true,
            )
        }
        var endExclusive = end + endToken.length
        if (text.getOrNull(endExclusive) == '\r') endExclusive++
        if (text.getOrNull(endExclusive) == '\n') endExclusive++
        val entries = text.substring(contentStart, end).lineSequence()
            .map { it.trimEnd('\r') }
            .take(32)
            .toList()
        fun value(key: String): String? = entries.firstOrNull { it.startsWith("$key=") }
            ?.substringAfter('=')?.take(1_024)?.ifBlank { null }
        val observedUid = value("uid")?.toIntOrNull()
        val executable = value("executable")
        val provider = when (executable?.substringAfterLast('/')) {
            "busybox" -> "busybox_ash"
            "mksh" -> "mksh"
            "bash" -> "bash"
            "dash" -> "dash"
            "toybox" -> "toybox_sh"
            else -> value("provider") ?: "unknown"
        }
        val runtime = JSONObject()
            .put("host_identity", identity)
            .put("uid", observedUid ?: JSONObject.NULL)
            .put("uid_scope", if (environment.isLinux) "guest" else "android")
            .put("shell_provider", provider)
            .put("shell_executable", executable ?: JSONObject.NULL)
            .put("available_commands", JSONArray(entries.filter { it.startsWith("command=") }.map { it.substringAfter('=') }.filter { it in commands }))
            .put("capability_scope", "当前 Shell 的命令解析结果；不表示具备服务访问权限，也不替代执行前授权检查")
        return Output(
            text = text.take(start) + text.substring(endExclusive),
            runtime = runtime,
            metadataBytes = text.substring(start, endExclusive).toByteArray(Charsets.UTF_8).size,
            truncated = false,
        )
    }

    /** 文本末尾作为 marker 前缀残片的最长长度（整段文本都是前缀时即为文本长度）。 */
    private fun partialTokenSuffixLength(text: String, token: String): Int {
        val maxLength = minOf(text.length, token.length - 1)
        for (length in maxLength downTo 1) {
            if (text.regionMatches(text.length - length, token, 0, length)) return length
        }
        return 0
    }
}
