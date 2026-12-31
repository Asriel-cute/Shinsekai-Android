package com.dreemurr.shinsekai.voice

import com.dreemurr.shinsekai.testutil.bodyText
import com.dreemurr.shinsekai.testutil.parseJsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.RequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TtsProvidersTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun parse(body: RequestBody): JsonObject = parseJsonObject(body.bodyText())

    @Test
    fun randomVoicePrefixIsEightAlphanumericChars() {
        val prefix = randomVoicePrefix()
        assertEquals(8, prefix.length)
        assertTrue(prefix.all { it in 'a'..'z' || it in '0'..'9' })
    }

    @Test
    fun languageHelpers() {
        assertEquals(listOf("zh"), aliyunLanguageHint("zh-CN"))
        assertEquals(listOf("en"), aliyunLanguageHint("english"))
        assertNull(aliyunLanguageHint(null))
        assertNull(aliyunLanguageHint(""))

        assertEquals("Chinese", minimaxLanguageBoost("zh"))
        assertEquals("Japanese", minimaxLanguageBoost("ja-JP"))
        assertEquals("English", minimaxLanguageBoost("en"))
        assertEquals("auto", minimaxLanguageBoost(null))
        assertEquals("auto", minimaxLanguageBoost(""))
        assertEquals("auto", minimaxLanguageBoost("fr"))
    }

    @Test
    fun hexAndDataUriHelpers() {
        assertArrayEquals(byteArrayOf(0, -1, 16), hexToBytes("00ff10"))
        val wav = File(tmp.root, "a.wav").apply { writeBytes("AB".toByteArray()) }
        val m4a = File(tmp.root, "b.m4a").apply { writeBytes("AB".toByteArray()) }
        val mp3 = File(tmp.root, "c.mp3").apply { writeBytes("AB".toByteArray()) }
        val bin = File(tmp.root, "d.bin").apply { writeBytes("AB".toByteArray()) }
        assertEquals("data:audio/wav;base64,QUI=", audioDataUri(wav))
        assertEquals("data:audio/mp4;base64,QUI=", audioDataUri(m4a))
        assertEquals("data:audio/mpeg;base64,QUI=", audioDataUri(mp3))
        assertEquals("data:audio/mpeg;base64,QUI=", audioDataUri(bin))
    }

    @Test
    fun aliyunRequestBodies() {
        val list = parse(TtsRequests.aliyunListVoice())
        assertEquals("voice-enrollment", list["model"]?.jsonPrimitive?.content)
        val listInput = list.getValue("input").jsonObject
        assertEquals("list_voice", listInput["action"]?.jsonPrimitive?.content)
        assertEquals("100", listInput["page_size"]?.jsonPrimitive?.content)
        assertEquals("0", listInput["page_index"]?.jsonPrimitive?.content)
        assertFalse(listInput.containsKey("max_prompt_audio_length"))

        val create = parse(TtsRequests.aliyunCreateVoice("cosyvoice-v2", "data:audio/mpeg;base64,QUI=", "ja"))
        val createInput = create.getValue("input").jsonObject
        assertEquals("create_voice", createInput["action"]?.jsonPrimitive?.content)
        assertEquals("cosyvoice-v2", createInput["target_model"]?.jsonPrimitive?.content)
        assertEquals("data:audio/mpeg;base64,QUI=", createInput["audio"]?.jsonPrimitive?.content)
        assertEquals(listOf("ja"), createInput.getValue("language_hints").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("30.0", createInput["max_prompt_audio_length"]?.jsonPrimitive?.content)
        val prefix = createInput.getValue("prefix").jsonPrimitive.content
        assertEquals(8, prefix.length)
        assertTrue(prefix.all { it in 'a'..'z' || it in '0'..'9' })
        assertFalse(createInput.containsKey("voice_id"))
        assertFalse(createInput.containsKey("page_size"))

        val createNoLang = parse(TtsRequests.aliyunCreateVoice("m", "data:x", null)).getValue("input").jsonObject
        assertFalse(createNoLang.containsKey("language_hints"))

        val query = parse(TtsRequests.aliyunQueryVoice("vid")).getValue("input").jsonObject
        assertEquals("query_voice", query["action"]?.jsonPrimitive?.content)
        assertEquals("vid", query["voice_id"]?.jsonPrimitive?.content)
        assertFalse(query.containsKey("max_prompt_audio_length"))

        val delete = parse(TtsRequests.aliyunDeleteVoice("vid")).getValue("input").jsonObject
        assertEquals("delete_voice", delete["action"]?.jsonPrimitive?.content)
        assertEquals("vid", delete["voice_id"]?.jsonPrimitive?.content)
        assertFalse(delete.containsKey("max_prompt_audio_length"))

        val synth = parse(TtsRequests.aliyunSynth("m", "v", "台词", "zh"))
        assertEquals("m", synth["model"]?.jsonPrimitive?.content)
        val synthInput = synth.getValue("input").jsonObject
        assertEquals("台词", synthInput["text"]?.jsonPrimitive?.content)
        assertEquals("v", synthInput["voice"]?.jsonPrimitive?.content)
        // encodeDefaults=false：format=mp3 为默认值不显式发送。
        assertFalse(synthInput.containsKey("format"))
        assertEquals(listOf("zh"), synthInput.getValue("language_hints").jsonArray.map { it.jsonPrimitive.content })
        val synthNoLang = parse(TtsRequests.aliyunSynth("m", "v", "t", null)).getValue("input").jsonObject
        assertFalse(synthNoLang.containsKey("language_hints"))
    }

    @Test
    fun minimaxRequestBodies() {
        val clone = parse(TtsRequests.minimaxCloneVoice(1L, "v1", 2L, " 文本 ", "en"))
        assertEquals("{\"file_id\":1,\"voice_id\":\"v1\",\"clone_prompt\":{\"prompt_audio\":2,\"prompt_text\":\"文本\"},\"language_boost\":\"English\"}", clone.toString())
        val cloneNoPrompt = parse(TtsRequests.minimaxCloneVoice(1L, "v1", null, "文本", null))
        assertEquals("{\"file_id\":1,\"voice_id\":\"v1\",\"language_boost\":\"auto\"}", cloneNoPrompt.toString())
        val cloneBlankText = parse(TtsRequests.minimaxCloneVoice(1L, "v1", 2L, "   ", "ja"))
        assertEquals("{\"file_id\":1,\"voice_id\":\"v1\",\"language_boost\":\"Japanese\"}", cloneBlankText.toString())

        assertEquals("{\"voice_type\":\"all\"}", parse(TtsRequests.minimaxListVoice()).toString())
        assertEquals(
            "{\"voice_type\":\"voice_cloning\",\"voice_id\":\"v1\"}",
            parse(TtsRequests.minimaxDeleteVoice("v1")).toString(),
        )
        assertEquals(
            "{\"model\":\"m\",\"text\":\"台词\",\"voice_setting\":{\"voice_id\":\"v1\"},\"audio_setting\":{},\"language_boost\":\"Chinese\"}",
            parse(TtsRequests.minimaxSynth("m", "v1", "台词", "zh")).toString(),
        )
    }

    @Test
    fun aliyunResponseParsers() {
        val voices = """{"output":{"voice_list":[{"voice_id":"b"},{"voice_id":"a"},{"x":1}]}}"""
        assertEquals(listOf("a", "b"), TtsResponses.aliyunVoiceIds(voices))
        assertEquals(emptyList<String>(), TtsResponses.aliyunVoiceIds("bad"))
        assertEquals(emptyList<String>(), TtsResponses.aliyunVoiceIds("""{"output":{}}"""))

        assertEquals("v1", TtsResponses.aliyunVoiceId("""{"output":{"voice_id":"v1"}}"""))
        assertNull(TtsResponses.aliyunVoiceId("""{"output":{}}"""))
        assertEquals("OK", TtsResponses.aliyunStatus("""{"output":{"status":"OK"}}"""))
        assertNull(TtsResponses.aliyunStatus("bad"))
    }

    @Test
    fun minimaxResponseParsers() {
        assertEquals(123L, TtsResponses.minimaxFileId("""{"file":{"file_id":123}}"""))
        assertNull(TtsResponses.minimaxFileId("""{"file":{"file_id":"x"}}"""))
        assertNull(TtsResponses.minimaxFileId("bad"))

        assertEquals(0, TtsResponses.minimaxStatusCode("""{"base_resp":{"status_code":0}}"""))
        assertEquals(1004, TtsResponses.minimaxStatusCode("""{"base_resp":{"status_code":1004,"status_msg":"认证失败"}}"""))
        assertEquals("认证失败", TtsResponses.minimaxStatusMessage("""{"base_resp":{"status_code":1004,"status_msg":"认证失败"}}"""))
        assertNull(TtsResponses.minimaxStatusCode("""{"base_resp":{}}"""))

        val nested = """{"a":{"voice_id":"v2"},"b":[{"voice_id":"v1"},{"voice_id":""},{"voice_id":123}],"c":{"d":{"voice_id":"v2"}}}"""
        assertEquals(listOf("123", "v1", "v2"), TtsResponses.minimaxVoiceIds(nested))
        assertEquals(emptyList<String>(), TtsResponses.minimaxVoiceIds("bad"))

        assertEquals("AB12", TtsResponses.minimaxAudioHex("""{"data":{"audio":"AB12"}}"""))
        assertNull(TtsResponses.minimaxAudioHex("""{"data":{"audio":"  "}}"""))
        assertNull(TtsResponses.minimaxAudioHex("""{"data":{}}"""))
    }

    @Test
    fun aliyunAudioUrlAndErrorParsers() {
        assertEquals("u", TtsResponses.aliyunAudioUrl("""{"output":{"audio":{"url":"u"}}}"""))
        assertNull(TtsResponses.aliyunAudioUrl("""{"output":{"audio":{"url":"  "}}}"""))
        assertNull(TtsResponses.aliyunAudioUrl("""{"output":{"audio":{"data":"QUI="}}}"""))
        assertNull(TtsResponses.aliyunAudioUrl("bad"))

        assertEquals("m", TtsResponses.errorMessage("""{"message":"m"}"""))
        assertEquals("e", TtsResponses.errorMessage("""{"error":{"message":"e"}}"""))
        assertEquals("s", TtsResponses.errorMessage("""{"base_resp":{"status_msg":"s"}}"""))
        assertNull(TtsResponses.errorMessage(null))
        assertNull(TtsResponses.errorMessage("bad"))
        assertNull(TtsResponses.errorMessage("{}"))
    }
}
