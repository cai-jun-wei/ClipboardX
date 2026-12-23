package com.clipboardx.sync.ui

import com.clipboardx.core.ClipKind
import com.clipboardx.core.ClipSummary
import com.clipboardx.core.SmartSubtype
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class SyntaxTest {
    @Test
    fun jsonKeysStringsNumbersAndKeywords() {
        val s = """{ "code": 200, "msg": "剪贴板", "ok": true }"""
        val t = tokenizeSyntax(s, isJson = true)
        val kinds = t.map { s.substring(it.first, it.second) to it.third }
        assertTrue("\"code\"" to SyntaxToken.Purple in kinds)
        assertTrue("200" to SyntaxToken.Amber in kinds)
        assertTrue("\"剪贴板\"" to SyntaxToken.Green in kinds)
        assertTrue("true" to SyntaxToken.Purple in kinds)
        var prev = 0
        for ((a, b, _) in t) { assertTrue(a >= prev && b > a && b <= s.length); prev = b }
    }

    @Test
    fun codeCommentsAndSingleQuotes() {
        val s = "let a = 'x' // note"
        val t = tokenizeSyntax(s, isJson = false).map { s.substring(it.first, it.second) to it.third }
        assertTrue("let" to SyntaxToken.Purple in t)
        assertTrue("'x'" to SyntaxToken.Green in t)
        assertTrue("// note" to SyntaxToken.Muted in t)
        // JSON mode does not treat // or ' specially.
        assertFalse(tokenizeSyntax(s, isJson = true).any { it.third == SyntaxToken.Muted })
    }

    @Test
    fun unterminatedStringStopsAtEnd() {
        val s = "\"abc"
        assertEquals(listOf(Triple(0, 4, SyntaxToken.Green)), tokenizeSyntax(s, true))
    }

    @Test
    fun clipTimeIsMonthDayHourMinute() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+08:00"))
        assertEquals("11/15 06:13", formatClipTime(1_700_000_000_000, cal))
        val ny = Calendar.getInstance(TimeZone.getTimeZone("GMT-05:00"))
        assertEquals("11/14 17:13", formatClipTime(1_700_000_000_000, ny))
    }

    @Test
    fun jsonFoldBlocksAndFolding() {
        val lines = """
            {
              "code": 200,
              "account": {
                "id": 1,
                "tags": [
                  "a",
                  "b"
                ]
              },
              "empty": {}
            }
        """.trimIndent().lines()
        val blocks = jsonFoldBlocks(lines)
        assertEquals(setOf(0, 2, 4), blocks.keys)
        assertEquals(FoldBlock(2, 8, true, 2), blocks[2])
        assertEquals(FoldBlock(4, 7, false, 2), blocks[4])
        assertEquals(3, blocks[0]!!.children)

        val shown = visibleFoldLines(lines, blocks, setOf(2))
        val folded = shown.first { it.folded }
        assertEquals(3, folded.number)
        assertEquals("  \"account\": {…},", folded.text)
        assertEquals(lines.size - 6, shown.size)
        assertEquals(10, shown[shown.size - 2].number) // numbering keeps the original lines
    }

    @Test
    fun contextMenuMatchesDesktopOrder() {
        val json = ClipSummary(1, "h", ClipKind.Text, SmartSubtype.Json, previewText = "{}")
        val a = rowMenuActions(json, compact = false, paired = false)
        assertEquals(RowMenuAction.Detail, a.first())
        assertEquals(RowMenuAction.Copy, a[1])
        assertEquals(RowMenuAction.CopyAndReturn, a[2])
        assertTrue(RowMenuAction.CopyPlain in a)
        assertTrue(RowMenuAction.EditContent in a)
        assertFalse(RowMenuAction.Send in a)
        assertEquals(RowMenuAction.Delete, a.last())

        val pinnedImage = ClipSummary(2, "i", ClipKind.Image, SmartSubtype.Plain, previewText = "", ocrText = "hi", pinOrder = 0, isFavorite = true)
        val b = rowMenuActions(pinnedImage, compact = true, paired = true)
        assertFalse(RowMenuAction.CopyAndReturn in b)
        assertEquals(RowMenuAction.Copy, b.first())
        assertTrue(RowMenuAction.CopyOcr in b)
        assertTrue(b.containsAll(listOf(RowMenuAction.Unpin, RowMenuAction.PinUp, RowMenuAction.PinDown, RowMenuAction.PinTop)))
        assertTrue(RowMenuAction.Unfavorite in b)
        assertFalse(RowMenuAction.EditContent in b)
        assertTrue(RowMenuAction.Send in b)
        assertTrue(RowMenuAction.SaveImage in b)
        assertFalse(RowMenuAction.SaveImage in a)
    }
}
