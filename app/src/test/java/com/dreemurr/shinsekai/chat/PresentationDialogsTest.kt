package com.dreemurr.shinsekai.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentationDialogsTest {

    @Test
    fun presentationKindMatchesReservedNames() {
        assertEquals(PresentationKind.Scene, presentationKind("SCENE"))
        assertEquals(PresentationKind.Scene, presentationKind(" SCENE "))
        assertEquals(PresentationKind.Bgm, presentationKind("bgm"))
        assertEquals(PresentationKind.Bgm, presentationKind(" BgM "))
        assertEquals(PresentationKind.Stat, presentationKind("STAT"))
        assertEquals(PresentationKind.Choice, presentationKind("CHOICE"))
    }

    @Test
    fun presentationKindIsCaseSensitiveExceptBgm() {
        assertNull(presentationKind("scene"))
        assertNull(presentationKind("stat"))
        assertNull(presentationKind("choice"))
        assertNull(presentationKind("旁白"))
        assertNull(presentationKind(""))
    }

    @Test
    fun hasContentTreatsPresentationAsValid() {
        assertFalse(Dialog(name = "", speech = "").hasContent())
        assertFalse(Dialog(name = "  ", speech = " \n").hasContent())
        assertTrue(Dialog(name = "STAT", speech = "").hasContent())
        assertTrue(Dialog(name = "bgm", speech = "").hasContent())
        assertTrue(Dialog(name = "旁白", speech = "").hasContent())
        assertTrue(Dialog(name = "", speech = "嗯").hasContent())
    }

    @Test
    fun choiceOptionsSplitsHalfWidthFullWidthAndNewlines() {
        assertEquals(listOf("A", "B", "C"), choiceOptions("A/B/C"))
        assertEquals(listOf("A", "B", "C", "D"), choiceOptions(" A ／ B\nC /  /D "))
        assertEquals(emptyList<String>(), choiceOptions(""))
        assertEquals(emptyList<String>(), choiceOptions(" / \n "))
    }
}
