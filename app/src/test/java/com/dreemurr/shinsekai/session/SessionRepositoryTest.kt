package com.dreemurr.shinsekai.session

import com.dreemurr.shinsekai.background.Background
import com.dreemurr.shinsekai.character.Character
import com.dreemurr.shinsekai.character.CharacterSprite
import com.dreemurr.shinsekai.chat.CAMERA_TOOL_NAME
import com.dreemurr.shinsekai.chat.CAMERA_TOOL_RESULT
import com.dreemurr.shinsekai.chat.Dialog
import com.dreemurr.shinsekai.chat.DialogJsonParser
import com.dreemurr.shinsekai.chat.InputType
import com.dreemurr.shinsekai.chat.Role
import com.dreemurr.shinsekai.chat.ThinkingPart
import com.dreemurr.shinsekai.chat.TokenEstimator
import com.dreemurr.shinsekai.core.appJson
import com.dreemurr.shinsekai.template.TemplateGenerator
import com.dreemurr.shinsekai.testutil.chatSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val rootDir: File get() = File(tmp.root, "sessions")

    private fun newRepo() = SessionRepository(rootDir, Dispatchers.Unconfined)

    private fun character(id: String, name: String = id, sprites: Int = 0) = Character(
        id = id,
        name = name,
        sprites = List(sprites) { CharacterSprite(file = "${it + 1}.png") },
    )

    private fun encode(vararg dialogs: Dialog): String = DialogJsonParser.encode(dialogs.toList())

    @Test
    fun createGeneratesSystemSnapshotAndPersists() = runTest {
        val repo = newRepo()
        repo.load()
        val c1 = character("c1", "艾琳")
        val c2 = character("c2", "鲍勃")
        val scenario = "  雨夜  "
        val s = repo.create(
            characters = listOf(c1, c2),
            scenario = scenario,
            voiceLanguages = mapOf("c1" to "ja", "ghost" to "en"),
            title = "   ",
        )

        assertEquals("艾琳、鲍勃", s.title)
        assertEquals(listOf("c1", "c2"), s.characterIds)
        assertNull(s.playerCharacterId)
        assertEquals(mapOf("c1" to "ja"), s.voiceLanguages)
        assertTrue(s.cloudTtsEnabled)
        assertFalse(s.autoPlayEnabled)
        assertFalse(s.statEnabled)
        assertFalse(s.choiceEnabled)
        assertNull(s.backgroundId)
        assertEquals(ChatType.TEXT, s.chatType)
        assertEquals("雨夜", s.scenario)
        assertTrue(s.createdAt > 0)
        assertEquals(s.createdAt, s.updatedAt)
        assertEquals(1, s.history.size)
        assertEquals(Role.system, s.history[0].role)
        val expectedSystem = TemplateGenerator.composeForLlm(
            "雨夜",
            TemplateGenerator.generate(listOf(c1, c2), mapOf("c1" to "ja")),
        )
        assertEquals(expectedSystem, s.history[0].content)
        assertEquals(listOf(s), repo.sessions.value)
        val persisted = appJson.decodeFromString(ChatSession.serializer(), File(rootDir, "${s.id}.json").readText())
        assertEquals(s, persisted)
    }

    @Test
    fun autoTitleForThreeCharactersAndExplicitTitleTrimmed() = runTest {
        val repo = newRepo()
        repo.load()
        val chars = listOf(character("a", "甲"), character("b", "乙"), character("c", "丙"))
        val auto = repo.create(chars, scenario = "")
        assertEquals("甲、乙 等 3 人", auto.title)
        val titled = repo.create(listOf(chars[0]), scenario = "", title = " 我的会话 ")
        assertEquals("我的会话", titled.title)
        assertEquals(listOf(titled, auto), repo.sessions.value)
    }

    @Test
    fun playerCharacterIdNormalizedAndVideoCleared() = runTest {
        val repo = newRepo()
        repo.load()
        val c1 = character("c1", "甲")
        val c2 = character("c2", "乙")

        assertNull(repo.create(listOf(c1), scenario = "", playerCharacterId = "c1").playerCharacterId)
        assertEquals("c2", repo.create(listOf(c1, c2), scenario = "", playerCharacterId = "c2").playerCharacterId)
        assertNull(repo.create(listOf(c1, c2), scenario = "", playerCharacterId = "ghost").playerCharacterId)

        val video = repo.create(listOf(c1, c2), scenario = "", playerCharacterId = "c1", chatType = ChatType.VIDEO)
        assertEquals(ChatType.VIDEO, video.chatType)
        assertNull(video.playerCharacterId)
        // VIDEO 会话的 system 快照不包含主控段。
        assertFalse(video.history[0].content.contains("主控角色："))
        assertTrue(video.history[0].content.contains("视频通话："))
    }

    @Test
    fun loadSortsSkipsBrokenAndFillsLegacyDefaults() = runTest {
        rootDir.mkdirs()
        File(rootDir, "newer.json").writeText(appJson.encodeToString(ChatSession.serializer(), chatSession("newer", updatedAt = 20)))
        File(rootDir, "older.json").writeText(appJson.encodeToString(ChatSession.serializer(), chatSession("older", updatedAt = 10)))
        File(rootDir, "broken.json").writeText("{broken")
        File(rootDir, "missing.json").writeText("""{"id":"x"}""")
        // 视频聊天/数值/选项/自动播放上线前的老存档：缺的字段按默认值加载，不丢弃。
        File(rootDir, "legacy.json").writeText(
            """{"id":"legacy","title":"legacy","characterIds":["c1"],"cloudTtsEnabled":true,"scenario":"","history":[{"role":"system","content":"sys"}],"createdAt":1,"updatedAt":30}""",
        )
        File(rootDir, "notes.txt").writeText("ignored")
        File(rootDir, "cam").mkdirs()

        val repo = newRepo()
        repo.load()
        val sessions = repo.sessions.value
        assertEquals(listOf("legacy", "newer", "older"), sessions.map { it.id })
        val legacy = sessions.first()
        assertEquals(ChatType.TEXT, legacy.chatType)
        assertFalse(legacy.statEnabled)
        assertFalse(legacy.choiceEnabled)
        assertFalse(legacy.autoPlayEnabled)
    }

    @Test
    fun updateSetupRegeneratesSystemAndKeepsOtherEntries() = runTest {
        val repo = newRepo()
        repo.load()
        val c1 = character("c1", "甲")
        val c2 = character("c2", "乙")
        val background = Background(
            id = "b1",
            name = "森林",
            sprites = listOf("1.png"),
            bgTags = "1. 清晨",
            bgm = listOf("a.mp3"),
            bgmTags = "1. 林间微风",
        )
        val s = repo.create(listOf(c1), scenario = "旧场景", title = "标题", playerCharacterId = "c1")
        repo.appendEntry(s.id, SessionEntry(Role.user, "你好"))
        repo.appendAssistantResult(s.id, encode(Dialog(name = "甲", speech = "嗯")), complete = true)

        val updated = repo.updateSetup(
            id = s.id,
            characters = listOf(c1, c2),
            scenario = "  新场景 ",
            cloudTtsEnabled = false,
            playerCharacterId = "c2",
            background = background,
            title = "  ",
            chatType = ChatType.TEXT,
            statEnabled = true,
            choiceEnabled = true,
        )!!
        assertEquals(s.id, updated.id)
        assertEquals("标题", updated.title)
        assertEquals(listOf("c1", "c2"), updated.characterIds)
        assertEquals("c2", updated.playerCharacterId)
        assertFalse(updated.cloudTtsEnabled)
        assertTrue(updated.statEnabled)
        assertTrue(updated.choiceEnabled)
        assertEquals("b1", updated.backgroundId)
        assertEquals("新场景", updated.scenario)
        assertEquals(3, updated.history.size)
        assertEquals(Role.system, updated.history[0].role)
        assertEquals(
            TemplateGenerator.composeForLlm(
                "新场景",
                TemplateGenerator.generate(
                    listOf(c1, c2),
                    playerCharacterId = "c2",
                    background = background,
                    statEnabled = true,
                    choiceEnabled = true,
                ),
            ),
            updated.history[0].content,
        )
        assertEquals(SessionEntry(Role.user, "你好"), updated.history[1])
        assertEquals(encode(Dialog(name = "甲", speech = "嗯")), updated.history[2].content)
        assertEquals(updated, repo.sessions.value.single())
        assertTrue(updated.updatedAt >= s.updatedAt)
        assertNull(repo.updateSetup("missing", listOf(c1), scenario = ""))
    }

    @Test
    fun updateSetupKeepsAutoPlayToggle() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲")), scenario = "")
        repo.setAutoPlay(s.id, true)

        val updated = repo.updateSetup(s.id, listOf(character("c1", "甲")), scenario = "新场景")!!
        assertTrue(updated.autoPlayEnabled)
        assertEquals(1, updated.history.size)
        assertEquals(updated, repo.sessions.value.single())
    }

    @Test
    fun setAutoPlayPersistsWithoutTouchingHistoryOrSystem() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲")), scenario = "场景")
        repo.appendAssistantResult(s.id, encode(Dialog(name = "甲", speech = "嗯")), complete = true)
        val before = repo.sessions.value.single()

        val enabled = repo.setAutoPlay(s.id, true)!!
        assertTrue(enabled.autoPlayEnabled)
        assertEquals(before.history, enabled.history)
        assertEquals(enabled, repo.sessions.value.single())
        val persisted = appJson.decodeFromString(
            ChatSession.serializer(),
            File(rootDir, "${s.id}.json").readText(),
        )
        assertTrue(persisted.autoPlayEnabled)

        assertFalse(repo.setAutoPlay(s.id, false)!!.autoPlayEnabled)
        assertNull(repo.setAutoPlay("missing", true))
    }

    @Test
    fun updateSetupPrependsSystemWhenHistoryLacksIt() = runTest {
        rootDir.mkdirs()
        val legacy = chatSession("s1", history = listOf(SessionEntry(Role.user, "hi")))
        File(rootDir, "s1.json").writeText(appJson.encodeToString(ChatSession.serializer(), legacy))
        val repo = newRepo()
        repo.load()
        val updated = repo.updateSetup("s1", listOf(character("c1", "甲")), scenario = "场景")!!
        assertEquals(2, updated.history.size)
        assertEquals(Role.system, updated.history[0].role)
        assertEquals(SessionEntry(Role.user, "hi"), updated.history[1])
    }

    @Test
    fun truncateClampsKeepToValidRange() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲")), scenario = "")
        repo.appendEntry(s.id, SessionEntry(Role.user, "u1"))
        repo.appendAssistantResult(s.id, encode(Dialog(name = "甲", speech = "a1")), complete = true)
        repo.appendEntry(s.id, SessionEntry(Role.user, "u2"))

        assertEquals(4, repo.sessions.value.single().history.size)
        assertEquals(2, repo.truncate(s.id, keep = 2)!!.history.size)
        // keep 超过现有条数按现有条数钳制。
        assertEquals(2, repo.truncate(s.id, keep = 99)!!.history.size)
        assertEquals(listOf(Role.system, Role.user), repo.sessions.value.single().history.map { it.role })
        // keep=0 至少保留 system 快照。
        assertEquals(1, repo.truncate(s.id, keep = 0)!!.history.size)
        assertEquals(Role.system, repo.sessions.value.single().history.single().role)
        assertNull(repo.truncate("missing", 1))
    }

    @Test
    fun truncateLastAssistantHandlesTailShapes() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲")), scenario = "")
        // 末条非 assistant：不变。
        val unchanged = repo.truncateLastAssistant(s.id, "x")!!
        assertEquals(1, unchanged.history.size)

        repo.appendAssistantResult(s.id, "残片原文", complete = false)
        val dropped = repo.truncateLastAssistant(s.id, "  ")!!
        assertEquals(1, dropped.history.size)

        repo.appendAssistantResult(s.id, "残片原文", complete = false)
        val replaced = repo.truncateLastAssistant(s.id, """{"dialog":[{"name":"甲"}]}""")!!
        assertEquals(2, replaced.history.size)
        assertFalse(replaced.history.last().complete)
        assertEquals("""{"dialog":[{"name":"甲"}]}""", replaced.history.last().content)

        repo.appendAssistantResult(s.id, encode(Dialog(name = "甲", speech = "完整")), complete = true)
        val trimmed = repo.truncateLastAssistant(s.id, encode(Dialog(name = "甲", speech = "播到一半")))!!
        assertEquals(encode(Dialog(name = "甲", speech = "播到一半")), trimmed.history.last().content)
        assertTrue(trimmed.history.last().complete)
    }

    @Test
    fun appendAssistantResultReplacesIncompleteTailOnly() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲")), scenario = "")

        repo.appendAssistantResult(s.id, "   ", complete = true)
        assertEquals(1, repo.sessions.value.single().history.size)

        repo.appendAssistantResult(s.id, "first", complete = true)
        repo.appendAssistantResult(s.id, "partial", complete = false)
        var history = repo.sessions.value.single().history
        assertEquals(3, history.size)
        assertFalse(history.last().complete)

        repo.appendAssistantResult(s.id, "partial2", complete = false)
        history = repo.sessions.value.single().history
        assertEquals(3, history.size)
        assertEquals("partial2", history.last().content)
        assertFalse(history.last().complete)

        repo.appendAssistantResult(s.id, "full", complete = true)
        history = repo.sessions.value.single().history
        assertEquals(3, history.size)
        assertEquals("full", history.last().content)
        assertTrue(history.last().complete)

        repo.appendAssistantResult("missing", "x", complete = true)
    }

    @Test
    fun applyCompactionReplacesFoldedEntriesAfterSystem() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲")), scenario = "")
        repeat(5) { repo.appendEntry(s.id, SessionEntry(Role.user, "u$it")) }
        val summary = SessionEntry(role = Role.user, content = "总结", summary = true)

        val compacted = repo.applyCompaction(s.id, summary, foldedCount = 2)!!
        val history = compacted.history
        assertEquals(5, history.size)
        assertEquals(Role.system, history[0].role)
        assertEquals(summary, history[1])
        assertEquals(listOf("u2", "u3", "u4"), history.drop(2).map { it.content })

        // foldedCount 超界按剩余条数钳制。
        val clamped = repo.applyCompaction(s.id, summary, foldedCount = 99)!!
        assertEquals(2, clamped.history.size)
        assertEquals(Role.system, clamped.history[0].role)
        assertEquals(summary, clamped.history[1])
    }

    @Test
    fun buildInputFiltersIncompleteAndAttachesOnlyLatestImage() = runTest {
        val repo = newRepo()
        val assistantText = encode(Dialog(name = "甲", speech = "回应"))
        val session = chatSession(
            history = listOf(
                SessionEntry(Role.system, "sys"),
                SessionEntry(Role.user, "u1"),
                SessionEntry(Role.assistant, assistantText),
                SessionEntry(Role.user, "残片", complete = false),
                SessionEntry(Role.user, "（摄像头画面）", image = "1.jpg"),
                SessionEntry(Role.user, "（摄像头画面）", image = "2.jpg"),
                SessionEntry(Role.user, "u2", statusContext = "[当前状态]\n场景：1"),
            ),
        )
        val items = repo.buildInput(session)
        assertEquals(6, items.size)
        assertEquals(listOf("sys", "u1", assistantText, "（摄像头画面）", "（摄像头画面）", "[当前状态]\n场景：1\n\nu2"), items.map { it.content })
        assertNull(items[3].imagePath)
        assertEquals(File(rootDir, "cam/s1/2.jpg").absolutePath, items[4].imagePath)
        assertNull(items[5].imagePath)
        assertTrue(items.none { it.type != InputType.message })

        val expectedTokens = listOf(
            TokenEstimator.entryTokens("sys"),
            TokenEstimator.entryTokens("u1"),
            TokenEstimator.entryTokens(assistantText),
            TokenEstimator.entryTokens("（摄像头画面）"),
            TokenEstimator.entryTokens("（摄像头画面）") + TokenEstimator.IMAGE_TOKENS,
            TokenEstimator.entryTokens("[当前状态]\n场景：1\n\nu2"),
        ).sum()
        assertEquals(expectedTokens, repo.estimateTokens(session))
    }

    @Test
    fun buildInputCameraContinuationInsertsToolPairBeforeImageMessage() = runTest {
        val repo = newRepo()
        val history = listOf(
            SessionEntry(Role.system, "sys"),
            SessionEntry(Role.user, "u1"),
            SessionEntry(Role.assistant, encode(Dialog(name = "甲", speech = "回应"))),
            SessionEntry(Role.user, "（摄像头画面）", image = "1.jpg"),
        )
        val session = chatSession(history = history)
        val thinking = listOf(ThinkingPart(text = "想", signature = "sig"))
        val items = repo.buildInput(
            session,
            cameraContinuation = true,
            cameraThoughtSignature = "thought-sig",
            cameraThinking = thinking,
        )
        assertEquals(6, items.size)
        val callId = "call_camera_${history.size}"
        val call = items[3]
        assertEquals(InputType.function_call, call.type)
        assertEquals(Role.assistant, call.role)
        assertEquals("{}", call.content)
        assertEquals(callId, call.callId)
        assertEquals(CAMERA_TOOL_NAME, call.toolName)
        assertEquals("thought-sig", call.thoughtSignature)
        assertEquals(thinking, call.thinking)

        val result = items[4]
        assertEquals(InputType.function_call_output, result.type)
        assertEquals(Role.user, result.role)
        assertEquals(CAMERA_TOOL_RESULT, result.content)
        assertEquals(callId, result.callId)
        assertEquals(CAMERA_TOOL_NAME, result.toolName)

        val image = items[5]
        assertEquals("（摄像头画面）", image.content)
        assertEquals(File(rootDir, "cam/s1/1.jpg").absolutePath, image.imagePath)

        // 无思考块时不带 thinking；非续跑请求不插入工具配对。
        val plain = repo.buildInput(session, cameraContinuation = true)
        assertNull(plain[3].thinking)
        assertEquals(4, repo.buildInput(session).size)

        // 末条不是带图 user 时续跑不插入。
        val noImage = chatSession("s2", history = history.dropLast(1) + SessionEntry(Role.user, "u2"))
        assertEquals(4, repo.buildInput(noImage, cameraContinuation = true).size)
    }

    @Test
    fun saveCameraImageKeepsOnlyLatestAndDeleteCleansCamDir() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲")), scenario = "")
        val first = repo.saveCameraImage(s.id, byteArrayOf(1))
        assertTrue(first.endsWith(".jpg"))
        val camDir = File(rootDir, "cam/${s.id}")
        assertTrue(File(camDir, first).isFile)

        Thread.sleep(5)
        val second = repo.saveCameraImage(s.id, byteArrayOf(2))
        assertTrue(second != first)
        assertEquals(listOf(second), camDir.list()!!.toList())
        assertTrue(File(camDir, second).readBytes().contentEquals(byteArrayOf(2)))

        assertTrue(repo.delete(s.id))
        assertFalse(camDir.exists())
        assertFalse(File(rootDir, "${s.id}.json").exists())
        assertTrue(repo.sessions.value.isEmpty())
    }

    @Test
    fun persistenceRoundTripAcrossRepositoryInstances() = runTest {
        val repo = newRepo()
        repo.load()
        val s = repo.create(listOf(character("c1", "甲", sprites = 2)), scenario = "开场", title = "往返", chatType = ChatType.TEXT)
        repo.appendEntry(s.id, SessionEntry(Role.user, "你好"))
        repo.appendAssistantResult(s.id, encode(Dialog(name = "甲", sprite = "2", speech = "嗯")), complete = true)
        val expected = repo.sessions.value.single()

        val reloaded = newRepo()
        reloaded.load()
        assertEquals(listOf(expected), reloaded.sessions.value)
        assertEquals(listOf(Dialog(name = "甲", sprite = "2", speech = "嗯")), reloaded.dialogsOf(expected.history.last()))
    }

    @Test
    fun previewOfPicksLastDialogSpeechFromLatestCompleteEntry() {
        val session = chatSession(
            history = listOf(
                SessionEntry(Role.system, "sys"),
                SessionEntry(Role.user, "你好"),
                SessionEntry(Role.assistant, encode(Dialog(name = "甲", speech = "第一句"), Dialog(name = "乙", speech = "最后一句"))),
                SessionEntry(Role.assistant, "这是残片不是JSON", complete = false),
            ),
        )
        assertEquals("最后一句", newRepo().previewOf(session))
    }

    @Test
    fun previewOfReturnsUserContentWhenLastCompleteEntryIsUser() {
        val session = chatSession(
            history = listOf(
                SessionEntry(Role.system, "sys"),
                SessionEntry(Role.assistant, encode(Dialog(name = "甲", speech = "回应"))),
                SessionEntry(Role.user, "用户新输入"),
            ),
        )
        assertEquals("用户新输入", newRepo().previewOf(session))
    }

    @Test
    fun previewOfEmptyForSystemOnlyOrUnparseableReply() {
        val repo = newRepo()
        assertEquals("", repo.previewOf(chatSession()))
        assertEquals("", repo.previewOf(chatSession(history = emptyList())))
        val unparseable = chatSession(
            history = listOf(
                SessionEntry(Role.system, "sys"),
                SessionEntry(Role.assistant, "纯文本无 JSON"),
            ),
        )
        assertEquals("", repo.previewOf(unparseable))
    }
}
