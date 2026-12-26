package com.dreemurr.shinsekai.template

import com.dreemurr.shinsekai.background.Background
import com.dreemurr.shinsekai.character.Character
import com.dreemurr.shinsekai.character.CharacterSprite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateGeneratorTest {

    private val reminder = "必须以规定的 JSON 格式回复。"

    private fun character(
        id: String,
        name: String,
        sprites: Int = 0,
        setting: String = "",
        emotion: String = "",
    ) = Character(
        id = id,
        name = name,
        characterSetting = setting,
        emotionTags = emotion,
        sprites = List(sprites) { CharacterSprite(file = "${it + 1}.png") },
    )

    private val background = Background(
        id = "b1",
        name = "森林",
        sprites = listOf("1.png", "2.png"),
        bgTags = "1. 清晨\n2. 黄昏",
        bgm = listOf("a.mp3"),
        bgmTags = "1. 林间微风",
    )

    @Test
    fun requiresAtLeastOneCharacter() {
        assertThrows(IllegalArgumentException::class.java) {
            TemplateGenerator.generate(emptyList())
        }
    }

    @Test
    fun basePromptHasContractRulesOpeningAndReminderTail() {
        val prompt = TemplateGenerator.generate(listOf(character("c1", "甲")))
        assertTrue(prompt.startsWith("出场人物有：甲\n\n"))
        assertTrue(prompt.contains("\"speech\": \"前端展示的台词\""))
        assertTrue(
            prompt.contains(
                "- 角色名限制：name 字段只能是以下之一：甲 以及其他可能出现的人物名，或者固定关键字：旁白。",
            ),
        )
        assertTrue(prompt.contains("- 立绘规范：该角色没有可用立绘，sprite 字段必须固定为 -1。"))
        assertTrue(prompt.contains("请开始对话，开始时介绍用户所处的情境和背景，以及正在做的事情：\n\n"))
        assertTrue(prompt.endsWith("$reminder\n"))

        assertFalse(prompt.contains("立绘说明:"))
        assertFalse(prompt.contains("角色说明："))
        assertFalse(prompt.contains("翻译字段："))
        assertFalse(prompt.contains("翻译范围："))
        assertFalse(prompt.contains("主控角色："))
        assertFalse(prompt.contains("视频通话："))
        assertFalse(prompt.contains("- 场景切换："))
        assertFalse(prompt.contains("- BGM切换："))
        assertFalse(prompt.contains("- 选项位置："))
        assertFalse(prompt.contains("- 数值显示："))
        assertFalse(prompt.contains("- 数值更新："))
        assertFalse(prompt.contains("无立绘角色："))
        assertFalse(prompt.contains("设置初始的场景和BGM"))
    }

    @Test
    fun spriteGuideAndMixedPlainCharacterRules() {
        val prompt = TemplateGenerator.generate(
            listOf(
                character("c1", "甲", sprites = 3, emotion = "平静、微笑"),
                character("c2", "乙"),
            ),
        )
        assertTrue(prompt.contains("立绘说明:\n甲有3张立绘：\n平静、微笑\n\n"))
        assertTrue(
            prompt.contains(
                "- 立绘规范：sprite 字段必须填写对应立绘的编号（从 1 开始，按立绘说明中的顺序），并根据当前台词语气和情绪自动选择最合适的立绘。",
            ),
        )
        assertTrue(prompt.contains("- 无立绘角色：乙 的 sprite 字段固定为 -1。"))
        assertTrue(prompt.contains("- 非立绘角色：当 name 为旁白 时，sprite 字段必须固定为 -1。"))
        assertFalse(prompt.contains("该角色没有可用立绘"))
    }

    @Test
    fun spriteGuideWithoutEmotionTagsOmitsTagLine() {
        val prompt = TemplateGenerator.generate(listOf(character("c1", "甲", sprites = 2)))
        assertTrue(prompt.contains("立绘说明:\n甲有2张立绘：\n"))
    }

    @Test
    fun characterSettingsSectionOnlyWhenPresent() {
        val prompt = TemplateGenerator.generate(listOf(character("c1", "甲", setting = "温柔的女仆")))
        assertTrue(prompt.contains("角色说明：\n以下是甲的角色设定：\n温柔的女仆\n"))
        assertFalse(TemplateGenerator.generate(listOf(character("c1", "甲"))).contains("角色说明："))
    }

    @Test
    fun translationRulesFollowSessionVoiceSnapshot() {
        val chars = listOf(character("c1", "甲"), character("c2", "乙"), character("c3", "丙"))
        val prompt = TemplateGenerator.generate(
            chars,
            voiceLanguages = mapOf("c1" to "ja", "c2" to "ja-JP", "c3" to "", "ghost" to "en"),
        )
        assertTrue(
            prompt.contains(
                "- 翻译字段：甲、乙→日语；丙→自动。上述角色每条台词必须输出目标语言的非空 translate，自动则自行判断目标语言，仅用于语音合成；" +
                    "绝对不得包含动作、表情、心理、旁白或解释等,「（小声）」「（微笑）」这类括号舞台指示一律禁止，否则会被语音合成读出",
            ),
        )
        assertTrue(prompt.contains("- 翻译范围：未列出的角色、旁白、陌生角色及 speech 为空的条目不填 translate。"))

        val unknownLanguage = TemplateGenerator.generate(
            listOf(character("c1", "甲"), character("c2", "乙")),
            voiceLanguages = mapOf("c1" to "fr", "c2" to "en-US"),
        )
        assertTrue(unknownLanguage.contains("甲→自动；乙→英语"))

        val noSnapshot = TemplateGenerator.generate(chars)
        assertFalse(noSnapshot.contains("翻译字段："))
        assertFalse(noSnapshot.contains("翻译范围："))
    }

    @Test
    fun backgroundSectionsAndOpeningWhenScenesAndBgmPresent() {
        val prompt = TemplateGenerator.generate(listOf(character("c1", "甲")), background = background)
        assertTrue(prompt.contains("场景说明：\n现在有2个可用场景：\n1. 清晨\n2. 黄昏\n\n"))
        assertTrue(prompt.contains("BGM说明：\n现在有1个可用BGM：\n1. 林间微风\n\n"))
        assertTrue(prompt.contains("或者固定关键字：旁白、SCENE、bgm。"))
        assertTrue(prompt.contains("- 场景切换：当 name 为 SCENE 时，sprite 字段填写场景编号（从 1 开始）"))
        assertTrue(prompt.contains("- BGM切换：当 name 为 bgm 时，sprite 字段填写 BGM 编号（从 1 开始）"))
        assertTrue(prompt.contains("开始时介绍用户所处的情境和背景，设置初始的场景和BGM，以及正在做的事情："))
    }

    @Test
    fun backgroundOnlyBgmOrEmptyPackage() {
        val bgmOnly = background.copy(sprites = emptyList(), bgTags = "")
        val bgmPrompt = TemplateGenerator.generate(listOf(character("c1", "甲")), background = bgmOnly)
        assertFalse(bgmPrompt.contains("场景说明："))
        assertTrue(bgmPrompt.contains("BGM说明："))
        assertFalse(bgmPrompt.contains("- 场景切换："))
        assertTrue(bgmPrompt.contains("- BGM切换："))
        assertTrue(bgmPrompt.contains("或者固定关键字：旁白、bgm。"))
        assertTrue(bgmPrompt.contains("设置初始的场景和BGM"))

        val empty = Background(id = "b2", name = "空包")
        val emptyPrompt = TemplateGenerator.generate(listOf(character("c1", "甲")), background = empty)
        assertFalse(emptyPrompt.contains("场景说明："))
        assertFalse(emptyPrompt.contains("BGM说明："))
        assertFalse(emptyPrompt.contains("SCENE"))
        assertFalse(emptyPrompt.contains("设置初始的场景和BGM"))
        assertTrue(emptyPrompt.contains("或者固定关键字：旁白。"))
    }

    @Test
    fun statAndChoiceRulesToggleWithFlags() {
        val chars = listOf(character("c1", "甲", sprites = 1))
        val statOnly = TemplateGenerator.generate(chars, statEnabled = true)
        assertTrue(statOnly.contains("- 数值显示：STAT 元素表示用户或角色状态。"))
        assertTrue(statOnly.contains("- 数值更新："))
        assertFalse(statOnly.contains("- 选项位置："))
        assertTrue(statOnly.contains("或者固定关键字：旁白、STAT。"))
        assertTrue(statOnly.contains("- 非立绘角色：当 name 为旁白、STAT 时，sprite 字段必须固定为 -1。"))
        assertTrue(statOnly.contains("， STAT 可给出用户的数值，以及正在做的事情："))

        val choiceOnly = TemplateGenerator.generate(chars, choiceEnabled = true)
        assertTrue(choiceOnly.contains("- 选项位置：dialog 数组的最后一个元素必须是 CHOICE。"))
        assertTrue(choiceOnly.contains("- 选项格式："))
        assertTrue(choiceOnly.contains("- 选项平衡："))
        assertFalse(choiceOnly.contains("- 数值显示："))
        assertTrue(choiceOnly.contains("或者固定关键字：旁白、CHOICE。"))
        assertFalse(choiceOnly.contains("STAT 可给出"))

        val both = TemplateGenerator.generate(chars, statEnabled = true, choiceEnabled = true)
        assertTrue(both.contains("或者固定关键字：旁白、CHOICE、STAT。"))
        assertTrue(both.contains("- 非立绘角色：当 name 为旁白、CHOICE、STAT 时，sprite 字段必须固定为 -1。"))
    }

    @Test
    fun videoChatSectionAndPlayerSectionAreMutuallyExclusive() {
        val chars = listOf(character("c1", "甲"), character("c2", "乙"))
        val video = TemplateGenerator.generate(chars, playerCharacterId = "c2", videoChat = true)
        assertTrue(video.contains("视频通话：你正在与用户进行视频通话。"))
        assertTrue(video.contains("调用 request_camera 工具（无参数）发起画面请求"))
        assertFalse(video.contains("主控角色："))

        val player = TemplateGenerator.generate(chars, playerCharacterId = "c2")
        assertTrue(player.contains("主控角色：乙（由用户扮演，AI 可根据角色设定、背景等补充日常台词和反应）"))
        assertTrue(player.contains("用户消息代表乙已经说出的台词"))
        assertTrue(player.contains("涉及关键行动、重大选择、承诺或立场时"))
        assertTrue(player.contains("涉及乙的旁白应写出乙，不要用“你”指代。"))
        assertTrue(player.contains("主控台词复述：必须把用户台词作为 dialog 首项复述，可以适当补充润色。"))
        assertFalse(player.contains("视频通话："))
    }

    @Test
    fun playerCharacterIgnoredWhenAloneOrUnknown() {
        assertFalse(TemplateGenerator.generate(listOf(character("c1", "甲")), playerCharacterId = "c1").contains("主控角色："))
        assertFalse(
            TemplateGenerator.generate(
                listOf(character("c1", "甲"), character("c2", "乙")),
                playerCharacterId = "ghost",
            ).contains("主控角色："),
        )
    }

    @Test
    fun composeForLlmTrimsAndNeverDuplicatesReminder() {
        val system = TemplateGenerator.generate(listOf(character("c1", "甲")))
        val composed = TemplateGenerator.composeForLlm("", system)
        assertTrue(composed.endsWith(reminder))
        assertEquals(1, Regex(Regex.escape(reminder)).findAll(composed).count())

        assertEquals("sys\n\n雨夜\n\n$reminder", TemplateGenerator.composeForLlm("  雨夜  ", "sys"))
        assertEquals(reminder, TemplateGenerator.composeForLlm("", ""))
        assertEquals(reminder, TemplateGenerator.composeForLlm("   ", "   "))
        assertEquals("s\n\n$reminder", TemplateGenerator.composeForLlm("s", "   "))
    }
}
