package com.dreemurr.shinsekai.character

import com.dreemurr.shinsekai.core.ImportError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterYamlParserTest {

    private fun parse(yaml: String) = CharacterYamlParser.parse(yaml.toByteArray(Charsets.UTF_8))

    private fun assertParseError(error: ImportError, yaml: String) {
        assertEquals(error, assertThrows(CharacterPackageException::class.java) { parse(yaml) }.error)
    }

    @Test
    fun parsesFullCharacterWithMapAndScalarSprites() {
        val (characters, warnings) = parse(
            """
            - name: 艾琳
              color: "#ff88aa"
              sprite_prefix: elin
              character_setting: 温柔的女仆
              emotion_tags: 平静、微笑
              sprite_scale: "1.25"
              speech_speed: 1.5
              speech_volume: 0.6
              sprites:
                - path: data/characters\elin\1.png
                  voice_path: speech/1.mp3
                  voice_text: " 哦？ "
                  voice_type: Preset
                - path: 2.png
                  voice_path: 2.mp3
                  voice_text: ""
                  voice_type: weird
                - path: 3.png
                  voice_path: 3.mp3
                - 4.png
                - path: ../../
            """.trimIndent(),
        )
        assertTrue(warnings.isEmpty())
        assertEquals(1, characters.size)
        val c = characters.single()
        assertEquals("艾琳", c.name)
        assertEquals("#ff88aa", c.color)
        assertEquals("elin", c.spritePrefix)
        assertEquals("温柔的女仆", c.characterSetting)
        assertEquals("平静、微笑", c.emotionTags)
        assertEquals(1.25f, c.spriteScale)
        assertEquals(1.5f, c.speechSpeed)
        assertEquals(0.6f, c.speechVolume)

        assertEquals(5, c.sprites.size)
        assertEquals(RawSprite("1.png", "1.mp3", "哦？", "preset"), c.sprites[0])
        assertEquals(RawSprite("2.png", "2.mp3", null, "fallback"), c.sprites[1])
        assertEquals(RawSprite("3.png", "3.mp3", null, "fallback"), c.sprites[2])
        assertEquals(RawSprite("4.png", null, null, null), c.sprites[3])
        assertEquals(RawSprite(null, null, null, null), c.sprites[4])
    }

    @Test
    fun appliesDefaultsForMissingFields() {
        val (characters, warnings) = parse("- name: \"  甲  \"")
        assertTrue(warnings.isEmpty())
        val c = characters.single()
        assertEquals("甲", c.name)
        assertEquals("", c.color)
        assertEquals("", c.spritePrefix)
        assertEquals("", c.characterSetting)
        assertEquals("", c.emotionTags)
        assertEquals(1f, c.spriteScale)
        assertEquals(1f, c.speechSpeed)
        assertEquals(1f, c.speechVolume)
        assertTrue(c.sprites.isEmpty())
    }

    @Test
    fun acceptsSingleMapRoot() {
        val (characters, _) = parse("name: 独行者\nsprites:\n  - a.png")
        assertEquals("独行者", characters.single().name)
        assertEquals("a.png", characters.single().sprites.single().imageFileName)
    }

    @Test
    fun voiceTypeInferredFromVoiceTextWhenExplicitTypeMissing() {
        val (characters, _) = parse(
            """
            - name: 甲
              sprites:
                - path: 1.png
                  voice_path: 1.mp3
                  voice_text: 台词
                - path: 2.png
                  voice_path: 2.mp3
                  voice_type: Reference
                - path: 3.png
                  voice_path: 3.mp3
            """.trimIndent(),
        )
        val sprites = characters.single().sprites
        assertEquals("reference", sprites[0].voiceType)
        assertEquals("reference", sprites[1].voiceType)
        assertEquals("fallback", sprites[2].voiceType)
    }

    @Test
    fun skipsEntriesWithoutNameWithWarning() {
        val (characters, warnings) = parse("- color: red\n- name: 乙")
        assertEquals(listOf("乙"), characters.map { it.name })
        assertEquals(listOf("跳过一个缺少 name 的角色条目"), warnings)
    }

    @Test
    fun stripsBom() {
        val (characters, _) = parse("\uFEFF- name: 甲")
        assertEquals("甲", characters.single().name)
    }

    @Test
    fun reportsEmptyAndMalformedPackages() {
        assertParseError(ImportError.EmptyPackage, "- color: red")
        assertParseError(ImportError.EmptyPackage, "null")
        assertParseError(ImportError.MalformedYaml, "just text")
        assertParseError(ImportError.MalformedYaml, "- name: [unclosed")
    }

    @Test
    fun packagePathBasenameKeepsOnlyValidFinalSegment() {
        assertEquals("1.png", packagePathBasename("data\\characters\\elin\\1.png"))
        assertEquals("1.png", packagePathBasename("  a/b/1.png  "))
        assertEquals("plain.png", packagePathBasename("plain.png"))
        assertNull(packagePathBasename(""))
        assertNull(packagePathBasename("   "))
        assertNull(packagePathBasename("a/."))
        assertNull(packagePathBasename("a/.."))
        assertNull(packagePathBasename("a/"))
        assertNull(packagePathBasename("a/b\u0000.png"))
    }
}
