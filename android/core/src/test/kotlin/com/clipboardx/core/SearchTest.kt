package com.clipboardx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors `search.rs` / `pinyin_index.rs` tests, plus the pipeline used by the Android list. */
class SearchTest {
    private fun cand(
        id: Long,
        preview: String,
        full: String = preview,
        pinyin: String = PinyinIndex.build(full),
        kind: ClipKind = ClipKind.Text,
        subtype: SmartSubtype = SmartSubtype.Plain,
        fav: Boolean = false,
        pin: Long? = null,
        scope: String? = null,
        alias: String = "",
        app: String? = "Editor",
    ) = SearchCandidate(
        ClipSummary(
            id = id, contentHash = "h$id", kind = kind, subtype = subtype, previewText = preview,
            alias = alias, sourceAppName = app, isFavorite = fav, pinOrder = pin,
            pinScope = if (pin != null) scope ?: "all" else null, byteSize = full.length.toLong(),
            createdAtMs = id, updatedAtMs = id,
        ),
        full, pinyin,
    )

    @Test
    fun parsesTypeAppAndRegexQueries() {
        val q1 = Search.parseQuery("type:image app:browser banner")
        assertEquals(FilterTab.Image, q1.typeFilter)
        assertEquals("browser", q1.appFilter)
        assertEquals("banner", q1.freeText)

        val q2 = Search.parseQuery("/^#[0-9a-fA-F]{6}$/")
        assertEquals("^#[0-9a-fA-F]{6}$", q2.regexPattern)
        assertTrue(q2.freeText.isEmpty())

        for (alias in listOf("type:favorites", "type:favorite", "type:fav", "type:star", "type:starred")) {
            val q = Search.parseQuery(alias)
            assertEquals(FilterTab.Favorites, q.typeFilter)
            assertTrue(q.hasFilters())
        }
        assertFalse(Search.parseQuery("   ").hasFilters())
        assertEquals("type:unknown x", Search.parseQuery("type:unknown x").freeText)
        assertEquals(FilterTab.Accounts, Search.parseQuery("type:vault").typeFilter)
        assertEquals("app:", Search.parseQuery("app:").freeText)
    }

    @Test
    fun retainsPinyinMatchesAndDeepFullTextMatchesBeyond240Chars() {
        val cPinyin = cand(1, "跨平台离线剪贴板", pinyin = "kptlxjtb kuapingtailixianjiantieban")
        val longPrefix = "a".repeat(320)
        val fullLong = "$longPrefix NEEDLE_DEEP_TOKEN_42 trailing context"
        val cDeep = cand(2, longPrefix.substring(0, 240), fullLong, "")
        val cNoise = cand(3, "completely unrelated line", pinyin = "")

        val resPy = Search.filterAndRank(listOf(cPinyin, cNoise), Search.parseQuery("jtb"))
        assertEquals(listOf(1L), resPy.map { it.id })

        val resDeep = Search.filterAndRank(listOf(cDeep, cNoise), Search.parseQuery("needle_deep_token_42"))
        assertEquals(listOf(2L), resDeep.map { it.id })
        assertTrue(resDeep[0].matchSnippet!!.contains("NEEDLE_DEEP_TOKEN_42"))

        val resRe = Search.filterAndRank(listOf(cDeep), Search.parseQuery("/DEEP_TOKEN_\\d+/"))
        assertEquals(1, resRe.size)
    }

    @Test
    fun highlightRangesMergeAndCoverEveryToken() {
        val text = "中文 Rust 剪贴板 RUST 测试"
        val ranges = Search.highlightRanges(text, "rust 剪贴")
        assertEquals(3, ranges.size)
        assertEquals("Rust", text.substring(ranges[0].first, ranges[0].last + 1))
        assertEquals("剪贴", text.substring(ranges[1].first, ranges[1].last + 1))
        assertEquals("RUST", text.substring(ranges[2].first, ranges[2].last + 1))
        assertEquals(listOf(0..4), Search.highlightRanges("abcde", "abc cde"))
        assertEquals(listOf(1..3), Search.highlightRanges("x123y", "/\\d+/"))
        assertTrue(Search.highlightRanges("abc", "/(/").isEmpty())
    }

