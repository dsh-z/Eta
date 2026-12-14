package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * OpenAI Responses API (`/v1/responses`) 与 Gemini (`generateContent` / `streamGenerateContent`)
 * 相对 OpenAI Chat Completions 的协议转换。
 *
 * 纯 JVM，仅依赖 kotlinx.serialization。所有函数返回的始终是目标协议的 JSON 形状；
 * 上游出错时同形状写出 `error` 字段（Chat 形状为 `{"error":{"message":...}}`），
 * HTTP 状态码由调用方决定。
 */
internal object LocalGatewayExtraProtocolTranslator {

    private val lenientJson = Json { isLenient = true; ignoreUnknownKeys = true }

    private const val DONE = "[DONE]"

    // ------------------------------------------------------------------ basics

    /** 仅用于解析 SSE `data:` 负载；空串、`[DONE]` 或非 JSON 对象返回 null。 */
    fun parseSseData(data: String): JsonObject? {
        val trimmed = data.trim()
        if (trimmed.isEmpty() || trimmed == DONE) return null
        return runCatching { lenientJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
    }

    /** 从 `{"error": {...}}` 中取错误文本；没有错误返回 null。 */
    fun errorMessageOf(payload: JsonObject): String? {
        val error = payload["error"] ?: return null
        if (error is JsonPrimitive) return error.content.ifEmpty { "upstream error" }
        val obj = error as? JsonObject ?: return "upstream error"
        return obj.text("message") ?: error.toString()
    }

    private fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

    private fun JsonObject.text(vararg keys: String): String? {
        for (key in keys) {
            val value = this[key] as? JsonPrimitive ?: continue
            if (value === JsonNull) continue
            if (value.isString) {
                if (value.content.isNotEmpty()) return value.content
            } else {
                return value.content
            }
        }
        return null
    }

    private fun JsonObject.int(vararg keys: String): Int? {
        for (key in keys) {
            val value = this[key] as? JsonPrimitive ?: continue
            if (value === JsonNull || value.isString) continue
            return value.intOrNull
        }
        return null
    }

    private fun JsonElement.plainText(): String = when (this) {
        is JsonPrimitive -> content
        is JsonArray -> joinToString(separator = "") { it.plainText() }
        is JsonObject -> text("text") ?: this["content"]?.plainText() ?: toString()
    }

    private fun parseArguments(raw: JsonElement?): JsonObject = when (raw) {
        null, is JsonNull -> JsonObject(emptyMap())
        is JsonObject -> raw
        else -> raw.plainText().trim().takeIf { it.isNotEmpty() }?.let { text ->
            runCatching { lenientJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
        } ?: JsonObject(emptyMap())
    }

    private fun argumentsText(raw: JsonElement?): String = when (raw) {
        null, JsonNull -> "{}"
        is JsonPrimitive -> raw.content.ifBlank { "{}" }
        else -> raw.toString()
    }

    private fun newId(prefix: String): String = prefix + UUID.randomUUID().toString().replace("-", "").take(24)

    private fun shortId(prefix: String, data: String): String = prefix + data.hashCode().toUInt().toString(16)

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    private fun chatRole(raw: String?): String = when (raw) {
        "assistant", "model" -> "assistant"
        "system", "developer" -> "system"
        "tool", "function" -> "tool"
        else -> "user"
    }

    private fun textMessage(role: String, text: String): JsonObject = JsonObject(
        mapOf(
            "role" to JsonPrimitive(role),
            "content" to JsonPrimitive(text),
        ),
    )

    private fun chatToolCall(callId: String, name: String, arguments: String): JsonObject = JsonObject(
        mapOf(
            "id" to JsonPrimitive(callId),
            "type" to JsonPrimitive("function"),
            "function" to JsonObject(
                mapOf(
                    "name" to JsonPrimitive(name),
                    "arguments" to JsonPrimitive(arguments),
                ),
            ),
        ),
    )

    private fun emptyObjectSchema(): JsonObject = JsonObject(
        mapOf(
            "type" to JsonPrimitive("object"),
            "properties" to JsonObject(emptyMap()),
        ),
    )

    /** 文本消息的 content 既可能是字符串，也可能是 `[{type:"text",text:...}]` 数组。 */
    private fun chatContentText(content: JsonElement?): String = when (content) {
        null, is JsonNull -> ""
        is JsonPrimitive -> content.content
        is JsonArray -> buildString {
            for (part in content) {
                val entry = part.asObjectOrNull()
                if (entry == null) append(part.plainText()) else append(entry.text("text") ?: "")
            }
        }
        else -> (content as JsonObject).text("text") ?: ""
    }

    private fun chatUsage(usage: JsonObject?): JsonObject {
        val prompt = usage?.int("prompt_tokens") ?: 0
        val completion = usage?.int("completion_tokens") ?: 0
        return JsonObject(
            mapOf(
                "prompt_tokens" to JsonPrimitive(prompt),
                "completion_tokens" to JsonPrimitive(completion),
                "total_tokens" to JsonPrimitive(usage?.int("total_tokens") ?: (prompt + completion)),
            ),
        )
    }

    // ============================================================ Responses API

    fun openAiResponsesToChatRequest(payload: JsonObject, modelId: String): JsonObject {
        errorMessageOf(payload)?.let { message -> return chatError(message) }

        val messages = mutableListOf<JsonObject>()
        payload["instructions"]?.plainText()?.takeIf { it.isNotEmpty() }?.let { messages += textMessage("system", it) }

        when (val input = payload["input"]) {
            null, is JsonNull -> Unit
            is JsonPrimitive -> input.content.takeIf { it.isNotEmpty() }?.let { messages += textMessage("user", it) }
            is JsonArray -> for (element in input) {
                element.asObjectOrNull()?.let { appendResponsesItem(messages, it) }
            }
            is JsonObject -> appendResponsesItem(messages, input)
        }

        val fields = linkedMapOf<String, JsonElement>()
        fields["model"] = JsonPrimitive(modelId)
        fields["messages"] = JsonArray(messages.toList())
        payload.int("max_output_tokens")?.let { fields["max_tokens"] = JsonPrimitive(it) }
        for (key in listOf("temperature", "top_p", "stream")) {
            val value = payload[key] as? JsonPrimitive ?: continue
            if (value !== JsonNull) fields[key] = value
        }
        (payload["tools"] as? JsonArray)?.let { tools ->
            val converted = responsesToolsToChat(tools)
            if (converted.isNotEmpty()) fields["tools"] = JsonArray(converted)
        }
        payload["tool_choice"]?.let { choice ->
            if (choice !is JsonNull) fields["tool_choice"] = responsesToolChoiceToChat(choice)
        }
        return JsonObject(fields)
    }

    private fun chatError(message: String): JsonObject = JsonObject(
        mapOf("error" to JsonObject(mapOf("message" to JsonPrimitive(message)))),
    )

    private fun appendResponsesItem(messages: MutableList<JsonObject>, item: JsonObject) {
        when (item.text("type")) {
            null, "message", "input_message" -> {
                val text = responsesContentText(item["content"])
                if (text.isNotEmpty()) messages += textMessage(chatRole(item.text("role")), text)
            }
            "function_call" -> appendFunctionCall(
                messages,
                item.text("call_id", "id") ?: newId("call_"),
                item.text("name") ?: "",
                argumentsText(item["arguments"]),
            )
            "function_call_output" -> messages += JsonObject(
                mapOf(
                    "role" to JsonPrimitive("tool"),
                    "tool_call_id" to JsonPrimitive(item.text("call_id") ?: newId("call_")),
                    "content" to JsonPrimitive(item["output"]?.plainText() ?: ""),
                ),
            )
            else -> Unit
        }
    }

    /** 同一轮连续的 function_call 合并进同一条 assistant 消息的 tool_calls。 */
    private fun appendFunctionCall(messages: MutableList<JsonObject>, callId: String, name: String, arguments: String) {
        val last = messages.lastOrNull()
        val call = chatToolCall(callId, name, arguments)
        val existing = last?.get("tool_calls") as? JsonArray
        if (last != null && last.text("role") == "assistant" && existing != null) {
            messages[messages.lastIndex] = JsonObject(
                mapOf(
                    "role" to JsonPrimitive("assistant"),
                    "tool_calls" to JsonArray(existing.toList() + call),
                ),
            )
            return
        }
        messages += JsonObject(
            mapOf(
                "role" to JsonPrimitive("assistant"),
                "content" to JsonNull,
                "tool_calls" to JsonArray(listOf(call)),
            ),
        )
    }

    private fun responsesContentText(content: JsonElement?): String = when (content) {
        null, is JsonNull -> ""
        is JsonPrimitive -> content.content
        is JsonArray -> buildString {
            for (part in content) {
                val entry = part.asObjectOrNull()
                if (entry == null) append(part.plainText()) else append(entry.text("text") ?: "")
            }
        }
        else -> (content as JsonObject).text("text") ?: ""
    }

    private fun responsesToolsToChat(tools: JsonArray): List<JsonElement> {
        val converted = mutableListOf<JsonElement>()
        for (element in tools) {
            val tool = element.asObjectOrNull() ?: continue
            val function = tool["function"] as? JsonObject
            // 内置工具（web_search 等）Chat 无法表达，跳过。
            if (tool.text("type") != "function" && function == null) continue
            val name = tool.text("name") ?: function?.text("name") ?: continue
            val fields = linkedMapOf<String, JsonElement>("name" to JsonPrimitive(name))
            (tool.text("description") ?: function?.text("description"))?.let { fields["description"] = JsonPrimitive(it) }
            fields["parameters"] = tool["parameters"] ?: function?.get("parameters") ?: emptyObjectSchema()
            converted += JsonObject(
                mapOf(
                    "type" to JsonPrimitive("function"),
                    "function" to JsonObject(fields),
                ),
            )
        }
        return converted
    }

    private fun responsesToolChoiceToChat(choice: JsonElement): JsonElement = when (choice) {
        is JsonPrimitive -> JsonPrimitive(choice.content)
        is JsonObject -> choice.text("name")?.let { name ->
            JsonObject(
                mapOf(
                    "type" to JsonPrimitive("function"),
                    "function" to JsonObject(mapOf("name" to JsonPrimitive(name))),
                ),
            )
        } ?: JsonPrimitive("auto")
        else -> JsonPrimitive("auto")
    }

    fun openAiChatToResponsesResponse(payload: JsonObject, virtualModel: String): JsonObject {
        val responseId = newId("resp_")
        errorMessageOf(payload)?.let { message ->
            return JsonObject(
                mapOf(
                    "id" to JsonPrimitive(responseId),
                    "object" to JsonPrimitive("response"),
                    "created_at" to JsonPrimitive(nowSeconds()),
                    "status" to JsonPrimitive("failed"),
                    "model" to JsonPrimitive(virtualModel),
                    "output" to JsonArray(emptyList()),
                    "error" to JsonObject(
                        mapOf(
                            "code" to JsonPrimitive("upstream_error"),
                            "message" to JsonPrimitive(message),
                        ),
                    ),
                ),
            )
        }

        val message = (payload["choices"] as? JsonArray)
            ?.firstOrNull()
            ?.asObjectOrNull()
            ?.get("message") as? JsonObject
        val output = mutableListOf<JsonObject>()
        message?.text("reasoning_content", "reasoning")?.let { reasoning ->
            output += reasoningItemJson(reasoning, shortId("rs_", reasoning), "completed")
        }
        val content = chatContentText(message?.get("content"))
        if (content.isNotEmpty()) output += messageItemJson(content, shortId("msg_", content), "completed")
        (message?.get("tool_calls") as? JsonArray)?.let { calls ->
            for (element in calls) {
                val call = element.asObjectOrNull() ?: continue
                val function = call["function"] as? JsonObject
                output += functionCallItemJson(
                    callId = call.text("id") ?: newId("call_"),
                    name = function?.text("name") ?: "",
                    arguments = argumentsText(function?.get("arguments")),
                    status = "completed",
                )
            }
        }

        return JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive(responseId),
                "object" to JsonPrimitive("response"),
                "created_at" to JsonPrimitive(nowSeconds()),
                "status" to JsonPrimitive("completed"),
                "model" to JsonPrimitive(virtualModel),
                "output" to JsonArray(output.toList()),
                "usage" to responsesUsage(payload["usage"] as? JsonObject),
            ),
        )
    }

