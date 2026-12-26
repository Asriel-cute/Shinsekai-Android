package com.dreemurr.shinsekai.ui.voices

import com.dreemurr.shinsekai.voice.TtsProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VoiceFormValidationTest {

    private val audio = File("voice.mp3")

    private fun cloneForm(
        name: String = "卡片",
        provider: TtsProvider = TtsProvider.ALIYUN,
        baseUrl: String = "https://example.com",
        apiKey: String = "key",
        model: String = "model",
        voiceId: String = "",
        cloneAudio: File? = audio,
    ) = VoiceCloneViewModel.Form(
        name = name,
        provider = provider,
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        voiceId = voiceId,
        cloneAudio = cloneAudio,
    )

    @Test
    fun cloneFormRequiresBasicFields() {
        assertTrue(cloneForm().valid)
        assertFalse(cloneForm(name = " ").valid)
        assertFalse(cloneForm(baseUrl = "").valid)
        assertFalse(cloneForm(apiKey = "").valid)
        assertFalse(cloneForm(model = "").valid)
        assertFalse(cloneForm(cloneAudio = null).valid)
    }

    @Test
    fun cloneFormMiniMaxRequiresValidVoiceId() {
        assertFalse(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "").valid)
        assertFalse(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "short").valid)
        assertTrue(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "voice_001").valid)
        assertTrue(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "  voice-001  ").valid)
        assertFalse(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "voice_001-").valid)
        assertFalse(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "voice_001_").valid)
        assertFalse(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "1voice_01").valid)
        assertFalse(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "voice 001").valid)
        assertFalse(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "a".repeat(257)).valid)
        assertTrue(cloneForm(provider = TtsProvider.MINIMAX, voiceId = "A".repeat(256)).valid)
    }

    @Test
    fun editFormValidityDependsOnProvider() {
        val aliyun = VoiceCardEditViewModel.Form(
            name = "卡片",
            provider = TtsProvider.ALIYUN,
            baseUrl = "https://example.com",
            voiceId = "v1",
        )
        assertTrue(aliyun.valid)
        assertFalse(aliyun.copy(name = "").valid)
        assertFalse(aliyun.copy(baseUrl = " ").valid)
        assertFalse(aliyun.copy(voiceId = "").valid)

        val minimax = VoiceCardEditViewModel.Form(
            name = "卡片",
            provider = TtsProvider.MINIMAX,
            baseUrl = "https://example.com",
            model = "speech-2.8-hd",
            voiceId = "v1",
        )
        assertTrue(minimax.valid)
        assertFalse(minimax.copy(model = "").valid)
        assertFalse(minimax.copy(voiceId = " ").valid)
        assertFalse(minimax.copy(name = "").valid)
        assertFalse(minimax.copy(baseUrl = "").valid)
    }
}
