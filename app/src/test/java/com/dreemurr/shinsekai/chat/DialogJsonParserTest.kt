package com.dreemurr.shinsekai.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogJsonParserTest {

    private val expected = listOf(
        Dialog(name = "旁白", sprite = "-1", speech = "夜色渐深[远处传来钟声]{一下}", translate = ""),
        Dialog(name = "艾琳", sprite = "01", speech = "你来了？", translate = "You came?"),
        Dialog(name = "艾琳", sprite = "2", speech = "她说：\"别回头\"，然后笑了", translate = ""),
    )

    private val sample = "前缀说明{\"dialog\":[{\"name\":\"旁白\",\"sprite\":\"-1\",\"speech\":\"夜色渐深[远处传来钟声]{一下}\"}," +
        "{\"name\":\"艾琳\",\"sprite\":\"01\",\"speech\":\"你来了？\",\"translate\":\"You came?\"}," +
        "{\"name\":\"艾琳\",\"sprite\":\"2\",\"speech\":\"她说：\\\"别回头\\\"，然后笑了\"}]}"

    @Test
    fun parsesCompleteResponse() {
        assertEquals(expected, DialogJsonParser.parseAll(sample))
    }

    @Test
    fun incrementalParsingMatchesWholeAtEverySplit() {
        for (split in 1 until sample.length) {
            val parser = DialogJsonParser()
            val out = parser.append(sample.substring(0, split)) + parser.append(sample.substring(split))
            assertEquals("split=$split", expected, out)
        }
    }

    @Test
    fun singleCharacterChunksMatchWhole() {
        val parser = DialogJsonParser()
        val out = sample.indices.flatMap { parser.append(sample[it].toString()) }
        assertEquals(expected, out)
    }

    @Test
    fun tolerantToMissingNullAndQuotedNumbers() {
        val text = """{"dialog":[{"name":null,"sprite":null,"speech":null},{"speech":"只有台词","sprite":3,"name":"甲"},{"name":"乙","speech":"尾逗号","translate":"t",}]}"""
        val out = DialogJsonParser.parseAll(text)
        assertEquals(
            listOf(
                Dialog(name = "", sprite = "-1", speech = "", translate = ""),
                Dialog(name = "甲", sprite = "3", speech = "只有台词", translate = ""),
                Dialog(name = "乙", sprite = "-1", speech = "尾逗号", translate = "t"),
            ),
            out,
        )
    }

    @Test
    fun extraClosingBraceKeepsFollowingObjects() {
        val text = """[{"name":"A","speech":"one"}}{"name":"B","speech":"two"}]"""
        assertEquals(listOf("one", "two"), DialogJsonParser.parseAll(text).map { it.speech })
    }

    @Test
    fun malformedObjectSkippedAndLaterObjectsKept() {
        val text = """[{"name":"A", broken},{"name":"B","speech":"ok"}]"""
        assertEquals(listOf("ok"), DialogJsonParser.parseAll(text).map { it.speech })
    }

    @Test
    fun nestedUnknownObjectInsideDialogIsIgnored() {
        val text = """[{"name":"A","speech":"hi","meta":{"x":[1,2]}}]"""
        assertEquals(listOf(Dialog(name = "A", speech = "hi")), DialogJsonParser.parseAll(text))
    }

    @Test
    fun arrayCloseThenAppendStartsNewScan() {
        val parser = DialogJsonParser()
        assertEquals(listOf("one"), parser.append("""{"dialog":[{"name":"A","speech":"one"}]}""").map { it.speech })
        assertEquals(listOf("two"), parser.append("""{"dialog":[{"name":"B","speech":"two"}]}""").map { it.speech })
    }

    @Test
    fun plainProseWithoutArrayYieldsNothing() {
        assertTrue(DialogJsonParser.parseAll("抱歉，我无法按格式回复。").isEmpty())
        assertTrue(DialogJsonParser.parseAll("").isEmpty())
    }

    @Test
    fun bracketInLeadingProseLocksCurrentBehavior() {
        // 现状：以首个 [ 定位数组，前缀散文含 [ 时本轮解析为空，由调用方按格式异常处理。
        assertTrue(DialogJsonParser.parseAll("""[提示] {"dialog":[{"name":"A","speech":"hi"}]}""").isEmpty())
    }

    @Test
    fun encodeWritesDefaultsAndRoundTrips() {
        val encoded = DialogJsonParser.encode(listOf(Dialog(name = "A", speech = "hi")))
        assertEquals("""{"dialog":[{"name":"A","sprite":"-1","speech":"hi","translate":""}]}""", encoded)
        assertEquals(listOf(Dialog(name = "A", speech = "hi")), DialogJsonParser.parseAll(encoded))
        assertEquals("""{"dialog":[]}""", DialogJsonParser.encode(emptyList()))
    }

    @Test
    fun encodeRoundTripsParsedDialogs() {
        assertEquals(expected, DialogJsonParser.parseAll(DialogJsonParser.encode(expected)))
    }
}
