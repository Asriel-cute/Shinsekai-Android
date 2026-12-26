package com.dreemurr.shinsekai.chat

import com.dreemurr.shinsekai.testutil.MockServerRule
import com.dreemurr.shinsekai.testutil.assertInstanceOf
import com.dreemurr.shinsekai.testutil.chatJson
import com.dreemurr.shinsekai.testutil.sse
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class ChatRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val mock = MockServerRule()

    private val server get() = mock.server
    private val repo = ChatRepository()

    private fun baseUrl() = server.url("/v1/").toString()

    private fun settings(
        provider: LlmProvider = LlmProvider.OPENAI,
        apiType: OpenAiApiType = OpenAiApiType.RESPONSES,
        model: String = "test-model",
        base: String = baseUrl(),
    ) = ChatSettings(
        provider = provider,
        apiType = apiType,
        baseUrl = base,
        apiKey = "sk-test",
        modelName = model,
        reasoningEffort = "low",
    )

    private fun textResponse(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).body(body).build()

    private fun dialogDelta(speech: String = "你好", name: String = "甲", sprite: String = "1") =
        """{"type":"response.output_text.delta","delta":"{\"dialog\":[{\"name\":\"$name\",\"sprite\":\"$sprite\",\"speech\":\"$speech\"}]}"}"""

    private fun requestJson(request: RecordedRequest): JsonObject =
        chatJson.parseToJsonElement(request.body!!.utf8()).jsonObject

    @Test
    fun responsesStreamEmitsDialogPartsAndCompletedRawText(): Unit = runBlocking {
        server.enqueue(textResponse(sse(dialogDelta(), """{"type":"response.completed"}""")))

        val events = repo.getChatStream(
            settings(),
            listOf(InputItem(role = Role.user, content = "hi")),
            cameraTool = false,
            cameraBudget = 0,
        ).toList()

        val expectedText = """{"dialog":[{"name":"甲","sprite":"1","speech":"你好"}]}"""
        assertEquals(
            listOf(
                ChatStreamEvent.DialogPart(Dialog(name = "甲", sprite = "1", speech = "你好")),
                ChatStreamEvent.Completed(expectedText),
            ),
            events,
        )
        assertNull(repo.rawTextSoFar())

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/responses", request.target)
        assertEquals("Bearer sk-test", request.headers["Authorization"])
        val body = requestJson(request)
        assertEquals("test-model", body["model"]?.jsonPrimitive?.content)
        assertEquals(true, body["stream"]?.jsonPrimitive?.boolean)
        assertFalse(body.containsKey("response_format"))
        assertFalse(body.containsKey("tools"))
        assertEquals("""{"effort":"low","summary":"auto"}""", body["reasoning"].toString())
    }

    @Test
    fun doneSentinelFinishesOpenAiStream(): Unit = runBlocking {
        server.enqueue(textResponse(sse(dialogDelta("好"), "[DONE]")))
        val events = repo.getChatStream(settings(), listOf(InputItem(role = Role.user, content = "hi")), false, 0).toList()
        assertEquals(2, events.size)
        assertEquals(ChatStreamEvent.DialogPart(Dialog(name = "甲", sprite = "1", speech = "好")), events[0])
        assertTrue(events[1] is ChatStreamEvent.Completed)
    }

    @Test
    fun anthropicStreamCollectsThinkingPartsWithSignature(): Unit = runBlocking {
        server.enqueue(
            textResponse(
                sse(
                    """{"type":"content_block_start","content_block":{"type":"thinking"}}""",
                    """{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"考"}}""",
                    """{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"虑"}}""",
                    """{"type":"content_block_delta","delta":{"type":"signature_delta","signature":"sig-1"}}""",
                    """{"type":"content_block_start","content_block":{"type":"text"}}""",
                    """{"type":"content_block_delta","delta":{"type":"text_delta","text":"{\"dialog\":[{\"name\":\"甲\",\"speech\":\"嗨\"}]}"}}""",
                    """{"type":"message_stop"}""",
                ),
            ),
        )
        val events = repo.getChatStream(
            settings(provider = LlmProvider.ANTHROPIC),
            listOf(InputItem(role = Role.user, content = "hi")),
            false,
            0,
        ).toList()

        assertEquals(
            listOf(
                ChatStreamEvent.Thinking("考"),
                ChatStreamEvent.Thinking("虑"),
                ChatStreamEvent.DialogPart(Dialog(name = "甲", sprite = "-1", speech = "嗨")),
                ChatStreamEvent.Completed(
                    rawText = """{"dialog":[{"name":"甲","speech":"嗨"}]}""",
                    thinking = listOf(ThinkingPart(text = "考虑", signature = "sig-1")),
                ),
            ),
            events,
        )
        val request = server.takeRequest()
        assertEquals("/v1/v1/messages", request.target)
        assertEquals("sk-test", request.headers["x-api-key"])
        assertEquals("2023-06-01", request.headers["anthropic-version"])
        val body = requestJson(request)
        assertEquals("""{"type":"enabled","budget_tokens":2048}""", body["thinking"].toString())
        assertFalse(body.containsKey("temperature"))
    }

    @Test
    fun chatCompletionsAndGoogleStreamsAreSupported(): Unit = runBlocking {
        server.enqueue(
            textResponse(
                sse(
                    """{"choices":[{"delta":{"content":"{\"dialog\":[{\"name\":\"甲\",\"speech\":\"一\"}]}"}}]}""",
                    """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
                ),
            ),
        )
        val chatEvents = repo.getChatStream(
            settings(apiType = OpenAiApiType.CHAT_COMPLETIONS),
            listOf(InputItem(role = Role.user, content = "hi")),
            false,
            0,
        ).toList()
        assertEquals(ChatStreamEvent.DialogPart(Dialog(name = "甲", sprite = "-1", speech = "一")), chatEvents.first())
        assertTrue(chatEvents.last() is ChatStreamEvent.Completed)
        assertEquals("/v1/chat/completions", server.takeRequest().target)

        server.enqueue(
            textResponse(
                sse("""{"candidates":[{"content":{"parts":[{"text":"{\"dialog\":[{\"name\":\"甲\",\"speech\":\"二\"}]}"}]}}]}"""),
            ),
        )
        val googleEvents = repo.getChatStream(
            settings(provider = LlmProvider.GOOGLE, model = "gemini-x", base = server.url("/").toString()),
            listOf(InputItem(role = Role.user, content = "hi")),
            false,
            0,
        ).toList()
        assertEquals(ChatStreamEvent.DialogPart(Dialog(name = "甲", sprite = "-1", speech = "二")), googleEvents.first())
        assertTrue(googleEvents.last() is ChatStreamEvent.Completed)
        assertEquals("/v1beta/models/gemini-x:streamGenerateContent?alt=sse", server.takeRequest().target)
    }

    @Test
    fun cameraToolEmitsEventDropsFollowingTextAndRespectsBudget(): Unit = runBlocking {
        val cameraStream = sse(
            dialogDelta("看这里"),
            """{"type":"response.output_item.added","item":{"type":"function_call","name":"request_camera"}}""",
            """{"type":"response.output_text.delta","delta":"后文被丢弃"}""",
            """{"type":"response.completed"}""",
        )
        server.enqueue(textResponse(cameraStream))
        val events = repo.getChatStream(
            settings(),
            listOf(InputItem(role = Role.user, content = "hi")),
            cameraTool = true,
            cameraBudget = 1,
        ).toList()
        assertEquals(
            listOf(
                ChatStreamEvent.DialogPart(Dialog(name = "甲", sprite = "1", speech = "看这里")),
                ChatStreamEvent.CameraRequested(null),
                ChatStreamEvent.Completed("""{"dialog":[{"name":"甲","sprite":"1","speech":"看这里"}]}"""),
            ),
            events,
        )
        val body = requestJson(server.takeRequest())
        assertEquals("request_camera", body["tools"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)
        assertFalse(body.containsKey("tool_choice"))

        // 预算为 0 时工具命中被静默忽略，后续文本照常拼接进原文。
        server.enqueue(textResponse(cameraStream))
        val noBudget = repo.getChatStream(
            settings(),
            listOf(InputItem(role = Role.user, content = "hi")),
            cameraTool = true,
            cameraBudget = 0,
        ).toList()
        assertTrue(noBudget.none { it is ChatStreamEvent.CameraRequested })
        val completed = noBudget.last() as ChatStreamEvent.Completed
        assertTrue(completed.rawText.endsWith("后文被丢弃"))
    }

    @Test
    fun imagePathResolvedToBase64AndMissingFileFallsBackToPlainText(): Unit = runBlocking {
        val frame = tmp.newFile("frame.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val okStream = sse("""{"type":"response.output_text.delta","delta":"{\"dialog\":[{\"name\":\"甲\",\"speech\":\"看到了\"}]}"}""", "[DONE]")
        server.enqueue(textResponse(okStream))
        server.enqueue(textResponse(okStream))

        repo.getChatStream(
            settings(),
            listOf(InputItem(role = Role.user, content = "（摄像头画面）", imagePath = frame.absolutePath)),
            false,
            0,
        ).toList()
        val withImage = requestJson(server.takeRequest())
        val parts = withImage["input"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, parts.size)
        assertEquals("input_text", parts[0]["type"]?.jsonPrimitive?.content)
        assertEquals("（摄像头画面）", parts[0]["text"]?.jsonPrimitive?.content)
        assertEquals("input_image", parts[1]["type"]?.jsonPrimitive?.content)
        assertEquals("data:image/jpeg;base64,AQID", parts[1]["image_url"]?.jsonPrimitive?.content)

        repo.getChatStream(
            settings(),
            listOf(InputItem(role = Role.user, content = "（摄像头画面）", imagePath = File(tmp.root, "missing.jpg").absolutePath)),
            false,
            0,
        ).toList()
        val withoutImage = requestJson(server.takeRequest())
        assertEquals("（摄像头画面）", withoutImage["input"]!!.jsonArray[0].jsonObject["content"]?.jsonPrimitive?.content)
    }

    @Test
    fun malformedDataLinesAreSkipped(): Unit = runBlocking {
        val body = "data: {broken\n\nevent: ping\n\ndata:\n\n" +
            sse(
                """{"type":"response.output_text.delta","delta":"{\"dialog\":[{\"name\":\"甲\",\"speech\":\"ok\"}]}"}""",
                "[DONE]",
            )
        server.enqueue(textResponse(body))
        val events = repo.getChatStream(settings(), listOf(InputItem(role = Role.user, content = "hi")), false, 0).toList()
        assertEquals(ChatStreamEvent.DialogPart(Dialog(name = "甲", speech = "ok")), events.first())
        assertTrue(events.last() is ChatStreamEvent.Completed)
    }

    @Test
    fun httpErrorsMapToFriendlyMessages(): Unit = runBlocking {
        val input = listOf(InputItem(role = Role.user, content = "hi"))

        server.enqueue(textResponse("{}", code = 401))
        assertEquals(listOf(ChatStreamEvent.Error("", "API Key 无效或未授权")), repo.getChatStream(settings(), input, false, 0).toList())
        server.takeRequest()

        server.enqueue(textResponse("{}", code = 429))
        assertEquals(listOf(ChatStreamEvent.Error("", "请求过于频繁或额度不足")), repo.getChatStream(settings(), input, false, 0).toList())
        server.takeRequest()

        server.enqueue(textResponse("oops", code = 500))
        assertEquals(listOf(ChatStreamEvent.Error("", "服务器错误")), repo.getChatStream(settings(), input, false, 0).toList())
        server.takeRequest()

        server.enqueue(textResponse("""{"error":{"message":"模型不存在"}}""", code = 400))
        assertEquals(listOf(ChatStreamEvent.Error("", "模型不存在")), repo.getChatStream(settings(), input, false, 0).toList())
        server.takeRequest()

        server.enqueue(textResponse("plain failure", code = 400))
        assertEquals(listOf(ChatStreamEvent.Error("", "请求失败（HTTP 400）")), repo.getChatStream(settings(), input, false, 0).toList())
        server.takeRequest()
    }

    @Test
    fun streamInBandErrorEventCarriesMessage(): Unit = runBlocking {
        server.enqueue(textResponse(sse("""{"type":"error","error":{"message":"超载"}}""")))
        val events = repo.getChatStream(settings(provider = LlmProvider.ANTHROPIC), listOf(InputItem(role = Role.user, content = "hi")), false, 0).toList()
        assertEquals(listOf(ChatStreamEvent.Error("", "超载")), events)
    }

    @Test
    fun invalidBaseUrlAndUnreachableHostProduceErrors(): Unit = runBlocking {
        val input = listOf(InputItem(role = Role.user, content = "hi"))
        val invalid = repo.getChatStream(settings(base = "https://::bad/"), input, false, 0).toList()
        assertEquals(listOf(ChatStreamEvent.Error("", "BaseUrl 格式不正确")), invalid)

        val dead = MockWebServer()
        dead.start()
        val deadUrl = dead.url("/v1/").toString()
        dead.close()
        val unreachable = repo.getChatStream(settings(base = deadUrl), input, false, 0).toList()
        assertEquals(listOf(ChatStreamEvent.Error("", "网络连接失败，请检查网络或 BaseUrl")), unreachable)
    }

    @Test
    fun cancelMidStreamEmitsCancelledWithPartialRawText(): Unit = runBlocking {
        val body = sse(
            """{"type":"response.output_text.delta","delta":"{\"dialog\":[{\"name\":\"甲\",\"speech\":\"慢一点\"}]}"}""",
            """{"type":"response.output_text.delta","delta":"后面还有很长的内容需要慢慢发送避免一次读完"}""",
            "[DONE]",
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(body)
                .throttleBody(48, 100, TimeUnit.MILLISECONDS)
                .build(),
        )

        var terminal: ChatStreamEvent? = null
        val job = launch {
            repo.getChatStream(settings(), listOf(InputItem(role = Role.user, content = "hi")), false, 0)
                .collect { event ->
                    when (event) {
                        is ChatStreamEvent.DialogPart -> repo.cancel()
                        is ChatStreamEvent.Cancelled, is ChatStreamEvent.Completed, is ChatStreamEvent.Error -> terminal = event
                        else -> Unit
                    }
                }
        }
        job.join()

        val cancelled = assertInstanceOf(ChatStreamEvent.Cancelled::class.java, terminal)
        assertTrue(cancelled.rawText.contains("\"dialog\""))
        assertNull(repo.rawTextSoFar())
    }

    @Test
    fun fetchModelsUsesProviderEndpointAndHeaders(): Unit = runBlocking {
        server.enqueue(textResponse("""{"data":[{"id":"b"},{"id":"a"}]}"""))
        assertEquals(
            ModelsResult.Success(listOf("a", "b")),
            repo.fetchModels(LlmProvider.OPENAI, baseUrl(), "k1"),
        )
        val openaiReq = server.takeRequest()
        assertEquals("/v1/models", openaiReq.target)
        assertEquals("Bearer k1", openaiReq.headers["Authorization"])

        server.enqueue(textResponse("""{"data":[{"id":"m2"},{"id":"m1"}]}"""))
        assertEquals(
            ModelsResult.Success(listOf("m1", "m2")),
            repo.fetchModels(LlmProvider.ANTHROPIC, server.url("/").toString(), "k2"),
        )
        val anthropicReq = server.takeRequest()
        assertEquals("/v1/models?limit=1000", anthropicReq.target)
        assertEquals("k2", anthropicReq.headers["x-api-key"])

        server.enqueue(textResponse("""{"models":[{"name":"models/g2","supportedGenerationMethods":["generateContent"]},{"name":"models/g1"}]}"""))
        assertEquals(
            ModelsResult.Success(listOf("g1", "g2")),
            repo.fetchModels(LlmProvider.GOOGLE, server.url("/").toString(), "k3"),
        )
        val googleReq = server.takeRequest()
        assertEquals("/v1beta/models?pageSize=1000", googleReq.target)
        assertEquals("k3", googleReq.headers["x-goog-api-key"])

        server.enqueue(textResponse("{}", code = 401))
        assertEquals(ModelsResult.Failure("API Key 无效或未授权"), repo.fetchModels(LlmProvider.OPENAI, baseUrl(), "k"))
        server.takeRequest()

        assertEquals(ModelsResult.Failure("BaseUrl 格式不正确"), repo.fetchModels(LlmProvider.OPENAI, "https://::bad/", "k"))
    }

    @Test
    fun testConnectionReportsSuccessOrFriendlyFailure(): Unit = runBlocking {
        server.enqueue(textResponse("ok"))
        val ok = assertInstanceOf(ConnectionTestResult.Success::class.java, repo.testConnection(settings()))
        assertTrue(ok.elapsedMs >= 0)
        val req = server.takeRequest()
        assertEquals("/v1/responses", req.target)
        val body = requestJson(req)
        assertEquals("16", body["max_output_tokens"]?.jsonPrimitive?.content)
        assertEquals(false, body["stream"]?.jsonPrimitive?.boolean)

        server.enqueue(textResponse("{}", code = 401))
        assertEquals(ConnectionTestResult.Failure("API Key 无效或未授权"), repo.testConnection(settings()))
        server.takeRequest()

        server.enqueue(textResponse("ok"))
        assertTrue(
            repo.testConnection(settings(provider = LlmProvider.GOOGLE, model = "gemini-x", base = server.url("/").toString()))
                is ConnectionTestResult.Success,
        )
        assertEquals("/v1beta/models/gemini-x:generateContent", server.takeRequest().target)

        assertEquals(ConnectionTestResult.Failure("BaseUrl 格式不正确"), repo.testConnection(settings(base = "https://::bad/")))
    }

    @Test
    fun summarizePostsNonStreamingRequestAndParsesText(): Unit = runBlocking {
        server.enqueue(textResponse("""{"output":[{"content":[{"type":"output_text","text":"总结结果"}]}]}"""))
        assertEquals("总结结果", repo.summarize(settings(), "sys", "usr"))
        val req = server.takeRequest()
        assertEquals("/v1/responses", req.target)
        val body = requestJson(req)
        assertEquals("2048", body["max_output_tokens"]?.jsonPrimitive?.content)
        assertEquals(false, body["stream"]?.jsonPrimitive?.boolean)

        server.enqueue(textResponse("""{"content":[{"type":"text","text":"A"}]}"""))
        assertEquals("A", repo.summarize(settings(provider = LlmProvider.ANTHROPIC), "sys", "usr"))
        server.takeRequest()

        server.enqueue(textResponse("oops", code = 500))
        assertNull(repo.summarize(settings(), "sys", "usr"))
        server.takeRequest()

        server.enqueue(textResponse("""{"output":[]}"""))
        assertNull(repo.summarize(settings(), "sys", "usr"))
        server.takeRequest()

        assertNull(repo.summarize(settings(base = "https://::bad/"), "sys", "usr"))
    }
}
