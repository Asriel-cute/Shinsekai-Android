package com.dreemurr.shinsekai.testutil

import kotlinx.serialization.json.Json

// 与 ChatRepository 相同的序列化配置，供各 ProviderSpec 请求体测试复用。
val chatJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}
