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

class ChatCompletionsSpecTest {

    private fun body(
        history: List<InputItem>,
        effort: ReasoningEffort = ReasoningEffort.none,
        cameraTool: Boolean = false,
    ): JsonObject = ChatCompletionsSpec.streamBody("gpt-x", history, effort, cameraTool)

    @Test
    fun plainTextRequestShape() {
        val obj = body(
            listOf(
                InputItem(role = Role.system, content = "sys"),
                InputItem(role = Role.user, content = "hi"),
            ),
        )
        assertEquals("gpt-x", obj["model"]?.jsonPrimitive?.content)
        assertEquals(true, obj["stream"]?.jsonPrimitive?.boolean)
        assertEquals("0.7", obj["temperature"]?.jsonPrimitive?.content)
        assertFalse(obj.containsKey("reasoning_effort"))
        assertFalse(obj.containsKey("tools"))
        assertFalse(obj.containsKey("response_format"))
        val messages = obj["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        assertEquals(listOf("sys", "hi"), messages.map { it["content"]!!.jsonPrimitive.content })
    }

    @Test
    fun reasoningEffortOnlySentWhenEnabled() {
        val obj = body(listOf(InputItem(role = Role.user, content = "hi")), effort = ReasoningEffort.high)
        assertEquals("high", obj["reasoning_effort"]?.jsonPrimitive?.content)
        val none = body(listOf(InputItem(role = Role.user, content = "hi")), effort = ReasoningEffort.none)
        assertFalse(none.containsKey("reasoning_effort"))
    }

    @Test
    fun imageMessageUsesTextAndImageUrlParts() {
        val obj = body(listOf(InputItem(role = Role.user, content = "看图", imageBase64 = "QUJD")))
        val content = obj["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, content.size)
        assertEquals("""{"type":"text","text":"看图"}""", content[0].toString())
        assertEquals("""{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,QUJD"}}""", content[1].toString())
    }

    @Test
    fun cameraToolShape() {
        val tools = body(listOf(InputItem(role = Role.user, content = "hi")), cameraTool = true)["tools"]!!.jsonArray
        val tool = tools.single().jsonObject
        assertEquals("function", tool["type"]?.jsonPrimitive?.content)
        val fn = tool["function"]!!.jsonObject
        assertEquals("request_camera", fn["name"]?.jsonPrimitive?.content)
        assertTrue(fn["description"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("""{"type":"object","properties":{}}""", fn["parameters"].toString())
    }

    @Test
    fun functionCallsMergeIntoPrecedingAssistantAndStandaloneCreatesNullContent() {
        val history = listOf(
            InputItem(role = Role.assistant, content = "先看看"),
            InputItem(type = InputType.function_call, role = Role.assistant, content = "{}", callId = "c1", toolName = "request_camera"),
            InputItem(type = InputType.function_call, role = Role.assistant, content = """{"a":1}""", callId = "c2", toolName = "t2"),
            InputItem(type = InputType.function_call_output, role = Role.user, content = "ok", callId = "c1"),
            InputItem(type = InputType.message, role = Role.assistant, content = "收到"),
            InputItem(type = InputType.function_call, role = Role.assistant, content = "{}", callId = "c3", toolName = "t3"),
        )
        val messages = body(history)["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, messages.size)

        val first = messages[0]
        assertEquals("assistant", first["role"]?.jsonPrimitive?.content)
        assertEquals("先看看", first["content"]?.jsonPrimitive?.content)
        val calls = first["tool_calls"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("c1", "c2"), calls.map { it["id"]!!.jsonPrimitive.content })
        assertEquals("request_camera", calls[0]["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("{}", calls[0]["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content)
        assertEquals("""{"a":1}""", calls[1]["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content)
        assertEquals("function", calls[0]["type"]!!.jsonPrimitive.content)

        assertEquals("tool", messages[1]["role"]?.jsonPrimitive?.content)
        assertEquals("c1", messages[1]["tool_call_id"]?.jsonPrimitive?.content)
        assertEquals("ok", messages[1]["content"]?.jsonPrimitive?.content)

        // 紧邻 assistant 文本后的 function_call 并入同一条消息。
        assertEquals("assistant", messages[2]["role"]?.jsonPrimitive?.content)
        assertEquals("收到", messages[2]["content"]?.jsonPrimitive?.content)
        assertEquals("c3", messages[2]["tool_calls"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun functionCallWithoutPrecedingAssistantCreatesNullContentMessage() {
        val history = listOf(
            InputItem(type = InputType.function_call, role = Role.assistant, content = "{}", callId = "c1", toolName = CAMERA_TOOL_NAME),
        )
        val message = body(history)["messages"]!!.jsonArray.single().jsonObject
        assertEquals("assistant", message["role"]?.jsonPrimitive?.content)
        assertEquals("null", message["content"].toString())
        assertEquals("c1", message["tool_calls"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun parsesSseDeltaReasoningToolAndFinish() {
        assertEquals(
            listOf(SseParseResult.Delta("你"), SseParseResult.Done),
            ChatCompletionsSpec.parseSseData(parseJsonObject("""{"choices":[{"delta":{"content":"你"},"finish_reason":"stop"}]}""")),
        )
        assertEquals(
            listOf(SseParseResult.Thinking("想")),
            ChatCompletionsSpec.parseSseData(parseJsonObject("""{"choices":[{"delta":{"reasoning_content":"想"}}]}""")),
        )
        assertEquals(
            listOf(SseParseResult.Thinking("想")),
            ChatCompletionsSpec.parseSseData(parseJsonObject("""{"choices":[{"delta":{"reasoning":"想"}}]}""")),
        )
        assertEquals(
            listOf(SseParseResult.Thinking("优先")),
            ChatCompletionsSpec.parseSseData(parseJsonObject("""{"choices":[{"delta":{"reasoning_content":"优先","reasoning":"忽略"}}]}""")),
        )
        assertEquals(
            listOf(SseParseResult.CameraTool()),
            ChatCompletionsSpec.parseSseData(
                parseJsonObject("""{"choices":[{"delta":{"tool_calls":[{"function":{"name":"request_camera"}}]}}]}"""),
            ),
        )
        assertTrue(
            ChatCompletionsSpec.parseSseData(
                parseJsonObject("""{"choices":[{"delta":{"tool_calls":[{"function":{"name":"other"}}]}}]}"""),
            ).isEmpty(),
        )
        assertTrue(ChatCompletionsSpec.parseSseData(parseJsonObject("""{"choices":[]}""")).isEmpty())
        assertTrue(ChatCompletionsSpec.parseSseData(parseJsonObject("""{"choices":[{"delta":{}}]}""")).isEmpty())
        assertEquals(
            listOf(SseParseResult.Failed("限流")),
            ChatCompletionsSpec.parseSseData(parseJsonObject("""{"error":{"message":"限流"}}""")),
        )
        assertEquals(listOf(SseParseResult.Failed("上游返回错误")), ChatCompletionsSpec.parseSseData(parseJsonObject("""{"error":{}}""")))
    }
}
