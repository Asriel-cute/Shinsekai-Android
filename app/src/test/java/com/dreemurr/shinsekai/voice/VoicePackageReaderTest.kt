package com.dreemurr.shinsekai.voice

import com.dreemurr.shinsekai.testutil.assertInstanceOf
import com.dreemurr.shinsekai.testutil.textEntry
import com.dreemurr.shinsekai.testutil.writeZip
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class VoicePackageReaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun pkg(vararg entries: Pair<String, ByteArray>): File =
        writeZip(File(tmp.root, "pkg-${UUID.randomUUID()}.voice"), entries.toMap())

    private fun outDir(): File = File(tmp.root, "out-${UUID.randomUUID()}")

    private fun readOk(source: File, out: File = outDir()): VoicePackage =
        assertInstanceOf(VoicePackageResult.Success::class.java, VoicePackageReader.read(source, out)).pkg

    private fun readFailure(source: File): String =
        assertInstanceOf(VoicePackageResult.Failure::class.java, VoicePackageReader.read(source, outDir())).message

    @Test
    fun readsManifestAndExtractsReferencedAudio() {
        val source = pkg(
            textEntry("manifest.json", """{"name":"艾琳","lang":"ja","clone_path":"audio/clone.mp3","prompt_path":"audio\\prompt.wav","prompt_text":"台词"}"""),
            "audio/clone.mp3" to byteArrayOf(1, 2),
            "audio/prompt.wav" to byteArrayOf(3, 4),
            "audio/unused.mp3" to byteArrayOf(5),
        )
        val out = outDir()
        val p = readOk(source, out)
        assertEquals("艾琳", p.name)
        assertEquals("ja", p.lang)
        assertEquals("台词", p.promptText)
        assertNotNull(p.cloneAudio)
        assertEquals("clone.mp3", p.cloneAudio!!.name)
        assertArrayEquals(byteArrayOf(1, 2), p.cloneAudio.readBytes())
        assertNotNull(p.promptAudio)
        assertEquals("prompt.wav", p.promptAudio!!.name)
        assertArrayEquals(byteArrayOf(3, 4), p.promptAudio.readBytes())
        assertEquals(2, out.list()!!.size)
    }

    @Test
    fun missingOptionalFieldsAndEntriesBecomeNull() {
        val p = readOk(pkg(textEntry("manifest.json", """{"name":"甲"}""")))
        assertEquals("甲", p.name)
        assertNull(p.lang)
        assertNull(p.cloneAudio)
        assertNull(p.promptAudio)
        assertNull(p.promptText)

        val dangling = readOk(
            pkg(textEntry("manifest.json", """{"name":"甲","clone_path":"missing.mp3","prompt_path":"missing.wav"}""")),
        )
        assertNull(dangling.cloneAudio)
        assertNull(dangling.promptAudio)
    }

    @Test
    fun sameBasenameAudioGetsUniqueTargetNames() {
        val source = pkg(
            textEntry("manifest.json", """{"name":"甲","clone_path":"a/same.mp3","prompt_path":"b/same.mp3"}"""),
            "a/same.mp3" to byteArrayOf(1),
            "b/same.mp3" to byteArrayOf(2),
        )
        val out = outDir()
        val p = readOk(source, out)
        assertEquals("same.mp3", p.cloneAudio!!.name)
        assertEquals("same-1.mp3", p.promptAudio!!.name)
        assertArrayEquals(byteArrayOf(1), p.cloneAudio.readBytes())
        assertArrayEquals(byteArrayOf(2), p.promptAudio.readBytes())
    }

    @Test
    fun failuresCarryReadableMessages() {
        assertEquals("语音包缺少 manifest.json", readFailure(pkg("audio/a.mp3" to byteArrayOf(1))))
        assertEquals(
            "manifest.json 解析失败",
            readFailure(pkg(textEntry("manifest.json", "{broken"))),
        )
        assertEquals(
            "语音包缺少角色名",
            readFailure(pkg(textEntry("manifest.json", """{"lang":"ja"}"""))),
        )
        assertEquals(
            "语音包缺少角色名",
            readFailure(pkg(textEntry("manifest.json", """{"name":"  "}"""))),
        )
        val garbage = File(tmp.root, "bad.voice").apply { writeBytes("not a zip".toByteArray()) }
        assertEquals("语音包已损坏或格式不受支持", readFailure(garbage))
    }
}
