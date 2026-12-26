package com.dreemurr.shinsekai.testutil

import okhttp3.RequestBody
import okio.Buffer

// 拼接 SSE 响应体：每个负载一行 data:，空行分隔。
fun sse(vararg payloads: String): String = buildString {
    for (payload in payloads) {
        append("data: ").append(payload).append("\n\n")
    }
}

// 读取 OkHttp RequestBody 文本供请求体断言。
fun RequestBody.bodyText(): String {
    val buffer = Buffer()
    writeTo(buffer)
    return buffer.readUtf8()
}
