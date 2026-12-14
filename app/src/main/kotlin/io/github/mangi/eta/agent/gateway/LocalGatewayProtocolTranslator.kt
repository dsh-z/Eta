package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val DEFAULT_MAX_TOKENS = 4096

/**
 * OpenAI Chat Completions 与 Anthropic Messages 之间的纯 JVM 协议转换。
 *
 * 覆盖请求、非流式响应与 SSE 流式事件；保留 tool_calls/tool_use/tool_result、
 * reasoning_content/thinking 与 usage。不依赖 Android / OkHttp。
 */
internal object LocalGatewayProtocolTranslator {

    // ------------------------------------------------------------ OpenAI -> Anthropic request

    fun openAiChatToAnthropicRequest(payload: JsonObject, modelId: String): JsonObject {
        val systemParts = mutableListOf<String>()
        val messages = mutableListOf<JsonObject>()
        val rawMessages = payload["messages"] as? JsonArray
        if (rawMessages != null) {
            for (element in rawMessages) {
                val message = element as? JsonObject ?: continue
                when (message.str("role")) {
                    "system", "developer" -> {
                        val text = textOf(message["content"])
                        if (text.isNotEmpty()) systemParts += text
                    }
                    "tool" -> {
                        val block = buildJsonObject {
                            put("type", "tool_result")
                            put("tool_use_id", message.str("tool_call_id") ?: "")
                            put("content", textOf(message["content"]))
                        }
                        appendToolResults(messages, listOf(block))
                    }
                    "assistant" -> {
                        val blocks = mutableListOf<JsonElement>()
                        val reasoning = message.str("reasoning_content") ?: message.str("reasoning")
                        if (!reasoning.isNullOrEmpty()) {
                            blocks += buildJsonObject {
                                put("type", "thinking")
                                put("thinking", reasoning)
                            }
                        }
                        val text = textOf(message["content"])
                        if (text.isNotEmpty()) blocks += textBlock(text)
                        val calls = message["tool_calls"] as? JsonArray
                        if (calls != null) {
                            var fallbackIndex = 0
                            for (callElement in calls) {
                                val call = callElement as? JsonObject ?: continue
                                val function = call["function"] as? JsonObject
                                blocks += buildJsonObject {
                                    put("type", "tool_use")
                                    put("id", call.str("id") ?: "call_${fallbackIndex++}")
                                    put("name", function?.str("name") ?: call.str("name") ?: "")
                                    put("input", parseArguments(function?.str("arguments")))
                                }
                            }
                        }
                        appendBlocks(messages, "assistant", blocks)
                    }
                    else -> appendBlocks(messages, "user", openAiContentToAnthropicBlocks(message["content"]))
                }
            }
        }

        val maxTokens = payload.intValue("max_tokens")
            ?: payload.intValue("max_completion_tokens")
            ?: DEFAULT_MAX_TOKENS

        return buildJsonObject {
            put("model", modelId)
            put("messages", JsonArray(messages))
            if (systemParts.isNotEmpty()) put("system", systemParts.joinToString("\n"))
            put("max_tokens", maxTokens)
            payload["temperature"]?.takeIf { it !is JsonNull }?.let { put("temperature", it) }
            payload["top_p"]?.takeIf { it !is JsonNull }?.let { put("top_p", it) }
            put("stream", payload.booleanValue("stream") ?: false)
            stopToSequences(payload["stop"])?.let { put("stop_sequences", it) }
            openAiToolsToAnthropic(payload["tools"] as? JsonArray)?.let { put("tools", it) }
            openAiToolChoiceToAnthropic(payload["tool_choice"])?.let { put("tool_choice", it) }
        }
    }

    // ------------------------------------------------------------ Anthropic -> OpenAI request

