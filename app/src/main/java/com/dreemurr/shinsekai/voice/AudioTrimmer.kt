package com.dreemurr.shinsekai.voice

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

// 阿里复刻参考音频最长 60 秒，超限按格式无损截断前段；任何失败回退原文件，由服务端报错。
internal object AudioTrimmer {

    const val MAX_DURATION_MS = 60_000L
    private const val MAX_DURATION_US = MAX_DURATION_MS * 1000

    // 截断结果；file 为原文件或同目录临时文件，调用方用完后删除临时文件。
    data class TrimResult(val file: File, val trimmed: Boolean)

    fun trim(source: File): TrimResult {
        val cut = runCatching {
            when (source.extension.lowercase()) {
                "mp3" -> trimMp3(source)
                "wav" -> trimWav(source)
                "m4a", "mp4", "aac" -> trimM4a(source)
                else -> null
            }
        }.getOrElse {
            it.printStackTrace()
            null
        }
        return if (cut != null) TrimResult(cut, true) else TrimResult(source, false)
    }

    // ---- MP3：逐帧累计时长，在不超限的帧边界截字节前缀 ----

    private val mp3BitratesV1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val mp3BitratesV2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val mp3RatesV1 = intArrayOf(44100, 48000, 32000)
    private val mp3RatesV2 = intArrayOf(22050, 24000, 16000)
    private val mp3RatesV25 = intArrayOf(11025, 12000, 8000)

    private class Mp3Frame(val bytes: Int, val durationUs: Long)

    private fun trimMp3(source: File): File? {
        RandomAccessFile(source, "r").use { raf ->
            val length = raf.length()
            val audioStart = id3v2End(raf, length)
            var pos = audioStart
            var totalUs = 0L
            while (pos + 4 <= length) {
                raf.seek(pos)
                val frame = parseMp3Frame(raf.readInt()) ?: return null
                if (pos + frame.bytes > length) return null
                if (totalUs + frame.durationUs > MAX_DURATION_US) {
                    if (pos <= audioStart) return null
                    return writePrefix(source, pos, "mp3")
                }
                totalUs += frame.durationUs
                pos += frame.bytes
            }
            return null
        }
    }

    // 仅识别 Layer III；free 码率/保留值无法定长，按解析失败回退。
    private fun parseMp3Frame(header: Int): Mp3Frame? {
        if (header ushr 21 != 0x7FF) return null
        val version = (header ushr 19) and 3
        if (version == 1) return null
        if ((header ushr 17) and 3 != 1) return null
        val bitrateIdx = (header ushr 12) and 0xF
        val rateIdx = (header ushr 10) and 3
        if (bitrateIdx == 0 || bitrateIdx == 15 || rateIdx == 3) return null
        val mpeg1 = version == 3
        val bitrate = (if (mpeg1) mp3BitratesV1 else mp3BitratesV2)[bitrateIdx] * 1000
        val sampleRate = when (version) {
            3 -> mp3RatesV1
            2 -> mp3RatesV2
            else -> mp3RatesV25
        }[rateIdx]
        val padding = (header ushr 9) and 1
        val bytes = (if (mpeg1) 144 else 72) * bitrate / sampleRate + padding
        val samples = if (mpeg1) 1152 else 576
        return Mp3Frame(bytes, samples * 1_000_000L / sampleRate)
    }

