package com.dreemurr.shinsekai.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCardModelsTest {

    @Test
    fun normalizeMapsKnownLanguagesAndAliases() {
        assertEquals("zh", VoiceLanguages.normalize("zh"))
        assertEquals("zh", VoiceLanguages.normalize(" zh-CN "))
        assertEquals("zh", VoiceLanguages.normalize("ZH_cn"))
        assertEquals("zh", VoiceLanguages.normalize("chinese"))
        assertEquals("zh", VoiceLanguages.normalize("cmn"))
        assertEquals("zh", VoiceLanguages.normalize("hans"))
        assertEquals("zh", VoiceLanguages.normalize("cn"))
        assertEquals("ja", VoiceLanguages.normalize("ja"))
        assertEquals("ja", VoiceLanguages.normalize("ja-JP"))
        assertEquals("ja", VoiceLanguages.normalize("jp"))
        assertEquals("ja", VoiceLanguages.normalize("jpn"))
        assertEquals("ja", VoiceLanguages.normalize("Japanese"))
        assertEquals("en", VoiceLanguages.normalize("en"))
        assertEquals("en", VoiceLanguages.normalize("en-US"))
        assertEquals("en", VoiceLanguages.normalize("eng"))
        assertEquals("en", VoiceLanguages.normalize("english"))
        assertNull(VoiceLanguages.normalize(null))
        assertNull(VoiceLanguages.normalize(""))
        assertNull(VoiceLanguages.normalize("  "))
        assertNull(VoiceLanguages.normalize("fr"))
        assertNull(VoiceLanguages.normalize("fr-FR"))
    }

    @Test
    fun aliyunModelDerivedFromVoiceIdWithFallback() {
        assertEquals("cosyvoice-v2", aliyunModelFromVoiceId("cosyvoice-v2-abc123-xyz789"))
        assertEquals("cosyvoice-v2", aliyunModelFromVoiceId(" cosyvoice-v2-abc123-xyz789 "))
        assertEquals("", aliyunModelFromVoiceId("only-one"))
        assertEquals("fb", aliyunModelFromVoiceId("only-one", fallback = "fb"))
        assertEquals("fb", aliyunModelFromVoiceId("cosyvoice-v2", fallback = "fb"))
    }

    @Test
    fun providerLookupAndReadiness() {
        assertEquals(TtsProvider.ALIYUN, ttsProviderOf("ALIYUN"))
        assertEquals(TtsProvider.MINIMAX, ttsProviderOf("MINIMAX"))
        assertNull(ttsProviderOf("aliyun"))
        assertNull(ttsProviderOf("unknown"))

        val ready = VoiceCard(id = "1", name = "n", provider = "ALIYUN", voiceId = "v")
        assertTrue(ready.isTtsReady)
        assertEquals(TtsProvider.ALIYUN, ready.providerEnum)
        assertFalse(ready.copy(voiceId = " ").isTtsReady)
        assertFalse(ready.copy(provider = "nope").isTtsReady)
        assertTrue(ready.copy(provider = "MINIMAX").isTtsReady)
    }

    @Test
    fun synthModelPrefersAliyunVoiceIdPrefixAndKeepsMinimaxModel() {
        val aliyun = VoiceCard(id = "1", name = "n", provider = "ALIYUN", model = "old-model", voiceId = "cosyvoice-v3-prefix-uid")
        assertEquals("cosyvoice-v3", aliyun.synthModel)
        assertEquals("old-model", aliyun.copy(voiceId = "short").synthModel)
        val minimax = VoiceCard(id = "2", name = "n", provider = "MINIMAX", model = "speech-2.8-hd", voiceId = "abc-123-xyz")
        assertEquals("speech-2.8-hd", minimax.synthModel)
    }
}
