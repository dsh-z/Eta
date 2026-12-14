package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Responses API 与 Gemini 协议转换的纯 JVM 单测。 */
class LocalGatewayExtraProtocolTranslatorTest {

    private fun obj(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !== JsonNull }?.content

    private fun JsonObject.arr(key: String): JsonArray = this[key]!!.jsonArray

    private fun JsonArray.objs(): List<JsonObject> = map { it.jsonObject }

    private fun JsonObject.num(key: String): Long {
        val primitive = this[key] as? JsonPrimitive
        assertNotNull("缺少字段 $key", primitive)
        primitive!!
        assertTrue("字段 $key 应为数字：$this", !primitive.isString)
        return primitive.content.toLongOrNull() ?: (assertEquals("字段 $key 非整数", 0L, 1L) as Any).let { 0L }
    }

    private val responsesRequest = """
        {
          "model": "gpt-5",
          "instructions": "You are a router.",
          "input": [
            {"type": "message", "role": "user", "content": [{"type": "input_text", "text": "查一下上海天气"}]},
            {"type": "function_call", "call_id": "call_1", "name": "get_weather", "arguments": "{\"city\":\"上海\"}"},
            {"type": "function_call", "call_id": "call_2", "name": "get_air", "arguments": "{}"},
            {"type": "function_call_output", "call_id": "call_1", "output": "晴 26℃"}
          ],
          "max_output_tokens": 256,
          "temperature": 0.4,
          "top_p": 0.9,
          "stream": true,
          "tools": [
            {"type": "function", "name": "get_weather", "description": "天气", "parameters": {"type": "object", "properties": {"city": {"type": "string"}}}},
            {"type": "web_search"}
          ],
          "tool_choice": {"type": "function", "name": "get_weather"}
        }
    """.trimIndent()

    // ------------------------------------------------------------ Responses -> Chat

