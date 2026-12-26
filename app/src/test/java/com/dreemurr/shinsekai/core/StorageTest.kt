package com.dreemurr.shinsekai.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun cleanFileNameReplacesIllegalCharsAndTrims() {
        assertEquals("a_b_c_d_e_f_g_h_i_j_.jpg", cleanFileName("a<b>c:d\"e/f\\g|h?i*j\u0001.jpg"))
        assertEquals("hidden", cleanFileName(" .hidden "))
        assertEquals("asset", cleanFileName(""))
        assertEquals("asset", cleanFileName("..."))
        assertEquals("fallback", cleanFileName(" .. ", fallback = "fallback"))
    }

    @Test
    fun cleanFileNameTruncatesLongNamesKeepingExtension() {
        val long = "a".repeat(130) + ".png"
        val cleaned = cleanFileName(long)
        assertEquals(120, cleaned.length)
        assertTrue(cleaned.endsWith(".png"))
        assertEquals("a".repeat(116) + ".png", cleaned)

        val noExt = cleanFileName("b".repeat(130))
        assertEquals(120, noExt.length)

        val exact = "c".repeat(120)
        assertEquals(exact, cleanFileName(exact))
    }

    @Test
    fun uniqueAssetNameAddsIncrementingSuffix() {
        val used = mutableSetOf<String>()
        assertEquals("a.png", uniqueAssetName("a.png", used))
        used += "a.png"
        assertEquals("a-1.png", uniqueAssetName("a.png", used))
        used += "a-1.png"
        assertEquals("a-2.png", uniqueAssetName("a.png", used))
        assertEquals("file-1", uniqueAssetName("file", mutableSetOf("file")))
        assertEquals("a.b-1.png", uniqueAssetName("a.b.png", mutableSetOf("a.b.png")))
    }

    @Test
    fun writeTextAtomicOverwritesAndLeavesNoTempFile() {
        val target = File(tmp.root, "nested/dir/file.json")
        writeTextAtomic(target, "first")
        assertEquals("first", target.readText())
        writeTextAtomic(target, "second")
        assertEquals("second", target.readText())
        assertFalse(File(target.parentFile, "file.json.tmp").exists())
        assertEquals(listOf("file.json"), File(tmp.root, "nested/dir").list()!!.toList())
    }
}