    private fun responsesUsage(usage: JsonObject?): JsonObject {
        val input = usage?.int("prompt_tokens", "input_tokens") ?: 0
        val output = usage?.int("completion_tokens", "output_tokens") ?: 0
        return JsonObject(
            mapOf(
                "input_tokens" to JsonPrimitive(input),
                "input_tokens_details" to JsonObject(mapOf("cached_tokens" to JsonPrimitive(usage?.int("cached_tokens") ?: 0))),
                "output_tokens" to JsonPrimitive(output),
                "output_tokens_details" to JsonObject(mapOf("reasoning_tokens" to JsonPrimitive(usage?.int("reasoning_tokens") ?: 0))),
                "total_tokens" to JsonPrimitive(usage?.int("total_tokens") ?: (input + output)),
            ),
        )
    }

    fun summaryTextPart(text: String): JsonObject = JsonObject(
        mapOf(
            "type" to JsonPrimitive("summary_text"),
            "text" to JsonPrimitive(text),
        ),
    )

    fun outputTextPart(text: String): JsonObject = JsonObject(
        mapOf(
            "type" to JsonPrimitive("output_text"),
            "text" to JsonPrimitive(text),
            "annotations" to JsonArray(emptyList()),
        ),
    )

    fun reasoningItemJson(
        text: String,
        id: String,
        status: String = "in_progress",
        summary: String? = text,
    ): JsonObject {
        val fields = linkedMapOf<String, JsonElement>(
            "type" to JsonPrimitive("reasoning"),
            "id" to JsonPrimitive(id),
            "summary" to JsonArray(summary?.let { listOf(summaryTextPart(it)) } ?: emptyList()),
        )
        if (status == "completed") fields["status"] = JsonPrimitive(status)
        return JsonObject(fields)
    }

