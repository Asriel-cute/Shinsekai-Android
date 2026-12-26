package com.dreemurr.shinsekai.testutil

import com.dreemurr.shinsekai.chat.InputItem
import com.dreemurr.shinsekai.chat.ProviderSpec
import com.dreemurr.shinsekai.chat.ReasoningEffort
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// 用与 ChatRepository 相同的 Json 配置编码流式请求体再解析回 JsonObject，供各 ProviderSpec 请求体断言复用。
internal fun ProviderSpec.streamBody(
    model: String,
    history: List<InputItem>,
    effort: ReasoningEffort = ReasoningEffort.none,
    cameraTool: Boolean = false,
): JsonObject = parseJsonObject(buildStreamBody(chatJson, model, history, effort, cameraTool).bodyText())

// 解析 JSON 负载文本（SSE data 行等）为 JsonObject。
fun parseJsonObject(text: String): JsonObject = chatJson.parseToJsonElement(text).jsonObject
