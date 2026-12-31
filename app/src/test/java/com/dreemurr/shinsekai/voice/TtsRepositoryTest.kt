package com.dreemurr.shinsekai.voice

import com.dreemurr.shinsekai.testutil.MockServerRule
import com.dreemurr.shinsekai.testutil.assertInstanceOf
import com.dreemurr.shinsekai.testutil.chatJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class TtsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val mock = MockServerRule()

    private val server get() = mock.server
    private val repo = TtsRepository()

    private fun aliyunBase() = server.url("/aliyun/").toString()

    private fun minimaxBase() = server.url("/minimax/").toString()

    private fun synthParams(
        provider: TtsProvider,
        baseUrl: String = if (provider == TtsProvider.ALIYUN) aliyunBase() else minimaxBase(),
        model: String = "m",
        voiceId: String = "v",
        text: String = "台词",
        language: String? = "ja",
    ) = TtsRepository.SynthParams(
        provider = provider,
        baseUrl = baseUrl,
        apiKey = "key",
        model = model,
        voiceId = voiceId,
        text = text,
        language = language,
    )

    @Test
    fun minimaxSynthDecodesHexAudio(): Unit = runBlocking {
        mock.enqueue("""{"base_resp":{"status_code":0,"status_msg":"success"},"data":{"audio":"0102ff"}}""")
        val result = assertInstanceOf(SynthResult.Ok::class.java, repo.synth(synthParams(TtsProvider.MINIMAX)))
        assertArrayEquals(byteArrayOf(1, 2, -1), result.audio)

        val request = server.takeRequest()
        assertEquals("/minimax/t2a_v2", request.target)
        assertEquals("Bearer key", request.headers["Authorization"])
        val body = chatJson.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals("m", body["model"]?.jsonPrimitive?.content)
        assertEquals("台词", body["text"]?.jsonPrimitive?.content)
        assertEquals("""{"voice_id":"v"}""", body["voice_setting"].toString())
        assertEquals("Japanese", body["language_boost"]?.jsonPrimitive?.content)
        assertFalse(body.containsKey("response_format"))
    }

    @Test
    fun minimaxSynthFailuresMapToReadableMessages(): Unit = runBlocking {
        mock.enqueue("""{"base_resp":{"status_code":1004,"status_msg":"认证失败"}}""")
        assertEquals(SynthResult.Failure("认证失败"), repo.synth(synthParams(TtsProvider.MINIMAX)))
        server.takeRequest()

        mock.enqueue("""{"base_resp":{"status_code":1001}}""")
        assertEquals(SynthResult.Failure("合成失败（错误码 1001）"), repo.synth(synthParams(TtsProvider.MINIMAX)))
        server.takeRequest()

        mock.enqueue("""{"base_resp":{"status_code":0}}""")
        assertEquals(SynthResult.Failure("合成响应缺少音频数据"), repo.synth(synthParams(TtsProvider.MINIMAX)))
        server.takeRequest()

        val httpCases = listOf(
            401 to "API Key 无效或未授权",
            403 to "无访问权限，请检查账号认证状态",
            429 to "请求过于频繁或额度不足",
            500 to "服务器错误",
        )
        for ((code, message) in httpCases) {
            mock.enqueue("{}", code = code)
            assertEquals(SynthResult.Failure(message), repo.synth(synthParams(TtsProvider.MINIMAX)))
            server.takeRequest()
        }

        mock.enqueue("""{"base_resp":{"status_msg":"参数错误"}}""", code = 400)
        assertEquals(SynthResult.Failure("参数错误"), repo.synth(synthParams(TtsProvider.MINIMAX)))
        server.takeRequest()

        mock.enqueue("plain", code = 418)
        assertEquals(SynthResult.Failure("请求失败（HTTP 418）"), repo.synth(synthParams(TtsProvider.MINIMAX)))
        server.takeRequest()
    }

    @Test
    fun aliyunSynthDownloadsAudioFromUrl(): Unit = runBlocking {
        val audioUrl = server.url("/audio/out.mp3").toString()
        mock.enqueue("""{"output":{"audio":{"data":"","url":"$audioUrl"},"finish_reason":"stop"}}""")
        server.enqueue(MockResponse.Builder().body(Buffer().write(byteArrayOf(1, 2, 3))).build())
        val result = assertInstanceOf(
            SynthResult.Ok::class.java,
            repo.synth(synthParams(TtsProvider.ALIYUN, model = "cosyvoice-v2", voiceId = "cosy-v2-x", text = "你好", language = "zh")),
        )
        assertArrayEquals(byteArrayOf(1, 2, 3), result.audio)

        val request = server.takeRequest()
        assertEquals("/aliyun/services/audio/tts/SpeechSynthesizer", request.target)
        assertEquals("Bearer key", request.headers["Authorization"])
        assertNull(request.headers["X-DashScope-SSE"])
        val body = chatJson.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals("cosyvoice-v2", body["model"]?.jsonPrimitive?.content)
        val input = body["input"]!!.jsonObject
        assertEquals("你好", input["text"]?.jsonPrimitive?.content)
        assertEquals("cosy-v2-x", input["voice"]?.jsonPrimitive?.content)
        assertEquals("[\"zh\"]", input["language_hints"].toString())

        // 音频链接预签名，下载请求不带 API Key。
        val download = server.takeRequest()
        assertEquals("GET", download.method)
        assertEquals("/audio/out.mp3", download.target)
        assertNull(download.headers["Authorization"])
    }

    @Test
    fun aliyunSynthFailures(): Unit = runBlocking {
        assertEquals(
            SynthResult.Failure("无法从 Voice ID 解析合成模型"),
            repo.synth(synthParams(TtsProvider.ALIYUN, model = "  ")),
        )
        assertEquals(0, server.requestCount)

        mock.enqueue("""{"output":{"audio":{"data":""}}}""")
        assertEquals(SynthResult.Failure("合成响应缺少音频链接"), repo.synth(synthParams(TtsProvider.ALIYUN)))
        server.takeRequest()

        mock.enqueue("bad", code = 500)
        assertEquals(SynthResult.Failure("服务器错误"), repo.synth(synthParams(TtsProvider.ALIYUN)))
        server.takeRequest()

        val audioUrl = server.url("/audio/out.mp3").toString()
        mock.enqueue("""{"output":{"audio":{"url":"$audioUrl"}}}""")
        mock.enqueue("expired", code = 403)
        assertEquals(SynthResult.Failure("音频下载失败（HTTP 403）"), repo.synth(synthParams(TtsProvider.ALIYUN)))
        server.takeRequest()
        server.takeRequest()

        mock.enqueue("""{"output":{"audio":{"url":"$audioUrl"}}}""")
        mock.enqueue("")
        assertEquals(SynthResult.Failure("合成响应中没有音频数据"), repo.synth(synthParams(TtsProvider.ALIYUN)))
        server.takeRequest()
        server.takeRequest()
    }

    @Test
    fun fetchVoiceIdsForBothProviders(): Unit = runBlocking {
        mock.enqueue("""{"output":{"voice_list":[{"voice_id":"v2"},{"voice_id":"v1"}]}}""")
        assertEquals(VoiceIdsResult.Success(listOf("v1", "v2")), repo.fetchVoiceIds(TtsProvider.ALIYUN, aliyunBase(), "k"))
        val aliyunReq = server.takeRequest()
        assertEquals("/aliyun/services/audio/tts/customization", aliyunReq.target)
        assertEquals("Bearer k", aliyunReq.headers["Authorization"])
        assertTrue(aliyunReq.body!!.utf8().contains("\"action\":\"list_voice\""))

        mock.enqueue("""{"system_voice":[{"voice_id":"sv"}],"voice_cloning":[{"voice_id":"cv"}]}""")
        assertEquals(VoiceIdsResult.Success(listOf("cv", "sv")), repo.fetchVoiceIds(TtsProvider.MINIMAX, minimaxBase(), "k"))
        val minimaxReq = server.takeRequest()
        assertEquals("/minimax/get_voice", minimaxReq.target)
        assertEquals("""{"voice_type":"all"}""", minimaxReq.body!!.utf8())

        mock.enqueue("oops", code = 500)
        assertEquals(VoiceIdsResult.Failure("服务器错误"), repo.fetchVoiceIds(TtsProvider.MINIMAX, minimaxBase(), "k"))
        server.takeRequest()
    }

    @Test
    fun deleteVoiceForBothProviders(): Unit = runBlocking {
        mock.enqueue("")
        assertEquals(DeleteVoiceResult.Success, repo.deleteVoice(TtsProvider.ALIYUN, aliyunBase(), "k", "v1"))
        val aliyunReq = server.takeRequest()
        assertEquals("/aliyun/services/audio/tts/customization", aliyunReq.target)
        assertTrue(aliyunReq.body!!.utf8().contains("\"action\":\"delete_voice\""))
        assertTrue(aliyunReq.body!!.utf8().contains("\"voice_id\":\"v1\""))

        mock.enqueue("""{"base_resp":{"status_code":0,"status_msg":"success"}}""")
        assertEquals(DeleteVoiceResult.Success, repo.deleteVoice(TtsProvider.MINIMAX, minimaxBase(), "k", "v1"))
        val minimaxReq = server.takeRequest()
        assertEquals("/minimax/delete_voice", minimaxReq.target)
        assertEquals("""{"voice_type":"voice_cloning","voice_id":"v1"}""", minimaxReq.body!!.utf8())

        mock.enqueue("""{"base_resp":{"status_code":1002,"status_msg":"invalid voice"}}""")
        assertEquals(DeleteVoiceResult.Failure("invalid voice"), repo.deleteVoice(TtsProvider.MINIMAX, minimaxBase(), "k", "v1"))
        server.takeRequest()

        mock.enqueue("""{"base_resp":{"status_code":1002}}""")
        assertEquals(DeleteVoiceResult.Failure("删除失败（错误码 1002）"), repo.deleteVoice(TtsProvider.MINIMAX, minimaxBase(), "k", "v1"))
        server.takeRequest()

        mock.enqueue("{}", code = 401)
        assertEquals(DeleteVoiceResult.Failure("API Key 无效或未授权"), repo.deleteVoice(TtsProvider.ALIYUN, aliyunBase(), "k", "v1"))
        server.takeRequest()
    }

    @Test
    fun minimaxCloneUploadsThenSubmitsWithPromptPair(): Unit = runBlocking {
        val cloneAudio = File(tmp.root, "clone.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
        val promptAudio = File(tmp.root, "prompt.wav").apply { writeBytes(byteArrayOf(3, 4)) }
        mock.enqueue("""{"file":{"file_id":11},"base_resp":{"status_code":0}}""")
        mock.enqueue("""{"file":{"file_id":22},"base_resp":{"status_code":0}}""")
        mock.enqueue("""{"base_resp":{"status_code":0}}""")

        val params = TtsRepository.CloneParams(
            provider = TtsProvider.MINIMAX,
            baseUrl = minimaxBase(),
            apiKey = "key",
            model = "m",
            voiceId = " myvoice-01 ",
            cloneAudio = cloneAudio,
            promptAudio = promptAudio,
            promptText = "参考文字",
            language = "en",
        )
        assertEquals(CloneVoiceResult.Success("myvoice-01"), repo.cloneVoice(params))

        val first = server.takeRequest()
        assertEquals("/minimax/files/upload", first.target)
        assertTrue(first.headers["Content-Type"]!!.startsWith("multipart/form-data"))
        val firstBody = first.body!!.utf8()
        assertTrue(firstBody.contains("name=\"purpose\""))
        assertTrue(firstBody.contains("voice_clone"))
        assertTrue(firstBody.contains("filename=\"clone.mp3\""))

        val second = server.takeRequest()
        assertEquals("/minimax/files/upload", second.target)
        val secondBody = second.body!!.utf8()
        assertTrue(secondBody.contains("prompt_audio"))
        assertTrue(secondBody.contains("filename=\"prompt.wav\""))

        val third = server.takeRequest()
        assertEquals("/minimax/voice_clone", third.target)
        assertEquals(
            """{"file_id":11,"voice_id":"myvoice-01","clone_prompt":{"prompt_audio":22,"prompt_text":"参考文字"},"language_boost":"English"}""",
            third.body!!.utf8(),
        )
    }

    @Test
    fun minimaxCloneFailures(): Unit = runBlocking {
        val cloneAudio = File(tmp.root, "clone.mp3").apply { writeBytes(byteArrayOf(1)) }
        val promptAudio = File(tmp.root, "prompt.wav").apply { writeBytes(byteArrayOf(2)) }
        fun params(audio: File = cloneAudio, prompt: File? = null, text: String? = null) = TtsRepository.CloneParams(
            provider = TtsProvider.MINIMAX,
            baseUrl = minimaxBase(),
            apiKey = "key",
            model = "m",
            voiceId = "myvoice-01",
            cloneAudio = audio,
            promptAudio = prompt,
            promptText = text,
        )

        mock.enqueue("""{"base_resp":{"status_code":1001,"status_msg":"bad"}}""")
        assertEquals(CloneVoiceResult.Failure("克隆音频上传失败：bad"), repo.cloneVoice(params()))
        server.takeRequest()

        mock.enqueue("""{"file":{"file_id":1},"base_resp":{"status_code":0}}""")
        mock.enqueue("""{"base_resp":{"status_code":1001,"status_msg":"bad prompt"}}""")
        assertEquals(CloneVoiceResult.Failure("参考音频上传失败：bad prompt"), repo.cloneVoice(params(prompt = promptAudio)))
        server.takeRequest()
        server.takeRequest()

        mock.enqueue("""{"file":{"file_id":1},"base_resp":{"status_code":0}}""")
        mock.enqueue("""{"base_resp":{"status_code":1004,"status_msg":"相似度不足"}}""")
        assertEquals(CloneVoiceResult.Failure("相似度不足"), repo.cloneVoice(params()))
        server.takeRequest()
        server.takeRequest()

        mock.enqueue("""{"file":{"file_id":1},"base_resp":{"status_code":0}}""")
        mock.enqueue("""{"base_resp":{"status_code":1004}}""")
        assertEquals(CloneVoiceResult.Failure("克隆失败（错误码 1004）"), repo.cloneVoice(params()))
        server.takeRequest()
        server.takeRequest()

        mock.enqueue("""{"base_resp":{"status_code":0},"file":{}}""")
        assertEquals(CloneVoiceResult.Failure("克隆音频上传失败：响应缺少 file_id"), repo.cloneVoice(params()))
        server.takeRequest()
    }

    @Test
    fun aliyunCloneCreatesVoiceThenPollsUntilDeployed(): Unit = runBlocking {
        val cloneAudio = File(tmp.root, "clone.mp3").apply { writeBytes(byteArrayOf(1)) }
        mock.enqueue("""{"output":{"voice_id":"cosy-v1-prefix-uid"}}""")
        mock.enqueue("""{"output":{"status":"DEPLOYING"}}""")
        mock.enqueue("""{"output":{"status":"OK"}}""")

        val params = TtsRepository.CloneParams(
            provider = TtsProvider.ALIYUN,
            baseUrl = aliyunBase(),
            apiKey = "key",
            model = "cosyvoice-v2",
            voiceId = "",
            cloneAudio = cloneAudio,
            language = "ja",
        )
        val start = System.currentTimeMillis()
        assertEquals(CloneVoiceResult.Success("cosy-v1-prefix-uid"), repo.cloneVoice(params))
        // 轮询间隔固定 2s/次，这里走两次轮询（2 + 2 秒）。
        assertTrue(System.currentTimeMillis() - start >= 3500)

        val create = server.takeRequest()
        assertEquals("/aliyun/services/audio/tts/customization", create.target)
        val createBody = create.body!!.utf8()
        assertTrue(createBody.contains("\"action\":\"create_voice\""))
        assertTrue(createBody.contains("\"target_model\":\"cosyvoice-v2\""))
        assertTrue(createBody.contains("data:audio/mpeg;base64,AQ=="))
        assertTrue(createBody.contains("\"language_hints\":[\"ja\"]"))
        assertTrue(createBody.contains("\"max_prompt_audio_length\":30.0"))

        val poll1 = server.takeRequest()
        assertEquals("/aliyun/services/audio/tts/customization", poll1.target)
        assertTrue(poll1.body!!.utf8().contains("\"action\":\"query_voice\""))
        assertTrue(poll1.body!!.utf8().contains("\"voice_id\":\"cosy-v1-prefix-uid\""))
        server.takeRequest()
    }

    @Test
    fun aliyunCloneTrimsOverlongAudioBeforeCreate(): Unit = runBlocking {
        // MPEG1 Layer III 128kbps/44100Hz：单帧 417 字节约 26.1ms，3500 帧约 91 秒。
        val frame = ByteArray(417)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte()
        frame[2] = 0x90.toByte()
        val longMp3 = ByteArray(3500 * 417).also { out ->
            for (i in 0 until 3500) frame.copyInto(out, i * 417)
        }
        val cloneAudio = File(tmp.root, "long.mp3").apply { writeBytes(longMp3) }
        mock.enqueue("""{"output":{"voice_id":"v1"}}""")
        mock.enqueue("""{"output":{"status":"OK"}}""")

        val params = TtsRepository.CloneParams(
            provider = TtsProvider.ALIYUN,
            baseUrl = aliyunBase(),
            apiKey = "key",
            model = "cosyvoice-v2",
            voiceId = "",
            cloneAudio = cloneAudio,
        )
        assertEquals(CloneVoiceResult.Success("v1", trimmed = true), repo.cloneVoice(params))

        val create = server.takeRequest()
        val body = chatJson.parseToJsonElement(create.body!!.utf8()).jsonObject
        val uri = body["input"]!!.jsonObject["audio"]!!.jsonPrimitive.content
        assertTrue(uri.startsWith("data:audio/mpeg;base64,"))
        val sent = Base64.getDecoder().decode(uri.removePrefix("data:audio/mpeg;base64,"))
        val keptFrames = (60_000_000L / (1152 * 1_000_000L / 44100)).toInt()
        assertEquals(keptFrames * 417, sent.size)
        assertArrayEquals(longMp3.copyOfRange(0, sent.size), sent)
        // 截断临时文件用完即删。
        assertFalse(File(tmp.root, "long-trim60.mp3").exists())
        server.takeRequest()
    }

    @Test
    fun aliyunCloneFailurePaths(): Unit = runBlocking {
        val cloneAudio = File(tmp.root, "clone.mp3").apply { writeBytes(byteArrayOf(1)) }
        fun params() = TtsRepository.CloneParams(
            provider = TtsProvider.ALIYUN,
            baseUrl = aliyunBase(),
            apiKey = "key",
            model = "cosyvoice-v2",
            voiceId = "",
            cloneAudio = cloneAudio,
        )

        mock.enqueue("""{"message":"配额不足"}""")
        assertEquals(CloneVoiceResult.Failure("配额不足"), repo.cloneVoice(params()))
        server.takeRequest()

        mock.enqueue("{}")
        assertEquals(CloneVoiceResult.Failure("创建音色失败，未返回 Voice ID"), repo.cloneVoice(params()))
        server.takeRequest()

        mock.enqueue("""{"output":{"voice_id":"v1"}}""")
        mock.enqueue("""{"output":{"status":"UNDEPLOYED"}}""")
        assertEquals(CloneVoiceResult.Failure("音色审核未通过"), repo.cloneVoice(params()))
        server.takeRequest()
        server.takeRequest()
    }

    @Test
    fun networkAndBaseUrlFailures(): Unit = runBlocking {
        val dead = MockWebServer()
        dead.start()
        val deadUrl = dead.url("/").toString()
        dead.close()

        assertEquals(
            VoiceIdsResult.Failure("网络连接失败，请检查网络或 BaseUrl"),
            repo.fetchVoiceIds(TtsProvider.MINIMAX, deadUrl, "k"),
        )
        assertEquals(
            SynthResult.Failure("BaseUrl 格式不正确"),
            repo.synth(synthParams(TtsProvider.MINIMAX, baseUrl = "https://::bad/")),
        )
        assertEquals(
            DeleteVoiceResult.Failure("网络连接失败，请检查网络或 BaseUrl"),
            repo.deleteVoice(TtsProvider.ALIYUN, deadUrl, "k", "v"),
        )
        val cloneAudio = File(tmp.root, "clone.mp3").apply { writeBytes(byteArrayOf(1)) }
        assertEquals(
            CloneVoiceResult.Failure("BaseUrl 格式不正确"),
            repo.cloneVoice(
                TtsRepository.CloneParams(
                    provider = TtsProvider.MINIMAX,
                    baseUrl = "https://::bad/",
                    apiKey = "k",
                    model = "m",
                    voiceId = "myvoice-01",
                    cloneAudio = cloneAudio,
                ),
            ),
        )
    }

    @Test
    fun aliyunCloneRetriesTransientPollFailures(): Unit = runBlocking {
        val cloneAudio = File(tmp.root, "clone.mp3").apply { writeBytes(byteArrayOf(1)) }
        mock.enqueue("""{"output":{"voice_id":"v1"}}""")
        mock.enqueue("server error", code = 500)
        mock.enqueue("""{"output":{"status":"OK"}}""")
        val params = TtsRepository.CloneParams(
            provider = TtsProvider.ALIYUN,
            baseUrl = aliyunBase(),
            apiKey = "key",
            model = "cosyvoice-v2",
            voiceId = "",
            cloneAudio = cloneAudio,
        )
        assertEquals(CloneVoiceResult.Success("v1"), repo.cloneVoice(params))
        repeat(3) { server.takeRequest() }
    }
}