    fun messageItemJson(text: String, id: String, status: String): JsonObject {
        val fields = linkedMapOf<String, JsonElement>(
            "type" to JsonPrimitive("message"),
            "id" to JsonPrimitive(id),
            "role" to JsonPrimitive("assistant"),
            "content" to JsonArray(if (text.isEmpty()) emptyList() else listOf(outputTextPart(text))),
        )
        if (status.isNotEmpty()) fields["status"] = JsonPrimitive(status)
        return JsonObject(fields)
    }

    fun functionCallItemJson(
        callId: String,
        name: String,
        arguments: String?,
        status: String,
        id: String = shortId("fc_", callId),
    ): JsonObject {
        val fields = linkedMapOf<String, JsonElement>(
            "type" to JsonPrimitive("function_call"),
            "id" to JsonPrimitive(id),
            "call_id" to JsonPrimitive(callId),
        )
        if (name.isNotEmpty()) fields["name"] = JsonPrimitive(name)
        if (arguments != null) fields["arguments"] = JsonPrimitive(arguments)
        if (status.isNotEmpty()) fields["status"] = JsonPrimitive(status)
        return JsonObject(fields)
    }

    // --------------------------------------------- Chat stream -> Responses

    /**
     * 把上游 Chat 流式 chunk 转成 Responses API 事件序列。
     *
     * `processChunk` 逐块产出增量事件；上游 `[DONE]` 后调用一次 `finish`，补齐 done 事件并产出
     * `response.completed`（上游出错时为 `response.failed`）。
     */
    class OpenAiChatStreamToResponsesConverter(private val virtualModel: String) {
        private val responseId = newId("resp_")
        private val createdAt = nowSeconds()

        private var sequence = 0
        private var createdSent = false
        private var finalized = false

        private var reasoningOpen = false
        private var reasoningIndex = 0
        private var reasoningBuffer = StringBuilder()
        private var reasoningItemId = ""

        private var textOpen = false
        private var textIndex = 0
        private var textBuffer = StringBuilder()
        private var textItemId = ""

        private val toolStates = LinkedHashMap<Int, ToolCallState>()

        private var finishReason: String? = null
        private var usage: JsonObject? = null
        private var failure: String? = null

