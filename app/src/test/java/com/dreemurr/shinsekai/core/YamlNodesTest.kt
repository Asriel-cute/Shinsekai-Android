package com.dreemurr.shinsekai.core

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlMap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlNodesTest {

    @Test
    fun stripBomRemovesLeadingBomOnly() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertArrayEquals("abc".toByteArray(), stripBom(bom + "abc".toByteArray()))
        assertArrayEquals("abc".toByteArray(), stripBom("abc".toByteArray()))
        assertArrayEquals(byteArrayOf(1, 2), stripBom(byteArrayOf(1, 2)))
    }

    @Test
    fun nodeHelpersTolerateQuotedNumbersNullsAndTags() {
        val root = Yaml.default.parseToYamlNode(
            """
            name: 甲
            quoted: "0.8"
            number: 1.5
            nullValue: null
            tagged: !!str 5
            bad: abc
            """.trimIndent(),
        )
        val map = root.unwrap() as YamlMap
        assertEquals("甲", map.str("name"))
        assertEquals(0.8f, map.float("quoted"))
        assertEquals(1.5f, map.float("number"))
        assertNull(map.str("nullValue"))
        assertEquals("5", map.str("tagged"))
        assertNull(map.float("bad"))
        assertNull(map.str("missing"))
        assertNull(map.node("missing"))
    }

    @Test
    fun yamlRootItemsHandlesListWithInvalidEntries() {
        val root = Yaml.default.parseToYamlNode(
            """
            - name: a
            - null
            - just text
            - name: b
            """.trimIndent(),
        )
        val warnings = mutableListOf<String>()
        val parsed = yamlRootItems(root, "角色", warnings) as YamlRoot.Items
        assertEquals(listOf("a", "b"), parsed.items.map { it.str("name") })
        assertEquals(listOf("第 3 个角色条目不是键值结构，已跳过"), warnings)
    }

    @Test
    fun yamlRootItemsAcceptsSingleMapRoot() {
        val root = Yaml.default.parseToYamlNode("name: solo")
        val warnings = mutableListOf<String>()
        val parsed = yamlRootItems(root, "背景", warnings) as YamlRoot.Items
        assertEquals(listOf("solo"), parsed.items.map { it.str("name") })
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun yamlRootItemsClassifiesEmptyAndScalarRoots() {
        val warnings = mutableListOf<String>()
        assertEquals(YamlRoot.Empty, yamlRootItems(Yaml.default.parseToYamlNode("null"), "角色", warnings))
        assertEquals(YamlRoot.NotACollection, yamlRootItems(Yaml.default.parseToYamlNode("just text"), "角色", warnings))
    }
}
