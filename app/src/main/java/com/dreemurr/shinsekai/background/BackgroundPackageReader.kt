package com.dreemurr.shinsekai.background

import com.dreemurr.shinsekai.core.BACKGROUND_YAML_NAME
import com.dreemurr.shinsekai.core.ZipPackageException
import com.dreemurr.shinsekai.core.ZipPackageExtractor
import com.dreemurr.shinsekai.core.ZipPackageSpec
import java.io.File

// 只读取根目录 background.yaml 和 sprites/、bgm/；解包逻辑见 ZipPackageExtractor。
internal object BackgroundPackageReader {

    private val spec = ZipPackageSpec(
        label = "背景包",
        yamlName = BACKGROUND_YAML_NAME,
        assetDirs = listOf("sprites/", "bgm/"),
    )

    // 从已暂存 ZIP 解包；结构错误转换为背景包领域异常。
    fun extract(staged: File, rawDir: File): ByteArray =
        try {
            ZipPackageExtractor.extract(staged, rawDir, spec)
        } catch (e: ZipPackageException) {
            throw BackgroundPackageException(e.error, e.message ?: "", e.cause)
        }
}
