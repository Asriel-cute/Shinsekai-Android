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

class ResponsesSpecTest {

    private fun body(
        history: List<InputItem>,
        effort: ReasoningEffort = ReasoningEffort.none,
        cameraTool: Boolean = false,
    ): JsonObject = ResponsesSpec.streamBody("gpt-x", history, effort, cameraTool)

    @Test
    fun plainTextRequestKeepsStringContentAndSendsDefaults() {
        val obj = body(
            listOf(
                InputItem(role = Role.system, content = "sys"),
                InputItem(role = Role.user, content = "hi"),
                InputItem(role = Role.assistant, content = "yo"),
            ),
        )
        assertEquals("gpt-x", obj["model"]?.jsonPrimitive?.content)
        assertEquals(true, obj["stream"]?.jsonPrimitive?.boolean)
        assertEquals("0.7", obj["temperature"]?.jsonPrimitive?.content)
        assertEquals("""{"effort":"none"}""", obj["reasoning"].toString())
        assertFalse(obj.containsKey("tools"))
        assertFalse(obj.containsKey("text"))
        assertFalse(obj.containsKey("response_format"))

        val input = obj["input"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("system", "user", "assistant"), input.map { it["role"]!!.jsonPrimitive.content })
        assertEquals(listOf("message", "message", "message"), input.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("sys", input[0]["content"]!!.jsonPrimitive.content)
        assertEquals("hi", input[1]["content"]!!.jsonPrimitive.content)
        assertEquals("yo", input[2]["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun reasoningSummaryOnlyAddedWhenThinkingEnabled() {
        val low = body(listOf(InputItem(role = Role.user, content = "hi")), effort = ReasoningEffort.low)
        assertEquals("""{"effort":"low","summary":"auto"}""", low["reasoning"].toString())
        val max = body(listOf(InputItem(role = Role.user, content = "hi")), effort = ReasoningEffort.max)
        assertEquals("""{"effort":"max","summary":"auto"}""", max["reasoning"].toString())
    }

    @Test
    fun imageMessageUsesInputTextAndInputImageParts() {
        val obj = body(listOf(InputItem(role = Role.user, content = "看图", imageBase64 = "QUJD")))
        val content = obj["input"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, content.size)
        assertEquals("""{"type":"input_text","text":"看图"}""", content[0].toString())
        assertEquals("""{"type":"input_image","image_url":"data:image/jpeg;base64,QUJD"}""", content[1].toString())
    }

    @Test
    fun cameraToolDeclaredOnlyWhenRequested() {
        val obj = body(listOf(InputItem(role = Role.user, content = "hi")), cameraTool = true)
        val tools = obj["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        val tool = tools[0].jsonObject
        assertEquals("function", tool["type"]?.jsonPrimitive?.content)
        assertEquals("request_camera", tool["name"]?.jsonPrimitive?.content)
        assertTrue(tool["description"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("""{"type":"object","properties":{}}""", tool["parameters"].toString())
        assertFalse(obj.containsKey("tool_choice"))
        assertFalse(obj.containsKey("response_format"))
    }

    @Test
    fun functionCallReplaysOpaqueReasoningBeforeIt() {
        val raw = """{"type":"reasoning","id":"rs_1","encrypted_content":"x"}"""
        val item = InputItem(
            type = InputType.function_call,
            role = Role.assistant,
            content = "{}",
            callId = "call_1",
            toolName = CAMERA_TOOL_NAME,
            thinking = listOf(
                ThinkingPart(opaque = raw),
                ThinkingPart(text = "plain", signature = "sig"),
                ThinkingPart(opaque = "not json"),
            ),
        )
        val input = body(listOf(item))["input"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, input.size)
        assertEquals(raw, input[0].toString())
        assertEquals("function_call", input[1]["type"]?.jsonPrimitive?.content)
        assertEquals("call_1", input[1]["call_id"]?.jsonPrimitive?.content)
        assertEquals(CAMERA_TOOL_NAME, input[1]["name"]?.jsonPrimitive?.content)
        assertEquals("{}", input[1]["arguments"]?.jsonPrimitive?.content)
    }

    @Test
    fun functionCallOutputSerialized() {
        val item = InputItem(type = InputType.function_call_output, role = Role.user, content = "done", callId = "call_1")
        val input = body(listOf(item))["input"]!!.jsonArray[0].jsonObject
        assertEquals("""{"type":"function_call_output","call_id":"call_1","output":"done"}""", input.toString())
    }

    @Test
    fun parsesSseDeltasThinkingAndTerminals() {
        assertEquals(listOf(SseParseResult.Delta("hi")), ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.output_text.delta","delta":"hi"}""")))
        assertTrue(ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.output_text.delta"}""")).isEmpty())
        assertEquals(
            listOf(SseParseResult.Thinking("想")),
            ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.reasoning_summary_text.delta","delta":"想"}""")),
        )
        assertEquals(
            listOf(SseParseResult.Thinking("raw")),
            ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.reasoning_text.delta","delta":"raw"}""")),
        )
        assertTrue(ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.reasoning_summary_text.delta","delta":""}""")).isEmpty())
        assertEquals(listOf(SseParseResult.Done), ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.completed"}""")))
        assertEquals(listOf(SseParseResult.Done), ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.incomplete"}""")))
        assertEquals(
            listOf(SseParseResult.Failed("额度不足")),
            ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.failed","response":{"error":{"message":"额度不足"}}}""")),
        )
        assertEquals(listOf(SseParseResult.Failed("上游返回错误")), ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.failed"}""")))
        assertTrue(ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.created"}""")).isEmpty())
    }

    @Test
    fun parsesCameraToolAndReasoningItems() {
        val added = parseJsonObject("""{"type":"response.output_item.added","item":{"type":"function_call","name":"request_camera"}}""")
        assertEquals(listOf(SseParseResult.CameraTool()), ResponsesSpec.parseSseData(added))
        val other = parseJsonObject("""{"type":"response.output_item.added","item":{"type":"function_call","name":"other"}}""")
        assertTrue(ResponsesSpec.parseSseData(other).isEmpty())

        val reasoning = """{"type":"reasoning","id":"rs_1","summary":[]}"""
        val addedReasoning = parseJsonObject("""{"type":"response.output_item.added","item":$reasoning}""")
        assertTrue(ResponsesSpec.parseSseData(addedReasoning).isEmpty())
        val doneReasoning = parseJsonObject("""{"type":"response.output_item.done","item":$reasoning}""")
        val result = ResponsesSpec.parseSseData(doneReasoning).single() as SseParseResult.ThinkingItem
        assertEquals(reasoning, result.json.toString())

        assertTrue(ResponsesSpec.parseSseData(parseJsonObject("""{"type":"response.output_item.done"}""")).isEmpty())
    }
}