        fun processChunk(chunk: JsonObject): List<Pair<String, JsonObject>> {
            if (finalized) return emptyList()
            val events = mutableListOf<Pair<String, JsonObject>>()
            ensureCreated(events)

            errorMessageOf(chunk)?.let { message ->
                failure = message
                return events
            }
            (chunk["usage"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.let { usage = it }
            val choice = (chunk["choices"] as? JsonArray)?.firstOrNull()?.asObjectOrNull() ?: return events
            val delta = choice["delta"] as? JsonObject

            val reasoning = delta?.text("reasoning_content", "reasoning")
            if (!reasoning.isNullOrEmpty()) {
                if (!reasoningOpen) {
                    reasoningOpen = true
                    reasoningIndex = outputItemCount()
                    reasoningBuffer = StringBuilder()
                    reasoningItemId = newId("rs_")
                    events += "response.output_item.added" to buildJsonObject {
                        put("type", "response.output_item.added")
                        put("sequence_number", nextSequence())
                        put("output_index", reasoningIndex)
                        put("item", reasoningItemJson("", reasoningItemId, "in_progress", summary = null))
                    }
                    events += "response.reasoning_summary_part.added" to buildJsonObject {
                        put("type", "response.reasoning_summary_part.added")
                        put("sequence_number", nextSequence())
                        put("item_id", reasoningItemId)
                        put("output_index", reasoningIndex)
                        put("summary_index", 0)
                        put("part", summaryTextPart(""))
                    }
                }
                events += "response.reasoning.delta" to buildJsonObject {
                    put("type", "response.reasoning.delta")
                    put("sequence_number", nextSequence())
                    put("item_id", reasoningItemId)
                    put("output_index", reasoningIndex)
                    put("summary_index", 0)
                    put("delta", reasoning)
                }
                events += "response.reasoning_summary_text.delta" to buildJsonObject {
                    put("type", "response.reasoning_summary_text.delta")
                    put("sequence_number", nextSequence())
                    put("item_id", reasoningItemId)
                    put("output_index", reasoningIndex)
                    put("summary_index", 0)
                    put("delta", reasoning)
                }
                reasoningBuffer.append(reasoning)
            }

            delta?.get("content")?.let { contentDeltaText(it) }?.let { text ->
                if (!textOpen) {
                    textOpen = true
                    textIndex = outputItemCount()
                    textBuffer = StringBuilder()
                    textItemId = newId("msg_")
                    events += "response.output_item.added" to buildJsonObject {
                        put("type", "response.output_item.added")
                        put("sequence_number", nextSequence())
                        put("output_index", textIndex)
                        put("item", messageItemJson("", textItemId, "in_progress"))
                    }
                    events += "response.content_part.added" to buildJsonObject {
                        put("type", "response.content_part.added")
                        put("sequence_number", nextSequence())
                        put("item_id", textItemId)
                        put("output_index", textIndex)
                        put("content_index", 0)
                        put("part", outputTextPart(""))
                    }
                }
                events += "response.output_text.delta" to buildJsonObject {
                    put("type", "response.output_text.delta")
                    put("sequence_number", nextSequence())
                    put("item_id", textItemId)
                    put("output_index", textIndex)
                    put("content_index", 0)
                    put("delta", text)
                }
                textBuffer.append(text)
            }

            (delta?.get("tool_calls") as? JsonArray)?.let { calls ->
                for (element in calls) {
                    val call = element.asObjectOrNull() ?: continue
                    val index = call.int("index") ?: 0
                    val function = call["function"] as? JsonObject
                    val state = toolStates.getOrPut(index) {
                        val createdState = ToolCallState(
                            callId = call.text("id") ?: newId("call_"),
                            name = function?.text("name") ?: "",
                            outputIndex = outputItemCount() + toolStates.size,
                            itemId = newId("fc_"),
                        )
                        events += "response.output_item.added" to buildJsonObject {
                            put("type", "response.output_item.added")
                            put("sequence_number", nextSequence())
                            put("output_index", createdState.outputIndex)
                            put("item", functionCallItemJson(createdState.callId, createdState.name, "", "in_progress", createdState.itemId))
                        }
                        createdState
                    }
                    if (state.name.isEmpty()) state.name = function?.text("name") ?: ""
                    val arguments = function?.get("arguments")?.plainText() ?: ""
                    if (arguments.isNotEmpty()) {
                        state.arguments.append(arguments)
                        events += "response.function_call_arguments.delta" to buildJsonObject {
                            put("type", "response.function_call_arguments.delta")
                            put("sequence_number", nextSequence())
                            put("item_id", state.itemId)
                            put("output_index", state.outputIndex)
                            put("delta", arguments)
                        }
                    }
                }
            }

            choice.text("finish_reason")?.let { finishReason = it }
            return events
        }

        fun finish(): List<Pair<String, JsonObject>> {
            if (finalized) return emptyList()
            finalized = true
            val events = mutableListOf<Pair<String, JsonObject>>()
            ensureCreated(events)

            val output = mutableListOf<JsonObject>()
            if (reasoningOpen) {
                val text = reasoningBuffer.toString()
                val item = reasoningItemJson(text, reasoningItemId, "completed")
                output += item
                events += "response.reasoning_summary_text.done" to buildJsonObject {
                    put("type", "response.reasoning_summary_text.done")
                    put("sequence_number", nextSequence())
                    put("item_id", reasoningItemId)
                    put("output_index", reasoningIndex)
                    put("summary_index", 0)
                    put("text", text)
                }
                events += "response.output_item.done" to buildJsonObject {
                    put("type", "response.output_item.done")
                    put("sequence_number", nextSequence())
                    put("output_index", reasoningIndex)
                    put("item", item)
                }
            }
            if (textOpen) {
                val text = textBuffer.toString()
                val item = messageItemJson(text, textItemId, "completed")
                output += item
                events += "response.output_text.done" to buildJsonObject {
                    put("type", "response.output_text.done")
                    put("sequence_number", nextSequence())
                    put("item_id", textItemId)
                    put("output_index", textIndex)
                    put("content_index", 0)
                    put("text", text)
                }
                events += "response.content_part.done" to buildJsonObject {
                    put("type", "response.content_part.done")
                    put("sequence_number", nextSequence())
                    put("item_id", textItemId)
                    put("output_index", textIndex)
                    put("content_index", 0)
                    put("part", outputTextPart(text))
                }
                events += "response.output_item.done" to buildJsonObject {
                    put("type", "response.output_item.done")
                    put("sequence_number", nextSequence())
                    put("output_index", textIndex)
                    put("item", item)
                }
            }
            for (state in toolStates.values.sortedBy { it.outputIndex }) {
                val arguments = state.arguments.toString().ifBlank { "{}" }
                val item = functionCallItemJson(state.callId, state.name, arguments, "completed", state.itemId)
                output += item
                events += "response.function_call_arguments.done" to buildJsonObject {
                    put("type", "response.function_call_arguments.done")
                    put("sequence_number", nextSequence())
                    put("item_id", state.itemId)
                    put("output_index", state.outputIndex)
                    put("arguments", arguments)
                }
                events += "response.output_item.done" to buildJsonObject {
                    put("type", "response.output_item.done")
                    put("sequence_number", nextSequence())
                    put("output_index", state.outputIndex)
                    put("item", item)
                }
            }

            failure?.let { message ->
                events += "response.failed" to buildJsonObject {
                    put("type", "response.failed")
                    put("sequence_number", nextSequence())
                    put(
                        "response",
                        JsonObject(
                            linkedMapOf(
                                "id" to JsonPrimitive(responseId),
                                "object" to JsonPrimitive("response"),
                                "created_at" to JsonPrimitive(createdAt),
                                "status" to JsonPrimitive("failed"),
                                "model" to JsonPrimitive(virtualModel),
                                "output" to JsonArray(output.toList()),
                                "error" to JsonObject(
                                    mapOf(
                                        "code" to JsonPrimitive("upstream_error"),
                                        "message" to JsonPrimitive(message),
                                    ),
                                ),
                            ),
                        ),
                    )
                }
                return events
            }

            val incompleteReason = when (finishReason) {
                "length" -> "max_output_tokens"
                "content_filter" -> "content_filter"
                else -> null
            }
            events += "response.completed" to buildJsonObject {
                put("type", "response.completed")
                put("sequence_number", nextSequence())
                put(
                    "response",
                    JsonObject(
                        linkedMapOf(
                            "id" to JsonPrimitive(responseId),
                            "object" to JsonPrimitive("response"),
                            "created_at" to JsonPrimitive(createdAt),
                            "status" to JsonPrimitive(if (incompleteReason == null) "completed" else "incomplete"),
                            "model" to JsonPrimitive(virtualModel),
                            "output" to JsonArray(output.toList()),
                            "usage" to responsesUsage(usage),
                        ),
                    ).let { response ->
                        if (incompleteReason == null) response else JsonObject(
                            response.toMutableMap().apply {
                                put("incomplete_details", JsonObject(mapOf("reason" to JsonPrimitive(incompleteReason))))
                            },
                        )
                    },
                )
            }
            return events
        }

        private fun ensureCreated(events: MutableList<Pair<String, JsonObject>>) {
            if (createdSent) return
            createdSent = true
            events += "response.created" to buildJsonObject {
                put("type", "response.created")
                put("sequence_number", nextSequence())
                put(
                    "response",
                    JsonObject(
                        linkedMapOf(
                            "id" to JsonPrimitive(responseId),
                            "object" to JsonPrimitive("response"),
                            "created_at" to JsonPrimitive(createdAt),
                            "status" to JsonPrimitive("in_progress"),
                            "model" to JsonPrimitive(virtualModel),
                            "output" to JsonArray(emptyList()),
                        ),
                    ),
                )
            }
        }

        private fun contentDeltaText(content: JsonElement): String? = when (content) {
            is JsonPrimitive -> content.content.takeIf { it.isNotEmpty() }
            is JsonArray -> buildString {
                for (part in content) part.asObjectOrNull()?.text("text")?.let { append(it) }
            }.takeIf { it.isNotEmpty() }
            is JsonObject -> content.text("text")?.takeIf { it.isNotEmpty() }
        }

        private fun outputItemCount(): Int =
            (if (reasoningOpen) 1 else 0) + (if (textOpen) 1 else 0) + toolStates.size

        private fun nextSequence(): Int = sequence++

        private class ToolCallState(
            val callId: String,
            var name: String,
            val outputIndex: Int,
            val itemId: String,
        ) {
            val arguments = StringBuilder()
        }
    }

    // ================================================================== Gemini

    fun openAiChatToGeminiRequest(payload: JsonObject, modelId: String): JsonObject {
        errorMessageOf(payload)?.let { message -> return geminiError(message) }

        val systemParts = mutableListOf<JsonObject>()
        val contents = mutableListOf<JsonObject>()
        var pendingUserParts = mutableListOf<JsonObject>()
        var pendingCalls = mutableListOf<JsonObject>()
        var pendingToolParts = mutableListOf<JsonObject>()

        fun flushFunctionCalls() {
            if (pendingCalls.isNotEmpty()) {
                contents += contentOf("model", pendingCalls.toList())
                pendingCalls = mutableListOf()
            }
            if (pendingToolParts.isNotEmpty()) {
                contents += contentOf("user", pendingToolParts.toList())
                pendingToolParts = mutableListOf()
            }
        }

        fun flushPending() {
            if (pendingUserParts.isNotEmpty()) {
                contents += contentOf("user", pendingUserParts.toList())
                pendingUserParts = mutableListOf()
            }
            flushFunctionCalls()
        }

        (payload["messages"] as? JsonArray)?.let { messages ->
            for (element in messages) {
                val message = element.asObjectOrNull() ?: continue
                when (chatRole(message.text("role"))) {
                    "system" -> systemParts += textPart(chatContentText(message["content"]))
                    "user" -> pendingUserParts += textPart(chatContentText(message["content"]))
                    "assistant" -> {
                        flushPending()
                        val text = chatContentText(message["content"])
                        val calls = (message["tool_calls"] as? JsonArray)?.let { callsArray ->
                            callsArray.mapNotNull { callElement ->
                                val call = callElement.asObjectOrNull() ?: return@mapNotNull null
                                val function = call["function"] as? JsonObject
                                functionCallPart(function?.text("name") ?: "", parseArguments(function?.get("arguments")))
                            }
                        }.orEmpty()
                        if (text.isNotEmpty() || calls.isNotEmpty()) {
                            val parts = mutableListOf<JsonObject>()
                            if (text.isNotEmpty()) parts += textPart(text)
                            parts += calls
                            contents += contentOf("model", parts)
                        }
                    }
                    "tool" -> {
                        flushPending()
                        val content = message["content"]
                        val parsed = parseArguments(content)
                        val response = if (parsed.isEmpty() && content is JsonPrimitive && content.content.isNotBlank()) {
                            JsonObject(mapOf("result" to JsonPrimitive(content.content)))
                        } else {
                            parsed
                        }
                        val name = message.text("name") ?: message.text("tool_call_id") ?: ""
                        pendingToolParts += JsonObject(
                            mapOf(
                                "functionResponse" to JsonObject(
                                    linkedMapOf(
                                        "name" to JsonPrimitive(name),
                                        "response" to response,
                                    ),
                                ),
                            ),
                        )
                    }
                    else -> pendingUserParts += textPart(chatContentText(message["content"]))
                }
            }
        }
        if (systemParts.isEmpty()) {
            payload["developer_instructions"]?.plainText()?.takeIf { it.isNotEmpty() }?.let { systemParts += textPart(it) }
        }
        flushPending()

        val fields = linkedMapOf<String, JsonElement>("contents" to JsonArray(contents.toList()))
        if (systemParts.isNotEmpty()) {
            fields["systemInstruction"] = JsonObject(mapOf("parts" to JsonArray(systemParts.toList())))
        }
        geminiFunctionDeclarations(payload)?.let { declarations ->
            fields["tools"] = JsonArray(listOf(JsonObject(mapOf("functionDeclarations" to declarations))))
        }
        buildGenerationConfig(payload)?.let { fields["generationConfig"] = it }
        return JsonObject(fields)
    }

    private fun geminiError(message: String): JsonObject = JsonObject(
        mapOf(
            "error" to JsonObject(
                linkedMapOf(
                    "code" to JsonPrimitive(502),
                    "message" to JsonPrimitive(message),
                    "status" to JsonPrimitive("UNAVAILABLE"),
                ),
            ),
        ),
    )

    private fun textPart(text: String): JsonObject = JsonObject(mapOf("text" to JsonPrimitive(text)))

    private fun thoughtPart(text: String): JsonObject = JsonObject(
        linkedMapOf(
            "text" to JsonPrimitive(text),
            "thought" to JsonPrimitive(true),
        ),
    )

    private fun functionCallPart(name: String, args: JsonObject): JsonObject = JsonObject(
        mapOf(
            "functionCall" to JsonObject(
                linkedMapOf(
                    "name" to JsonPrimitive(name),
                    "args" to args,
                ),
            ),
        ),
    )

    private fun contentOf(role: String, parts: List<JsonObject>): JsonObject = JsonObject(
        linkedMapOf(
            "role" to JsonPrimitive(role),
            "parts" to JsonArray(parts.toList()),
        ),
    )

    private fun geminiFunctionDeclarations(payload: JsonObject): JsonArray? {
        val tools = payload["tools"] as? JsonArray ?: return null
        val declarations = mutableListOf<JsonObject>()
        for (element in tools) {
            val tool = element.asObjectOrNull() ?: continue
            if (tool.text("type") != null && tool.text("type") != "function") continue
            val function = tool["function"] as? JsonObject
            val name = function?.text("name") ?: tool.text("name") ?: continue
            val fields = linkedMapOf<String, JsonElement>("name" to JsonPrimitive(name))
            (function?.text("description") ?: tool.text("description"))?.let { fields["description"] = JsonPrimitive(it) }
            fields["parameters"] = function?.get("parameters") ?: tool["parameters"] ?: emptyObjectSchema()
            declarations += JsonObject(fields)
        }
        return if (declarations.isEmpty()) null else JsonArray(declarations.toList())
    }

    private fun buildGenerationConfig(payload: JsonObject): JsonObject? {
        val config = mutableMapOf<String, JsonElement>()
        for (key in listOf("temperature", "top_p", "max_tokens", "max_completion_tokens", "n", "stop")) {
            val value = payload[key] as? JsonPrimitive ?: continue
            if (value === JsonNull) continue
            when (key) {
                "temperature" -> config["temperature"] = value
                "top_p" -> config["topP"] = value
                "max_tokens", "max_completion_tokens" -> config["maxOutputTokens"] = value
                "n" -> if ((value.intOrNull ?: 1) > 1) config["candidateCount"] = value
                "stop" -> {
                    val raw = payload["stop"]
                    config["stopSequences"] = when {
                        raw is JsonArray -> raw
                        value.isString -> JsonArray(listOf(JsonPrimitive(value.content)))
                        else -> continue
                    }
                }
            }
        }
        return if (config.isEmpty()) null else JsonObject(config.toMap())
    }

    fun geminiToOpenAiChatRequest(payload: JsonObject, modelId: String): JsonObject {
        errorMessageOf(payload)?.let { message -> return chatError(message) }

        val messages = mutableListOf<JsonObject>()
        (payload["systemInstruction"] as? JsonObject)?.let { instruction ->
            val text = geminiPartsText(instruction["parts"], includeThoughts = false)
            if (text.isNotEmpty()) messages += textMessage("system", text)
        }
        (payload["contents"] as? JsonArray)?.let { contentsArray ->
            for (element in contentsArray) {
                val content = element.asObjectOrNull() ?: continue
                val parts = content["parts"] as? JsonArray ?: JsonArray(emptyList())
                if (content.text("role") == "model") {
                    appendGeminiModelTurn(messages, parts)
                } else {
                    appendGeminiUserTurn(messages, parts)
                }
            }
        }

        val fields = linkedMapOf<String, JsonElement>()
        fields["model"] = JsonPrimitive(modelId)
        fields["messages"] = JsonArray(messages.toList())
        payload["tools"]?.let { tools ->
            val converted = geminiToolsToChat(tools)
            if (converted.isNotEmpty()) fields["tools"] = JsonArray(converted)
        }
        (payload["generationConfig"] as? JsonObject)?.let { config ->
            for ((key, value) in config) {
                when (key) {
                    "temperature" -> fields["temperature"] = value
                    "topP" -> fields["top_p"] = value
                    "maxOutputTokens" -> fields["max_tokens"] = value
                    "candidateCount" -> if ((value as? JsonPrimitive)?.intOrNull ?: 1 > 1) fields["n"] = value
                    "stopSequences" -> fields["stop"] = value
                    "thinkingConfig" -> fields["thinking"] = JsonObject(mapOf("type" to JsonPrimitive("enabled")))
                }
            }
        }
        return JsonObject(fields)
    }

    private fun appendGeminiUserTurn(messages: MutableList<JsonObject>, parts: JsonArray) {
        val text = geminiPartsText(parts, includeThoughts = false)
        if (text.isNotEmpty()) messages += textMessage("user", text)
        for (part in parts) {
            val entry = part.asObjectOrNull() ?: continue
            val functionResponse = entry["functionResponse"] as? JsonObject ?: continue
            val name = functionResponse.text("name") ?: ""
            val result = functionResponse["response"] ?: JsonNull
            messages += JsonObject(
                linkedMapOf(
                    "role" to JsonPrimitive("tool"),
                    // Gemini 的 functionResponse 不带 id，用函数名生成稳定的伪 id 以对齐同轮 assistant 的 tool_call。
                    "tool_call_id" to JsonPrimitive(functionResponse.text("id") ?: "call_$name"),
                    "name" to JsonPrimitive(name),
                    "content" to JsonPrimitive(if (result is JsonPrimitive) result.content else result.toString()),
                ),
            )
        }
    }

    private fun appendGeminiModelTurn(messages: MutableList<JsonObject>, parts: JsonArray) {
        val text = geminiPartsText(parts, includeThoughts = false)
        val reasoning = geminiPartsText(parts, includeThoughts = true)
        val calls = parts.mapNotNull { part ->
            val entry = part.asObjectOrNull() ?: return@mapNotNull null
            val call = entry["functionCall"] as? JsonObject ?: return@mapNotNull null
            chatToolCall(
                callId = call.text("id") ?: newId("call_"),
                name = call.text("name") ?: "",
                arguments = argumentsText(call["args"]),
            )
        }
        if (text.isEmpty() && reasoning.isEmpty() && calls.isEmpty()) return
        val fields = linkedMapOf<String, JsonElement>("role" to JsonPrimitive("assistant"))
        fields["content"] = JsonPrimitive(text)
        if (reasoning.isNotEmpty()) fields["reasoning_content"] = JsonPrimitive(reasoning)
        if (calls.isNotEmpty()) fields["tool_calls"] = JsonArray(calls.toList())
        messages += JsonObject(fields)
    }

    /**
     * 拼接 parts 的文本：`includeThoughts=false` 跳过 `thought:true` 与 functionCall/functionResponse；
     * `true` 只取 `thought:true` 段。
     */
    private fun geminiPartsText(parts: JsonElement?, includeThoughts: Boolean): String {
        val array = parts as? JsonArray ?: return if (includeThoughts) "" else parts?.plainText() ?: ""
        return buildString {
            for (part in array) {
                val entry = part.asObjectOrNull()
                if (entry == null) {
                    if (!includeThoughts) append(part.plainText())
                    continue
                }
                val isThought = entry["thought"] as? JsonPrimitive == JsonPrimitive(true)
                if (includeThoughts != isThought) continue
                if (!includeThoughts && (entry["functionCall"] != null || entry["functionResponse"] != null)) continue
                append(entry.text("text") ?: "")
            }
        }
    }

    private fun geminiToolsToChat(tools: JsonElement): List<JsonElement> {
        val converted = mutableListOf<JsonElement>()
        val array = tools as? JsonArray ?: return converted
        for (element in array) {
            val tool = element.asObjectOrNull() ?: continue
            for (declarationElement in (tool["functionDeclarations"] as? JsonArray).orEmpty()) {
                val declaration = declarationElement.asObjectOrNull() ?: continue
                val name = declaration.text("name") ?: continue
                val fields = linkedMapOf<String, JsonElement>("name" to JsonPrimitive(name))
                declaration.text("description")?.let { fields["description"] = JsonPrimitive(it) }
                fields["parameters"] = declaration["parameters"] ?: emptyObjectSchema()
                converted += JsonObject(
                    mapOf(
                        "type" to JsonPrimitive("function"),
                        "function" to JsonObject(fields),
                    ),
                )
            }
        }
        return converted
    }

    // ------------------------------------------------------ Gemini response

    private fun geminiContentParts(payload: JsonObject): JsonArray? =
        ((payload["candidates"] as? JsonArray)?.firstOrNull()?.asObjectOrNull()?.get("content") as? JsonObject)
            ?.get("parts") as? JsonArray

    private fun geminiFinishReason(payload: JsonObject): String? =
        (payload["candidates"] as? JsonArray)?.firstOrNull()?.asObjectOrNull()?.text("finishReason")

    private fun chatFinishReason(finishReason: String?): String? = when (finishReason) {
        "STOP" -> "stop"
        "MAX_TOKENS" -> "length"
        "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY" -> "content_filter"
        null -> null
        else -> finishReason.lowercase()
    }

    private fun geminiToChatFinish(chatFinishReason: String?): String = when (chatFinishReason) {
        "length" -> "MAX_TOKENS"
        "content_filter" -> "SAFETY"
        "stop", "tool_calls", null -> "STOP"
        else -> chatFinishReason.uppercase()
    }

    private fun geminiUsage(usage: JsonObject?): JsonObject {
        val prompt = usage?.int("promptTokenCount") ?: 0
        val candidates = usage?.int("candidatesTokenCount") ?: 0
        val thoughts = usage?.int("thoughtsTokenCount") ?: 0
        val cached = usage?.int("cachedContentTokenCount") ?: 0
        val fields = linkedMapOf<String, JsonElement>(
            "prompt_tokens" to JsonPrimitive(prompt),
            "completion_tokens" to JsonPrimitive(candidates + thoughts),
            "total_tokens" to JsonPrimitive(usage?.int("totalTokenCount") ?: (prompt + candidates + thoughts)),
        )
        if (cached > 0) fields["prompt_tokens_details"] = JsonObject(mapOf("cached_tokens" to JsonPrimitive(cached)))
        if (thoughts > 0) fields["completion_tokens_details"] = JsonObject(mapOf("reasoning_tokens" to JsonPrimitive(thoughts)))
        return JsonObject(fields)
    }

    fun geminiToOpenAiChatResponse(payload: JsonObject, virtualModel: String): JsonObject {
        val id = newId("chatcmpl-")
        errorMessageOf(payload)?.let { message ->
            return JsonObject(
                mapOf(
                    "id" to JsonPrimitive(id),
                    "object" to JsonPrimitive("chat.completion"),
                    "model" to JsonPrimitive(virtualModel),
                    "error" to JsonObject(
                        mapOf(
                            "code" to JsonPrimitive(payload["error"]?.asObjectOrNull()?.text("status") ?: "upstream_error"),
                            "message" to JsonPrimitive(message),
                        ),
                    ),
                ),
            )
        }

        val parts = geminiContentParts(payload) ?: JsonArray(emptyList())
        val text = geminiPartsText(parts, includeThoughts = false)
        val reasoning = geminiPartsText(parts, includeThoughts = true)
        val toolCalls = mutableListOf<JsonObject>()
        for (part in parts) {
            val entry = part.asObjectOrNull() ?: continue
            val call = entry["functionCall"] as? JsonObject ?: continue
            toolCalls += JsonObject(
                mapOf(
                    "id" to JsonPrimitive(call.text("id") ?: newId("call_")),
                    "type" to JsonPrimitive("function"),
                    "function" to JsonObject(
                        linkedMapOf(
                            "name" to JsonPrimitive(call.text("name") ?: ""),
                            "arguments" to JsonPrimitive(argumentsText(call["args"])),
                        ),
                    ),
                ),
            )
        }

        val messageFields = linkedMapOf<String, JsonElement>(
            "role" to JsonPrimitive("assistant"),
            "content" to if (text.isEmpty() && toolCalls.isNotEmpty()) JsonNull else JsonPrimitive(text),
        )
        if (reasoning.isNotEmpty()) messageFields["reasoning_content"] = JsonPrimitive(reasoning)
        if (toolCalls.isNotEmpty()) messageFields["tool_calls"] = JsonArray(toolCalls.toList())

        val finish = chatFinishReason(geminiFinishReason(payload)) ?: if (toolCalls.isNotEmpty()) "tool_calls" else "stop"
        return JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive(id),
                "object" to JsonPrimitive("chat.completion"),
                "created" to JsonPrimitive(nowSeconds()),
                "model" to JsonPrimitive(virtualModel),
                "choices" to JsonArray(
                    listOf(
                        JsonObject(
                            linkedMapOf(
                                "index" to JsonPrimitive(0),
                                "message" to JsonObject(messageFields),
                                "finish_reason" to JsonPrimitive(finish),
                            ),
                        ),
                    ),
                ),
                "usage" to geminiUsage(payload["usageMetadata"] as? JsonObject),
            ),
        )
    }

