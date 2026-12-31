package com.dreemurr.shinsekai.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class AudioTrimmerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // MPEG1 Layer III 128kbps/44100Hz 无 padding：帧长 417 字节，单帧 26122 微秒。
    private val frameBytes = 417
    private val frameUs = 1152 * 1_000_000L / 44100
    private val keptFrames = (AudioTrimmer.MAX_DURATION_MS * 1000 / frameUs).toInt()

    private fun mp3Stream(frames: Int): ByteArray {
        val frame = ByteArray(frameBytes)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte()
        frame[2] = 0x90.toByte()
        return ByteArray(frames * frameBytes).also { out ->
            for (i in 0 until frames) frame.copyInto(out, i * frameBytes)
        }
    }

    @Test
    fun mp3OverLimitCutAtFrameBoundary() {
        val source = File(tmp.root, "long.mp3").apply { writeBytes(mp3Stream(3500)) }
        val result = AudioTrimmer.trim(source)
        assertTrue(result.trimmed)
        assertEquals("long-trim60.mp3", result.file.name)
        assertEquals(source.parentFile, result.file.parentFile)
        assertArrayEquals(mp3Stream(keptFrames), result.file.readBytes())
        // 原文件不动。
        assertEquals(3500L * frameBytes, source.length())
    }

    @Test
    fun mp3UnderLimitUntouched() {
        val source = File(tmp.root, "short.mp3").apply { writeBytes(mp3Stream(100)) }
        val result = AudioTrimmer.trim(source)
        assertFalse(result.trimmed)
        assertEquals(source, result.file)
    }

    @Test
    fun mp3KeepsId3v2Tag() {
        val tag = ByteArray(10 + 64)
        tag[0] = 'I'.code.toByte()
        tag[1] = 'D'.code.toByte()
        tag[2] = '3'.code.toByte()
        tag[3] = 4
        tag[9] = 64 // syncsafe 尺寸
        for (i in 10 until tag.size) tag[i] = (i % 251).toByte()
        val source = File(tmp.root, "tagged.mp3").apply { writeBytes(tag + mp3Stream(3500)) }
        val result = AudioTrimmer.trim(source)
        assertTrue(result.trimmed)
        assertArrayEquals(tag + mp3Stream(keptFrames), result.file.readBytes())
    }

    @Test
    fun mp3CorruptBeforeLimitFallsBack() {
        // 限制前出现坏帧：无法确认截断点，回退原文件。
        val bytes = mp3Stream(1000) + ByteArray(16) + mp3Stream(2500)
        val source = File(tmp.root, "corrupt.mp3").apply { writeBytes(bytes) }
        val result = AudioTrimmer.trim(source)
        assertFalse(result.trimmed)
        assertEquals(source, result.file)
    }

    // 16-bit PCM WAV；format 1 普通 / 0xFFFE EXTENSIBLE，data 为确定字节便于前缀比对。
    private fun wavBytes(seconds: Int, sampleRate: Int = 16000, channels: Int = 1, format: Int = 1): ByteArray {
        val blockAlign = channels * 2
        val byteRate = sampleRate * blockAlign
        val dataSize = byteRate * seconds
        val fmtSize = if (format == 1) 16 else 40
        val out = ByteArrayOutputStream()
        fun le16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun le32(v: Long) {
            for (i in 0..3) out.write(((v ushr (8 * i)) and 0xFF).toInt())
        }
        fun ascii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        ascii("RIFF")
        le32((12 + 8 + fmtSize + 8 + dataSize).toLong())
        ascii("WAVE")
        ascii("fmt ")
        le32(fmtSize.toLong())
        le16(format)
        le16(channels)
        le32(sampleRate.toLong())
        le32(byteRate.toLong())
        le16(blockAlign)
        le16(16)
        if (format != 1) {
            le16(22) // cbSize
            le16(16) // valid bits
            le32(3) // channel mask
            le16(1) // SubFormat = PCM
            out.write(byteArrayOf(0, 0, 0, 0, 0x10, 0, 0x80.toByte(), 0, 0, 0xAA.toByte(), 0, 0x38, 0x9B.toByte(), 0x71))
        }
        ascii("data")
        le32(dataSize.toLong())
        out.write(ByteArray(dataSize) { (it % 251).toByte() })
        return out.toByteArray()
    }

    private fun le32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)

    @Test
    fun wavOverLimitTruncatedWithFixedHeaders() {
        val source = File(tmp.root, "long.wav").apply { writeBytes(wavBytes(90)) }
        val result = AudioTrimmer.trim(source)
        assertTrue(result.trimmed)
        val bytes = result.file.readBytes()
        // 16000Hz 单声道 16-bit：60s = 1,920,000 字节。
        val keep = 16000 * 2 * 60
        val dataHeader = 12 + 8 + 16
        assertEquals(dataHeader + 8 + keep, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8L, le32(bytes, 4))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, dataHeader, 4, Charsets.US_ASCII))
        assertEquals(keep.toLong(), le32(bytes, dataHeader + 4))
        val original = source.readBytes()
        assertArrayEquals(
            original.copyOfRange(44, 44 + keep),
            bytes.copyOfRange(dataHeader + 8, dataHeader + 8 + keep),
        )
    }

    @Test
    fun wavUnderLimitUntouched() {
        val source = File(tmp.root, "short.wav").apply { writeBytes(wavBytes(10)) }
        val result = AudioTrimmer.trim(source)
        assertFalse(result.trimmed)
        assertEquals(source, result.file)
    }

    @Test
    fun wavFloatFormatUntouched() {
        val source = File(tmp.root, "float.wav").apply { writeBytes(wavBytes(90, format = 3)) }
        val result = AudioTrimmer.trim(source)
        assertFalse(result.trimmed)
        assertEquals(source, result.file)
    }

    @Test
    fun wavExtensiblePcmTruncated() {
        val source = File(tmp.root, "ext.wav").apply { writeBytes(wavBytes(90, format = 0xFFFE)) }
        val result = AudioTrimmer.trim(source)
        assertTrue(result.trimmed)
        val bytes = result.file.readBytes()
        val keep = 16000 * 2 * 60
        val dataHeader = 12 + 8 + 40
        assertEquals(dataHeader + 8 + keep, bytes.size)
        assertEquals(keep.toLong(), le32(bytes, dataHeader + 4))
    }

    @Test
    fun wavOddSizedChunkBeforeDataPreserved() {
        val base = wavBytes(90)
        val insert = 12 + 8 + 16
        val chunk = "LIST".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 0, 0, 0, 1, 2, 3, 0)
        val spliced = base.copyOfRange(0, insert) + chunk + base.copyOfRange(insert, base.size)
        val source = File(tmp.root, "odd.wav").apply { writeBytes(spliced) }
        val result = AudioTrimmer.trim(source)
        assertTrue(result.trimmed)
        val bytes = result.file.readBytes()
        val keep = 16000 * 2 * 60
        val dataHeader = insert + chunk.size
        assertEquals(dataHeader + 8 + keep, bytes.size)
        assertEquals(keep.toLong(), le32(bytes, dataHeader + 4))
        assertArrayEquals(chunk, bytes.copyOfRange(insert, insert + chunk.size))
    }

    @Test
    fun wavDataBeforeFmtFallsBack() {
        // 非标准布局：data 在 fmt 之前，截断会丢 fmt，应回退原文件。
        val base = wavBytes(90)
        val fmtEnd = 12 + 8 + 16
        val reordered = base.copyOfRange(0, 12) + base.copyOfRange(fmtEnd, base.size) + base.copyOfRange(12, fmtEnd)
        val source = File(tmp.root, "reordered.wav").apply { writeBytes(reordered) }
        val result = AudioTrimmer.trim(source)
        assertFalse(result.trimmed)
        assertEquals(source, result.file)
    }

    @Test
    fun unknownExtensionUntouched() {
        val source = File(tmp.root, "audio.ogg").apply { writeBytes(ByteArray(1024)) }
        val result = AudioTrimmer.trim(source)
        assertFalse(result.trimmed)
        assertEquals(source, result.file)
    }

    @Test
    fun m4aFallsBackWhenFrameworkUnavailable() {
        // 单测环境无 Android 框架，MediaExtractor 抛错后回退原文件。
        val source = File(tmp.root, "audio.m4a").apply { writeBytes(ByteArray(1024)) }
        val result = AudioTrimmer.trim(source)
        assertFalse(result.trimmed)
        assertEquals(source, result.file)
    }
}
