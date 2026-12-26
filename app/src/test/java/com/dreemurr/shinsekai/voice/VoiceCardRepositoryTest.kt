package com.dreemurr.shinsekai.voice

import com.dreemurr.shinsekai.core.appJson
import com.dreemurr.shinsekai.settings.ApiKeyCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoiceCardRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // 纯 JVM 测试只验证落盘与过滤，不触碰 Keystore 加解密路径。
    private fun newRepo(file: File) = VoiceCardRepository(file, ApiKeyCipher(), Dispatchers.Unconfined)

    private fun card(id: String, name: String = id, createdAt: Long = 0, provider: String = "ALIYUN") =
        VoiceCard(id = id, name = name, provider = provider, voiceId = "v-$id", createdAt = createdAt)

    @Test
    fun loadMissingCorruptAndUnknownProvidersAreHandled() = runTest {
        val missing = newRepo(File(tmp.root, "missing.json"))
        missing.load()
        assertEquals(emptyList<VoiceCard>(), missing.cards.value)

        val file = File(tmp.root, "cards.json")
        val cards = listOf(
            card("a", createdAt = 1),
            card("b", createdAt = 3, provider = "MINIMAX"),
            card("bad", createdAt = 5, provider = "UNKNOWN"),
            card("c", createdAt = 2),
        )
        file.writeText(appJson.encodeToString(voiceCardListSerializer, cards))

        val repo = newRepo(file)
        repo.load()
        assertEquals(listOf("b", "c", "a"), repo.cards.value.map { it.id })

        val corrupt = File(tmp.root, "corrupt.json").apply { writeText("{broken") }
        val broken = newRepo(corrupt)
        broken.load()
        assertEquals(emptyList<VoiceCard>(), broken.cards.value)
    }

    @Test
    fun upsertReplacesOrAppendsAndSortsByCreatedAtDesc() = runTest {
        val file = File(tmp.root, "cards.json")
        val repo = newRepo(file)
        repo.load()
        repo.upsert(card("a", createdAt = 10))
        repo.upsert(card("b", createdAt = 30))
        repo.upsert(card("c", createdAt = 20))
        assertEquals(listOf("b", "c", "a"), repo.cards.value.map { it.id })

        repo.upsert(card("a", name = "改名", createdAt = 10))
        assertEquals(listOf("b", "c", "a"), repo.cards.value.map { it.id })
        assertEquals("改名", repo.cards.value.last().name)

        val reloaded = newRepo(file)
        reloaded.load()
        assertEquals(repo.cards.value, reloaded.cards.value)

        repo.delete("c")
        assertEquals(listOf("b", "a"), repo.cards.value.map { it.id })
        val afterDelete = newRepo(file)
        afterDelete.load()
        assertEquals(listOf("b", "a"), afterDelete.cards.value.map { it.id })

        repo.delete("missing")
        assertEquals(listOf("b", "a"), repo.cards.value.map { it.id })
        assertFalse(File(tmp.root, "cards.json.tmp").exists())
        assertTrue(file.readText().isNotBlank())
    }

    @Test
    fun newCardIdsAreDistinctUuids() {
        val repo = newRepo(File(tmp.root, "cards.json"))
        val ids = (1..20).map { repo.newCardId() }.toSet()
        assertEquals(20, ids.size)
        assertTrue(ids.all { it.length == 36 })
    }
}