    fun anthropicToOpenAiChatRequest(payload: JsonObject, modelId: String): JsonObject {
        val messages = mutableListOf<JsonObject>()

        val systemText = anthropicSystemText(payload["system"])
        if (systemText.isNotEmpty()) {
            messages += buildJsonObject {
                put("role", "system")
                put("content", systemText)
            }
        }

        val rawMessages = payload["messages"] as? JsonArray
        if (rawMessages != null) {
            for (element in rawMessages) {
                val message = element as? JsonObject ?: continue
                val role = message.str("role") ?: "user"
                val content = message["content"]
                if (content is JsonArray) {
                    val blocks = content.mapNotNull { it as? JsonObject }
                    if (role == "assistant") {
                        val text = blocks.filter { it.str("type") == "text" }
                            .mapNotNull { it.str("text") }
                            .joinToString("")
                        val thinking = blocks.filter { it.str("type") == "thinking" }
                            .mapNotNull { it.str("thinking") }
                            .joinToString("")
                        val toolCalls = blocks.filter { it.str("type") == "tool_use" }.map { block ->
                            buildJsonObject {
                                put("id", block.str("id") ?: "")
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", block.str("name") ?: "")
                                    put("arguments", (block["input"] ?: JsonObject(emptyMap())).toString())
                                })
                            }
                        }
                        if (text.isNotEmpty() || thinking.isNotEmpty() || toolCalls.isNotEmpty()) {
                            messages += buildJsonObject {
                                put("role", "assistant")
                                put("content", text)
                                if (thinking.isNotEmpty()) put("reasoning_content", thinking)
                                if (toolCalls.isNotEmpty()) put("tool_calls", JsonArray(toolCalls))
                            }
                        }
                    } else {
                        val toolResults = blocks.filter { it.str("type") == "tool_result" }
                        for (result in toolResults) {
                            messages += buildJsonObject {
                                put("role", "tool")
                                put("tool_call_id", result.str("tool_use_id") ?: "")
                                put("content", textOf(result["content"]))
                            }
                        }
                        val rest = blocks.filter { it.str("type") != "tool_result" }
                        if (rest.isNotEmpty()) {
                            messages += buildJsonObject {
                                put("role", "user")
                                put("content", anthropicBlocksToOpenAiContent(rest))
                            }
                        }
                    }
                } else {
                    messages += buildJsonObject {
                        put("role", role)
                        put("content", textOf(content))
                    }
                }
            }
        }

        return buildJsonObject {
            put("model", modelId)
            put("messages", JsonArray(messages))
            put("max_tokens", payload.intValue("max_tokens") ?: DEFAULT_MAX_TOKENS)
            payload["temperature"]?.takeIf { it !is JsonNull }?.let { put("temperature", it) }
            payload["top_p"]?.takeIf { it !is JsonNull }?.let { put("top_p", it) }
            put("stream", payload.booleanValue("stream") ?: false)
            anthropicStopToOpenAi(payload["stop_sequences"])?.let { put("stop", it) }
            anthropicToolsToOpenAi(payload["tools"] as? JsonArray)?.let { put("tools", it) }
            anthropicToolChoiceToOpenAi(payload["tool_choice"])?.let { put("tool_choice", it) }
        }
    }

    // ------------------------------------------------------------ Anthropic -> OpenAI response

    fun anthropicToOpenAiChatResponse(payload: JsonObject, virtualModel: String): JsonObject {
        val text = StringBuilder()
        val thinking = StringBuilder()
        val toolCalls = mutableListOf<JsonElement>()

        val blocks = payload["content"] as? JsonArray
        if (blocks != null) {
            for (element in blocks) {
                val block = element as? JsonObject ?: continue
                when (block.str("type")) {
                    "text" -> text.append(block.str("text") ?: "")
                    "thinking" -> thinking.append(block.str("thinking") ?: "")
                    "tool_use" -> toolCalls += buildJsonObject {
                        put("id", block.str("id") ?: "")
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", block.str("name") ?: "")
                            put("arguments", (block["input"] ?: JsonObject(emptyMap())).toString())
                        })
                    }
                }
            }
        }

        val message = buildJsonObject {
            put("role", "assistant")
            when {
                text.isNotEmpty() -> put("content", text.toString())
                toolCalls.isEmpty() -> put("content", "")
                else -> put("content", JsonNull)
            }
            if (thinking.isNotEmpty()) put("reasoning_content", thinking.toString())
            if (toolCalls.isNotEmpty()) put("tool_calls", JsonArray(toolCalls))
        }

        return buildJsonObject {
            put("id", payload.str("id") ?: "gateway-anthropic")
            put("object", "chat.completion")
            put("created", System.currentTimeMillis() / 1000)
            put("model", virtualModel)
            put("choices", JsonArray(listOf(buildJsonObject {
                put("index", 0)
                put("message", message)
                put("finish_reason", anthropicStopToFinish(payload.str("stop_reason")))
            })))
            put("usage", openAiUsageFromAnthropic(payload["usage"] as? JsonObject))
        }
    }

    // ------------------------------------------------------------ OpenAI -> Anthropic response

    fun openAiChatToAnthropicResponse(payload: JsonObject, virtualModel: String): JsonObject {
        val choice = (payload["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val message = choice?.get("message") as? JsonObject
        val text = textOf(message?.get("content"))
        val thinking = message.str("reasoning_content")
            ?: message.str("reasoning")
            ?: message.str("thinking")

        val content = mutableListOf<JsonElement>()
        if (!thinking.isNullOrEmpty()) {
            content += buildJsonObject {
                put("type", "thinking")
                put("thinking", thinking)
            }
        }
        if (text.isNotEmpty()) content += textBlock(text)
        val calls = message?.get("tool_calls") as? JsonArray
        if (calls != null) {
            for (callElement in calls) {
                val call = callElement as? JsonObject ?: continue
                val function = call["function"] as? JsonObject
                content += buildJsonObject {
                    put("type", "tool_use")
                    put("id", call.str("id") ?: "")
                    put("name", function?.str("name") ?: call.str("name") ?: "")
                    put("input", parseArguments(function?.str("arguments")))
                }
            }
        }
        if (content.isEmpty()) content += textBlock("")

        return buildJsonObject {
            put("id", payload.str("id") ?: "gateway-openai")
            put("type", "message")
            put("role", "assistant")
            put("model", virtualModel)
            put("content", JsonArray(content))
            put("stop_reason", openAiFinishToAnthropic(choice.str("finish_reason")))
            put("stop_sequence", JsonNull)
            put("usage", anthropicUsageFromOpenAi(payload["usage"] as? JsonObject))
        }
    }

    // ------------------------------------------------------------ Anthropic stream -> OpenAI

    /**
     * Anthropic SSE 事件 -> OpenAI `chat.completion.chunk`。
     * 每个上游事件可产出 0..n 个 chunk；调用方负责在流结束时补 `[DONE]`。
     */
    class AnthropicStreamToOpenAiConverter(private val virtualModel: String) {

        private var id: String = "gateway-anthropic"
        private val created: Long = System.currentTimeMillis() / 1000
        private var inputTokens = 0
        private var outputTokens = 0
        private var cachedTokens = 0
        private var nextToolIndex = 0
        private val toolIndexByBlock = mutableMapOf<Int, Int>()

        fun processEvent(event: JsonObject): List<JsonObject> {
            return when (event.str("type")) {
                "message_start" -> {
                    val message = event["message"] as? JsonObject
                    message.str("id")?.let { id = it }
                    val usage = message?.get("usage") as? JsonObject
                    inputTokens = usage.intValue("input_tokens") ?: inputTokens
                    outputTokens = usage.intValue("output_tokens") ?: outputTokens
                    cachedTokens = usage.intValue("cache_read_input_tokens") ?: cachedTokens
                    listOf(chunk(buildJsonObject {
                        put("role", "assistant")
                        put("content", "")
                    }))
                }
                "content_block_start" -> {
                    val index = event.intValue("index") ?: 0
                    val block = event["content_block"] as? JsonObject ?: return emptyList()
                    when (block.str("type")) {
                        "tool_use" -> {
                            val toolIndex = nextToolIndex++
                            toolIndexByBlock[index] = toolIndex
                            listOf(chunk(buildJsonObject {
                                put("tool_calls", JsonArray(listOf(buildJsonObject {
                                    put("index", toolIndex)
                                    put("id", block.str("id") ?: "")
                                    put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", block.str("name") ?: "")
                                        put("arguments", "")
                                    })
                                })))
                            }))
                        }
                        "text" -> block.str("text")?.takeIf { it.isNotEmpty() }
                            ?.let { listOf(chunk(buildJsonObject { put("content", it) })) }
                            .orEmpty()
                        "thinking" -> block.str("thinking")?.takeIf { it.isNotEmpty() }
                            ?.let { listOf(chunk(buildJsonObject { put("reasoning_content", it) })) }
                            .orEmpty()
                        else -> emptyList()
                    }
                }
                "content_block_delta" -> {
                    val index = event.intValue("index") ?: 0
                    val delta = event["delta"] as? JsonObject ?: return emptyList()
                    when (delta.str("type")) {
                        "text_delta" -> delta.str("text")?.takeIf { it.isNotEmpty() }
                            ?.let { listOf(chunk(buildJsonObject { put("content", it) })) }
                            .orEmpty()
                        "thinking_delta" -> delta.str("thinking")?.takeIf { it.isNotEmpty() }
                            ?.let { listOf(chunk(buildJsonObject { put("reasoning_content", it) })) }
                            .orEmpty()
                        "input_json_delta" -> {
                            val toolIndex = toolIndexByBlock[index] ?: return emptyList()
                            val partial = delta.str("partial_json") ?: ""
                            listOf(chunk(buildJsonObject {
                                put("tool_calls", JsonArray(listOf(buildJsonObject {
                                    put("index", toolIndex)
                                    put("function", buildJsonObject { put("arguments", partial) })
                                })))
                            }))
                        }
                        else -> emptyList()
                    }
                }
                "message_delta" -> {
                    val delta = event["delta"] as? JsonObject
                    val usage = event["usage"] as? JsonObject
                    outputTokens = usage.intValue("output_tokens") ?: outputTokens
                    listOf(chunk(
                        delta = JsonObject(emptyMap()),
                        finish = mapFinishReason(delta.str("stop_reason")),
                        includeUsage = true,
                    ))
                }
                else -> emptyList()
            }
        }

        private fun chunk(
            delta: JsonObject,
            finish: String? = null,
            includeUsage: Boolean = false,
        ): JsonObject = buildJsonObject {
            put("id", id)
            put("object", "chat.completion.chunk")
            put("created", created)
            put("model", virtualModel)
            put("choices", JsonArray(listOf(buildJsonObject {
                put("index", 0)
                put("delta", delta)
                put("finish_reason", finish)
            })))
            if (includeUsage) {
                put("usage", buildJsonObject {
                    put("prompt_tokens", inputTokens)
                    put("completion_tokens", outputTokens)
                    put("total_tokens", inputTokens + outputTokens)
                    if (cachedTokens > 0) {
                        put("prompt_tokens_details", buildJsonObject {
                            put("cached_tokens", cachedTokens)
                        })
                    }
                })
            }
        }

        private fun mapFinishReason(stopReason: String?): String? = when (stopReason) {
            null -> null
            "max_tokens" -> "length"
            "tool_use" -> "tool_calls"
            "refusal" -> "content_filter"
            else -> "stop"
        }
    }

    // ------------------------------------------------------------ OpenAI stream -> Anthropic

    /**
     * OpenAI `chat.completion.chunk` -> Anthropic SSE 事件。
     * `finish()` 负责收尾（content_block_stop / message_delta / message_stop），可安全重复调用。
     */
    class OpenAiStreamToAnthropicConverter(private val virtualModel: String) {

        private var messageId = "gateway-openai"
        private var created = System.currentTimeMillis() / 1000
        private var started = false
        private var completed = false
        private var nextBlockIndex = 0
        private var openBlockIndex = -1
        private var openBlockKind: String? = null
        private var openToolCallIndex = -1
        private var finish = "end_turn"
        private var inputTokens = 0
        private var outputTokens = 0
        private var cachedTokens = 0

        fun processChunk(chunk: JsonObject): List<Pair<String, JsonObject>> {
            val out = mutableListOf<Pair<String, JsonObject>>()
            if (completed) return out

            (chunk["usage"] as? JsonObject)?.let { readUsage(it) }
            if (!started) {
                chunk.str("id")?.let { messageId = it }
                (chunk["created"] as? JsonPrimitive)?.longOrNull?.let { created = it }
                out += "message_start" to messageStart()
                started = true
            }

            val choice = (chunk["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                ?: return out
            val delta = (choice["delta"] as? JsonObject)
                ?: (choice["message"] as? JsonObject)
                ?: JsonObject(emptyMap())

            delta.str("content")?.takeIf { it.isNotEmpty() }?.let { content ->
                ensureBlock(out, "text") {
                    contentBlockStart(openBlockIndex, buildJsonObject {
                        put("type", "text")
                        put("text", "")
                    })
                }
                out += "content_block_delta" to contentBlockDelta(openBlockIndex, buildJsonObject {
                    put("type", "text_delta")
                    put("text", content)
                })
            }

            val reasoning = delta.str("reasoning_content") ?: delta.str("reasoning")
            if (!reasoning.isNullOrEmpty()) {
                ensureBlock(out, "thinking") {
                    contentBlockStart(openBlockIndex, buildJsonObject {
                        put("type", "thinking")
                        put("thinking", "")
                    })
                }
                out += "content_block_delta" to contentBlockDelta(openBlockIndex, buildJsonObject {
                    put("type", "thinking_delta")
                    put("thinking", reasoning)
                })
            }

            val toolCalls = delta["tool_calls"] as? JsonArray
            if (toolCalls != null) {
                for (element in toolCalls) {
                    val call = element as? JsonObject ?: continue
                    val callIndex = call.intValue("index") ?: 0
                    val function = call["function"] as? JsonObject
                    if (openBlockKind != "tool" || openToolCallIndex != callIndex) {
                        closeOpenBlock(out)
                        openBlockIndex = nextBlockIndex++
                        openBlockKind = "tool"
                        openToolCallIndex = callIndex
                        out += "content_block_start" to contentBlockStart(openBlockIndex, buildJsonObject {
                            put("type", "tool_use")
                            put("id", call.str("id") ?: "call_$callIndex")
                            put("name", function?.str("name") ?: "")
                            put("input", JsonObject(emptyMap()))
                        })
                    }
                    function?.str("arguments")?.takeIf { it.isNotEmpty() }?.let { partial ->
                        out += "content_block_delta" to contentBlockDelta(openBlockIndex, buildJsonObject {
                            put("type", "input_json_delta")
                            put("partial_json", partial)
                        })
                    }
                }
            }

            choice.str("finish_reason")?.let {
                finish = mapFinishReason(it)
                closeOpenBlock(out)
            }
            return out
        }

        fun finish(): List<Pair<String, JsonObject>> {
            if (completed) return emptyList()
            val out = mutableListOf<Pair<String, JsonObject>>()
            if (!started) {
                out += "message_start" to messageStart()
                started = true
            }
            closeOpenBlock(out)
            out += "message_delta" to buildJsonObject {
                put("type", "message_delta")
                put("delta", buildJsonObject {
                    put("stop_reason", finish)
                    put("stop_sequence", JsonNull)
                })
                put("usage", buildJsonObject {
                    put("output_tokens", outputTokens)
                    if (cachedTokens > 0) put("cache_read_input_tokens", cachedTokens)
                })
            }
            out += "message_stop" to buildJsonObject { put("type", "message_stop") }
            completed = true
            return out
        }

        private inline fun ensureBlock(
            out: MutableList<Pair<String, JsonObject>>,
            kind: String,
            start: () -> JsonObject,
        ) {
            if (openBlockKind == kind) return
            closeOpenBlock(out)
            openBlockIndex = nextBlockIndex++
            openBlockKind = kind
            out += "content_block_start" to start()
        }

        private fun messageStart(): JsonObject = buildJsonObject {
            put("type", "message_start")
            put("message", buildJsonObject {
                put("id", messageId)
                put("type", "message")
                put("role", "assistant")
                put("model", virtualModel)
                put("content", JsonArray(emptyList()))
                put("stop_reason", JsonNull)
                put("stop_sequence", JsonNull)
                put("usage", buildJsonObject {
                    put("input_tokens", inputTokens)
                    put("output_tokens", 0)
                    if (cachedTokens > 0) put("cache_read_input_tokens", cachedTokens)
                })
            })
        }

        private fun closeOpenBlock(out: MutableList<Pair<String, JsonObject>>) {
            if (openBlockIndex < 0) return
            out += "content_block_stop" to buildJsonObject {
                put("type", "content_block_stop")
                put("index", openBlockIndex)
            }
            openBlockIndex = -1
            openBlockKind = null
            openToolCallIndex = -1
        }

        private fun contentBlockStart(index: Int, block: JsonObject): JsonObject = buildJsonObject {
            put("type", "content_block_start")
            put("index", index)
            put("content_block", block)
        }

        private fun contentBlockDelta(index: Int, delta: JsonObject): JsonObject = buildJsonObject {
            put("type", "content_block_delta")
            put("index", index)
            put("delta", delta)
        }

        private fun readUsage(usage: JsonObject) {
            usage.intValue("prompt_tokens")?.let { inputTokens = it }
            usage.intValue("completion_tokens")?.let { outputTokens = it }
            (usage["prompt_tokens_details"] as? JsonObject)
                .intValue("cached_tokens")
                ?.let { cachedTokens = it }
        }

        private fun mapFinishReason(reason: String?): String = when (reason) {
            "length" -> "max_tokens"
            "tool_calls", "function_call" -> "tool_use"
            "content_filter" -> "refusal"
            else -> "end_turn"
        }
    }
}

// 兼容顶层直接使用流式转换器的调用方。
internal typealias AnthropicStreamToOpenAiConverter = LocalGatewayProtocolTranslator.AnthropicStreamToOpenAiConverter
internal typealias OpenAiStreamToAnthropicConverter = LocalGatewayProtocolTranslator.OpenAiStreamToAnthropicConverter

// ------------------------------------------------------------ shared helpers

private fun textBlock(text: String): JsonObject = buildJsonObject {
    put("type", "text")
    put("text", text)
}

private fun appendBlocks(out: MutableList<JsonObject>, role: String, blocks: List<JsonElement>) {
    if (blocks.isEmpty()) return
    val last = out.lastOrNull()
    if (last != null && last.str("role") == role) {
        val existing = (last["content"] as? JsonArray)?.toList().orEmpty()
        out[out.lastIndex] = buildJsonObject {
            put("role", role)
            put("content", JsonArray(existing + blocks))
        }
    } else {
        out += buildJsonObject {
            put("role", role)
            put("content", JsonArray(blocks))
        }
    }
}

/** 连续 tool 消息合并进同一条 user 消息；tool_result 必须排在该消息内容最前面。 */
private fun appendToolResults(out: MutableList<JsonObject>, blocks: List<JsonElement>) {
    val last = out.lastOrNull()
    if (last != null && last.str("role") == "user") {
        val existing = (last["content"] as? JsonArray)?.toList().orEmpty()
        val onlyToolResults = existing.isNotEmpty() && existing.all {
            (it as? JsonObject)?.str("type") == "tool_result"
        }
        val merged = if (onlyToolResults) existing + blocks else blocks + existing
        out[out.lastIndex] = buildJsonObject {
            put("role", "user")
            put("content", JsonArray(merged))
        }
    } else {
        out += buildJsonObject {
            put("role", "user")
            put("content", JsonArray(blocks))
        }
    }
}

private fun openAiContentToAnthropicBlocks(content: JsonElement?): List<JsonElement> {
    val blocks = mutableListOf<JsonElement>()
    when (content) {
        null, is JsonNull -> Unit
        is JsonPrimitive -> content.contentOrNull?.takeIf { it.isNotEmpty() }?.let { blocks += textBlock(it) }
        is JsonArray -> for (element in content) {
            val part = element as? JsonObject
            if (part == null) {
                (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                    ?.let { blocks += textBlock(it) }
                continue
            }
            when (part.str("type")) {
                "image_url" -> openAiImageToAnthropicBlock(part)?.let { blocks += it }
                "image" -> {
                    val source = part["source"] as? JsonObject
                    val mediaType = source?.str("media_type")
                    val data = source?.str("data")
                    if (mediaType != null && data != null) {
                        blocks += buildJsonObject {
                            put("type", "image")
                            put("source", buildJsonObject {
                                put("type", "base64")
                                put("media_type", mediaType)
                                put("data", data)
                            })
                        }
                    }
                }
                else -> part.str("text")?.takeIf { it.isNotEmpty() }?.let { blocks += textBlock(it) }
            }
        }
        else -> Unit
    }
    return blocks
}

private fun openAiImageToAnthropicBlock(part: JsonObject): JsonObject? {
    val url = when (val raw = part["image_url"]) {
        is JsonPrimitive -> raw.contentOrNull
        is JsonObject -> raw.str("url")
        else -> null
    }?.takeIf { it.isNotEmpty() } ?: return null
    if (url.startsWith("data:")) {
        val comma = url.indexOf(',')
        if (comma <= 5) return null
        val mediaType = url.substring(5, comma).substringBefore(';').ifBlank { "image/png" }
        return buildJsonObject {
            put("type", "image")
            put("source", buildJsonObject {
                put("type", "base64")
                put("media_type", mediaType)
                put("data", url.substring(comma + 1))
            })
        }
    }
    return buildJsonObject {
        put("type", "image")
        put("source", buildJsonObject {
            put("type", "url")
            put("url", url)
        })
    }
}

private fun anthropicBlocksToOpenAiContent(blocks: List<JsonObject>): JsonElement {
    val parts = mutableListOf<JsonElement>()
    var hasImage = false
    for (block in blocks) {
        when (block.str("type")) {
            "image" -> {
                anthropicImageToOpenAiUrl(block)?.let { url ->
                    hasImage = true
                    parts += buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject { put("url", url) })
                    }
                }
            }
            else -> block.str("text")?.let {
                parts += buildJsonObject {
                    put("type", "text")
                    put("text", it)
                }
            }
        }
    }
    if (!hasImage) {
        return JsonPrimitive(parts.joinToString("") {
            ((it as? JsonObject)?.str("text") ?: "")
        })
    }
    return JsonArray(parts)
}