    @Test
    fun `responses request maps instructions input tools and params`() {
        val chat = LocalGatewayExtraProtocolTranslator.openAiResponsesToChatRequest(obj(responsesRequest), "gpt-5")

        assertEquals("gpt-5", chat.str("model"))
        assertEquals(256, chat.num("max_tokens"))
        assertEquals("temperature 透传", 0.4, chat["temperature"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        assertEquals("top_p 透传", 0.9, chat["top_p"]!!.jsonPrimitive.content.toDouble(), 1e-6)
        assertEquals("true", chat["stream"]!!.jsonPrimitive.content)

        val messages = chat.arr("messages").objs()
        assertEquals("system", messages[0].str("role"))
        assertEquals("You are a router.", messages[0].str("content"))
        assertEquals("user", messages[1].str("role"))
        assertEquals("查一下上海天气", messages[1].str("content"))

        val assistant = messages[2]
        assertEquals("assistant", assistant.str("role"))
        val toolCalls = assistant.arr("tool_calls").objs()
        assertEquals(2, toolCalls.size)
        assertEquals("call_1", toolCalls[0].str("id"))
        assertEquals("get_weather", toolCalls[0]["function"]!!.jsonObject.str("name"))
        assertEquals("{\"city\":\"上海\"}", toolCalls[0]["function"]!!.jsonObject.str("arguments"))
        assertEquals("get_air", toolCalls[1]["function"]!!.jsonObject.str("name"))

        val toolMessage = messages[3]
        assertEquals("tool", toolMessage.str("role"))
        assertEquals("call_1", toolMessage.str("tool_call_id"))
        assertEquals("晴 26℃", toolMessage.str("content"))
        assertEquals(4, messages.size)

        val tools = chat.arr("tools").objs()
        assertEquals("仅 function 工具被转换", 1, tools.size)
        val function = tools[0]["function"]!!.jsonObject
        assertEquals("function", tools[0].str("type"))
        assertEquals("get_weather", function.str("name"))
        assertEquals("天气", function.str("description"))
        assertEquals("object", function["parameters"]!!.jsonObject.str("type"))

        assertEquals("function", chat["tool_choice"]!!.jsonObject.str("type"))
        assertEquals("get_weather", chat["tool_choice"]!!.jsonObject["function"]!!.jsonObject.str("name"))
    }

    @Test
    fun `responses request accepts plain text input`() {
        val chat = LocalGatewayExtraProtocolTranslator.openAiResponsesToChatRequest(
            obj("""{"input": "直接用文本", "max_output_tokens": 32}"""),
            "m",
        )
        val messages = chat.arr("messages").objs()
        assertEquals(1, messages.size)
        assertEquals("user", messages[0].str("role"))
        assertEquals("直接用文本", messages[0].str("content"))
        assertEquals(32, chat.num("max_tokens"))
    }

    @Test
    fun `upstream error payload is preserved as chat error`() {
        val chat = LocalGatewayExtraProtocolTranslator.openAiResponsesToChatRequest(
            obj("""{"error": {"message": "quota"}}"""),
            "m",
        )
        assertEquals("quota", chat["error"]!!.jsonObject.str("message"))
    }

    // ------------------------------------------------------------ Chat -> Responses

    @Test
    fun `chat response maps reasoning message tool calls and usage`() {
        val chat = obj(
            """
            {"id":"x","choices":[{"index":0,"message":{"role":"assistant","reasoning_content":"先思考","content":"结论",
             "tool_calls":[{"id":"call_9","type":"function","function":{"name":"f","arguments":"{\"a\":1}"}}]},
             "finish_reason":"tool_calls"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}
            """,
        )
        val response = LocalGatewayExtraProtocolTranslator.openAiChatToResponsesResponse(chat, "gpt-v")

        assertEquals("response", response.str("object"))
        assertEquals("completed", response.str("status"))
        assertEquals("gpt-v", response.str("model"))
        assertEquals("resp_", response.str("id")!!.take(5))
        val output = response.arr("output").objs()
        assertEquals(3, output.size)

        assertEquals("reasoning", output[0].str("type"))
        val summary = output[0].arr("summary").objs()
        assertEquals("summary_text", summary[0].str("type"))
        assertEquals("先思考", summary[0].str("text"))

        assertEquals("message", output[1].str("type"))
        assertEquals("assistant", output[1].str("role"))
        val content = output[1].arr("content").objs()
        assertEquals("output_text", content[0].str("type"))
        assertEquals("结论", content[0].str("text"))

        assertEquals("function_call", output[2].str("type"))
        assertEquals("call_9", output[2].str("call_id"))
        assertEquals("f", output[2].str("name"))
        assertEquals("{\"a\":1}", output[2].str("arguments"))

        val usage = response["usage"]!!.jsonObject
        assertEquals(10, usage.num("input_tokens"))
        assertEquals(5, usage.num("output_tokens"))
        assertEquals(15, usage.num("total_tokens"))
    }

    @Test
    fun `chat error becomes failed response`() {
        val response = LocalGatewayExtraProtocolTranslator.openAiChatToResponsesResponse(
            obj("""{"error":{"message":"boom"}}"""),
            "m",
        )
        assertEquals("failed", response.str("status"))
        assertEquals("boom", response["error"]!!.jsonObject.str("message"))
        assertTrue(response.arr("output").isEmpty())
    }

    // ------------------------------------------------------------ Chat stream -> Responses

    @Test
    fun `chat stream emits responses events in order`() {
        val converter = LocalGatewayExtraProtocolTranslator.OpenAiChatStreamToResponsesConverter("gpt-v")
        val events = mutableListOf<Pair<String, JsonObject>>()
        events += converter.processChunk(
            obj("""{"choices":[{"index":0,"delta":{"role":"assistant","reasoning_content":"想"}}]}"""),
        )
        events += converter.processChunk(obj("""{"choices":[{"index":0,"delta":{"content":"你"}}]}"""))
        events += converter.processChunk(obj("""{"choices":[{"index":0,"delta":{"content":"好"}}]}"""))
        events += converter.processChunk(
            obj("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"f","arguments":"{\"x\":"}}]}}]}"""),
        )
        events += converter.processChunk(
            obj("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"1}"}}]},"finish_reason":"tool_calls"}]}"""),
        )
        events += converter.processChunk(
            obj("""{"choices":[],"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}"""),
        )
        events += converter.finish()

        val types = events.map { it.first }
        assertEquals("response.created", types.first())
        assertEquals("response.completed", types.last())
        assertTrue(types.contains("response.output_text.delta"))
        assertTrue(types.contains("response.reasoning.delta"))
        assertTrue(types.contains("response.function_call_arguments.delta"))
        assertEquals(1, types.count { it == "response.created" })

        val deltas = events.filter { it.first == "response.output_text.delta" }.map { it.second.str("delta") }
        assertEquals(listOf("你", "好"), deltas)
        assertEquals("想", events.first { it.first == "response.reasoning.delta" }.second.str("delta"))

        val argDeltas = events.filter { it.first == "response.function_call_arguments.delta" }.map { it.second.str("delta") }
        assertEquals(listOf("{\"x\":", "1}"), argDeltas)

        val completed = events.last().second["response"]!!.jsonObject
        assertEquals("completed", completed.str("status"))
        val items = completed.arr("output").objs()
        assertEquals(3, items.size)
        assertEquals("reasoning", items[0].str("type"))
        val messageParts = items[1].arr("content").objs()
        assertEquals("你好", messageParts[0].str("text"))
        assertEquals("completed", items[1].str("status"))
        assertEquals("function_call", items[2].str("type"))
        assertEquals("{\"x\":1}", items[2].str("arguments"))
        assertEquals("call_a", items[2].str("call_id"))
        val usage = completed["usage"]!!.jsonObject
        assertEquals(7, usage.num("input_tokens"))
        assertEquals(3, usage.num("output_tokens"))
        assertEquals(10, usage.num("total_tokens"))
    }

    @Test
    fun `chat stream error yields response created then failed`() {
        val converter = LocalGatewayExtraProtocolTranslator.OpenAiChatStreamToResponsesConverter("m")
        val events = converter.processChunk(obj("""{"error":{"message":"rate limited"}}""")) + converter.finish()
        assertEquals(listOf("response.created", "response.failed"), events.map { it.first })
        assertEquals("rate limited", events.last().second["response"]!!.jsonObject["error"]!!.jsonObject.str("message"))
    }

    // ------------------------------------------------------------ Chat -> Gemini

    private val chatRequest = """
        {
          "model": "gpt",
          "messages": [
            {"role": "system", "content": "系统"},
            {"role": "user", "content": "问题"},
            {"role": "assistant", "content": "调用工具", "tool_calls": [{"id": "call_1", "type": "function", "function": {"name": "calc", "arguments": "{\"x\":1}"}}]},
            {"role": "tool", "tool_call_id": "call_1", "name": "calc", "content": "{\"result\":2}"}
          ],
          "tools": [{"type": "function", "function": {"name": "calc", "description": "算", "parameters": {"type": "object", "properties": {"x": {}}}}}],
          "temperature": 0.2,
          "top_p": 0.8,
          "max_tokens": 128
        }
    """.trimIndent()

    @Test
    fun `chat request maps to gemini contents tools and generation config`() {
        val gemini = LocalGatewayExtraProtocolTranslator.openAiChatToGeminiRequest(obj(chatRequest), "gemini-2.5-pro")

        assertEquals(
            "系统",
            gemini["systemInstruction"]!!.jsonObject.arr("parts").objs()[0].str("text"),
        )
        val contents = gemini.arr("contents").objs()
        assertEquals(3, contents.size)

        assertEquals("user", contents[0].str("role"))
        assertEquals("问题", contents[0].arr("parts").objs()[0].str("text"))

        assertEquals("model", contents[1].str("role"))
        val modelParts = contents[1].arr("parts").objs()
        assertEquals("调用工具", modelParts[0].str("text"))
        val functionCall = modelParts[1]["functionCall"]!!.jsonObject
        assertEquals("calc", functionCall.str("name"))
        assertEquals("1", functionCall["args"]!!.jsonObject["x"]!!.jsonPrimitive.content)

        assertEquals("user", contents[2].str("role"))
        val functionResponse = contents[2].arr("parts").objs()[0]["functionResponse"]!!.jsonObject
        assertEquals("calc", functionResponse.str("name"))
        assertNotNull(functionResponse["response"]!!.jsonObject["result"])

        val declarations = gemini.arr("tools")[0].jsonObject.arr("functionDeclarations").objs()
        assertEquals("calc", declarations[0].str("name"))
        assertEquals("算", declarations[0].str("description"))
        assertEquals("object", declarations[0]["parameters"]!!.jsonObject.str("type"))

        val config = gemini["generationConfig"]!!.jsonObject
        assertEquals(0.2, config["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(0.8, config["topP"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(128, config.num("maxOutputTokens"))
    }

    // ------------------------------------------------------------ Gemini -> Chat request

    @Test
    fun `gemini request maps to openai messages tools and params`() {
        val gemini = obj(
            """
            {
              "systemInstruction": {"parts": [{"text": "你是助手"}]},
              "contents": [
                {"role": "user", "parts": [{"text": "你好"}]},
                {"role": "model", "parts": [{"text": "想一下", "thought": true}, {"text": "好"}, {"functionCall": {"name": "lookup", "args": {"q": "a"}}}]},
                {"role": "user", "parts": [{"functionResponse": {"name": "lookup", "response": {"v": 1}}}]}
              ],
              "tools": [{"functionDeclarations": [{"name": "lookup", "description": "查", "parameters": {"type": "object", "properties": {}}}]}],
              "generationConfig": {"temperature": 0.7, "topP": 0.5, "maxOutputTokens": 64, "candidateCount": 1, "stopSequences": ["END"]}
            }
            """,
        )
        val chat = LocalGatewayExtraProtocolTranslator.geminiToOpenAiChatRequest(gemini, "gpt-4o")

        assertEquals("gpt-4o", chat.str("model"))
        val messages = chat.arr("messages").objs()
        assertEquals(4, messages.size)
        assertEquals("system", messages[0].str("role"))
        assertEquals("你是助手", messages[0].str("content"))
        assertEquals("user", messages[1].str("role"))
        assertEquals("你好", messages[1].str("content"))

        assertEquals("assistant", messages[2].str("role"))
        assertEquals("好", messages[2].str("content"))
        assertEquals("想一下", messages[2].str("reasoning_content"))
        val call = messages[2].arr("tool_calls").objs()[0]
        assertEquals("lookup", call["function"]!!.jsonObject.str("name"))
        assertEquals(
            "a",
            Json.parseToJsonElement(call["function"]!!.jsonObject.str("arguments")!!).jsonObject["q"]!!.jsonPrimitive.content,
        )

        assertEquals("tool", messages[3].str("role"))
        assertEquals("call_lookup", messages[3].str("tool_call_id"))

        val tools = chat.arr("tools").objs()
        assertEquals("lookup", tools[0]["function"]!!.jsonObject.str("name"))

        assertEquals(0.7, chat["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(0.5, chat["top_p"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(64, chat.num("max_tokens"))
        assertEquals("END", chat.arr("stop")[0].jsonPrimitive.content)
        assertNull("candidateCount=1 不产生 n", chat["n"])
    }

    // ------------------------------------------------------------ Gemini response -> Chat

    @Test
    fun `gemini response maps to chat completion`() {
        val gemini = obj(
            """
            {"candidates": [{"content": {"role": "model", "parts": [
                {"text": "思考", "thought": true},
                {"text": "答案"},
                {"functionCall": {"name": "f", "args": {"k": 2}}}
              ]}, "finishReason": "STOP", "index": 0}],
             "usageMetadata": {"promptTokenCount": 11, "candidatesTokenCount": 4, "thoughtsTokenCount": 2, "totalTokenCount": 17}}
            """,
        )
        val chat = LocalGatewayExtraProtocolTranslator.geminiToOpenAiChatResponse(gemini, "gpt-v")

        assertEquals("chat.completion", chat.str("object"))
        assertEquals("gpt-v", chat.str("model"))
        val choice = chat.arr("choices").objs()[0]
        assertEquals("stop", choice.str("finish_reason"))
        val message = choice["message"]!!.jsonObject
        assertEquals("答案", message.str("content"))
        assertEquals("思考", message.str("reasoning_content"))
        val toolCall = message.arr("tool_calls").objs()[0]
        assertEquals("f", toolCall["function"]!!.jsonObject.str("name"))
        assertEquals(
            "2",
            Json.parseToJsonElement(toolCall["function"]!!.jsonObject.str("arguments")!!).jsonObject["k"]!!.jsonPrimitive.content,
        )

        val usage = chat["usage"]!!.jsonObject
        assertEquals(11, usage.num("prompt_tokens"))
        assertEquals(6, usage.num("completion_tokens"))
        assertEquals(17, usage.num("total_tokens"))
    }

    @Test
    fun `gemini finish reasons map to chat finish reasons`() {
        fun finish(raw: String): String? {
            val payload = obj("""{"candidates":[{"content":{"parts":[{"text":"x"}]},"finishReason":"$raw"}]}""")
            return LocalGatewayExtraProtocolTranslator.geminiToOpenAiChatResponse(payload, "m")
                .arr("choices").objs()[0].str("finish_reason")
        }
        assertEquals("length", finish("MAX_TOKENS"))
        assertEquals("content_filter", finish("SAFETY"))
        assertEquals("stop", finish("STOP"))
    }

    // ------------------------------------------------------------ Chat -> Gemini response

    @Test
    fun `chat response maps to gemini candidates`() {
        val chat = obj(
            """
            {"id":"c1","choices":[{"index":0,"message":{"role":"assistant","reasoning_content":"想","content":"答",
              "tool_calls":[{"id":"call_1","type":"function","function":{"name":"g","arguments":"{\"n\":3}"}}]},"finish_reason":"tool_calls"}],
             "usage":{"prompt_tokens":8,"completion_tokens":6,"total_tokens":14}}
            """,
        )
        val gemini = LocalGatewayExtraProtocolTranslator.openAiChatToGeminiResponse(chat, "gemini-v")

        assertEquals("gemini-v", gemini.str("modelVersion"))
        val candidate = gemini.arr("candidates").objs()[0]
        assertEquals("STOP", candidate.str("finishReason"))
        assertEquals("model", candidate["content"]!!.jsonObject.str("role"))
        val parts = candidate["content"]!!.jsonObject.arr("parts").objs()
        assertEquals(3, parts.size)
        assertEquals("想", parts[0].str("text"))
        assertEquals(true, (parts[0]["thought"] as JsonPrimitive).content.toBoolean())
        assertEquals("答", parts[1].str("text"))
        val call = parts[2]["functionCall"]!!.jsonObject
        assertEquals("g", call.str("name"))
        assertEquals("3", call["args"]!!.jsonObject["n"]!!.jsonPrimitive.content)

        val usage = gemini["usageMetadata"]!!.jsonObject
        assertEquals(8, usage.num("promptTokenCount"))
        assertEquals(6, usage.num("candidatesTokenCount"))
        assertEquals(14, usage.num("totalTokenCount"))
    }

    @Test
    fun `chat length finish maps to MAX_TOKENS`() {
        val chat = obj("""{"choices":[{"index":0,"message":{"role":"assistant","content":"x"},"finish_reason":"length"}]}""")
        val gemini = LocalGatewayExtraProtocolTranslator.openAiChatToGeminiResponse(chat, "m")
        assertEquals("MAX_TOKENS", gemini.arr("candidates").objs()[0].str("finishReason"))
    }

    // ------------------------------------------------------------ Gemini stream -> Chat

    @Test
    fun `gemini stream emits chat chunks`() {
        val converter = LocalGatewayExtraProtocolTranslator.GeminiStreamToOpenAiConverter("gpt-v")
        val chunks = mutableListOf<JsonObject>()
        chunks += converter.processEvent(
            obj("""{"candidates":[{"content":{"role":"model","parts":[{"text":"想","thought":true},{"text":"你"}]},"index":0}]}"""),
        )
        chunks += converter.processEvent(obj("""{"candidates":[{"content":{"role":"model","parts":[{"text":"好"}]},"index":0}]}"""))
        chunks += converter.processEvent(
            obj("""{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"f","args":{"a":1}}}]},"finishReason":"STOP","index":0}],"usageMetadata":{"promptTokenCount":3,"candidatesTokenCount":2,"totalTokenCount":5}}"""),
        )
        chunks += converter.processEvent(
            obj("""{"candidates":[{"content":{"role":"model","parts":[]},"finishReason":"STOP","index":0}],"usageMetadata":{"promptTokenCount":3,"candidatesTokenCount":2,"totalTokenCount":5}}"""),
        )

        assertEquals("chat.completion.chunk", chunks[0].str("object"))
        assertEquals("gpt-v", chunks[0].str("model"))
        val first = chunks[0].arr("choices").objs()[0]["delta"]!!.jsonObject
        assertEquals("想", first.str("reasoning_content"))
        assertEquals("你", first.str("content"))

        val second = chunks[1].arr("choices").objs()[0]
        assertEquals("好", second["delta"]!!.jsonObject.str("content"))
        assertTrue(second["finish_reason"] is JsonNull)

        val third = chunks[2].arr("choices").objs()[0]
        assertEquals("stop", third.str("finish_reason"))
        val toolCall = third["delta"]!!.jsonObject.arr("tool_calls").objs()[0]
        assertEquals("f", toolCall["function"]!!.jsonObject.str("name"))

        val usage = chunks[3]["usage"]!!.jsonObject
        assertEquals(3, usage.num("prompt_tokens"))
        assertEquals(2, usage.num("completion_tokens"))
        assertEquals(5, usage.num("total_tokens"))
        assertEquals("第三事件:增量+finishReason;第四事件:usage;第五事件:重复 finishReason 不再产出", 5, chunks.size)
    }

    @Test
    fun `gemini stream error becomes chat error chunk`() {
        val converter = LocalGatewayExtraProtocolTranslator.GeminiStreamToOpenAiConverter("m")
        val chunks = converter.processEvent(obj("""{"error":{"message":"safety"}}"""))
        assertEquals(1, chunks.size)
        assertEquals("safety", chunks[0]["error"]!!.jsonObject.str("message"))
    }

    // ------------------------------------------------------------ Chat stream -> Gemini

    @Test
    fun `chat stream emits gemini candidates`() {
        val converter = LocalGatewayExtraProtocolTranslator.OpenAiStreamToGeminiConverter("gemini-v")
        val events = mutableListOf<JsonObject>()
        events += converter.processChunk(obj("""{"choices":[{"index":0,"delta":{"reasoning_content":"想","content":"你"}}]}"""))
        events += converter.processChunk(obj("""{"choices":[{"index":0,"delta":{"content":"好"}}]}"""))
        events += converter.processChunk(
            obj("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":4,"completion_tokens":2,"total_tokens":6}}"""),
        )
        events += converter.finish()

        val first = events[0].arr("candidates").objs()[0]
        assertEquals("model", first["content"]!!.jsonObject.str("role"))
        val parts = first["content"]!!.jsonObject.arr("parts").objs()
        assertEquals("想", parts[0].str("text"))
        assertEquals(true, (parts[0]["thought"] as JsonPrimitive).content.toBoolean())
        assertEquals("你", parts[1].str("text"))
        assertNull(first["finishReason"])
        assertEquals("gemini-v", events[0].str("modelVersion"))

        val second = events[1].arr("candidates").objs()[0]
        assertEquals("好", second["content"]!!.jsonObject.arr("parts").objs()[0].str("text"))

        val final = events[2].arr("candidates").objs()[0]
        assertEquals("STOP", final.str("finishReason"))
        assertTrue(final["content"]!!.jsonObject.arr("parts").isEmpty())
        assertNull("中间增量块不带 finishReason", events[1].arr("candidates").objs()[0]["finishReason"])

        assertEquals("增量块、空增量块、DONE 后补发的收尾块", 3, events.size)
        val usage = events[2]["usageMetadata"]!!.jsonObject
        assertEquals(4, usage.num("promptTokenCount"))
        assertEquals(2, usage.num("candidatesTokenCount"))
        assertEquals(6, usage.num("totalTokenCount"))
    }

    @Test
    fun `chat stream function call emits gemini functionCall part`() {
        val converter = LocalGatewayExtraProtocolTranslator.OpenAiStreamToGeminiConverter("m")
        val events = converter.processChunk(
            obj("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"f","arguments":"{\"a\":2}"}}]}}]}"""),
        )
        val parts = events[0].arr("candidates").objs()[0]["content"]!!.jsonObject.arr("parts").objs()
        val call = parts[0]["functionCall"]!!.jsonObject
        assertEquals("f", call.str("name"))
        assertEquals("2", call["args"]!!.jsonObject["a"]!!.jsonPrimitive.content)
        assertEquals("增量与 DONE 收尾分离：只有增量块", 1, events.size)
    }

    @Test
    fun `chat stream error becomes gemini error`() {
        val converter = LocalGatewayExtraProtocolTranslator.OpenAiStreamToGeminiConverter("m")
        val events = converter.processChunk(obj("""{"error":{"message":"upstream"}}"""))
        assertEquals(1, events.size)
        val error = events[0]["error"]!!.jsonObject
        assertEquals("upstream", error.str("message"))
        assertEquals("UNAVAILABLE", error.str("status"))
    }

    // ------------------------------------------------------------ SSE parsing

    @Test
    fun `sse data parsing skips done and rejects garbage`() {
        assertNull(LocalGatewayExtraProtocolTranslator.parseSseData("[DONE]"))
        assertNull(LocalGatewayExtraProtocolTranslator.parseSseData("  "))
        assertNull(LocalGatewayExtraProtocolTranslator.parseSseData("not-json"))
        assertEquals("x", LocalGatewayExtraProtocolTranslator.parseSseData("""{"delta":"x"}""")!!.str("delta"))
    }
}