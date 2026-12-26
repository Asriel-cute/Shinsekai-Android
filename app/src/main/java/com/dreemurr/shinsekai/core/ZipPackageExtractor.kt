package com.dreemurr.shinsekai.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile

// 两类包根目录 yaml 名：类型嗅探与各自 Reader 共用。
internal const val CHARACTER_YAML_NAME = "character.yaml"
internal const val BACKGROUND_YAML_NAME = "background.yaml"

// 角色包/背景包共用的 ZIP 解包配置：yaml 名、素材目录与错误文案前缀。
internal class ZipPackageSpec(
    val label: String,
    val yamlName: String,
    val assetDirs: List<String>,
)

// 解包过程的结构性错误；由两类包 Reader 转换为各自的领域异常。
internal class ZipPackageException(
    val error: ImportError,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

// 导入包暂存与解包：来源流只打开一次，PK 头探测后整包写盘，之后嗅探与解压都基于 ZipFile 随机访问。
internal object ZipPackageExtractor {

    // 暂存目录固定路径：每次导入用 UUID 文件名，启动时清残留，导入结束由调用方删暂存文件。
    fun importStagingDir(cacheDir: File): File = File(cacheDir, "import_staging")

    // 暂存包移入仓库 staging 并返回包文件；rename 失败（跨文件系统）退回复制。
    fun adoptStaged(source: File, stagingDir: File): File {
        val target = File(stagingDir, "package.zip")
        target.parentFile?.mkdirs()
        if (!source.renameTo(target)) source.copyTo(target, overwrite = true)
        return target
    }

    // PK 头非 ZIP 不落盘直接报错；写盘失败清理半成品。
    fun stage(open: () -> InputStream, target: File) {
        try {
            open().use { input ->
                val head = ByteArray(4)
                var n = 0
                while (n < 4) {
                    val read = input.read(head, n, 4 - n)
                    if (read < 0) break
                    n += read
                }
                if (!isZipHead(head, n)) {
                    throw ZipPackageException(ImportError.NotAZip, "不是有效的 ZIP 包")
                }
                target.parentFile?.mkdirs()
                target.outputStream().buffered(64 * 1024).use { out ->
                    out.write(head, 0, n)
                    input.copyTo(out, 64 * 1024)
                }
            }
        } catch (e: ZipPackageException) {
            target.delete()
            throw e
        } catch (e: Exception) {
            target.delete()
            throw ZipPackageException(ImportError.Io, "读取文件失败: ${e.message}", e)
        }
    }

    // 只读根目录 yaml 与指定素材目录；结构错误直接抛出，无回退路径。
    fun extract(staged: File, rawDir: File, spec: ZipPackageSpec): ByteArray {
        try {
            ZipFile(staged).use { zip ->
                var yamlBytes: ByteArray? = null
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val path = normalizeEntryPath(entry.name) ?: continue
                    when {
                        path.equals(spec.yamlName, ignoreCase = true) ->
                            yamlBytes = zip.getInputStream(entry).use { it.readBytes() }

                        isAssetPath(path, spec) ->
                            zip.getInputStream(entry).use { input -> writeFile(input, File(rawDir, path)) }
                    }
                }
                return yamlBytes ?: throw ZipPackageException(
                    ImportError.MissingYaml,
                    "包内未找到 ${spec.yamlName}",
                )
            }
        } catch (e: ZipException) {
            throw ZipPackageException(ImportError.BrokenArchive, "${spec.label}读取失败: ${e.message}", e)
        } catch (e: IOException) {
            throw ZipPackageException(ImportError.Io, "${spec.label}读取失败: ${e.message}", e)
        }
    }

    // 导入类型嗅探：扩展名优先，无法判断时只扫 ZipFile 中央目录条目名，根目录 yaml 决定类型，不解压任何数据。
    fun sniffBackground(staged: File, name: String?): Boolean {
        if (name != null && name.endsWith(".char", ignoreCase = true)) return false
        if (name != null && name.endsWith(".bg", ignoreCase = true)) return true
        return try {
            ZipFile(staged).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val path = normalizeEntryPath(entries.nextElement().name) ?: continue
                    when {
                        path.equals(BACKGROUND_YAML_NAME, ignoreCase = true) -> return true
                        path.equals(CHARACTER_YAML_NAME, ignoreCase = true) -> return false
                    }
                }
            }
            false // 无根 yaml 时走角色导入，由其报出具体错误。
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    // 仅识别 PK\x03\x04 / PK\x05\x06，避免暂存误选的大文件。
    private fun isZipHead(head: ByteArray, n: Int): Boolean {
        if (n < 4) return false
        val pk = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        val localFileHeader = head[2] == 3.toByte() && head[3] == 4.toByte()
        val emptyArchive = head[2] == 5.toByte() && head[3] == 6.toByte()
        return pk && (localFileHeader || emptyArchive)
    }

    private fun isAssetPath(path: String, spec: ZipPackageSpec): Boolean =
        spec.assetDirs.any { path.startsWith(it, ignoreCase = true) }

    private fun writeFile(input: InputStream, target: File) {
        try {
            target.parentFile?.mkdirs()
            target.outputStream().buffered(64 * 1024).use { out ->
                input.copyTo(out, 64 * 1024)
            }
        } catch (e: ZipException) {
            throw e
        } catch (e: IOException) {
            throw ZipPackageException(ImportError.Io, "解压素材失败: ${target.name}", e)
        }
    }
}

// 跳过目录、空路径和含 NUL 的条目，不做路径安全校验。
internal fun normalizeEntryPath(rawName: String): String? {
    var path = rawName.replace('\\', '/').trim()
    while (path.startsWith("./")) path = path.substring(2)
    if (path.isEmpty() || path.endsWith("/")) return null
    if ('\u0000' in path) return null
    return path
}