    fun openAiChatToGeminiResponse(payload: JsonObject, virtualModel: String): JsonObject {
        val responseId = newId("gemini-")
        errorMessageOf(payload)?.let { message -> return geminiError(message) }

        val usage = payload["usage"] as? JsonObject
        val prompt = usage?.int("prompt_tokens") ?: 0
        val completion = usage?.int("completion_tokens") ?: 0
        val cached = (usage?.get("prompt_tokens_details") as? JsonObject)?.int("cached_tokens") ?: 0

        val choice = (payload["choices"] as? JsonArray)?.firstOrNull()?.asObjectOrNull()
        val message = choice?.get("message") as? JsonObject
        val parts = mutableListOf<JsonObject>()
        message?.text("reasoning_content")?.let { parts += thoughtPart(it) }
        val text = chatContentText(message?.get("content"))
        if (text.isNotEmpty()) parts += textPart(text)
        (message?.get("tool_calls") as? JsonArray)?.let { calls ->
            for (element in calls) {
                val call = element.asObjectOrNull() ?: continue
                val function = call["function"] as? JsonObject
                parts += functionCallPart(function?.text("name") ?: "", parseArguments(function?.get("arguments")))
            }
        }
        // tool_calls / stop 都映射为 STOP：调用意图由 functionCall part 表达。
        val finishReason = geminiToChatFinish(choice?.text("finish_reason"))

        val usageFields = linkedMapOf<String, JsonElement>(
            "promptTokenCount" to JsonPrimitive(prompt),
            "candidatesTokenCount" to JsonPrimitive(completion),
            "totalTokenCount" to JsonPrimitive(usage?.int("total_tokens") ?: (prompt + completion)),
        )
        if (cached > 0) usageFields["cachedContentTokenCount"] = JsonPrimitive(cached)

        return JsonObject(
            linkedMapOf(
                "candidates" to JsonArray(
                    listOf(
                        JsonObject(
                            linkedMapOf(
                                "content" to contentOf("model", parts),
                                "finishReason" to JsonPrimitive(finishReason),
                                "index" to JsonPrimitive(0),
                            ),
                        ),
                    ),
                ),
                "usageMetadata" to JsonObject(usageFields),
                "modelVersion" to JsonPrimitive(virtualModel),
                "responseId" to JsonPrimitive(responseId),
            ),
        )
    }

