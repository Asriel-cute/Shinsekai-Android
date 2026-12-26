package com.dreemurr.shinsekai.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoiceBindingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newBindings(file: File = File(tmp.root, "voice_bindings.json")) = VoiceBindings(file, Dispatchers.Unconfined)

    @Test
    fun loadMissingOrCorruptFileFallsBackToEmpty() = runTest {
        val missing = newBindings()
        missing.load()
        assertEquals(emptyMap<String, String>(), missing.bindings.value)

        val corrupt = File(tmp.root, "corrupt.json").apply { writeText("{broken") }
        val repo = newBindings(corrupt)
        repo.bind("c1", "card1")
        // 模拟损坏文件：新实例读取应回退空 Map。
        corrupt.writeText("{broken")
        val reloaded = newBindings(corrupt)
        reloaded.load()
        assertEquals(emptyMap<String, String>(), reloaded.bindings.value)
    }

    @Test
    fun bindUnbindAndClearCardPersistAcrossInstances() = runTest {
        val file = File(tmp.root, "voice_bindings.json")
        val repo = newBindings(file)
        repo.load()
        repo.bind("c1", "card1")
        repo.bind("c2", "card2")
        repo.bind("c3", "card1")
        repo.bind("c1", "card3")
        assertEquals(mapOf("c1" to "card3", "c2" to "card2", "c3" to "card1"), repo.bindings.value)

        val reloaded = newBindings(file)
        reloaded.load()
        assertEquals(repo.bindings.value, reloaded.bindings.value)

        repo.unbind("c2")
        assertEquals(mapOf("c1" to "card3", "c3" to "card1"), repo.bindings.value)
        repo.clearCard("card1")
        assertEquals(mapOf("c1" to "card3"), repo.bindings.value)
        repo.clearCard("missing")
        assertEquals(mapOf("c1" to "card3"), repo.bindings.value)

        assertFalse(File(tmp.root, "voice_bindings.json.tmp").exists())
        assertTrue(file.readText().isNotBlank())
    }
}
