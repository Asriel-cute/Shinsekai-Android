package com.dreemurr.shinsekai.testutil

import com.dreemurr.shinsekai.chat.Role
import com.dreemurr.shinsekai.session.ChatSession
import com.dreemurr.shinsekai.session.ChatType
import com.dreemurr.shinsekai.session.SessionEntry

// 测试用会话：只暴露各用例关心的字段，其余取固定默认值。
fun chatSession(
    id: String = "s1",
    title: String = id,
    history: List<SessionEntry> = listOf(SessionEntry(Role.system, "sys")),
    updatedAt: Long = 1,
) = ChatSession(
    id = id,
    title = title,
    characterIds = listOf("c1"),
    playerCharacterId = null,
    voiceLanguages = emptyMap(),
    cloudTtsEnabled = true,
    autoPlayEnabled = false,
    statEnabled = false,
    choiceEnabled = false,
    backgroundId = null,
    chatType = ChatType.TEXT,
    scenario = "",
    history = history,
    createdAt = 1,
    updatedAt = updatedAt,
)
