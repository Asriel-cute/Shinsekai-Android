package com.dreemurr.shinsekai.chat

import com.dreemurr.shinsekai.session.SessionEntry
import com.dreemurr.shinsekai.testutil.MockServerRule
import com.dreemurr.shinsekai.testutil.chatJson
import com.dreemurr.shinsekai.testutil.chatSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class ContextCompressorTest {

    @get:Rule
    val mock = MockServerRule()

    private val server get() = mock.server
    private val compressor = ContextCompressor(ChatRepository())

    private fun settings() = ChatSettings(
        provider = LlmProvider.OPENAI,
        baseUrl = server.url("/v1/").toString(),
        apiKey = "k",
        modelName = "m",
    )

    private fun enqueueSummary(text: String, code: Int = 200) {
        server.enqueue(
            MockResponse.Builder()
                .code(code)
                .body("""{"output":[{"content":[{"type":"output_text","text":"$text"}]}]}""")
                .build(),
        )
    }

    @Test
    fun tooFewEntriesReturnNullWithoutRequest(): Unit = runBlocking {
        val history = listOf(SessionEntry(Role.system, "sys")) + List(ContextCompressor.RECENT_ENTRIES) {
            SessionEntry(Role.user, "u$it")
        }
        assertNull(compressor.compact(chatSession(history = history), settings()))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun compactBuildsSummaryEntryAndTranscript(): Unit = runBlocking {
        val folded = listOf(
            SessionEntry(Role.user, "第一句"),
            SessionEntry(
                Role.assistant,
                DialogJsonParser.encode(
                    listOf(
                        Dialog(name = "甲", sprite = "1", speech = "台词A"),
                        Dialog(name = "STAT", sprite = "-1", speech = "heart|生命|1"),
                        Dialog(name = "SCENE", sprite = "2", speech = ""),
                        Dialog(name = "CHOICE", sprite = "-1", speech = "A/B"),
                    ),
                ),
            ),
            SessionEntry(Role.user, "残片内容", complete = false),
            SessionEntry(Role.user, "【历史对话总结】旧摘要", summary = true),
        )
        val recent = List(ContextCompressor.RECENT_ENTRIES) { SessionEntry(Role.user, "recent-$it") }
        enqueueSummary("  新总结  ")

        val result = compressor.compact(chatSession(history = listOf(SessionEntry(Role.system, "sys")) + folded + recent), settings())!!
        assertEquals(4, result.foldedCount)
        assertEquals(
            SessionEntry(
                role = Role.user,
                content = "【历史对话总结】以下是之前对话的压缩总结：\n新总结\n\n请基于这个上下文继续对话。",
                summary = true,
            ),
            result.summaryEntry,
        )

        val request = server.takeRequest()
        assertEquals("/v1/responses", request.target)
        val body = chatJson.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals(false, body["stream"]?.jsonPrimitive?.boolean)
        assertEquals("2048", body["max_output_tokens"]?.jsonPrimitive?.content)
        val input = body["input"]!!.jsonArray.map { it.jsonObject }
        assertEquals("system", input[0]["role"]!!.jsonPrimitive.content)
        assertTrue(input[0]["content"]!!.jsonPrimitive.content.contains("对话总结助手"))
        val user = input[1]["content"]!!.jsonPrimitive.content
        assertTrue(user.contains("请将以下对话历史压缩成一个简洁的总结"))
        assertTrue(user.contains("\n用户：第一句\n甲：台词A\n【历史对话总结】旧摘要"))
        assertFalse(user.contains("残片内容"))
        assertFalse(user.contains("recent-"))
        assertFalse(user.contains("dialog"))
        assertFalse(user.contains("STAT"))
    }

    @Test
    fun capRecentDropsEarliestLinesWhenTranscriptTooLong(): Unit = runBlocking {
        val huge = "汉".repeat(70_000)
        val folded = listOf(
            SessionEntry(Role.user, "最早被丢弃"),
            SessionEntry(Role.user, huge),
        )
        val recent = List(ContextCompressor.RECENT_ENTRIES) { SessionEntry(Role.user, "recent-$it") }
        enqueueSummary("短总结")

        val result = compressor.compact(chatSession(history = listOf(SessionEntry(Role.system, "sys")) + folded + recent), settings())!!
        assertEquals(2, result.foldedCount)
        val body = chatJson.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        val user = body["input"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content
        assertTrue(user.contains(huge))
        assertFalse(user.contains("最早被丢弃"))
    }

    @Test
    fun emptySummaryOrHttpFailureThrowsIOException(): Unit = runBlocking {
        val folded = List(4) { SessionEntry(Role.user, "u$it") }
        val recent = List(ContextCompressor.RECENT_ENTRIES) { SessionEntry(Role.user, "recent-$it") }
        val history = listOf(SessionEntry(Role.system, "sys")) + folded + recent

        enqueueSummary("   ")
        try {
            compressor.compact(chatSession(history = history), settings())
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("摘要响应为空", e.message)
        }
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(500).body("oops").build())
        try {
            compressor.compact(chatSession(history = history), settings())
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("摘要响应为空", e.message)
        }
        server.takeRequest()
    }
}