    // ID3v2 标签总长（含 footer），无标签返回 0；标签随前缀原样保留。
    private fun id3v2End(raf: RandomAccessFile, length: Long): Long {
        if (length < 10) return 0
        raf.seek(0)
        val header = ByteArray(10)
        raf.readFully(header)
        if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) return 0
        val size = ((header[6].toInt() and 0x7F) shl 21) or
            ((header[7].toInt() and 0x7F) shl 14) or
            ((header[8].toInt() and 0x7F) shl 7) or
            (header[9].toInt() and 0x7F)
        val footer = if (header[5].toInt() and 0x10 != 0) 10 else 0
        return (10L + size + footer).coerceAtMost(length)
    }

    // ---- WAV：仅 PCM，按 byteRate 截 data 并重写 RIFF/data 长度 ----

    private fun trimWav(source: File): File? {
        RandomAccessFile(source, "r").use { raf ->
            val length = raf.length()
            if (length < 44) return null
            val header = ByteArray(12)
            raf.seek(0)
            raf.readFully(header)
            if (header.toString(0, 4) != "RIFF" || header.toString(8, 4) != "WAVE") return null

            var pos = 12L
            var byteRate = 0L
            var blockAlign = 0
            var pcm = false
            var fmtBeforeData = false
            var dataHeader = -1L
            var dataBody = -1L
            var dataSize = 0L
            while (pos + 8 <= length) {
                raf.seek(pos)
                val id = ByteArray(4)
                raf.readFully(id)
                val size = readLe32(raf)
                val body = pos + 8
                when (id.toString(Charsets.US_ASCII)) {
                    "fmt " -> {
                        if (size < 16) return null
                        val fmt = ByteArray(minOf(size, 40L).toInt())
                        raf.readFully(fmt)
                        val format = le16(fmt, 0)
                        // EXTENSIBLE 需 SubFormat 仍为 PCM；float 等阿里本就不收，不动。
                        pcm = format == 1 || (format == 0xFFFE && size >= 40 && le16(fmt, 24) == 1)
                        byteRate = le32(fmt, 8)
                        blockAlign = le16(fmt, 12)
                        if (dataHeader < 0) fmtBeforeData = true
                    }
                    "data" -> {
                        dataHeader = pos
                        dataBody = body
                        dataSize = size
                    }
                }
                if (dataHeader >= 0 && fmtBeforeData) break
                pos = body + size + (size and 1L)
            }
            if (!pcm || !fmtBeforeData || byteRate <= 0 || blockAlign <= 0 || dataHeader < 0) return null
            val available = (length - dataBody).coerceAtLeast(0)
            val limit = byteRate * MAX_DURATION_MS / 1000
            val keep = minOf(dataSize, available, limit) / blockAlign * blockAlign
            if (keep <= 0 || keep >= dataSize) return null

            val out = siblingFile(source, "wav") ?: return null
            BufferedOutputStream(FileOutputStream(out)).use { output ->
                // data 之前的 chunk 原样保留，data 之后的尾部 chunk 丢弃。
                output.write("RIFF".toByteArray(Charsets.US_ASCII))
                output.write(le32Bytes(dataHeader + keep))
                output.write("WAVE".toByteArray(Charsets.US_ASCII))
                raf.seek(12)
                copyBytes(raf, output, dataHeader - 12)
                output.write("data".toByteArray(Charsets.US_ASCII))
                output.write(le32Bytes(keep))
                raf.seek(dataBody)
                copyBytes(raf, output, keep)
            }
            return out
        }
    }

    // ---- M4A：按样本时间戳 remux，不重编码 ----

    private fun trimM4a(source: File): File? {
        val out = siblingFile(source, "m4a") ?: return null
        out.delete()
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        var success = false
        try {
            extractor.setDataSource(source.path)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) return null
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
            if (durationUs > 0 && durationUs <= MAX_DURATION_US) return null
            extractor.selectTrack(track)
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(format)
            muxer.start()
            started = true
            val capacity = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            } else {
                0
            }
            val buffer = ByteBuffer.allocate(if (capacity > 0) capacity else 256 * 1024)
            val info = MediaCodec.BufferInfo()
            // 边界留 200ms 余量，避免末帧解码后越过 60s。
            val cutoffUs = MAX_DURATION_US - 200_000
            while (true) {
                val time = extractor.sampleTime
                if (time < 0 || time >= cutoffUs) break
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                // 样本标志与编码标志常量集不同，只映射同步帧；音频轨样本均为同步帧。
                val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                info.set(0, size, time, flags)
                muxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            muxer.stop()
            started = false
            success = true
            return out
        } finally {
            if (started) runCatching { muxer?.stop() }.onFailure { it.printStackTrace() }
            runCatching { muxer?.release() }.onFailure { it.printStackTrace() }
            runCatching { extractor.release() }.onFailure { it.printStackTrace() }
            if (!success) out.delete()
        }
    }

    // ---- 公共小工具 ----

    private fun siblingFile(source: File, extension: String): File? {
        val dir = source.parentFile ?: return null
        return File(dir, "${source.nameWithoutExtension}-trim60.$extension")
    }

    private fun writePrefix(source: File, end: Long, extension: String): File? {
        val out = siblingFile(source, extension) ?: return null
        RandomAccessFile(source, "r").use { input ->
            BufferedOutputStream(FileOutputStream(out)).use { output ->
                input.seek(0)
                copyBytes(input, output, end)
            }
        }
        return out
    }

    private fun copyBytes(input: RandomAccessFile, output: BufferedOutputStream, count: Long) {
        val buffer = ByteArray(64 * 1024)
        var remaining = count
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (read < 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun readLe32(raf: RandomAccessFile): Long {
        val b = ByteArray(4)
        raf.readFully(b)
        return le32(b, 0)
    }

    private fun le32(b: ByteArray, offset: Int): Long =
        (b[offset].toLong() and 0xFF) or
            ((b[offset + 1].toLong() and 0xFF) shl 8) or
            ((b[offset + 2].toLong() and 0xFF) shl 16) or
            ((b[offset + 3].toLong() and 0xFF) shl 24)

    private fun le16(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)

    private fun le32Bytes(value: Long): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )

    private fun ByteArray.toString(offset: Int, length: Int): String =
        String(this, offset, length, Charsets.US_ASCII)
}