    // ---------------------------------------------- Gemini stream -> Chat

    class GeminiStreamToOpenAiConverter(private val virtualModel: String) {
        private val created = nowSeconds()
        private val id = newId("chatcmpl-")
        private var usageEmitted = false
        private var finishEmitted = false

        /** 每个 SSE 事件（一个 Gemini 响应块）产 0..n 个 OpenAI chat chunk。 */
        fun processEvent(event: JsonObject): List<JsonObject> {
            errorMessageOf(event)?.let { message ->
                return listOf(chatErrorChunk(message))
            }
            val results = mutableListOf<JsonObject>()
            var reasoningText: String? = null
            var contentText: String? = null
            val toolCalls = mutableListOf<JsonObject>()

            for (part in geminiContentParts(event).orEmpty()) {
                val entry = part.asObjectOrNull() ?: continue
                val text = entry.text("text")
                val isThought = entry["thought"] as? JsonPrimitive == JsonPrimitive(true)
                if (!text.isNullOrEmpty()) {
                    if (isThought) reasoningText = (reasoningText ?: "") + text else contentText = (contentText ?: "") + text
                }
                val call = entry["functionCall"] as? JsonObject ?: continue
                toolCalls += JsonObject(
                    linkedMapOf(
                        "index" to JsonPrimitive(toolCalls.size),
                        "id" to JsonPrimitive(call.text("id") ?: newId("call_")),
                        "type" to JsonPrimitive("function"),
                        "function" to JsonObject(
                            linkedMapOf(
                                "name" to JsonPrimitive(call.text("name") ?: ""),
                                "arguments" to JsonPrimitive(argumentsText(call["args"])),
                            ),
                        ),
                    ),
                )
            }

            val hasCandidate = (event["candidates"] as? JsonArray)?.isNotEmpty() == true
            val finishReason = chatFinishReason(geminiFinishReason(event))
            if (hasCandidate && (reasoningText != null || contentText != null || toolCalls.isNotEmpty() || finishReason != null)) {
                val deltaFields = linkedMapOf<String, JsonElement>()
                reasoningText?.let { deltaFields["reasoning_content"] = JsonPrimitive(it) }
                contentText?.let { deltaFields["content"] = JsonPrimitive(it) }
                if (toolCalls.isNotEmpty()) deltaFields["tool_calls"] = JsonArray(toolCalls.toList())
                results += chunk(JsonObject(deltaFields), finishReason)
                if (finishReason != null) finishEmitted = true
            }
            (event["usageMetadata"] as? JsonObject)?.let { usage ->
                if (!usageEmitted) {
                    usageEmitted = true
                    results += usageChunk(geminiUsage(usage))
                }
            }
            return results
        }

