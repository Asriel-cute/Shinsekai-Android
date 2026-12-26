package com.dreemurr.shinsekai.testutil

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// 测试内生成 ZIP 夹具：entries 为包内路径到字节内容，不入库二进制资源。
fun writeZip(target: File, entries: Map<String, ByteArray>): File {
    target.parentFile?.mkdirs()
    target.writeBytes(zipBytes(entries))
    return target
}

// 内存 ZIP 字节，供需要以流形式喂给 stage 的用例复用。
fun zipBytes(entries: Map<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((path, bytes) in entries) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

// 文本条目便捷构造，调用方按需与字节条目混合。
fun textEntry(path: String, text: String): Pair<String, ByteArray> =
    path to text.toByteArray(Charsets.UTF_8)