private fun anthropicImageToOpenAiUrl(block: JsonObject): String? {
    val source = block["source"] as? JsonObject ?: return null
    return when (source.str("type")) {
        "base64" -> "data:${source.str("media_type") ?: "image/png"};base64,${source.str("data") ?: ""}"
        "url" -> source.str("url")
        else -> null
    }
}

private fun anthropicSystemText(system: JsonElement?): String = when (system) {
    null, is JsonNull -> ""
    is JsonPrimitive -> system.contentOrNull.orEmpty()
    is JsonArray -> system.mapNotNull { element ->
        (element as? JsonObject)?.str("text") ?: (element as? JsonPrimitive)?.contentOrNull
    }.joinToString("\n")
    else -> ""
}

private fun openAiToolsToAnthropic(tools: JsonArray?): JsonArray? {
    if (tools == null) return null
    val converted = mutableListOf<JsonElement>()
    for (element in tools) {
        val tool = element as? JsonObject ?: continue
        val function = tool["function"] as? JsonObject ?: tool
        val name = function.str("name") ?: continue
        converted += buildJsonObject {
            put("name", name)
            function.str("description")?.let { put("description", it) }
            put("input_schema", function["parameters"] ?: emptySchema())
        }
    }
    return if (converted.isEmpty()) null else JsonArray(converted)
}

