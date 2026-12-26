package com.dreemurr.shinsekai.background

import com.dreemurr.shinsekai.core.ImportError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundYamlParserTest {

    private fun parse(yaml: String) = BackgroundYamlParser.parse(yaml.toByteArray(Charsets.UTF_8))

    private fun assertParseError(error: ImportError, yaml: String) {
        assertEquals(error, assertThrows(BackgroundPackageException::class.java) { parse(yaml) }.error)
    }

    @Test
    fun parsesFullBackgroundWithMapAndScalarEntries() {
        val (backgrounds, warnings) = parse(
            """
            - name: 森林
              sprite_prefix: forest
              bg_tags: |-
                1. 清晨森林
                2. 黄昏森林
              bgm_tags: |-
                1. 林间微风
              sprites:
                - path: data/backgrounds\forest\1.png
                - 2.png
              bgm_list:
                - path: forest/1.mp3
                - 2.mp3
            """.trimIndent(),
        )
        assertTrue(warnings.isEmpty())
        val b = backgrounds.single()
        assertEquals("森林", b.name)
        assertEquals("forest", b.spritePrefix)
        assertEquals(listOf("1.png", "2.png"), b.sprites)
        assertEquals(listOf("1.mp3", "2.mp3"), b.bgm)
        assertEquals("1. 清晨森林\n2. 黄昏森林", b.bgTags)
        assertEquals("1. 林间微风", b.bgmTags)
    }

    @Test
    fun appliesDefaultsForMissingFields() {
        val (backgrounds, warnings) = parse("- name: \"  城镇  \"")
        assertTrue(warnings.isEmpty())
        val b = backgrounds.single()
        assertEquals("城镇", b.name)
        assertEquals("", b.spritePrefix)
        assertEquals(emptyList<String?>(), b.sprites)
        assertEquals(emptyList<String?>(), b.bgm)
        assertEquals("", b.bgTags)
        assertEquals("", b.bgmTags)
    }

    @Test
    fun acceptsSingleMapRoot() {
        val (backgrounds, _) = parse("name: 独景\nsprites:\n  - a.png")
        assertEquals("独景", backgrounds.single().name)
        assertEquals(listOf<String?>("a.png"), backgrounds.single().sprites)
    }

    @Test
    fun emptyOrInvalidPathEntriesKeepNullPlaceholders() {
        val (backgrounds, warnings) = parse(
            """
            - name: 空位
              sprites:
                - path: a.png
                - ""
                - null
                - label: 非路径映射
                - path: c.png
              bgm_list:
                - path: a.mp3
                - null
                - path: c.mp3
            """.trimIndent(),
        )
        assertTrue(warnings.isEmpty())
        val b = backgrounds.single()
        assertEquals(listOf("a.png", null, null, null, "c.png"), b.sprites)
        assertEquals(listOf("a.mp3", null, "c.mp3"), b.bgm)
    }

    @Test
    fun skipsEntriesWithoutNameWithWarning() {
        val (backgrounds, warnings) = parse("- bg_tags: x\n- name: 乙")
        assertEquals(listOf("乙"), backgrounds.map { it.name })
        assertEquals(listOf("跳过一个缺少 name 的背景条目"), warnings)
    }

    @Test
    fun stripsBom() {
        val (backgrounds, _) = parse("\uFEFF- name: 甲")
        assertEquals("甲", backgrounds.single().name)
    }

    @Test
    fun reportsEmptyAndMalformedPackages() {
        assertParseError(ImportError.EmptyPackage, "- bg_tags: x")
        assertParseError(ImportError.EmptyPackage, "null")
        assertParseError(ImportError.MalformedYaml, "just text")
        assertParseError(ImportError.MalformedYaml, "- name: [unclosed")
    }
}
