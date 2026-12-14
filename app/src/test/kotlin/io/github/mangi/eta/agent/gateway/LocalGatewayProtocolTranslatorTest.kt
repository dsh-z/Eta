package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OpenAI Chat Completions <-> Anthropic Messages 协议转换单测。
 * 纯 JVM，不依赖 Android / Robolectric。
 */
class LocalGatewayProtocolTranslatorTest {

    // ------------------------------------------------------------ OpenAI -> Anthropic request

    @Test
    fun `openAi request merges system and maps tools tool calls and sampling fields`() {
        val input = obj(
            """
            {
              "model": "gpt-4o",
              "messages": [
                {"role": "system", "content": "be nice"},
                {"role": "developer", "content": [{"type": "text", "text": "be brief"}]},
                {"role": "user", "content": "hi"},
                {"role": "assistant", "content": null, "tool_calls": [
                  {"id": "call_1", "type": "function",
                   "function": {"name": "get_weather", "arguments": "{\"city\":\"Paris\"}"}}
                ]},
                {"role": "tool", "tool_call_id": "call_1", "content": "sunny"}
              ],
              "tools": [{"type": "function", "function": {
                "name": "get_weather", "description": "weather",
                "parameters": {"type": "object", "properties": {"city": {"type": "string"}}}
              }}],
              "tool_choice": {"type": "function", "function": {"name": "get_weather"}},
              "max_completion_tokens": 256,
              "temperature": 0.3,
              "top_p": 0.9,
              "stream": true,
              "stop": ["END", "STOP"]
            }
            """.trimIndent()
        )

        val out = LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(input, "claude-x")
        assertEquals("claude-x", out.text("model"))
        assertEquals("be nice\nbe brief", out.text("system"))
        assertEquals(256, out["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(0.3, out["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(0.9, out["top_p"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertTrue(out["stream"]!!.jsonPrimitive.content.toBoolean())

        val stop = out["stop_sequences"]!!.jsonArray
        assertEquals(2, stop.size)
        assertEquals("END", stop[0].jsonPrimitive.content)

        val messages = out["messages"]!!.jsonArray
        assertEquals(3, messages.size)
        val assistant = messages[1].jsonObject
        assertEquals("assistant", assistant.text("role"))
        val toolUse = assistant["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_use", toolUse.text("type"))
        assertEquals("call_1", toolUse.text("id"))
        assertEquals("get_weather", toolUse.text("name"))
        assertEquals("Paris", toolUse["input"]!!.jsonObject.text("city"))

        val toolResultMessage = messages[2].jsonObject
        assertEquals("user", toolResultMessage.text("role"))
        val toolResult = toolResultMessage["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_result", toolResult.text("type"))
        assertEquals("call_1", toolResult.text("tool_use_id"))
        assertEquals("sunny", toolResult.text("content"))

        val tool = out["tools"]!!.jsonArray[0].jsonObject
        assertEquals("get_weather", tool.text("name"))
        assertEquals("weather", tool.text("description"))
        assertEquals(
            "string",
            tool["input_schema"]!!.jsonObject["properties"]!!.jsonObject["city"]!!.jsonObject.text("type")
        )

        val choice = out["tool_choice"]!!.jsonObject
        assertEquals("tool", choice.text("type"))
        assertEquals("get_weather", choice.text("name"))
    }

    @Test
    fun `openAi request merges consecutive tool messages into one user turn`() {
        val input = obj(
            """
            {
              "messages": [
                {"role": "assistant", "content": null, "tool_calls": [
                  {"id": "a", "type": "function", "function": {"name": "f", "arguments": "{}"}},
                  {"id": "b", "type": "function", "function": {"name": "g", "arguments": "{}"}}
                ]},
                {"role": "tool", "tool_call_id": "a", "content": "one"},
                {"role": "tool", "tool_call_id": "b", "content": "two"}
              ]
            }
            """.trimIndent()
        )

        val out = LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(input, "m")
        val messages = out["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        val blocks = messages[1].jsonObject["content"]!!.jsonArray
        assertEquals(2, blocks.size)
        assertEquals("a", blocks[0].jsonObject.text("tool_use_id"))
        assertEquals("one", blocks[0].jsonObject.text("content"))
        assertEquals("b", blocks[1].jsonObject.text("tool_use_id"))
        assertEquals("two", blocks[1].jsonObject.text("content"))
    }

    // ------------------------------------------------------------ Anthropic -> OpenAI request

    @Test
    fun `anthropic request extracts system and splits tool results`() {
        val input = obj(
            """
            {
              "model": "claude-3",
              "system": [{"type": "text", "text": "sys1"}, {"type": "text", "text": "sys2"}],
              "messages": [
                {"role": "user", "content": "hello"},
                {"role": "assistant", "content": [
                  {"type": "thinking", "thinking": "hmm"},
                  {"type": "text", "text": "calling"},
                  {"type": "tool_use", "id": "tu_1", "name": "search", "input": {"q": "x"}}
                ]},
                {"role": "user", "content": [
                  {"type": "tool_result", "tool_use_id": "tu_1",
                   "content": [{"type": "text", "text": "result!"}]},
                  {"type": "text", "text": "thanks"}
                ]}
              ],
              "tools": [{"name": "search", "description": "s",
                         "input_schema": {"type": "object", "properties": {"q": {"type": "string"}}}}],
              "tool_choice": {"type": "any"},
              "max_tokens": 1000,
              "stop_sequences": ["X"],
              "stream": true
            }
            """.trimIndent()
        )

        val out = LocalGatewayProtocolTranslator.anthropicToOpenAiChatRequest(input, "gpt-4o")
        val messages = out["messages"]!!.jsonArray
        assertEquals(5, messages.size)
        assertEquals("system", messages[0].jsonObject.text("role"))
        assertEquals("sys1\nsys2", messages[0].jsonObject.text("content"))

        val assistant = messages[2].jsonObject
        assertEquals("assistant", assistant.text("role"))
        assertEquals("calling", assistant.text("content"))
        assertEquals("hmm", assistant.text("reasoning_content"))
        val call = assistant["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("tu_1", call.text("id"))
        assertEquals("search", call["function"]!!.jsonObject.text("name"))
        assertEquals("x", obj(call["function"]!!.jsonObject.text("arguments")).text("q"))

        val toolMessage = messages[3].jsonObject
        assertEquals("tool", toolMessage.text("role"))
        assertEquals("tu_1", toolMessage.text("tool_call_id"))
        assertEquals("result!", toolMessage.text("content"))

        assertEquals("user", messages[4].jsonObject.text("role"))
        assertEquals("thanks", messages[4].jsonObject.text("content"))

        val tool = out["tools"]!!.jsonArray[0].jsonObject
        assertEquals("function", tool.text("type"))
        assertEquals("search", tool["function"]!!.jsonObject.text("name"))
        assertEquals("object", tool["function"]!!.jsonObject["parameters"]!!.jsonObject.text("type"))
        assertEquals("required", out["tool_choice"]!!.jsonPrimitive.content)
        assertEquals(1000, out["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals("X", out["stop"]!!.jsonArray[0].jsonPrimitive.content)
    }

    // ------------------------------------------------------------ responses

    @Test
    fun `anthropic response maps text thinking tool use and usage`() {
        val input = obj(
            """
            {
              "id": "msg_1", "type": "message", "role": "assistant", "model": "claude-3",
              "content": [
                {"type": "thinking", "thinking": "think"},
                {"type": "text", "text": "answer"},
                {"type": "tool_use", "id": "toolu_1", "name": "search", "input": {"q": "x"}}
              ],
              "stop_reason": "tool_use",
              "usage": {"input_tokens": 10, "output_tokens": 5, "cache_read_input_tokens": 2}
            }
            """.trimIndent()
        )

        val out = LocalGatewayProtocolTranslator.anthropicToOpenAiChatResponse(input, "virtual")
        assertEquals("msg_1", out.text("id"))
        assertEquals("chat.completion", out.text("object"))
        assertEquals("virtual", out.text("model"))
        val choice = out["choices"]!!.jsonArray[0].jsonObject
        assertEquals("tool_calls", choice.text("finish_reason"))
        val message = choice["message"]!!.jsonObject
        assertEquals("answer", message.text("content"))
        assertEquals("think", message.text("reasoning_content"))
        val call = message["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("toolu_1", call.text("id"))
        assertEquals("search", call["function"]!!.jsonObject.text("name"))
        assertEquals("x", obj(call["function"]!!.jsonObject.text("arguments")).text("q"))

        val usage = out["usage"]!!.jsonObject
        assertEquals(10, usage["prompt_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(5, usage["completion_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(15, usage["total_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(
            2,
            usage["prompt_tokens_details"]!!.jsonObject["cached_tokens"]!!.jsonPrimitive.content.toInt()
        )
    }

    @Test
    fun `anthropic response maps max_tokens to length and ignores empty tool calls`() {
        val input = obj(
            """
            {"id": "msg_2", "content": [{"type": "text", "text": "cut"}],
             "stop_reason": "max_tokens", "usage": {"input_tokens": 1, "output_tokens": 2}}
            """.trimIndent()
        )
        val out = LocalGatewayProtocolTranslator.anthropicToOpenAiChatResponse(input, "v")
        val choice = out["choices"]!!.jsonArray[0].jsonObject
        assertEquals("length", choice.text("finish_reason"))
        assertEquals("cut", choice["message"]!!.jsonObject.text("content"))
        assertNull(choice["message"]!!.jsonObject["tool_calls"])
        assertNull(out["usage"]!!.jsonObject["prompt_tokens_details"])
    }

    @Test
    fun `openAi response maps text reasoning tool calls and usage`() {
        val input = obj(
            """
            {
              "id": "chatcmpl-1", "object": "chat.completion",
              "choices": [{
                "index": 0,
                "message": {
                  "role": "assistant", "content": "hi", "reasoning_content": "why",
                  "tool_calls": [{"id": "call_1", "type": "function",
                    "function": {"name": "search", "arguments": "{\"q\":\"y\"}"}}]
                },
                "finish_reason": "length"
              }],
              "usage": {"prompt_tokens": 20, "completion_tokens": 7,
                        "prompt_tokens_details": {"cached_tokens": 3}}
            }
            """.trimIndent()
        )

        val out = LocalGatewayProtocolTranslator.openAiChatToAnthropicResponse(input, "claude-x")
        assertEquals("chatcmpl-1", out.text("id"))
        assertEquals("message", out.text("type"))
        assertEquals("assistant", out.text("role"))
        assertEquals("claude-x", out.text("model"))
        assertEquals("max_tokens", out.text("stop_reason"))
        assertTrue(out["stop_sequence"]!!.toString() == "null")

        val content = out["content"]!!.jsonArray
        assertEquals(3, content.size)
        assertEquals("thinking", content[0].jsonObject.text("type"))
        assertEquals("why", content[0].jsonObject.text("thinking"))
        assertEquals("text", content[1].jsonObject.text("type"))
        assertEquals("hi", content[1].jsonObject.text("text"))
        assertEquals("tool_use", content[2].jsonObject.text("type"))
        assertEquals("call_1", content[2].jsonObject.text("id"))
        assertEquals("y", content[2].jsonObject["input"]!!.jsonObject.text("q"))

        val usage = out["usage"]!!.jsonObject
        assertEquals(20, usage["input_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(7, usage["output_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(3, usage["cache_read_input_tokens"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `openAi response without text keeps an empty text block`() {
        val input = obj(
            """
            {"id": "c", "choices": [{"index": 0,
              "message": {"role": "assistant", "content": ""}, "finish_reason": "stop"}],
             "usage": {"prompt_tokens": 1, "completion_tokens": 0}}
            """.trimIndent()
        )
        val out = LocalGatewayProtocolTranslator.openAiChatToAnthropicResponse(input, "v")
        assertEquals("end_turn", out.text("stop_reason"))
        val content = out["content"]!!.jsonArray
        assertEquals(1, content.size)
        assertEquals("", content[0].jsonObject.text("text"))
    }

    // ------------------------------------------------------------ Anthropic stream -> OpenAI

    @Test
    fun `anthropic stream converts text thinking and usage`() {
        val converter = LocalGatewayProtocolTranslator.AnthropicStreamToOpenAiConverter("virtual")
        val chunks = mutableListOf<JsonObject>()
        chunks += converter.processEvent(obj(
            """
            {"type": "message_start", "message": {"id": "msg_1", "role": "assistant",
              "usage": {"input_tokens": 12, "output_tokens": 1}}}
            """.trimIndent()
        ))
        chunks += converter.processEvent(obj(
            """{"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}}"""
        ))
        chunks += converter.processEvent(obj(
            """{"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "Hel"}}"""
        ))
        chunks += converter.processEvent(obj(
            """{"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "lo"}}"""
        ))
        chunks += converter.processEvent(obj(
            """{"type": "content_block_start", "index": 1, "content_block": {"type": "thinking", "thinking": ""}}"""
        ))
        chunks += converter.processEvent(obj(
            """{"type": "content_block_delta", "index": 1, "delta": {"type": "thinking_delta", "thinking": "hmm"}}"""
        ))
        val finalChunk = converter.processEvent(obj(
            """
            {"type": "message_delta", "delta": {"stop_reason": "end_turn"}, "usage": {"output_tokens": 5}}
            """.trimIndent()
        )).single()

        assertEquals("msg_1", chunks.first().text("id"))
        assertEquals("assistant", deltaOf(chunks.first()).text("role"))
        assertEquals("Hello", chunkField(chunks, "content"))
        assertEquals("hmm", chunkField(chunks, "reasoning_content"))

        val choice = finalChunk["choices"]!!.jsonArray[0].jsonObject
        assertEquals("stop", choice.text("finish_reason"))
        val usage = finalChunk["usage"]!!.jsonObject
        assertEquals(12, usage["prompt_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(5, usage["completion_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals(17, usage["total_tokens"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `anthropic stream converts tool use deltas`() {
        val converter = LocalGatewayProtocolTranslator.AnthropicStreamToOpenAiConverter("virtual")
        val chunks = mutableListOf<JsonObject>()
        chunks += converter.processEvent(obj(
            """{"type": "message_start", "message": {"id": "msg_2", "usage": {"input_tokens": 3}}}"""
        ))
        chunks += converter.processEvent(obj(
            """
            {"type": "content_block_start", "index": 0,
             "content_block": {"type": "tool_use", "id": "toolu_1", "name": "get_weather"}}
            """.trimIndent()
        ))
        chunks += converter.processEvent(obj(
            """{"type": "content_block_delta", "index": 0,
                "delta": {"type": "input_json_delta", "partial_json": "{\"city\":"}}"""
        ))
        chunks += converter.processEvent(obj(
            """{"type": "content_block_delta", "index": 0,
                "delta": {"type": "input_json_delta", "partial_json": "\"Paris\"}"}}"""
        ))
        val finalChunk = converter.processEvent(obj(
            """{"type": "message_delta", "delta": {"stop_reason": "tool_use"}, "usage": {"output_tokens": 9}}"""
        )).single()

        val toolChunk = chunks[1]
        val toolCall = deltaOf(toolChunk)["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals(0, toolCall["index"]!!.jsonPrimitive.content.toInt())
        assertEquals("toolu_1", toolCall.text("id"))
        assertEquals("get_weather", toolCall["function"]!!.jsonObject.text("name"))

        val arguments = chunks.drop(2)
            .mapNotNull { chunk ->
                val calls = deltaOf(chunk)["tool_calls"] as? JsonArray ?: return@mapNotNull null
                (calls.firstOrNull() as? JsonObject)?.get("function")
                    ?.let { it as? JsonObject }?.get("arguments")?.jsonPrimitive?.contentOrNull
            }
            .joinToString("")
        assertEquals("Paris", obj(arguments).text("city"))
        assertEquals("tool_calls", finalChunk["choices"]!!.jsonArray[0].jsonObject.text("finish_reason"))
    }

    // ------------------------------------------------------------ OpenAI stream -> Anthropic

    @Test
    fun `openAi stream emits the full anthropic event sequence`() {
        val converter = LocalGatewayProtocolTranslator.OpenAiStreamToAnthropicConverter("claude-x")
        val events = mutableListOf<Pair<String, JsonObject>>()
        events += converter.processChunk(obj(
            """
            {"id": "chatcmpl-1", "created": 1700000000, "choices": [
              {"index": 0, "delta": {"role": "assistant", "content": ""}, "finish_reason": null}]}
            """.trimIndent()
        ))
        events += converter.processChunk(obj(
            """{"choices": [{"index": 0, "delta": {"content": "Hel"}}]}"""
        ))
        events += converter.processChunk(obj(
            """{"choices": [{"index": 0, "delta": {"content": "lo"}}]}"""
        ))
        events += converter.processChunk(obj(
            """
            {"choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}],
             "usage": {"prompt_tokens": 11, "completion_tokens": 4}}
            """.trimIndent()
        ))
        events += converter.finish()

        assertEquals(
            listOf(
                "message_start",
                "content_block_start",
                "content_block_delta",
                "content_block_delta",
                "content_block_stop",
                "message_delta",
                "message_stop",
            ),
            events.map { it.first },
        )

        val message = events[0].second["message"]!!.jsonObject
        assertEquals("chatcmpl-1", message.text("id"))
        assertEquals("claude-x", message.text("model"))
        assertEquals("assistant", message.text("role"))
        // OpenAI 的 usage 只在末尾 chunk 出现，message_start 时还拿不到 prompt_tokens。
        assertEquals(0, message["usage"]!!.jsonObject["input_tokens"]!!.jsonPrimitive.content.toInt())

        assertEquals("Hello", deltaField(events, "text"))
        assertEquals(0, events[1].second["index"]!!.jsonPrimitive.content.toInt())

        val messageDelta = events[5].second
        assertEquals("end_turn", messageDelta["delta"]!!.jsonObject.text("stop_reason"))
        assertEquals(4, messageDelta["usage"]!!.jsonObject["output_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals("message_stop", events[6].second.text("type"))
        assertTrue(converter.finish().isEmpty())
    }

    @Test
    fun `openAi stream converts tool calls into a tool use block`() {
        val converter = LocalGatewayProtocolTranslator.OpenAiStreamToAnthropicConverter("v")
        val events = mutableListOf<Pair<String, JsonObject>>()
        events += converter.processChunk(obj(
            """{"id": "chatcmpl-2", "choices": [{"index": 0, "delta": {"role": "assistant"}}]}"""
        ))
        events += converter.processChunk(obj(
            """
            {"choices": [{"index": 0, "delta": {"tool_calls": [
              {"index": 0, "id": "call_a", "type": "function",
               "function": {"name": "lookup", "arguments": ""}}]}}]}
            """.trimIndent()
        ))
        events += converter.processChunk(obj(
            """{"choices": [{"index": 0, "delta": {"tool_calls": [
                {"index": 0, "function": {"arguments": "{\"q\":\"x\"}"}}]}}]}"""
        ))
        events += converter.processChunk(obj(
            """{"choices": [{"index": 0, "delta": {}, "finish_reason": "tool_calls"}]}"""
        ))
        events += converter.finish()

        val start = events.first { it.first == "content_block_start" }.second
        val block = start["content_block"]!!.jsonObject
        assertEquals("tool_use", block.text("type"))
        assertEquals("call_a", block.text("id"))
        assertEquals("lookup", block.text("name"))

        val partial = events.filter { it.first == "content_block_delta" }
            .mapNotNull { (it.second["delta"] as? JsonObject)?.get("partial_json")?.jsonPrimitive?.contentOrNull }
            .joinToString("")
        assertEquals("x", obj(partial).text("q"))

        val messageDelta = events.first { it.first == "message_delta" }.second
        assertEquals("tool_use", messageDelta["delta"]!!.jsonObject.text("stop_reason"))
        assertEquals("message_stop", events.last().first)
    }

    @Test
    fun `openAi stream converts reasoning content into thinking deltas`() {
        val converter = LocalGatewayProtocolTranslator.OpenAiStreamToAnthropicConverter("v")
        val events = mutableListOf<Pair<String, JsonObject>>()
        events += converter.processChunk(obj(
            """{"id": "c", "choices": [{"index": 0, "delta": {"reasoning_content": "step 1"}}]}"""
        ))
        events += converter.processChunk(obj(
            """{"choices": [{"index": 0, "delta": {"reasoning_content": " step 2"}}]}"""
        ))
        events += converter.finish()

        val start = events.first { it.first == "content_block_start" }.second
        assertEquals("thinking", start["content_block"]!!.jsonObject.text("type"))
        assertEquals("step 1 step 2", deltaField(events, "thinking"))
        assertEquals("end_turn", events.first { it.first == "message_delta" }
            .second["delta"]!!.jsonObject.text("stop_reason"))
    }

    // ------------------------------------------------------------ round trip

    @Test
    fun `round trip request keeps tool use and tool result semantics`() {
        val anthropic = obj(
            """
            {
              "model": "claude-3",
              "system": "sys",
              "messages": [
                {"role": "user", "content": "go"},
                {"role": "assistant", "content": [
                  {"type": "text", "text": "calling"},
                  {"type": "tool_use", "id": "tu_9", "name": "do_it", "input": {"k": 1}}
                ]},
                {"role": "user", "content": [
                  {"type": "tool_result", "tool_use_id": "tu_9", "content": "done"}
                ]}
              ],
              "max_tokens": 128
            }
            """.trimIndent()
        )

        val openAi = LocalGatewayProtocolTranslator.anthropicToOpenAiChatRequest(anthropic, "gpt")
        val back = LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(openAi, "claude-3")

        assertEquals("sys", back.text("system"))
        assertEquals(128, back["max_tokens"]!!.jsonPrimitive.content.toInt())
        val messages = back["messages"]!!.jsonArray
        assertEquals(3, messages.size)
        assertEquals("go", messages[0].jsonObject["content"]!!.jsonArray[0].jsonObject.text("text"))

        val assistantBlocks = messages[1].jsonObject["content"]!!.jsonArray
        assertEquals("text", assistantBlocks[0].jsonObject.text("type"))
        assertEquals("calling", assistantBlocks[0].jsonObject.text("text"))
        assertEquals("tool_use", assistantBlocks[1].jsonObject.text("type"))
        assertEquals("tu_9", assistantBlocks[1].jsonObject.text("id"))
        assertEquals("do_it", assistantBlocks[1].jsonObject.text("name"))
        assertEquals("1", assistantBlocks[1].jsonObject["input"]!!.jsonObject["k"]!!.jsonPrimitive.content)

        val resultBlocks = messages[2].jsonObject["content"]!!.jsonArray
        assertEquals("tool_result", resultBlocks[0].jsonObject.text("type"))
        assertEquals("tu_9", resultBlocks[0].jsonObject.text("tool_use_id"))
        assertEquals("done", resultBlocks[0].jsonObject.text("content"))
    }

    @Test
    fun `tool choice variants map in both directions`() {
        val required = LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(
            obj("""{"messages": [], "tool_choice": "required"}"""),
            "m",
        )
        assertEquals("any", required["tool_choice"]!!.jsonObject.text("type"))

        val none = LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(
            obj("""{"messages": [], "tool_choice": "none"}"""),
            "m",
        )
        assertEquals("none", none["tool_choice"]!!.jsonObject.text("type"))

        val auto = LocalGatewayProtocolTranslator.anthropicToOpenAiChatRequest(
            obj("""{"messages": [], "tool_choice": {"type": "auto"}}"""),
            "m",
        )
        assertEquals("auto", auto["tool_choice"]!!.jsonPrimitive.content)

        val tool = LocalGatewayProtocolTranslator.anthropicToOpenAiChatRequest(
            obj("""{"messages": [], "tool_choice": {"type": "tool", "name": "f"}}"""),
            "m",
        )
        val choice = tool["tool_choice"]!!.jsonObject
        assertEquals("function", choice.text("type"))
        assertEquals("f", choice["function"]!!.jsonObject.text("name"))
    }

    @Test
    fun `openAi request maps stop string and image url content`() {
        val input = obj(
            """
            {"messages": [{"role": "user", "content": [
              {"type": "text", "text": "look"},
              {"type": "image_url", "image_url": {"url": "data:image/png;base64,QUJD"}}
            ]}], "stop": "END"}
            """.trimIndent()
        )
        val out = LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(input, "m")
        assertEquals(1, out["stop_sequences"]!!.jsonArray.size)
        assertEquals("END", out["stop_sequences"]!!.jsonArray[0].jsonPrimitive.content)

        val blocks = out["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(2, blocks.size)
        assertEquals("text", blocks[0].jsonObject.text("type"))
        assertEquals("image", blocks[1].jsonObject.text("type"))
        val source = blocks[1].jsonObject["source"]!!.jsonObject
        assertEquals("base64", source.text("type"))
        assertEquals("image/png", source.text("media_type"))
        assertEquals("QUJD", source.text("data"))
    }

    @Test
    fun `openAi request defaults max tokens when absent`() {
        val out = LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(
            obj("""{"messages": [{"role": "user", "content": "hi"}]}"""),
            "m",
        )
        assertEquals(4096, out["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertFalse(out.containsKey("system"))
    }

    // ------------------------------------------------------------ helpers

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun JsonObject.text(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun deltaOf(chunk: JsonObject): JsonObject =
        (chunk["choices"]!!.jsonArray[0].jsonObject)["delta"]!!.jsonObject

    private fun chunkField(chunks: List<JsonObject>, field: String): String =
        chunks.joinToString("") { (deltaOf(it)[field] as? JsonPrimitive)?.contentOrNull.orEmpty() }

    private fun deltaField(events: List<Pair<String, JsonObject>>, field: String): String =
        events.filter { it.first == "content_block_delta" }
            .mapNotNull { (it.second["delta"] as? JsonObject)?.get(field)?.jsonPrimitive?.contentOrNull }
            .joinToString("")
}
