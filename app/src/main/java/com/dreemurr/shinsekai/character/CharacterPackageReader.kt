package com.dreemurr.shinsekai.character

import com.dreemurr.shinsekai.core.CHARACTER_YAML_NAME
import com.dreemurr.shinsekai.core.ZipPackageException
import com.dreemurr.shinsekai.core.ZipPackageExtractor
import com.dreemurr.shinsekai.core.ZipPackageSpec
import java.io.File

// 只读取根目录 character.yaml 和 sprites/、speech/；解包逻辑见 ZipPackageExtractor。
internal object CharacterPackageReader {

    private val spec = ZipPackageSpec(
        label = "角色包",
        yamlName = CHARACTER_YAML_NAME,
        assetDirs = listOf("sprites/", "speech/"),
    )

    // 从已暂存 ZIP 解包；结构错误转换为角色包领域异常。
    fun extract(staged: File, rawDir: File): ByteArray =
        try {
            ZipPackageExtractor.extract(staged, rawDir, spec)
        } catch (e: ZipPackageException) {
            throw CharacterPackageException(e.error, e.message ?: "", e.cause)
        }
}