private fun openAiToolChoiceToAnthropic(choice: JsonElement?): JsonElement? = when (choice) {
    null, is JsonNull -> null
    is JsonPrimitive -> when (choice.contentOrNull) {
        "auto" -> buildJsonObject { put("type", "auto") }
        "none" -> buildJsonObject { put("type", "none") }
        "required" -> buildJsonObject { put("type", "any") }
        else -> null
    }
    is JsonObject -> {
        val function = choice["function"] as? JsonObject
        val name = function?.str("name") ?: choice.str("name")
        if (name == null) null else buildJsonObject {
            put("type", "tool")
            put("name", name)
        }
    }
    else -> null
}

private fun anthropicToolsToOpenAi(tools: JsonArray?): JsonArray? {
    if (tools == null) return null
    val converted = mutableListOf<JsonElement>()
    for (element in tools) {
        val tool = element as? JsonObject ?: continue
        val name = tool.str("name") ?: continue
        converted += buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", name)
                tool.str("description")?.let { put("description", it) }
                put("parameters", tool["input_schema"] ?: emptySchema())
            })
        }
    }
    return if (converted.isEmpty()) null else JsonArray(converted)
}

private fun anthropicToolChoiceToOpenAi(choice: JsonElement?): JsonElement? = when (choice) {
    null, is JsonNull -> null
    is JsonObject -> when (choice.str("type")) {
        "auto" -> JsonPrimitive("auto")
        "none" -> JsonPrimitive("none")
        "any" -> JsonPrimitive("required")
        "tool" -> {
            val name = choice.str("name")
            if (name == null) null else buildJsonObject {
                put("type", "function")
                put("function", buildJsonObject { put("name", name) })
            }
        }
        else -> null
    }
    else -> null
}

