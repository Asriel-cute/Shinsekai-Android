package com.dreemurr.shinsekai.background

import com.dreemurr.shinsekai.character.ConflictDecision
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

class BackgroundRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val rootDir: File get() = File(tmp.root, "backgrounds")

    private fun newRepo() = BackgroundRepository(rootDir, Dispatchers.Unconfined)

    private fun pkg(yaml: String, assets: Map<String, ByteArray> = emptyMap()): File =
        writeZip(
            File(tmp.root, "bg-${UUID.randomUUID()}.zip"),
            mapOf("background.yaml" to yaml.toByteArray(Charsets.UTF_8)) + assets,
        )

    private val forestYaml = """
        - name: 森林
          sprite_prefix: forest
          bg_tags: |-
            1. 清晨森林
            2. 黄昏森林
          bgm_tags: |-
            1. 林间微风
          sprites:
            - path: data/backgrounds/forest/1.png
            - path: sprites/2.png
            - path: missing.png
          bgm_list:
            - path: forest/1.mp3
            - path: missing.mp3
    """.trimIndent()

    private val forestAssets = mapOf(
        "sprites/forest/1.png" to byteArrayOf(1),
        "sprites/forest/2.png" to byteArrayOf(2),
        "bgm/forest/1.mp3" to byteArrayOf(3),
    )

    private fun simpleYaml(name: String, bgmTags: String = "1. 曲一") = """
        - name: $name
          bgm_tags: "$bgmTags"
          sprites:
            - path: a.png
    """.trimIndent()

    @Test
    fun importInstallsBackgroundScenesAndBgm() = runTest {
        val repo = newRepo()
        repo.load()
        val imported = assertInstanceOf(
            BackgroundImportOutcome.Imported::class.java,
            repo.import(pkg(forestYaml, forestAssets), "forest.bg"),
        )
        assertEquals(
            listOf(
                "「森林」第 3 个场景在包内找不到图片，已留空",
                "「森林」第 2 首背景音乐在包内找不到音频，已留空",
            ),
            imported.warnings,
        )
        val b = imported.backgrounds.single()
        assertEquals("森林", b.name)
        assertEquals(listOf<String?>("1.png", "2.png", null), b.sprites)
        assertEquals(listOf<String?>("1.mp3", null), b.bgm)
        assertEquals("1. 清晨森林\n2. 黄昏森林", b.bgTags)
        assertEquals("1. 林间微风", b.bgmTags)
        assertEquals("forest.bg", b.sourceFileName)
        assertTrue(b.importedAt > 0)

        assertEquals(listOf(b), repo.backgrounds.value)
        val dir = File(rootDir, b.id)
        val persisted = appJson.decodeFromString(Background.serializer(), File(dir, "background.json").readText())
        assertEquals(b, persisted)
        assertEquals(File(dir, "sprites/1.png"), repo.sceneImage(b.id, 0))
        assertEquals(File(dir, "sprites/2.png"), repo.sceneImage(b.id, 1))
        assertNull(repo.sceneImage(b.id, 2))
        assertNull(repo.sceneImage(b.id, 3))
        assertNull(repo.sceneImage(b.id, -1))
        assertNull(repo.sceneImage("missing", 0))
        assertEquals(File(dir, "bgm/1.mp3"), repo.bgmFile(b.id, 0))
        assertNull(repo.bgmFile(b.id, 1))
    }

    @Test
    fun emptyPathEntriesKeepSceneNumbering() = runTest {
        val repo = newRepo()
        repo.load()
        val yaml = """
            - name: 空位
              sprites:
                - path: a.png
                - ""
                - null
                - path: c.png
              bgm_list:
                - path: a.mp3
                - path: c.mp3
        """.trimIndent()
        val assets = mapOf(
            "sprites/a.png" to byteArrayOf(1),
            "sprites/c.png" to byteArrayOf(2),
            "bgm/a.mp3" to byteArrayOf(3),
            "bgm/c.mp3" to byteArrayOf(4),
        )
        val b = (repo.import(pkg(yaml, assets)) as BackgroundImportOutcome.Imported).backgrounds.single()
        assertEquals(listOf("a.png", null, null, "c.png"), b.sprites)
        assertNull(repo.sceneImage(b.id, 1))
        assertNull(repo.sceneImage(b.id, 2))
        assertArrayEquals(byteArrayOf(2), repo.sceneImage(b.id, 3)!!.readBytes())
        assertArrayEquals(byteArrayOf(4), repo.bgmFile(b.id, 1)!!.readBytes())
    }

    @Test
    fun conflictResolveKeepBothOverwriteAndCancel() = runTest {
        val repo = newRepo()
        repo.load()
        val first = (repo.import(pkg(simpleYaml("森林"), mapOf("sprites/a.png" to byteArrayOf(1)))) as BackgroundImportOutcome.Imported).backgrounds.single()

        val token1 = (repo.import(pkg(simpleYaml("森林"), mapOf("sprites/a.png" to byteArrayOf(1)))) as BackgroundImportOutcome.NeedsDecision).token
        val second = (repo.resolve(token1, ConflictDecision.KeepBoth) as BackgroundImportOutcome.Imported).backgrounds.single()
        assertTrue(second.id != first.id)
        assertEquals("森林（1）", second.name)

        val token2 = (repo.import(pkg(simpleYaml("森林"), mapOf("sprites/a.png" to byteArrayOf(1)))) as BackgroundImportOutcome.NeedsDecision).token
        val stagingDir = File(rootDir, ".staging/$token2")
        assertTrue(stagingDir.exists())
        repo.cancel(token2)
        assertFalse(stagingDir.exists())
        assertEquals(BackgroundImportOutcome.Failed(ImportError.SessionNotFound), repo.resolve(token2, ConflictDecision.Overwrite))

        val token3 = (repo.import(pkg(simpleYaml("森林", bgmTags = "2. 曲二"), mapOf("sprites/a.png" to byteArrayOf(2)))) as BackgroundImportOutcome.NeedsDecision).token
        val updated = (repo.resolve(token3, ConflictDecision.Overwrite) as BackgroundImportOutcome.Imported).backgrounds.single()
        assertEquals(first.id, updated.id)
        assertEquals("2. 曲二", updated.bgmTags)
        assertArrayEquals(byteArrayOf(2), repo.sceneImage(first.id, 0)!!.readBytes())
        assertEquals(setOf(first.id, second.id), repo.backgrounds.value.map { it.id }.toSet())
        assertEquals(2, repo.backgrounds.value.size)
    }

    @Test
    fun invalidPackageFailsAndCleansStaging() = runTest {
        val repo = newRepo()
        repo.load()
        val noYaml = writeZip(File(tmp.root, "noyaml-${UUID.randomUUID()}.zip"), mapOf("sprites/a.png" to byteArrayOf(1)))
        assertEquals(BackgroundImportOutcome.Failed(ImportError.MissingYaml), repo.import(noYaml))
        assertEquals(BackgroundImportOutcome.Failed(ImportError.MalformedYaml), repo.import(pkg("just text")))
        assertEquals(BackgroundImportOutcome.Failed(ImportError.EmptyPackage), repo.import(pkg("- bg_tags: x")))
        assertTrue(repo.backgrounds.value.isEmpty())
        val staging = File(rootDir, ".staging")
        assertTrue(!staging.exists() || staging.list().isNullOrEmpty())
    }

    @Test
    fun loadSkipsBrokenDirsAndCleansStaging() = runTest {
        File(rootDir, "good").mkdirs()
        File(rootDir, "good/background.json").writeText(
            appJson.encodeToString(Background.serializer(), Background(id = "good", name = "好", importedAt = 5)),
        )
        File(rootDir, "broken").mkdirs()
        File(rootDir, "broken/background.json").writeText("{broken")
        File(rootDir, ".staging/junk").mkdirs()

        val repo = newRepo()
        repo.load()
        assertEquals(listOf("good"), repo.backgrounds.value.map { it.id })
        assertFalse(File(rootDir, ".staging").exists())
        assertTrue(repo.delete("good"))
        assertTrue(repo.backgrounds.value.isEmpty())
        assertFalse(repo.delete("good"))
    }
}