    @Test
    fun pinyinIndexMatchesDesktopFormat() {
        val idx = PinyinIndex.build("剪贴板截图")
        assertTrue(idx, idx.contains("jtbjt"))
        assertTrue(idx, idx.contains("jiantiebanjietu"))
        assertEquals("kptlxjtb kuapingtailixianjiantieban", PinyinIndex.build("跨平台离线剪贴板"))
        assertEquals("", PinyinIndex.build("cargo clippy --workspace"))
        assertEquals("zw zhongwen", PinyinIndex.build("abc 中文 123"))
    }

    @Test
    fun fuzzyOnlyHitsNeedAStrongScore() {
        val good = cand(1, "ClipboardManager settings", pinyin = "")
        val noise = cand(2, "c l i p scattered letters m g r", pinyin = "")
        // "clpmgr" is not a substring of either, so only the fuzzy path can keep them.
        val res = Search.filterAndRank(listOf(good, noise), Search.parseQuery("clpbrd"))
        assertEquals(listOf(1L), res.map { it.id })
        assertNull(FuzzyMatcher.score("xyz", "abc"))
        assertNotNull(FuzzyMatcher.score("abc", "a_b_c"))
        val consecutive = FuzzyMatcher.score("clip", "clipboard")!!
        val scattered = FuzzyMatcher.score("clip", "c-l-i-p")!!
        assertTrue("$consecutive vs $scattered", consecutive >= 4 * 16)
        assertTrue(FuzzyMatcher.score("cafe", "Café au lait")!! > 0)
    }

    @Test
    fun aliasBeatsPreviewAndPinsComeFirst() {
        val a = cand(1, "token in preview")
        val b = cand(2, "other", alias = "token alias")
        val c = cand(3, "token pinned", pin = 1)
        val res = Search.filterAndRank(listOf(a, b, c), Search.parseQuery("token"))
        assertEquals(listOf(3L, 2L, 1L), res.map { it.id })
    }

    @Test
    fun appAndTypeFilters() {
        val a = cand(1, "#ff0000", subtype = SmartSubtype.Color, app = "Figma")
        val b = cand(2, "{\"a\":1}", subtype = SmartSubtype.Json, app = "Chrome")
        val c = cand(3, "img", kind = ClipKind.Image, app = "Chrome")
        assertEquals(listOf(2L, 3L), Search.query(listOf(a, b, c), FilterTab.All, "app:chrome").map { it.id }.sorted())
        assertEquals(listOf(2L), Search.query(listOf(a, b, c), FilterTab.All, "type:code").map { it.id })
        assertEquals(listOf(1L), Search.query(listOf(a, b, c), FilterTab.Color, "").map { it.id })
        assertTrue(Search.query(listOf(a, b, c), FilterTab.All, "type:accounts").isEmpty())
    }

    @Test
    fun pinsAreScopedToTheirTab() {
        val textPin = cand(1, "pinned in text tab", pin = 1, scope = "text")
        val allPin = cand(2, "pinned in all tab", pin = 2, scope = "all")
        val recent = cand(9, "newest")
        val inAll = Search.query(listOf(textPin, allPin, recent), FilterTab.All, "")
        assertEquals(listOf(2L, 9L, 1L), inAll.map { it.id })
        assertNull(inAll.first { it.id == 1L }.pinOrder)
        val inText = Search.query(listOf(textPin, allPin, recent), FilterTab.Text, "")
        assertEquals(1L, inText.first().id)
    }

    @Test
    fun shortQueriesFallBackToFuzzyOnlyWhenNothingMatchesDirectly() {
        val target = cand(1, "ClipboardManager", pinyin = "")
        val other = cand(2, "unrelated", pinyin = "")
        // no substring hit -> desktop falls back to the fuzzy pass over the whole tab
        assertEquals(listOf(1L), Search.query(listOf(target, other), FilterTab.All, "clpbrd").map { it.id })
        // a substring hit exists -> fuzzy-only rows are not considered
        val direct = cand(3, "clpbrd literally", pinyin = "")
        assertEquals(listOf(3L), Search.query(listOf(target, other, direct), FilterTab.All, "clpbrd").map { it.id })
    }

    @Test
    fun invalidRegexReturnsNothing() {
        assertTrue(Search.query(listOf(cand(1, "abc")), FilterTab.All, "/[/").isEmpty())
    }

    @Test
    fun snippetWindow() {
        val text = "x".repeat(50) + "HIT" + "y".repeat(50)
        val s = Search.snippet(text, 50, 53)
        assertEquals("…" + "x".repeat(24) + "HIT" + "y".repeat(36) + "…", s)
    }
}
