package com.dreemurr.shinsekai.session

import com.dreemurr.shinsekai.background.Background
import com.dreemurr.shinsekai.character.Character
import com.dreemurr.shinsekai.chat.CAMERA_TOOL_NAME
import com.dreemurr.shinsekai.chat.CAMERA_TOOL_RESULT
import com.dreemurr.shinsekai.chat.Dialog
import com.dreemurr.shinsekai.chat.InputItem
import com.dreemurr.shinsekai.chat.InputType
import com.dreemurr.shinsekai.chat.Role
import com.dreemurr.shinsekai.chat.ThinkingPart
import com.dreemurr.shinsekai.chat.TokenEstimator
import com.dreemurr.shinsekai.template.TemplateGenerator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.IdentityHashMap
import java.util.UUID

// 单写 Mutex 保护；写盘成功后才更新内存状态。
class SessionRepository(
    private val rootDir: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = SessionStore(rootDir)
    private val mutex = Mutex()
    private val derivations = SessionDerivations()

    private val _sessions = MutableStateFlow<List<ChatSession>>(emptyList())
    val sessions: StateFlow<List<ChatSession>> = _sessions.asStateFlow()

    // 仅启动时调用。
    suspend fun load() = mutex.withLock {
        withContext(io) {
            store.ensureLayout()
            _sessions.value = store.loadAll()
            derivations.clear()
        }
    }

    // 现场生成提示词快照，作为首条 system 消息落盘；名称留空按角色自动命名。
    suspend fun create(
        characters: List<Character>,
        scenario: String,
        voiceLanguages: Map<String, String> = emptyMap(),
        cloudTtsEnabled: Boolean = true,
        playerCharacterId: String? = null,
        background: Background? = null,
        title: String? = null,
        chatType: ChatType = ChatType.TEXT,
        statEnabled: Boolean = false,
        choiceEnabled: Boolean = false,
    ): ChatSession = mutex.withLock {
        withContext(io) {
            val now = System.currentTimeMillis()
            val scenarioText = scenario.trim()
            val names = characters.map { it.name }
            val ids = characters.map { it.id }
            val idSet = ids.toSet()
            val voiceSnapshot = voiceLanguages.filterKeys { it in idSet }
            val playerId = normalizePlayerId(playerCharacterId, characters, chatType)
            val system = TemplateGenerator.generate(
                characters,
                voiceSnapshot,
                playerId,
                background,
                videoChat = chatType == ChatType.VIDEO,
                statEnabled = statEnabled,
                choiceEnabled = choiceEnabled,
            )
            val session = ChatSession(
                id = UUID.randomUUID().toString(),
                title = title?.trim()?.takeIf { it.isNotEmpty() } ?: autoTitle(names),
                characterIds = ids,
                playerCharacterId = playerId,
                voiceLanguages = voiceSnapshot,
                cloudTtsEnabled = cloudTtsEnabled,
                statEnabled = statEnabled,
                choiceEnabled = choiceEnabled,
                backgroundId = background?.id,
                chatType = chatType,
                scenario = scenarioText,
                history = listOf(
                    SessionEntry(
                        role = Role.system,
                        content = TemplateGenerator.composeForLlm(scenarioText, system),
                    ),
                ),
                createdAt = now,
                updatedAt = now,
            )
            store.write(session)
            _sessions.value = listOf(session) + _sessions.value
            session
        }
    }

    // 会话设置页保存：按当前角色/场景/背景重生成 system 快照，其余记录原样保留；名称留空保持原标题。
    suspend fun updateSetup(
        id: String,
        characters: List<Character>,
        scenario: String,
        voiceLanguages: Map<String, String> = emptyMap(),
        cloudTtsEnabled: Boolean = true,
        playerCharacterId: String? = null,
        background: Background? = null,
        title: String? = null,
        chatType: ChatType = ChatType.TEXT,
        statEnabled: Boolean = false,
        choiceEnabled: Boolean = false,
    ): ChatSession? = update(id) { session ->
        val ids = characters.map { it.id }
        val idSet = ids.toSet()
        val voiceSnapshot = voiceLanguages.filterKeys { it in idSet }
        val playerId = normalizePlayerId(playerCharacterId, characters, chatType)
        val system = TemplateGenerator.composeForLlm(
            scenario.trim(),
            TemplateGenerator.generate(
                characters,
                voiceSnapshot,
                playerId,
                background,
                videoChat = chatType == ChatType.VIDEO,
                statEnabled = statEnabled,
                choiceEnabled = choiceEnabled,
            ),
        )
        val history = if (session.history.firstOrNull()?.role == Role.system) {
            session.history.mapIndexed { index, entry ->
                if (index == 0) entry.copy(content = system) else entry
            }
        } else {
            listOf(SessionEntry(role = Role.system, content = system)) + session.history
        }
        session.copy(
            title = title?.trim()?.takeIf { it.isNotEmpty() } ?: session.title,
            characterIds = ids,
            playerCharacterId = playerId,
            voiceLanguages = voiceSnapshot,
            cloudTtsEnabled = cloudTtsEnabled,
            statEnabled = statEnabled,
            choiceEnabled = choiceEnabled,
            backgroundId = background?.id,
            chatType = chatType,
            scenario = scenario.trim(),
            history = history,
        )
    }

    // 回溯：截断到 keep（不含）；keep 至少保留 system 快照。
    suspend fun truncate(id: String, keep: Int): ChatSession? = update(id) { session ->
        session.copy(history = session.history.take(keep.coerceIn(1, session.history.size)))
    }

    // 打断播放：最后一条 assistant 只保留已播出的 dialog；content 为空则整条丢弃。
    suspend fun truncateLastAssistant(id: String, content: String): ChatSession? = update(id) { session ->
        val last = session.history.lastOrNull()
        if (last?.role != Role.assistant) return@update session
        val history = if (content.isBlank()) {
            session.history.dropLast(1)
        } else {
            session.history.dropLast(1) + last.copy(content = content)
        }
        session.copy(history = history)
    }

    // 手动压缩：把前 foldedCount 条非 system 记录替换为一条摘要。
    suspend fun applyCompaction(
        id: String,
        summary: SessionEntry,
        foldedCount: Int,
    ): ChatSession? = update(id) { session ->
        val rest = session.history.drop(1)
        val kept = rest.drop(foldedCount.coerceIn(0, rest.size))
        session.copy(history = listOf(session.history.first(), summary) + kept)
    }

    suspend fun delete(id: String): Boolean = mutex.withLock {
        withContext(io) {
            val removed = _sessions.value.firstOrNull { it.id == id }
            val deleted = store.delete(id)
            if (deleted) {
                // 连带清理摄像头帧目录；失败仅记录，不影响会话删除。
                camDir(id).deleteRecursively()
                removed?.let { derivations.evictAll(it.history) }
                _sessions.value = _sessions.value.filterNot { it.id == id }
            }
            deleted
        }
    }

    suspend fun rename(id: String, title: String): ChatSession? = update(id) { it.copy(title = title) }

    // 聊天页弹层快捷开关：只改自动播放，不重生成 system 快照、不动 history。
    suspend fun setAutoPlay(id: String, enabled: Boolean): ChatSession? =
        update(id) { it.copy(autoPlayEnabled = enabled) }

    suspend fun appendEntry(id: String, entry: SessionEntry): ChatSession? =
        update(id) { it.copy(history = it.history + entry) }

    // 结尾已有未完成回复时一律替换：重试成功的新回复也顶掉旧残片，避免残片悬挂在完整回复前。
    suspend fun appendAssistantResult(id: String, rawText: String, complete: Boolean) {
        if (rawText.isBlank()) return
        update(id) { session ->
            val last = session.history.lastOrNull()
            val replaceTail = last != null && last.role == Role.assistant && !last.complete
            val history = (if (replaceTail) session.history.dropLast(1) else session.history) +
                SessionEntry(role = Role.assistant, content = rawText, complete = complete)
            session.copy(history = history)
        }
    }

    // 摄像头帧落盘 sessions/cam/{sessionId}/{时间戳}.jpg，只保留最近一张并返回文件名；更早 image 条目构建请求时降级纯文字。
    suspend fun saveCameraImage(sessionId: String, bytes: ByteArray): String = mutex.withLock {
        withContext(io) {
            val dir = camDir(sessionId)
            dir.mkdirs()
            val name = "${System.currentTimeMillis()}.jpg"
            val tmp = File(dir, "$name.part")
            val target = File(dir, name)
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                dir.listFiles()?.forEach { if (it != target) it.delete() }
            } catch (e: Exception) {
                e.printStackTrace()
                tmp.delete()
                target.delete()
            }
            name
        }
    }

    // 进入请求的一条条目与其 token（文本走派生缓存，图像仅最近一帧计入）；续跑配对在 buildInput 里另加。
    private class RequestItem(val input: InputItem, val tokens: Int)

    // 请求组装与 token 估算共用此遍历，最近一帧规则只有这一处。
    private fun requestItems(session: ChatSession): List<RequestItem> {
        val lastImageIndex = session.history.indexOfLast { it.complete && it.image != null }
        return session.history.mapIndexedNotNull { index, entry ->
            val prepared = derivations.prepared(entry, session.statEnabled, session.choiceEnabled)
                ?: return@mapIndexedNotNull null
            val imagePath = entry.image?.takeIf { index == lastImageIndex }
                ?.let { name -> File(camDir(session.id), name).absolutePath }
            RequestItem(
                input = InputItem(role = entry.role, content = prepared.text, imagePath = imagePath),
                tokens = prepared.tokens + if (imagePath != null) TokenEstimator.IMAGE_TOKENS else 0,
            )
        }
    }

    // 续跑展开的工具配对与思考块仅本次请求生效、不落盘，后续回合按普通消息序列化；剥离与解析走条目级缓存，组装仍切 Default。
    suspend fun buildInput(
        session: ChatSession,
        cameraContinuation: Boolean = false,
        cameraThoughtSignature: String? = null,
        cameraThinking: List<ThinkingPart> = emptyList(),
    ): List<InputItem> = withContext(Dispatchers.Default) {
        val items = requestItems(session).map { it.input }.toMutableList()
        if (cameraContinuation) {
            val last = items.lastOrNull()
            if (last != null && last.role == Role.user && last.imagePath != null) {
                val callId = "call_camera_${session.history.size}"
                items.add(
                    items.size - 1,
                    InputItem(
                        type = InputType.function_call,
                        role = Role.assistant,
                        content = "{}",
                        callId = callId,
                        toolName = CAMERA_TOOL_NAME,
                        thoughtSignature = cameraThoughtSignature,
                        thinking = cameraThinking.takeIf { it.isNotEmpty() },
                    ),
                )
                items.add(
                    items.size - 1,
                    InputItem(
                        type = InputType.function_call_output,
                        role = Role.user,
                        content = CAMERA_TOOL_RESULT,
                        callId = callId,
                        toolName = CAMERA_TOOL_NAME,
                    ),
                )
            }
        }
        items
    }

    // token 估算与请求组装同源，文本估算走条目级缓存求和；冷缓存首次解析切 Default 避免阻塞主线程。
    suspend fun estimateTokens(session: ChatSession): Int = withContext(Dispatchers.Default) {
        requestItems(session).sumOf { it.tokens }
    }

    // assistant 条目的解析结果走派生缓存：回放、记录面板与列表预览共用同一次解析。
    fun dialogsOf(entry: SessionEntry): List<Dialog> = derivations.dialogs(entry)

    // 列表预览最后一条完整消息；assistant 取最后一句台词，解析走条目缓存。
    fun previewOf(session: ChatSession): String {
        val last = session.history.lastOrNull { it.complete && it.role != Role.system } ?: return ""
        return when (last.role) {
            Role.user -> last.content
            Role.assistant -> dialogsOf(last).lastOrNull()?.speech.orEmpty()
            Role.system -> ""
        }
    }

    // 主控至少要有对手戏角色且在选角内；失效按未设置处理。视频会话与主控规则互斥，固定为空。
    private fun normalizePlayerId(
        playerCharacterId: String?,
        characters: List<Character>,
        chatType: ChatType,
    ): String? = playerCharacterId
        ?.takeIf { chatType == ChatType.TEXT }
        ?.takeIf { id -> characters.size >= 2 && characters.any { it.id == id } }

    // 未命名会话按出场角色自动命名。
    private fun autoTitle(names: List<String>): String =
        if (names.size <= 2) {
            names.joinToString("、")
        } else {
            names.take(2).joinToString("、") + " 等 ${names.size} 人"
        }

    // 摄像头帧目录与 sessions/{id}.json 同级，不干扰 *.json 扫描。
    private fun camDir(sessionId: String) = File(rootDir, "cam/$sessionId")

    // 历史变更后清理被移除条目实例的派生缓存；复用未变的列表（如重命名）直接跳过。
    private fun pruneDerivations(previous: List<SessionEntry>, updated: List<SessionEntry>) {
        if (updated === previous) return
        val kept = IdentityHashMap<SessionEntry, Unit>(updated.size)
        for (entry in updated) kept[entry] = Unit
        derivations.evictAll(previous.filter { !kept.containsKey(it) })
    }

    private suspend fun update(
        id: String,
        transform: (ChatSession) -> ChatSession,
    ): ChatSession? = mutex.withLock {
        withContext(io) {
            val current = _sessions.value.firstOrNull { it.id == id } ?: return@withContext null
            val updated = transform(current).copy(updatedAt = System.currentTimeMillis())
            store.write(updated)
            pruneDerivations(current.history, updated.history)
            _sessions.value = _sessions.value
                .map { if (it.id == id) updated else it }
                .sortedByDescending { it.updatedAt }
            updated
        }
    }
}
