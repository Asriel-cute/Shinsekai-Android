package com.dreemurr.shinsekai.chat

import com.dreemurr.shinsekai.testutil.parseJsonObject
import com.dreemurr.shinsekai.testutil.streamBody
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicSpecTest {

    private fun body(
        history: List<InputItem>,
        effort: ReasoningEffort = ReasoningEffort.none,
        cameraTool: Boolean = false,
    ): JsonObject = AnthropicSpec.streamBody("claude-x", history, effort, cameraTool)

    @Test
    fun systemHoistedAndPlainMessagesMerged() {
        val obj = body(
            listOf(
                InputItem(role = Role.system, content = "s1"),
                InputItem(role = Role.system, content = "s2"),
                InputItem(role = Role.user, content = "u1"),
                InputItem(role = Role.user, content = "u2"),
                InputItem(role = Role.assistant, content = "a1"),
            ),
        )
        assertEquals("claude-x", obj["model"]?.jsonPrimitive?.content)
        assertEquals(true, obj["stream"]?.jsonPrimitive?.boolean)
        assertEquals("16384", obj["max_tokens"]?.jsonPrimitive?.content)
        assertEquals("0.7", obj["temperature"]?.jsonPrimitive?.content)
        assertFalse(obj.containsKey("thinking"))
        assertFalse(obj.containsKey("tools"))
        assertFalse(obj.containsKey("response_format"))
        assertEquals("s1\n\ns2", obj["system"]?.jsonPrimitive?.content)

        val messages = obj["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant"), messages.map { it["role"]!!.jsonPrimitive.content })
        val blocks = messages[0]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, blocks.size)
        assertEquals("""{"type":"text","text":"u1"}""", blocks[0].toString())
        assertEquals("""{"type":"text","text":"u2"}""", blocks[1].toString())
        // 单文本块保持纯字符串 content。
        assertEquals("a1", messages[1]["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun singleMessageContentStaysString() {
        val messages = body(listOf(InputItem(role = Role.user, content = "hi")))["messages"]!!.jsonArray
        assertEquals("""{"role":"user","content":"hi"}""", messages[0].toString())
    }

    @Test
    fun noSystemKeyWhenHistoryHasNoSystem() {
        val obj = body(listOf(InputItem(role = Role.user, content = "hi")))
        assertFalse(obj.containsKey("system"))
    }

    @Test
    fun imageBlockUsesBase64Source() {
        val obj = body(listOf(InputItem(role = Role.user, content = "看图", imageBase64 = "QUJD")))
        val blocks = obj["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, blocks.size)
        assertEquals("""{"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"QUJD"}}""", blocks[1].toString())
    }

    @Test
    fun thinkingBudgetsPerEffortAndTemperatureOmitted() {
        val history = listOf(InputItem(role = Role.user, content = "hi"))
        val low = body(history, effort = ReasoningEffort.low)
        assertEquals("""{"type":"enabled","budget_tokens":2048}""", low["thinking"].toString())
        assertFalse(low.containsKey("temperature"))
        assertEquals("8192", body(history, effort = ReasoningEffort.high)["thinking"]!!.jsonObject["budget_tokens"]!!.jsonPrimitive.content)
        assertEquals("12288", body(history, effort = ReasoningEffort.max)["thinking"]!!.jsonObject["budget_tokens"]!!.jsonPrimitive.content)
        assertEquals(16384L, body(history, effort = ReasoningEffort.max)["max_tokens"]!!.jsonPrimitive.content.toLong())
        assertFalse(body(history, effort = ReasoningEffort.none).containsKey("thinking"))
    }

    @Test
    fun thinkingBlocksPlacedFirstInAssistantMessageBeforeToolUse() {
        val signatureBlock = ThinkingPart(text = "想", signature = "sig")
        val opaque = """{"type":"redacted_thinking","data":"opaque"}"""
        val history = listOf(
            InputItem(role = Role.user, content = "hi"),
            InputItem(role = Role.assistant, content = "先看看"),
            InputItem(
                type = InputType.function_call,
                role = Role.assistant,
                content = "{}",
                callId = "c1",
                toolName = CAMERA_TOOL_NAME,
                thinking = listOf(signatureBlock, ThinkingPart(opaque = opaque), ThinkingPart(text = "noSig", signature = "")),
            ),
        )
        val messages = body(history, effort = ReasoningEffort.low)["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, messages.size)
        val blocks = messages[1]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(5, blocks.size)
        assertEquals("""{"type":"thinking","thinking":"想","signature":"sig"}""", blocks[0].toString())
        assertEquals(opaque, blocks[1].toString())
        assertEquals("""{"type":"thinking","thinking":"noSig","signature":""}""", blocks[2].toString())
        assertEquals("""{"type":"text","text":"先看看"}""", blocks[3].toString())
        assertEquals("tool_use", blocks[4]["type"]!!.jsonPrimitive.content)
        assertEquals("c1", blocks[4]["id"]!!.jsonPrimitive.content)
        assertEquals(CAMERA_TOOL_NAME, blocks[4]["name"]!!.jsonPrimitive.content)
        assertEquals("{}", blocks[4]["input"].toString())
    }

    @Test
    fun toolUseParsesArgumentsAndToolResultIsUserMessage() {
        val history = listOf(
            InputItem(type = InputType.function_call, role = Role.assistant, content = """{"x":1}""", callId = "c1", toolName = "t"),
            InputItem(type = InputType.function_call, role = Role.assistant, content = "{broken", callId = "c2", toolName = "t"),
            InputItem(type = InputType.function_call_output, role = Role.user, content = "done", callId = "c1"),
        )
        val messages = body(history)["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, messages.size)
        val toolUse = messages[0]["content"]!!.jsonArray[0].jsonObject
        assertEquals("""{"x":1}""", toolUse["input"].toString())
        assertEquals("{}", messages[0]["content"]!!.jsonArray[1].jsonObject["input"].toString())

        val result = messages[1]
        assertEquals("user", result["role"]!!.jsonPrimitive.content)
        assertEquals("""{"type":"tool_result","tool_use_id":"c1","content":"done"}""", result["content"]!!.jsonArray[0].toString())
    }

    @Test
    fun cameraToolShape() {
        val tools = body(listOf(InputItem(role = Role.user, content = "hi")), cameraTool = true)["tools"]!!.jsonArray
        val tool = tools.single().jsonObject
        assertEquals(CAMERA_TOOL_NAME, tool["name"]?.jsonPrimitive?.content)
        assertTrue(tool["description"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("""{"type":"object","properties":{}}""", tool["input_schema"].toString())
    }

    @Test
    fun parsesThinkingTextureToolAndTerminals() {
        assertEquals(
            listOf(SseParseResult.ThinkingBoundary()),
            AnthropicSpec.parseSseData(parseJsonObject("""{"type":"content_block_start","content_block":{"type":"thinking"}}""")),
        )
        val redacted = parseJsonObject("""{"type":"content_block_start","content_block":{"type":"redacted_thinking","data":"x"}}""")
        assertEquals("""{"type":"redacted_thinking","data":"x"}""", (AnthropicSpec.parseSseData(redacted).single() as SseParseResult.ThinkingItem).json.toString())
        assertEquals(
            listOf(SseParseResult.CameraTool()),
            AnthropicSpec.parseSseData(
                parseJsonObject("""{"type":"content_block_start","content_block":{"type":"tool_use","name":"request_camera"}}"""),
            ),
        )
        assertTrue(
            AnthropicSpec.parseSseData(
                parseJsonObject("""{"type":"content_block_start","content_block":{"type":"tool_use","name":"other"}}"""),
            ).isEmpty(),
        )
        assertTrue(AnthropicSpec.parseSseData(parseJsonObject("""{"type":"content_block_start","content_block":{"type":"text"}}""")).isEmpty())
        assertTrue(AnthropicSpec.parseSseData(parseJsonObject("""{"type":"content_block_start"}""")).isEmpty())

        assertEquals(
            listOf(SseParseResult.Delta("你好")),
            AnthropicSpec.parseSseData(parseJsonObject("""{"type":"content_block_delta","delta":{"type":"text_delta","text":"你好"}}""")),
        )
        assertEquals(
            listOf(SseParseResult.Thinking("想")),
            AnthropicSpec.parseSseData(parseJsonObject("""{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"想"}}""")),
        )
        assertEquals(
            listOf(SseParseResult.ThinkingBoundary("sig")),
            AnthropicSpec.parseSseData(parseJsonObject("""{"type":"content_block_delta","delta":{"type":"signature_delta","signature":"sig"}}""")),
        )
        assertTrue(
            AnthropicSpec.parseSseData(
                parseJsonObject("""{"type":"content_block_delta","delta":{"type":"input_json_delta","partial_json":"{}"}}"""),
            ).isEmpty(),
        )
        assertTrue(AnthropicSpec.parseSseData(parseJsonObject("""{"type":"content_block_delta"}""")).isEmpty())

        assertEquals(listOf(SseParseResult.Done), AnthropicSpec.parseSseData(parseJsonObject("""{"type":"message_stop"}""")))
        assertEquals(
            listOf(SseParseResult.Failed("超载")),
            AnthropicSpec.parseSseData(parseJsonObject("""{"type":"error","error":{"message":"超载"}}""")),
        )
        assertEquals(listOf(SseParseResult.Failed("上游返回错误")), AnthropicSpec.parseSseData(parseJsonObject("""{"type":"error"}""")))
        assertTrue(AnthropicSpec.parseSseData(parseJsonObject("""{"type":"ping"}""")).isEmpty())
    }
}
