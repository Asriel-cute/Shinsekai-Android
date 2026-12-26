package com.dreemurr.shinsekai.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatPayloadTest {

    @Test
    fun parsesStandardLines() {
        val stats = StatPayload.parse("heart|生命|72|100\nzap|精力|30|100")
        assertEquals(
            listOf(
                StatItem(icon = "heart", label = "生命", value = 72.0, max = 100.0),
                StatItem(icon = "zap", label = "精力", value = 30.0, max = 100.0),
            ),
            stats,
        )
        assertEquals("72", stats[0].valueText)
        assertEquals("100", stats[0].maxText)
    }

    @Test
    fun maxIsOptionalAndSlashFormAccepted() {
        val stats = StatPayload.parse("coins|金币|50\ngauge|进度|3/10")
        assertEquals(StatItem(icon = "coins", label = "金币", value = 50.0, max = null), stats[0])
        assertNull(stats[0].maxText)
        assertEquals(StatItem(icon = "gauge", label = "进度", value = 3.0, max = 10.0), stats[1])
    }

    @Test
    fun decimalValueTextKeepsDecimalPart() {
        assertEquals("3.5", StatItem(icon = "gauge", label = "x", value = 3.5).valueText)
        assertEquals("72", StatItem(icon = "gauge", label = "x", value = 72.0).valueText)
    }

    @Test
    fun toleratesHtmlBreaksBlocksTagsAndEscapedNewlines() {
        assertEquals(2, StatPayload.parse("heart|生命|72|100<br>zap|精力|30|100").size)
        assertEquals(2, StatPayload.parse("heart|生命|72|100<BR/>zap|精力|30").size)
        assertEquals(2, StatPayload.parse("heart|生命|72</div><span>|</span>100\nzap|精力|30").size)
        assertEquals(2, StatPayload.parse("heart|生命|72|100\\nzap|精力|30").size)
    }

    @Test
    fun unescapesEntitiesAfterStrippingTags() {
        val stats = StatPayload.parse("heart|生命&amp;体力|72")
        assertEquals("生命&体力", stats.single().label)
    }

    @Test
    fun iconAliasesKnownNamesAndLabelHints() {
        assertEquals("heart", StatPayload.parse("hp|生命|1").single().icon)
        assertEquals("heart", StatPayload.parse("HP|生命|1").single().icon)
        assertEquals("coins", StatPayload.parse("gold|金币|1").single().icon)
        assertEquals("star", StatPayload.parse("level|x|1").single().icon)
        assertEquals("zap", StatPayload.parse("unknown|能量|1").single().icon)
        assertEquals("heart", StatPayload.parse("unknown|生命|1").single().icon)
        assertEquals("gauge", StatPayload.parse("unknown|随机|1").single().icon)
    }

    @Test
    fun skipsInvalidLinesAndTruncatesLabel() {
        val longLabel = "长".repeat(60)
        val stats = StatPayload.parse("heart|$longLabel|1\nheart||1\nheart|生命|abc\nheart|精力|NaN\nheart|体力|1,,,000")
        assertEquals(2, stats.size)
        assertEquals(48, stats[0].label.length)
        assertEquals(1000.0, stats[1].value, 0.0)
    }

    @Test
    fun nonPositiveMaxIsDropped() {
        val stats = StatPayload.parse("heart|生命|10|0\nzap|精力|10|-5")
        assertNull(stats[0].max)
        assertNull(stats[1].max)
    }

    @Test
    fun limitsToEightItems() {
        val lines = (1..10).joinToString("\n") { "heart|属性$it|$it" }
        assertEquals(8, StatPayload.parse(lines).size)
    }

    @Test
    fun emptySpeechYieldsEmptyList() {
        assertTrue(StatPayload.parse("").isEmpty())
        assertTrue(StatPayload.parse("<br>  <div></div>").isEmpty())
    }
}