        /** 上游 `[DONE]` 前未出现 finishReason 时补一个收尾 chunk。 */
        fun finish(): List<JsonObject> = if (finishEmitted) emptyList() else {
            finishEmitted = true
            listOf(chunk(JsonObject(emptyMap()), "stop"))
        }

        private fun chatErrorChunk(message: String): JsonObject = JsonObject(
            mapOf("error" to JsonObject(mapOf("message" to JsonPrimitive(message)))),
        )

        private fun chunk(delta: JsonObject, finishReason: String?): JsonObject = JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive(id),
                "object" to JsonPrimitive("chat.completion.chunk"),
                "created" to JsonPrimitive(created),
                "model" to JsonPrimitive(virtualModel),
                "choices" to JsonArray(
                    listOf(
                        JsonObject(
                            linkedMapOf(
                                "index" to JsonPrimitive(0),
                                "delta" to delta,
                                "finish_reason" to (finishReason?.let { JsonPrimitive(it) } ?: JsonNull),
                            ),
                        ),
                    ),
                ),
            ),
        )

        private fun usageChunk(usage: JsonObject): JsonObject = JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive(id),
                "object" to JsonPrimitive("chat.completion.chunk"),
                "created" to JsonPrimitive(created),
                "model" to JsonPrimitive(virtualModel),
                "choices" to JsonArray(
                    listOf(
                        JsonObject(
                            linkedMapOf(
                                "index" to JsonPrimitive(0),
                                "delta" to JsonObject(emptyMap()),
                                "finish_reason" to JsonNull,
                            ),
                        ),
                    ),
                ),
                "usage" to usage,
            ),
        )
    }

    // ---------------------------------------------- Chat stream -> Gemini

    class OpenAiStreamToGeminiConverter(private val virtualModel: String) {
        private val responseId = newId("gemini-")
        private var generationStarted = false
        private var finishEmitted = false
        private var lastUsage: JsonObject? = null

        fun processChunk(chunk: JsonObject): List<JsonObject> {
            errorMessageOf(chunk)?.let { message -> return listOf(geminiError(message)) }
            val results = mutableListOf<JsonObject>()
            (chunk["usage"] as? JsonObject)?.let { lastUsage = it }

            val choice = (chunk["choices"] as? JsonArray)?.firstOrNull()?.asObjectOrNull() ?: return results
            val delta = choice["delta"] as? JsonObject
            val parts = mutableListOf<JsonObject>()
            delta?.text("reasoning_content")?.let { parts += thoughtPart(it) }
            val content = chatContentText(delta?.get("content"))
            if (content.isNotEmpty()) parts += textPart(content)
            (delta?.get("tool_calls") as? JsonArray)?.let { calls ->
                for (element in calls) {
                    val call = element.asObjectOrNull() ?: continue
                    val function = call["function"] as? JsonObject
                    parts += functionCallPart(function?.text("name") ?: "", parseArguments(function?.get("arguments")))
                }
            }

            // 同一上游 chunk 里的增量与 finish_reason 合并进一个 Gemini 块，避免多出空 candidate。
            val finishReason = choice.text("finish_reason")?.takeUnless { finishEmitted }
            if (finishReason != null) finishEmitted = true
            if (parts.isNotEmpty() || !generationStarted || finishReason != null) {
                generationStarted = true
                results += candidateEvent(parts, finishReason?.let { geminiToChatFinish(it) })
            }
            return results
        }

        /** 上游 `[DONE]` 前未出现 finish_reason 时补一个带 STOP 和 usageMetadata 的结束块。 */
        fun finish(): List<JsonObject> {
            if (finishEmitted) return emptyList()
            finishEmitted = true
            return listOf(candidateEvent(emptyList(), "STOP", withUsage = true))
        }

        private fun candidateEvent(parts: List<JsonObject>, finishReason: String?, withUsage: Boolean = true): JsonObject {
            val candidate = linkedMapOf<String, JsonElement>(
                "content" to contentOf("model", parts),
                "index" to JsonPrimitive(0),
            )
            if (finishReason != null) candidate["finishReason"] = JsonPrimitive(finishReason)
            val fields = linkedMapOf<String, JsonElement>(
                "candidates" to JsonArray(listOf(JsonObject(candidate))),
                "modelVersion" to JsonPrimitive(virtualModel),
                "responseId" to JsonPrimitive(responseId),
            )
            if (finishReason != null && withUsage) {
                val usage = lastUsage
                val prompt = usage?.int("prompt_tokens") ?: 0
                val completion = usage?.int("completion_tokens") ?: 0
                fields["usageMetadata"] = JsonObject(
                    linkedMapOf(
                        "promptTokenCount" to JsonPrimitive(prompt),
                        "candidatesTokenCount" to JsonPrimitive(completion),
                        "totalTokenCount" to JsonPrimitive(usage?.int("total_tokens") ?: (prompt + completion)),
                    ),
                )
            }
            return JsonObject(fields)
        }
    }
}
