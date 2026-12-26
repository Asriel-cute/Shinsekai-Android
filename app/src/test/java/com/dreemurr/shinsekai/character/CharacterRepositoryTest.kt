package com.dreemurr.shinsekai.character

import com.dreemurr.shinsekai.core.ImportError
import com.dreemurr.shinsekai.core.appJson
import com.dreemurr.shinsekai.testutil.assertInstanceOf
import com.dreemurr.shinsekai.testutil.writeZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class CharacterRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val rootDir: File get() = File(tmp.root, "characters")

    private fun newRepo() = CharacterRepository(rootDir, Dispatchers.Unconfined)

    private fun pkg(yaml: String, assets: Map<String, ByteArray> = emptyMap()): File =
        writeZip(
            File(tmp.root, "in-${UUID.randomUUID()}.zip"),
            mapOf("character.yaml" to yaml.toByteArray(Charsets.UTF_8)) + assets,
        )

    private fun rawPkg(bytes: ByteArray): File =
        File(tmp.root, "raw-${UUID.randomUUID()}.zip").apply { writeBytes(bytes) }

    private val elinYaml = """
        - name: 艾琳
          color: "#ff88aa"
          sprite_prefix: elin
          character_setting: 温柔的女仆
          emotion_tags: 平静
          sprite_scale: 1.1
          speech_speed: 1.2
          speech_volume: 0.8
          sprites:
            - path: data/characters/elin/1.png
              voice_path: elin/1.mp3
              voice_text: 哦？
              voice_type: preset
            - path: sprites/2.png
            - path: missing.png
              voice_path: missing.mp3
    """.trimIndent()

    private val elinAssets = mapOf(
        "sprites/elin/1.png" to byteArrayOf(1),
        "sprites/elin/2.png" to byteArrayOf(2),
        "speech/elin/1.mp3" to byteArrayOf(3),
    )

    private fun simpleYaml(name: String, color: String = "#111111", sprite: String = "a.png") = """
        - name: $name
          color: "$color"
          sprites:
            - path: $sprite
    """.trimIndent()

    @Test
    fun importInstallsCharacterAndAssets() = runTest {
        val repo = newRepo()
        repo.load()
        val imported = assertInstanceOf(ImportOutcome.Imported::class.java, repo.import(pkg(elinYaml, elinAssets), "elin.char"))
        assertEquals(1, imported.characters.size)
        assertEquals(
            listOf(
                "「艾琳」第 3 张立绘在包内找不到图片，已留空",
                "「艾琳」第 3 张立绘在包内找不到语音，已留空",
            ),
            imported.warnings,
        )

        val c = imported.characters.single()
        assertEquals("艾琳", c.name)
        assertEquals("#ff88aa", c.color)
        assertEquals("温柔的女仆", c.characterSetting)
        assertEquals("平静", c.emotionTags)
        assertEquals(1.1f, c.spriteScale)
        assertEquals(1.2f, c.speechSpeed)
        assertEquals(0.8f, c.speechVolume)
        assertEquals("elin.char", c.sourceFileName)
        assertTrue(c.importedAt > 0)
        assertEquals(3, c.sprites.size)
        assertEquals(CharacterSprite(file = "1.png", voiceFile = "1.mp3", voiceText = "哦？", voiceType = "preset"), c.sprites[0])
        assertEquals(CharacterSprite(file = "2.png"), c.sprites[1])
        assertEquals(CharacterSprite(file = null, voiceFile = null, voiceType = "fallback"), c.sprites[2])

        assertEquals(listOf(c), repo.characters.value)
        val dir = File(rootDir, c.id)
        assertArrayEquals(byteArrayOf(1), File(dir, "sprites/1.png").readBytes())
        assertArrayEquals(byteArrayOf(2), File(dir, "sprites/2.png").readBytes())
        assertArrayEquals(byteArrayOf(3), File(dir, "speech/1.mp3").readBytes())
        val persisted = appJson.decodeFromString(Character.serializer(), File(dir, "character.json").readText())
        assertEquals(c, persisted)

        assertEquals(File(dir, "sprites/1.png"), repo.spriteImage(c.id, 0))
        assertEquals(File(dir, "sprites/2.png"), repo.spriteImage(c.id, 1))
        assertNull(repo.spriteImage(c.id, 2))
        assertNull(repo.spriteImage(c.id, 3))
        assertNull(repo.spriteImage(c.id, -1))
        assertNull(repo.spriteImage("missing", 0))
        assertEquals(File(dir, "speech/1.mp3"), repo.spriteVoice(c.id, 0))
        assertNull(repo.spriteVoice(c.id, 1))
    }

    @Test
    fun ambiguousBasenameUsesSpritePrefixAndCountsUnused() = runTest {
        val repo = newRepo()
        repo.load()
        val yaml = "- name: 甲\n  sprite_prefix: bob\n  sprites:\n    - path: 1.png"
        val outcome = repo.import(
            pkg(yaml, mapOf("sprites/elin/1.png" to byteArrayOf(1), "sprites/bob/1.png" to byteArrayOf(2))),
        ) as ImportOutcome.Imported
        val c = outcome.characters.single()
        assertEquals("1.png", c.sprites.single().file)
        assertArrayEquals(byteArrayOf(2), repo.spriteImage(c.id, 0)!!.readBytes())
        assertEquals(listOf("包内 1 个素材未被任何角色引用，已忽略"), outcome.warnings)
    }

    @Test
    fun ambiguousBasenameWithoutPrefixLeavesSlotNullWithWarnings() = runTest {
        val repo = newRepo()
        repo.load()
        val yaml = "- name: 甲\n  sprites:\n    - path: 1.png\n    - path: 2.png"
        val outcome = repo.import(
            pkg(yaml, mapOf("sprites/a/1.png" to byteArrayOf(1), "sprites/b/1.png" to byteArrayOf(2), "sprites/2.png" to byteArrayOf(3))),
        ) as ImportOutcome.Imported
        val c = outcome.characters.single()
        assertEquals(2, c.sprites.size)
        assertNull(c.sprites[0].file)
        assertEquals("2.png", c.sprites[1].file)
        assertEquals(
            listOf(
                "「甲」第 1 张立绘在包内找不到图片，已留空",
                "包内 2 个素材未被任何角色引用，已忽略",
            ),
            outcome.warnings,
        )
    }

    @Test
    fun conflictOverwriteKeepsIdAndReplacesFiles() = runTest {
        val repo = newRepo()
        repo.load()
        val first = (repo.import(pkg(simpleYaml("艾琳"), mapOf("sprites/a.png" to byteArrayOf(1)))) as ImportOutcome.Imported).characters.single()

        val incoming = pkg(simpleYaml("艾琳", color = "#222222", sprite = "b.png"), mapOf("sprites/b.png" to byteArrayOf(2)))
        val pending = repo.import(incoming) as ImportOutcome.NeedsDecision
        assertEquals(listOf("艾琳"), pending.conflicts.map { it.incomingName })
        assertEquals(listOf("艾琳"), repo.characters.value.map { it.name })

        val resolved = repo.resolve(pending.token, ConflictDecision.Overwrite) as ImportOutcome.Imported
        val updated = resolved.characters.single()
        assertEquals(first.id, updated.id)
        assertEquals("#222222", updated.color)
        assertEquals("b.png", updated.sprites.single().file)
        assertEquals(listOf(first.id), repo.characters.value.map { it.id })
        assertEquals(listOf("b.png"), File(rootDir, "${first.id}/sprites").list()!!.toList())
        assertArrayEquals(byteArrayOf(2), repo.spriteImage(first.id, 0)!!.readBytes())

        // token 提交后即失效，重复提交按会话不存在处理。
        assertEquals(ImportOutcome.Failed(ImportError.SessionNotFound), repo.resolve(pending.token, ConflictDecision.KeepBoth))
    }

    @Test
    fun conflictKeepBothAddsSuffixAndIncrements() = runTest {
        val repo = newRepo()
        repo.load()
        val first = (repo.import(pkg(simpleYaml("艾琳"), mapOf("sprites/a.png" to byteArrayOf(1)))) as ImportOutcome.Imported).characters.single()

        val token1 = (repo.import(pkg(simpleYaml("艾琳"), mapOf("sprites/a.png" to byteArrayOf(1)))) as ImportOutcome.NeedsDecision).token
        val second = (repo.resolve(token1, ConflictDecision.KeepBoth) as ImportOutcome.Imported).characters.single()
        assertTrue(second.id != first.id)
        assertEquals("艾琳（1）", second.name)

        val token2 = (repo.import(pkg(simpleYaml("艾琳"), mapOf("sprites/a.png" to byteArrayOf(1)))) as ImportOutcome.NeedsDecision).token
        val third = (repo.resolve(token2, ConflictDecision.KeepBoth) as ImportOutcome.Imported).characters.single()
        assertEquals("艾琳（2）", third.name)
        assertEquals(listOf("艾琳", "艾琳（1）", "艾琳（2）"), repo.characters.value.sortedBy { it.importedAt }.map { it.name })
    }

    @Test
    fun cancelRemovesStagingAndInvalidatesToken() = runTest {
        val repo = newRepo()
        repo.load()
        repo.import(pkg(simpleYaml("艾琳"), mapOf("sprites/a.png" to byteArrayOf(1))))
        val pending = repo.import(pkg(simpleYaml("艾琳"), mapOf("sprites/a.png" to byteArrayOf(1)))) as ImportOutcome.NeedsDecision
        val stagingDir = File(rootDir, ".staging/${pending.token}")
        assertTrue(stagingDir.exists())

        repo.cancel(pending.token)
        assertFalse(stagingDir.exists())
        assertEquals(ImportOutcome.Failed(ImportError.SessionNotFound), repo.resolve(pending.token, ConflictDecision.Overwrite))
        // 不存在 token 取消静默成功。
        repo.cancel("missing")
        assertEquals(1, repo.characters.value.size)
    }

    @Test
    fun invalidPackagesFailWithErrorAndCleanStaging() = runTest {
        val repo = newRepo()
        repo.load()

        assertEquals(ImportOutcome.Failed(ImportError.BrokenArchive), repo.import(rawPkg("garbage".toByteArray())))
        val noYaml = writeZip(File(tmp.root, "noyaml-${UUID.randomUUID()}.zip"), mapOf("sprites/a.png" to byteArrayOf(1)))
        assertEquals(ImportOutcome.Failed(ImportError.MissingYaml), repo.import(noYaml))
        assertEquals(ImportOutcome.Failed(ImportError.MalformedYaml), repo.import(pkg("just text")))
        assertEquals(ImportOutcome.Failed(ImportError.MalformedYaml), repo.import(pkg("- name: [unclosed")))
        assertEquals(ImportOutcome.Failed(ImportError.EmptyPackage), repo.import(pkg("- color: red")))
        assertEquals(ImportOutcome.Failed(ImportError.EmptyPackage), repo.import(pkg("null")))

        assertTrue(repo.characters.value.isEmpty())
        val staging = File(rootDir, ".staging")
        assertTrue(!staging.exists() || staging.list().isNullOrEmpty())
    }

    @Test
    fun skipsNamelessEntriesWithWarning() = runTest {
        val repo = newRepo()
        repo.load()
        val outcome = repo.import(pkg("- color: red\n- name: 乙\n  sprites:\n    - path: a.png", mapOf("sprites/a.png" to byteArrayOf(1)))) as ImportOutcome.Imported
        assertEquals(listOf("乙"), outcome.characters.map { it.name })
        assertEquals(listOf("跳过一个缺少 name 的角色条目"), outcome.warnings)
    }

    @Test
    fun loadSkipsBrokenDirsSortsByImportedAtAndCleansStaging() = runTest {
        File(rootDir, "good2").mkdirs()
        File(rootDir, "good2/character.json").writeText(appJson.encodeToString(Character.serializer(), Character(id = "good2", name = "后", importedAt = 2)))
        File(rootDir, "good1").mkdirs()
        File(rootDir, "good1/character.json").writeText(appJson.encodeToString(Character.serializer(), Character(id = "good1", name = "先", importedAt = 1)))
        File(rootDir, "broken").mkdirs()
        File(rootDir, "broken/character.json").writeText("{broken")
        File(rootDir, "empty").mkdirs()
        File(rootDir, ".staging/junk").mkdirs()
        File(rootDir, ".staging/junk/leftover.txt").writeText("x")

        val repo = newRepo()
        repo.load()
        assertEquals(listOf("good1", "good2"), repo.characters.value.map { it.id })
        assertFalse(File(rootDir, ".staging").exists())
    }

    @Test
    fun deleteRemovesDirectoryAndUpdatesState() = runTest {
        val repo = newRepo()
        repo.load()
        val c = (repo.import(pkg(simpleYaml("艾琳"), mapOf("sprites/a.png" to byteArrayOf(1)))) as ImportOutcome.Imported).characters.single()
        assertTrue(repo.delete(c.id))
        assertFalse(File(rootDir, c.id).exists())
        assertTrue(repo.characters.value.isEmpty())
        assertFalse(repo.delete(c.id))
    }
}