private fun stopToSequences(stop: JsonElement?): JsonArray? = when (stop) {
    null, is JsonNull -> null
    is JsonPrimitive -> stop.contentOrNull?.takeIf { it.isNotEmpty() }
        ?.let { JsonArray(listOf(JsonPrimitive(it))) }
    is JsonArray -> stop.takeIf { it.isNotEmpty() }
    else -> null
}

private fun anthropicStopToOpenAi(stop: JsonElement?): JsonElement? = when (stop) {
    null, is JsonNull -> null
    is JsonArray -> stop.takeIf { it.isNotEmpty() }
    is JsonPrimitive -> stop
    else -> null
}

private fun parseArguments(raw: String?): JsonObject {
    if (raw.isNullOrBlank()) return JsonObject(emptyMap())
    return runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        ?: JsonObject(emptyMap())
}

private fun emptySchema(): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", JsonObject(emptyMap()))
}

private fun anthropicStopToFinish(stopReason: String?): String = when (stopReason) {
    "max_tokens" -> "length"
    "tool_use" -> "tool_calls"
    "refusal" -> "content_filter"
    else -> "stop"
}

private fun openAiFinishToAnthropic(finishReason: String?): String = when (finishReason) {
    "length" -> "max_tokens"
    "tool_calls", "function_call" -> "tool_use"
    "content_filter" -> "refusal"
    else -> "end_turn"
}

