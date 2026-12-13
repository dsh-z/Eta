package io.github.mangi.eta.agent.model.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject

/** 对模型返回的工具参数做确定性、无异常的轻量修复。 */
internal object ToolCallJsonRepair {
    private val strictJson = Json

    internal fun repairToolArgumentsJson(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (cleaned.isEmpty()) return "{}"
        if (isStrictObject(cleaned)) return cleaned

        val start = cleaned.indexOf('{')
        if (start < 0) return raw
        val candidate = extractObject(cleaned.substring(start)) ?: return raw
        val repaired = removeTrailingCommas(candidate)
        return if (isStrictObject(repaired) || isObject(repaired)) repaired else raw
    }

    private fun isStrictObject(value: String): Boolean =
        runCatching { strictJson.parseToJsonElement(value) is JsonObject }.getOrDefault(false)

    private fun isObject(value: String): Boolean = runCatching { JSONObject(value); true }.getOrDefault(false)

    private fun removeTrailingCommas(value: String): String {
        val result = StringBuilder(value.length)
        var inString = false
        var escaped = false
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (inString) {
                result.append(char)
                if (escaped) {
                    escaped = false
                } else if (char == '\\') {
                    escaped = true
                } else if (char == '"') {
                    inString = false
                }
                index++
                continue
            }
            if (char == '"') {
                inString = true
                result.append(char)
                index++
                continue
            }
            if (char == ',') {
                var next = index + 1
                while (next < value.length && value[next].isWhitespace()) next++
                if (next < value.length && (value[next] == '}' || value[next] == ']')) {
                    index++
                    while (index < next) index++
                    continue
                }
            }
            result.append(char)
            index++
        }
        return result.toString()
    }

    private fun extractObject(value: String): String? {
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        var stringStart = -1
        var lastSignificant = -1
        for (index in value.indices) {
            val char = value[index]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (char == '\\') {
                    escaped = true
                } else if (char == '"') {
                    inString = false
                }
                lastSignificant = index
                continue
            }
            when {
                char == '"' -> {
                    inString = true
                    stringStart = index
                }
                char == '{' || char == '[' -> stack.addLast(char)
                char == '}' || char == ']' -> {
                    if (stack.isEmpty() || (char == '}' && stack.last() != '{') ||
                        (char == ']' && stack.last() != '[')) return null
                    stack.removeLast()
                    if (stack.isEmpty()) return value.substring(0, index + 1)
                }
                !char.isWhitespace() -> lastSignificant = index
            }
        }
        if (stack.isEmpty()) return null
        val builder = StringBuilder(value.substring(0, (lastSignificant + 1).coerceAtLeast(0)))
        if (inString) {
            if (stringStart >= 0 && builder.lastOrNull() == '\\') builder.append('\\')
            builder.append('"')
        }
        while (stack.isNotEmpty()) builder.append(if (stack.removeLast() == '{') '}' else ']')
        return builder.toString()
    }
}
