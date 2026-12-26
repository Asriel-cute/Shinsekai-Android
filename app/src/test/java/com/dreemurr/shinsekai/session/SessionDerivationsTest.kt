package com.dreemurr.shinsekai.session

import com.dreemurr.shinsekai.chat.Dialog
import com.dreemurr.shinsekai.chat.DialogJsonParser
import com.dreemurr.shinsekai.chat.Role
import com.dreemurr.shinsekai.chat.TokenEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionDerivationsTest {

    private val derivations = SessionDerivations()

    private fun assistant(content: String, complete: Boolean = true) =
        SessionEntry(role = Role.assistant, content = content, complete = complete)

    @Test
    fun incompleteAndEmptyEntriesAreNotPrepared() {
        assertNull(derivations.prepared(assistant("x", complete = false), false, false))
        assertNull(derivations.prepared(SessionEntry(role = Role.user, content = ""), false, false))
    }

    @Test
    fun userEntryPrependsStatusContextAndCountsTokens() {
        val plain = derivations.prepared(SessionEntry(role = Role.user, content = "你好"), false, false)!!
        assertEquals("你好", plain.text)
        assertEquals(TokenEstimator.entryTokens("你好"), plain.tokens)

        val contextual = derivations.prepared(
            SessionEntry(role = Role.user, content = "你好", statusContext = "[当前状态]\n场景：1"),
            false,
            false,
        )!!
        assertEquals("[当前状态]\n场景：1\n\n你好", contextual.text)
        assertEquals(TokenEstimator.entryTokens(contextual.text), contextual.tokens)
    }

    @Test
    fun systemAndAssistantWithoutMarkersPassThrough() {
        assertEquals("sys", derivations.prepared(SessionEntry(role = Role.system, content = "sys"), false, false)!!.text)
        val raw = DialogJsonParser.encode(listOf(Dialog(name = "A", sprite = "1", speech = "hi")))
        assertEquals(raw, derivations.prepared(assistant(raw), false, false)!!.text)
    }

    @Test
    fun closedStatAndChoiceAreStrippedOthersKept() {
        val content = DialogJsonParser.encode(
            listOf(
                Dialog(name = "A", sprite = "1", speech = "hi"),
                Dialog(name = "STAT", sprite = "-1", speech = "heart|生命|1|10"),
                Dialog(name = "CHOICE", sprite = "-1", speech = "A/B"),
                Dialog(name = "SCENE", sprite = "2", speech = ""),
                Dialog(name = "bgm", sprite = "1", speech = ""),
            ),
        )
        val entry = assistant(content)
        val expectNames: (String) -> List<String> = { text -> DialogJsonParser.parseAll(text).map { it.name } }

        assertEquals(listOf("A", "SCENE", "bgm"), expectNames(derivations.prepared(entry, false, false)!!.text))
        assertEquals(listOf("A", "STAT", "SCENE", "bgm"), expectNames(derivations.prepared(entry, true, false)!!.text))
        assertEquals(listOf("A", "CHOICE", "SCENE", "bgm"), expectNames(derivations.prepared(entry, false, true)!!.text))
        // 开关全开无可剥，保持原文。
        assertEquals(content, derivations.prepared(entry, true, true)!!.text)
    }

    @Test
    fun allDialogsStrippedYieldsNull() {
        val onlyPresentation = DialogJsonParser.encode(
            listOf(Dialog(name = "STAT", sprite = "-1", speech = ""), Dialog(name = "CHOICE", sprite = "-1", speech = "A/B")),
        )
        assertNull(derivations.prepared(assistant(onlyPresentation), false, false))
    }

    @Test
    fun preparedCacheReusedUntilFlagsChange() {
        val entry = assistant(
            DialogJsonParser.encode(
                listOf(Dialog(name = "A", speech = "hi"), Dialog(name = "STAT", sprite = "-1", speech = "heart|生命|1")),
            ),
        )
        val off = derivations.prepared(entry, false, false)!!
        assertSame(off, derivations.prepared(entry, false, false))
        val on = derivations.prepared(entry, true, false)!!
        assertTrue(on.text.length > off.text.length)
        assertEquals(off.text, derivations.prepared(entry, false, false)!!.text)
    }

    @Test
    fun dialogsAreCachedAndEvictable() {
        val entry = assistant(DialogJsonParser.encode(listOf(Dialog(name = "A", speech = "hi"))))
        val cached = derivations.dialogs(entry)
        assertSame(cached, derivations.dialogs(entry))
        derivations.evictAll(listOf(entry))
        val reparsed = derivations.dialogs(entry)
        assertNotSame(cached, reparsed)
        assertEquals(listOf("A"), reparsed.map { it.name })
    }
}
