package com.dreemurr.shinsekai.core

import com.dreemurr.shinsekai.testutil.writeZip
import com.dreemurr.shinsekai.testutil.zipBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

class ZipPackageExtractorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val characterSpec = ZipPackageSpec(
        label = "角色包",
        yamlName = CHARACTER_YAML_NAME,
        assetDirs = listOf("sprites/", "speech/"),
    )

    private fun assertZipError(error: ImportError, block: () -> Unit) {
        assertEquals(error, assertThrows(ZipPackageException::class.java) { block() }.error)
    }

    @Test
    fun normalizeEntryPathNormalizesSeparatorsAndSkipsDirs() {
        assertEquals("sprites/a.png", normalizeEntryPath("sprites\\a.png"))
        assertEquals("sprites/a.png", normalizeEntryPath(" ./sprites/a.png "))
        assertEquals("a/b", normalizeEntryPath("././a/b"))
        assertNull(normalizeEntryPath("sprites/"))
        assertNull(normalizeEntryPath(""))
        assertNull(normalizeEntryPath("  "))
        assertNull(normalizeEntryPath("a\u0000b.png"))
    }

    @Test
    fun stageCopiesWholeStreamExactlyOnce() {
        val bytes = zipBytes(mapOf("character.yaml" to "x".toByteArray()))
        val target = File(tmp.root, "staged/package.zip")
        var opens = 0
        ZipPackageExtractor.stage(
            open = {
                opens++
                ByteArrayInputStream(bytes)
            },
            target = target,
        )
        assertEquals(1, opens)
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test
    fun stageRejectsNonZipAndShortStreamsAndCleansTarget() {
        val target = File(tmp.root, "staged/package.zip")
        assertZipError(ImportError.NotAZip) {
            ZipPackageExtractor.stage({ ByteArrayInputStream("hello world".toByteArray()) }, target)
        }
        assertFalse(target.exists())

        assertZipError(ImportError.NotAZip) {
            ZipPackageExtractor.stage({ ByteArrayInputStream("PK\u0003".toByteArray()) }, target)
        }
        assertFalse(target.exists())
    }

    @Test
    fun stageWrapsReadFailureAsIoAndCleansTarget() {
        val target = File(tmp.root, "staged/package.zip")
        val stream = object : InputStream() {
            private val head = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)
            private var index = 0
            override fun read(): Int = throw IOException("boom")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (index < head.size) {
                    b[off] = head[index++]
                    return 1
                }
                throw IOException("boom")
            }
        }
        assertZipError(ImportError.Io) {
            ZipPackageExtractor.stage({ stream }, target)
        }
        assertFalse(target.exists())
    }

    @Test
    fun extractReadsRootYamlAndOnlyAssetDirs() {
        val staged = writeZip(
            File(tmp.root, "pkg.zip"),
            mapOf(
                "character.yaml" to "name: a".toByteArray(),
                "sprites/a.png" to byteArrayOf(1),
                "sprites/sub/b.png" to byteArrayOf(2),
                "speech/a.mp3" to byteArrayOf(3),
                "models/model.bin" to byteArrayOf(4),
                "other/c.txt" to byteArrayOf(5),
            ),
        )
        val rawDir = File(tmp.root, "raw")
        val yaml = ZipPackageExtractor.extract(staged, rawDir, characterSpec)
        assertEquals("name: a", yaml.toString(Charsets.UTF_8))
        assertArrayEquals(byteArrayOf(1), File(rawDir, "sprites/a.png").readBytes())
        assertArrayEquals(byteArrayOf(2), File(rawDir, "sprites/sub/b.png").readBytes())
        assertArrayEquals(byteArrayOf(3), File(rawDir, "speech/a.mp3").readBytes())
        assertFalse(File(rawDir, "models").exists())
        assertFalse(File(rawDir, "other").exists())
    }

    @Test
    fun extractMatchesYamlCaseInsensitivelyAndKeepsBytes() {
        val yamlBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "name: a".toByteArray()
        val staged = writeZip(
            File(tmp.root, "pkg.zip"),
            mapOf("CHARACTER.YAML" to yamlBytes, "sub/character.yaml" to "ignored".toByteArray()),
        )
        val rawDir = File(tmp.root, "raw")
        assertArrayEquals(yamlBytes, ZipPackageExtractor.extract(staged, rawDir, characterSpec))
        assertFalse(File(rawDir, "sub/character.yaml").exists())
    }

    @Test
    fun extractFailsOnMissingYamlBrokenArchiveAndEmptyArchive() {
        val missing = writeZip(File(tmp.root, "missing.zip"), mapOf("sprites/a.png" to byteArrayOf(1)))
        assertZipError(ImportError.MissingYaml) {
            ZipPackageExtractor.extract(missing, File(tmp.root, "raw1"), characterSpec)
        }

        val broken = File(tmp.root, "broken.zip").apply { writeBytes("not a zip".toByteArray()) }
        assertZipError(ImportError.BrokenArchive) {
            ZipPackageExtractor.extract(broken, File(tmp.root, "raw2"), characterSpec)
        }

        val empty = writeZip(File(tmp.root, "empty.zip"), emptyMap())
        assertZipError(ImportError.MissingYaml) {
            ZipPackageExtractor.extract(empty, File(tmp.root, "raw3"), characterSpec)
        }
    }

    @Test
    fun adoptStagedMovesFileIntoStagingDir() {
        val source = tmp.newFile("incoming.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val stagingDir = File(tmp.root, "staging/token")
        val target = ZipPackageExtractor.adoptStaged(source, stagingDir)
        assertEquals(File(stagingDir, "package.zip"), target)
        assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())
        assertFalse(source.exists())
    }

    @Test
    fun sniffBackgroundPrefersExtension() {
        val bgZip = writeZip(File(tmp.root, "bg.zip"), mapOf("background.yaml" to "x".toByteArray()))
        val charZip = writeZip(File(tmp.root, "char.zip"), mapOf("character.yaml" to "x".toByteArray()))
        assertFalse(ZipPackageExtractor.sniffBackground(bgZip, "pkg.char"))
        assertFalse(ZipPackageExtractor.sniffBackground(bgZip, "PKG.CHAR"))
        assertTrue(ZipPackageExtractor.sniffBackground(charZip, "pkg.bg"))
        assertTrue(ZipPackageExtractor.sniffBackground(charZip, "PKG.BG"))
    }

    @Test
    fun sniffBackgroundScansCentralDirectoryRootYaml() {
        val bgZip = writeZip(File(tmp.root, "bg.zip"), mapOf("./background.yaml" to "x".toByteArray()))
        val charZip = writeZip(File(tmp.root, "char.zip"), mapOf("character.yaml" to "x".toByteArray()))
        val nestedOnly = writeZip(File(tmp.root, "nested.zip"), mapOf("sub/background.yaml" to "x".toByteArray()))
        val none = writeZip(File(tmp.root, "none.zip"), mapOf("readme.txt" to "x".toByteArray()))
        val garbage = tmp.newFile("garbage.zip").apply { writeBytes("nope".toByteArray()) }

        assertTrue(ZipPackageExtractor.sniffBackground(bgZip, null))
        assertTrue(ZipPackageExtractor.sniffBackground(bgZip, "archive.zip"))
        assertFalse(ZipPackageExtractor.sniffBackground(charZip, null))
        assertFalse(ZipPackageExtractor.sniffBackground(nestedOnly, null))
        assertFalse(ZipPackageExtractor.sniffBackground(none, null))
        assertFalse(ZipPackageExtractor.sniffBackground(garbage, null))
    }
}
