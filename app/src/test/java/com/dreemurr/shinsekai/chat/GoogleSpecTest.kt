package com.dreemurr.shinsekai.chat

import com.dreemurr.shinsekai.testutil.parseJsonObject
import com.dreemurr.shinsekai.testutil.streamBody
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleSpecTest {

    private fun body(
        history: List<InputItem>,
        effort: ReasoningEffort = ReasoningEffort.none,
        cameraTool: Boolean = false,
    ): JsonObject = GoogleSpec.streamBody("gemini-x", history, effort, cameraTool)

    @Test
    fun rolesMappedAndSystemInstructionSeparate() {
        val obj = body(
            listOf(
                InputItem(role = Role.system, content = "sys1"),
                InputItem(role = Role.system, content = "sys2"),
                InputItem(role = Role.user, content = "u1"),
                InputItem(role = Role.assistant, content = "a1"),
                InputItem(role = Role.assistant, content = "a2"),
            ),
        )
        assertEquals("sys1\n\nsys2", obj["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertFalse(obj["systemInstruction"]!!.jsonObject.containsKey("role"))
        assertEquals("0.7", obj["generationConfig"]!!.jsonObject["temperature"]!!.jsonPrimitive.content)
        assertFalse(obj["generationConfig"]!!.jsonObject.containsKey("thinkingConfig"))
        assertFalse(obj.containsKey("tools"))

        val contents = obj["contents"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "model"), contents.map { it["role"]!!.jsonPrimitive.content })
        val modelParts = contents[1]["parts"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("a1", "a2"), modelParts.map { it["text"]!!.jsonPrimitive.content })
    }

    @Test
    fun consecutiveUserMessagesMergedIntoOneContent() {
        val contents = body(
            listOf(
                InputItem(role = Role.user, content = "u1"),
                InputItem(role = Role.user, content = "u2"),
            ),
        )["contents"]!!.jsonArray
        assertEquals(1, contents.size)
        assertEquals(2, contents[0].jsonObject["parts"]!!.jsonArray.size)
    }

    @Test
    fun imagePartUsesInlineData() {
        val obj = body(listOf(InputItem(role = Role.user, content = "看图", imageBase64 = "QUJD")))
        val parts = obj["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray.map { it.jsonObject }
        assertEquals("""{"text":"看图"}""", parts[0].toString())
        assertEquals("""{"inline_data":{"mime_type":"image/jpeg","data":"QUJD"}}""", parts[1].toString())
    }

    @Test
    fun thinkingConfigPerEffort() {
        val history = listOf(InputItem(role = Role.user, content = "hi"))
        val low = body(history, effort = ReasoningEffort.low)["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("1024", low["thinkingBudget"]!!.jsonPrimitive.content)
        assertEquals("true", low["includeThoughts"]!!.jsonPrimitive.content)
        val high = body(history, effort = ReasoningEffort.high)["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("8192", high["thinkingBudget"]!!.jsonPrimitive.content)
        val max = body(history, effort = ReasoningEffort.max)["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("-1", max["thinkingBudget"]!!.jsonPrimitive.content)
        assertFalse(body(history, effort = ReasoningEffort.none)["generationConfig"]!!.jsonObject.containsKey("thinkingConfig"))
    }

    @Test
    fun functionCallCarriesThoughtSignatureAndResponseShape() {
        val history = listOf(
            InputItem(role = Role.user, content = "hi"),
            InputItem(type = InputType.function_call, role = Role.assistant, content = "{}", callId = "c1", toolName = CAMERA_TOOL_NAME, thoughtSignature = "sig"),
            InputItem(type = InputType.function_call_output, role = Role.user, content = "done", callId = "c1", toolName = CAMERA_TOOL_NAME),
        )
        val contents = body(history)["contents"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, contents.size)
        assertEquals("model", contents[1]["role"]!!.jsonPrimitive.content)
        val part = contents[1]["parts"]!!.jsonArray[0].jsonObject
        assertEquals(CAMERA_TOOL_NAME, part["functionCall"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("{}", part["functionCall"]!!.jsonObject["args"].toString())
        assertEquals("sig", part["thoughtSignature"]!!.jsonPrimitive.content)

        val result = contents[2]
        assertEquals("user", result["role"]!!.jsonPrimitive.content)
        assertEquals(
            """{"functionResponse":{"name":"request_camera","response":{"result":"done"}}}""",
            result["parts"]!!.jsonArray[0].toString(),
        )
    }

    @Test
    fun functionCallWithoutSignatureOmitsField() {
        val history = listOf(
            InputItem(type = InputType.function_call, role = Role.assistant, content = "{broken", callId = "c1", toolName = "t"),
        )
        val part = body(history)["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject
        assertFalse(part.containsKey("thoughtSignature"))
        assertEquals("{}", part["functionCall"]!!.jsonObject["args"].toString())
    }

    @Test
    fun cameraToolShape() {
        val tools = body(listOf(InputItem(role = Role.user, content = "hi")), cameraTool = true)["tools"]!!.jsonArray
        val decl = tools.single().jsonObject["functionDeclarations"]!!.jsonArray.single().jsonObject
        assertEquals(CAMERA_TOOL_NAME, decl["name"]?.jsonPrimitive?.content)
        assertTrue(decl["description"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("""{"type":"object","properties":{}}""", decl["parameters"].toString())
    }

    @Test
    fun parsesThoughtTextToolAndError() {
        val thought = parseJsonObject("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"想"}]}}]}""")
        assertEquals(listOf(SseParseResult.Thinking("想")), GoogleSpec.parseSseData(thought))

        val text = parseJsonObject("""{"candidates":[{"content":{"parts":[{"text":"hi"}]}}]}""")
        assertEquals(listOf(SseParseResult.Delta("hi")), GoogleSpec.parseSseData(text))

        val mixed = parseJsonObject(
            """{"candidates":[{"content":{"parts":[{"text":"看"},{"functionCall":{"name":"request_camera"},"thoughtSignature":"sig"}]}}]}""",
        )
        assertEquals(listOf(SseParseResult.Delta("看"), SseParseResult.CameraTool("sig")), GoogleSpec.parseSseData(mixed))

        assertTrue(
            GoogleSpec.parseSseData(parseJsonObject("""{"candidates":[{"content":{"parts":[{"functionCall":{"name":"other"}}]}}]}""")).isEmpty(),
        )
        assertTrue(GoogleSpec.parseSseData(parseJsonObject("""{"candidates":[]}""")).isEmpty())
        assertTrue(GoogleSpec.parseSseData(parseJsonObject("""{"candidates":[{"content":{}}]}""")).isEmpty())
        assertEquals(
            listOf(SseParseResult.Failed("配额用尽")),
            GoogleSpec.parseSseData(parseJsonObject("""{"error":{"message":"配额用尽"}}""")),
        )
        assertEquals(listOf(SseParseResult.Failed("上游返回错误")), GoogleSpec.parseSseData(parseJsonObject("""{"error":{}}""")))
    }
}