private fun openAiUsageFromAnthropic(usage: JsonObject?): JsonObject {
    val input = usage.intValue("input_tokens") ?: 0
    val output = usage.intValue("output_tokens") ?: 0
    val cacheRead = usage.intValue("cache_read_input_tokens") ?: 0
    val cacheCreation = usage.intValue("cache_creation_input_tokens") ?: 0
    return buildJsonObject {
        put("prompt_tokens", input)
        put("completion_tokens", output)
        put("total_tokens", input + output)
        if (cacheRead > 0 || cacheCreation > 0) {
            put("prompt_tokens_details", buildJsonObject {
                put("cached_tokens", cacheRead)
                put("cache_creation_tokens", cacheCreation)
            })
        }
    }
}

private fun anthropicUsageFromOpenAi(usage: JsonObject?): JsonObject {
    val input = usage.intValue("prompt_tokens") ?: 0
    val output = usage.intValue("completion_tokens") ?: 0
    val cached = (usage?.get("prompt_tokens_details") as? JsonObject).intValue("cached_tokens") ?: 0
    return buildJsonObject {
        put("input_tokens", input)
        put("output_tokens", output)
        if (cached > 0) put("cache_read_input_tokens", cached)
    }
}

private fun textOf(content: JsonElement?): String = when (content) {
    null, is JsonNull -> ""
    is JsonPrimitive -> content.contentOrNull.orEmpty()
    is JsonArray -> content.joinToString("") { element ->
        (element as? JsonObject)?.str("text")
            ?: (element as? JsonPrimitive)?.contentOrNull.orEmpty()
    }
    else -> ""
}

private fun JsonObject?.str(key: String): String? {
    val element = this?.get(key) ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.contentOrNull
}

private fun JsonObject?.intValue(key: String): Int? {
    val element = this?.get(key) ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.intOrNull
}

private fun JsonObject?.booleanValue(key: String): Boolean? {
    val element = this?.get(key) ?: return null
    if (element is JsonNull) return null
    return (element as? JsonPrimitive)?.booleanOrNull
}
