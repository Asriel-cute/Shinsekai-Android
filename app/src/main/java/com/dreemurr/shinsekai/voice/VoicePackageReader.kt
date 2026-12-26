package com.dreemurr.shinsekai.voice

import com.dreemurr.shinsekai.core.cleanFileName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

// .voice 语音包解析结果；字段缺失时对应项为 null，不视为失败。
class VoicePackage(
    val name: String,
    val lang: String?,
    val cloneAudio: File?,
    val promptAudio: File?,
    val promptText: String?,
)

sealed interface VoicePackageResult {
    data class Success(val pkg: VoicePackage) : VoicePackageResult
    data class Failure(val message: String) : VoicePackageResult
}

// .voice = ZIP（manifest.json + 音频）；ZipFile 直接随机访问，无流式回退。
object VoicePackageReader {

    // 解析并把引用的音频解包到 outDir，音频仅在克隆流程中临时使用。
    fun read(source: File, outDir: File): VoicePackageResult {
        return try {
            ZipFile(source).use { zip -> readFrom(zip, outDir) }
        } catch (e: IOException) {
            e.printStackTrace()
            VoicePackageResult.Failure("语音包已损坏或格式不受支持")
        } catch (e: Exception) {
            e.printStackTrace()
            VoicePackageResult.Failure("语音包解析失败")
        }
    }

    private fun readFrom(zip: ZipFile, outDir: File): VoicePackageResult {
        val manifest = zip.getEntry(MANIFEST) ?: return VoicePackageResult.Failure("语音包缺少 manifest.json")
        val manifestText = zip.getInputStream(manifest).bufferedReader(Charsets.UTF_8).readText()
        return assemble(manifestText) { path ->
            // 未给路径（缺键或空串）时不查条目，ZipFile.getEntry(null) 会抛 NPE。
            extract(entryKey(path)?.let(zip::getEntry), zip, outDir)
        }
    }

    // 统一组装：校验 manifest 与角色名，音频由 fetch 按包内路径获取。
    private fun assemble(
        manifestText: String,
        fetch: (String?) -> File?,
    ): VoicePackageResult {
        val obj = runCatching { parseJson(manifestText) }
            .getOrElse { return VoicePackageResult.Failure("manifest.json 解析失败") }
        val name = obj.str("name").orEmpty()
        if (name.isBlank()) return VoicePackageResult.Failure("语音包缺少角色名")
        return VoicePackageResult.Success(
            VoicePackage(
                name = name,
                lang = obj.str("lang"),
                cloneAudio = fetch(obj.str("clone_path")),
                promptAudio = fetch(obj.str("prompt_path")),
                promptText = obj.str("prompt_text"),
            ),
        )
    }

    // 统一以 / 分隔符匹配包内条目。
    private fun entryKey(path: String?): String? = path?.replace('\\', '/')?.trim()?.takeIf { it.isNotBlank() }

    private fun extract(entry: ZipEntry?, zip: ZipFile, outDir: File): File? {
        if (entry == null) return null
        return runCatching {
            val target = uniqueTarget(outDir, entry.name)
            target.parentFile?.mkdirs()
            zip.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
            target
        }.getOrNull()
    }

    // 保留原文件名，清理非法字符；冲突时加序号（磁盘判重）。
    private fun uniqueTarget(outDir: File, entryPath: String): File {
        val safe = cleanFileName(entryPath.substringAfterLast('/'), fallback = "audio")
        var candidate = File(outDir, safe)
        var index = 1
        while (candidate.exists()) {
            val dot = safe.lastIndexOf('.')
            val stem = if (dot > 0) safe.substring(0, dot) else safe
            val ext = if (dot > 0) safe.substring(dot) else ""
            candidate = File(outDir, "$stem-${index++}$ext")
        }
        return candidate
    }

    private fun parseJson(text: String) = lenientJson.parseToJsonElement(text).jsonObject

    private fun kotlinx.serialization.json.JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private const val MANIFEST = "manifest.json"

    private val lenientJson = Json { ignoreUnknownKeys = true }
}
