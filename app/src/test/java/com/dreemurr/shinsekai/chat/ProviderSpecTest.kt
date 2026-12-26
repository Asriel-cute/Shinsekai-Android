package com.dreemurr.shinsekai.chat

import com.dreemurr.shinsekai.testutil.bodyText
import com.dreemurr.shinsekai.testutil.chatJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ProviderSpecTest {

    private fun JsonObject.obj(key: String) = getValue(key).jsonObject

    @Test
    fun specForMapsProviderAndApiType() {
        assertSame(ResponsesSpec, specFor(LlmProvider.OPENAI, OpenAiApiType.RESPONSES))
        assertSame(ChatCompletionsSpec, specFor(LlmProvider.OPENAI, OpenAiApiType.CHAT_COMPLETIONS))
        assertSame(AnthropicSpec, specFor(LlmProvider.ANTHROPIC, OpenAiApiType.RESPONSES))
        assertSame(GoogleSpec, specFor(LlmProvider.GOOGLE, OpenAiApiType.CHAT_COMPLETIONS))
    }

    @Test
    fun urlsAndHeaders() {
        assertEquals("responses", ResponsesSpec.streamUrl("m"))
        assertEquals("responses", ResponsesSpec.testUrl("m"))
        assertEquals("responses", ResponsesSpec.summaryUrl("m"))
        assertEquals("models", ResponsesSpec.modelsUrl())
        assertEquals(mapOf("Authorization" to "Bearer k"), ResponsesSpec.headers("k"))

        assertEquals("chat/completions", ChatCompletionsSpec.streamUrl("m"))
        assertEquals("models", ChatCompletionsSpec.modelsUrl())

        assertEquals("v1/messages", AnthropicSpec.streamUrl("m"))
        assertEquals("v1/models?limit=1000", AnthropicSpec.modelsUrl())
        assertEquals(mapOf("x-api-key" to "k", "anthropic-version" to "2023-06-01"), AnthropicSpec.headers("k"))

        assertEquals("v1beta/models/gemini-x:streamGenerateContent?alt=sse", GoogleSpec.streamUrl("gemini-x"))
        assertEquals("v1beta/models/gemini-x:streamGenerateContent?alt=sse", GoogleSpec.streamUrl("models/gemini-x"))
        assertEquals("v1beta/models/gemini-x:generateContent", GoogleSpec.testUrl("gemini-x"))
        assertEquals("v1beta/models/gemini-x:generateContent", GoogleSpec.testUrl("models/gemini-x"))
        assertEquals("v1beta/models/gemini-x:generateContent", GoogleSpec.summaryUrl("gemini-x"))
        assertEquals("v1beta/models?pageSize=1000", GoogleSpec.modelsUrl())
        assertEquals(mapOf("x-goog-api-key" to "k"), GoogleSpec.headers("k"))
    }

    @Test
    fun parseModelsSortsDataIdsAndToleratesBadBody() {
        val body = """{"data":[{"id":"z-model"},{"id":"a-model"},{"noId":true}]}"""
        assertEquals(listOf("a-model", "z-model"), ResponsesSpec.parseModels(body))
        assertEquals(listOf("a-model", "z-model"), ChatCompletionsSpec.parseModels(body))
        assertEquals(listOf("a-model", "z-model"), AnthropicSpec.parseModels(body))
        assertEquals(emptyList<String>(), ResponsesSpec.parseModels("not json"))
        assertEquals(emptyList<String>(), ResponsesSpec.parseModels("{}"))
    }

    @Test
    fun parseModelsGoogleFiltersSupportedMethods() {
        val body = """{"models":[
            {"name":"models/gemini-b"},
            {"name":"models/embed","supportedGenerationMethods":["embedContent"]},
            {"name":"models/gemini-a","supportedGenerationMethods":["generateContent","countTokens"]}
        ]}"""
        assertEquals(listOf("gemini-a", "gemini-b"), GoogleSpec.parseModels(body))
        assertEquals(emptyList<String>(), GoogleSpec.parseModels("oops"))
    }

    @Test
    fun summaryParsersHandleEachProviderShape() {
        assertEquals(
            "hello",
            ResponsesSpec.parseSummary(
                """{"output":[{"content":[{"type":"reasoning","text":"x"},{"type":"output_text","text":"hel"},{"type":"output_text","text":"lo"}]}]}""",
            ),
        )
        assertNull(ResponsesSpec.parseSummary("""{"output":[]}"""))
        assertNull(ResponsesSpec.parseSummary("bad"))

        assertEquals("sum", ChatCompletionsSpec.parseSummary("""{"choices":[{"message":{"content":"sum"}}]}"""))
        assertNull(ChatCompletionsSpec.parseSummary("""{"choices":[{"message":{"content":""}}]}"""))

        assertEquals("sum", AnthropicSpec.parseSummary("""{"content":[{"type":"text","text":"sum"}]}"""))
        assertNull(AnthropicSpec.parseSummary("""{"content":[]}"""))

        assertEquals("sum", GoogleSpec.parseSummary("""{"candidates":[{"content":{"parts":[{"text":"su"},{"text":"m"}]}}]}"""))
        assertNull(GoogleSpec.parseSummary("""{"candidates":[]}"""))
    }

    @Test
    fun testBodiesShareTinyPromptAndOutputCaps() {
        val responses = ResponsesSpec.buildTestBody(chatJson, "m").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("m", responses["model"]?.jsonPrimitive?.content)
        assertEquals(false, responses["stream"]?.jsonPrimitive?.boolean)
        assertEquals("16", responses["max_output_tokens"]?.jsonPrimitive?.content)
        assertEquals("none", responses.obj("reasoning")["effort"]?.jsonPrimitive?.content)
        assertEquals("只回复两个字符:ok", responses["input"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertFalse(responses.containsKey("response_format"))

        val chat = ChatCompletionsSpec.buildTestBody(chatJson, "m").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("16", chat["max_completion_tokens"]?.jsonPrimitive?.content)
        assertFalse(chat.containsKey("reasoning_effort"))
        assertEquals(false, chat["stream"]?.jsonPrimitive?.boolean)

        val anthropic = AnthropicSpec.buildTestBody(chatJson, "m").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("16", anthropic["max_tokens"]?.jsonPrimitive?.content)
        assertFalse(anthropic.containsKey("system"))

        val google = GoogleSpec.buildTestBody(chatJson, "m").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("16", google.obj("generationConfig")["maxOutputTokens"]?.jsonPrimitive?.content)
        assertFalse(google.obj("generationConfig").containsKey("temperature"))
    }

    @Test
    fun summaryBodiesCarrySystemAndOutputCaps() {
        val responses = ResponsesSpec.buildSummaryBody(chatJson, "m", "sys", "usr").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("2048", responses["max_output_tokens"]?.jsonPrimitive?.content)
        val input = responses["input"]!!.jsonArray
        assertEquals("system", input[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("sys", input[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("usr", input[1].jsonObject["content"]!!.jsonPrimitive.content)

        val chat = ChatCompletionsSpec.buildSummaryBody(chatJson, "m", "sys", "usr").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("2048", chat["max_completion_tokens"]?.jsonPrimitive?.content)
        val messages = chat["messages"]!!.jsonArray
        assertEquals(listOf("system", "user"), messages.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        assertFalse(chat.containsKey("response_format"))

        val anthropic = AnthropicSpec.buildSummaryBody(chatJson, "m", "sys", "usr").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("2048", anthropic["max_tokens"]?.jsonPrimitive?.content)
        assertEquals("sys", anthropic["system"]?.jsonPrimitive?.content)
        assertEquals("user", anthropic["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)

        val google = GoogleSpec.buildSummaryBody(chatJson, "m", "sys", "usr").bodyText().let(chatJson::parseToJsonElement).jsonObject
        assertEquals("2048", google.obj("generationConfig")["maxOutputTokens"]?.jsonPrimitive?.content)
        assertEquals("sys", google.obj("systemInstruction")["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("usr", google["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }
}
