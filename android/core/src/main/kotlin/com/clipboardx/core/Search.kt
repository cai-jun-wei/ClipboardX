package com.clipboardx.core

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** Structured query parsed from the search bar (desktop `ParsedQuery`). */
data class ParsedQuery(
    val typeFilter: FilterTab? = null,
    val appFilter: String? = null,
    val regexPattern: String? = null,
    val freeText: String = "",
) {
    fun hasFilters(): Boolean = typeFilter != null || appFilter != null || regexPattern != null || freeText.isNotEmpty()
}

/**
 * Port of `crates/clipboardx-core/src/search.rs` (+ the candidate selection done by
 * `ClipboardService::query_summaries` and `HistoryStore::query_search_candidates`).
 *
 * Syntax: free text (all tokens must hit alias / text / pinyin / OCR / source app, with a
 * fuzzy fallback), `type:image|code|color|files|text|fav|account`, `app:<name>` and
 * `/regex/` (searches the full text).
 */
object Search {
    private val WS = Regex("\\s+")

    fun parseQuery(raw: String): ParsedQuery {
        val trimmed = raw.trim()
        if (trimmed.length >= 2 && trimmed.startsWith("/") && trimmed.endsWith("/")) {
            return ParsedQuery(regexPattern = trimmed.substring(1, trimmed.length - 1))
        }
        var typeFilter: FilterTab? = null
        var appFilter: String? = null
        val free = mutableListOf<String>()
        for (token in trimmed.split(WS).filter { it.isNotEmpty() }) {
            if (token.startsWith("type:")) {
                val tab = when (Inspector.asciiLower(token.removePrefix("type:"))) {
                    "text" -> FilterTab.Text
                    "image", "img" -> FilterTab.Image
                    "code", "json", "jwt" -> FilterTab.Code
                    "color", "hex" -> FilterTab.Color
                    "files", "file", "dir" -> FilterTab.Files
                    "favorites", "favorite", "fav", "star", "starred" -> FilterTab.Favorites
                    "account", "accounts", "vault" -> FilterTab.Accounts
                    else -> null
                }
                if (tab != null) typeFilter = tab else free.add(token)
            } else if (token.startsWith("app:") && token.length > 4) {
                appFilter = token.removePrefix("app:").lowercase()
            } else {
                free.add(token)
            }
        }
        return ParsedQuery(typeFilter, appFilter, null, free.joinToString(" "))
    }

    /** The tab whose rows and pin scope a query lists (desktop `effective_tab`). */
    fun effectiveTab(tab: FilterTab, parsed: ParsedQuery): FilterTab =
        if (tab == FilterTab.All) parsed.typeFilter ?: FilterTab.All else tab

    /**
     * Full pipeline used by the history list: [rows] are every candidate of the tab (any order).
     * Rows are scoped to [tab]'s pins, prefiltered like the desktop's SQL LIKE/FTS pass (with its
     * fuzzy fallback for short queries that hit nothing), then ranked.
     */
    fun query(rows: List<SearchCandidate>, tab: FilterTab, raw: String, limit: Int = Int.MAX_VALUE): List<ClipSummary> {
        val parsed = parseQuery(raw)
        val eff = effectiveTab(tab, parsed)
        if (eff == FilterTab.Accounts) return emptyList()
        val scoped = rows
            .filter { matchesFilterTab(it.summary, eff) }
            .map { it.copy(summary = it.summary.copy(pinOrder = it.summary.pinOrderIn(eff))) }
            .sortedWith(displayOrder)
        val broad = parsed.regexPattern != null || parsed.appFilter != null
        val candidates = if (broad || parsed.freeText.isEmpty()) {
            scoped
        } else {
            val tokens = parsed.freeText.split(WS).filter { it.isNotEmpty() }.take(8)
            val primary = scoped.filter { c -> tokens.all { likeHit(c, it) } }
            if (primary.isNotEmpty() || parsed.freeText.trim().length > 24) primary else scoped
        }
        return filterAndRank(candidates, parsed).take(limit)
    }

    /** Pins first (ascending order), then most recently used. */
    val displayOrder: Comparator<SearchCandidate> = Comparator { a, b ->
        val pa = a.summary.pinOrder
        val pb = b.summary.pinOrder
        when {
            pa != null && pb != null -> pa.compareTo(pb)
            pa != null -> -1
            pb != null -> 1
            else -> b.summary.updatedAtMs.compareTo(a.summary.updatedAtMs)
        }
    }

    /** SQLite `LIKE '%tok%'` (ASCII case-insensitive) over the same columns as the desktop. */
    private fun likeHit(c: SearchCandidate, tok: String): Boolean {
        val t = Inspector.asciiLower(tok)
        fun has(s: String?) = s != null && Inspector.asciiLower(s).contains(t)
        return has(c.searchText) || has(c.summary.alias) || has(c.pinyinIndex) || has(c.summary.ocrText) ||
            has(c.summary.sourceAppName)
    }

    fun compileRegex(pattern: String): Pattern? = try {
        Pattern.compile(pattern)
    } catch (_: PatternSyntaxException) {
        null
    }

    /** Desktop `filter_and_rank_candidates`. */
    fun filterAndRank(candidates: List<SearchCandidate>, parsed: ParsedQuery): List<ClipSummary> {
        val regex = parsed.regexPattern?.let { compileRegex(it) }
        if (parsed.regexPattern != null && regex == null) return emptyList()

        val filtered = candidates.mapNotNull { cand ->
            if (parsed.typeFilter != null && !matchesFilterTab(cand.summary, parsed.typeFilter)) return@mapNotNull null
            if (parsed.appFilter != null) {
                val ok = cand.summary.sourceAppName?.lowercase()?.contains(parsed.appFilter) == true
                if (!ok) return@mapNotNull null
            }
            if (regex != null) {
                val s = cand.summary
                if (regex.matcher(s.alias).find() || regex.matcher(s.previewText).find() || regex.matcher(s.ocrText).find()) {
                    return@mapNotNull cand
                }
                val m = regex.matcher(cand.searchText)
                if (m.find()) {
                    return@mapNotNull cand.copy(summary = s.copy(matchSnippet = snippet(cand.searchText, m.start(), m.end())))
                }
                return@mapNotNull null
            }
            cand
        }

        if (parsed.freeText.isEmpty()) return filtered.map { it.summary }

        val tokens = parsed.freeText.split(WS).filter { it.isNotEmpty() }.map { it.lowercase() }
        val minFuzzyOnly = maxOf(parsed.freeText.codePointCount(0, parsed.freeText.length) * 18, 32)

        val scored = filtered.mapNotNull { cand ->
            var summary = cand.summary
            val aliasL = summary.alias.lowercase()
            val previewL = summary.previewText.lowercase()
            val fullL = cand.searchText.lowercase()
            val pinyinL = cand.pinyinIndex.lowercase()
            val ocrL = summary.ocrText.lowercase()
            val appL = (summary.sourceAppName ?: "").lowercase()

            var allDirect = true
            var anyAlias = false
            var anyPreview = false
            var anyDeep = false
            var anyPinyin = false
            var anyOcr = false
            var deepToken: String? = null
            for (tok in tokens) {
                val hitAlias = aliasL.isNotEmpty() && aliasL.contains(tok)
                val hitPreview = previewL.contains(tok)
                val hitFull = fullL.contains(tok)
                val hitPinyin = pinyinL.isNotEmpty() && pinyinL.contains(tok)
                val hitOcr = ocrL.isNotEmpty() && ocrL.contains(tok)
                val hitApp = appL.isNotEmpty() && appL.contains(tok)
                if (!(hitAlias || hitPreview || hitFull || hitPinyin || hitOcr || hitApp)) {
                    allDirect = false
                    break
                }
                anyAlias = anyAlias || hitAlias
                anyPreview = anyPreview || hitPreview
                if (hitFull && !hitPreview) {
                    anyDeep = true
                    if (deepToken == null) deepToken = tok
                }
                anyPinyin = anyPinyin || hitPinyin
                anyOcr = anyOcr || hitOcr
            }

            val haystack = "${summary.alias} ${summary.previewText} ${cand.pinyinIndex} ${summary.ocrText} ${summary.sourceAppName ?: ""}"
            val fuzzy = FuzzyMatcher.score(parsed.freeText, haystack)

            val score = if (allDirect) {
                var s = fuzzy ?: 80
                if (anyAlias) s += 2_400
                if (anyPreview) {
                    s += 900
                } else if (anyDeep) {
                    s += 720
                    deepToken?.let { tok -> summary = summary.copy(matchSnippet = caseInsensitiveSnippet(cand.searchText, tok)) }
                }
                if (anyPinyin) s += 680
                if (anyOcr) {
                    s += 620
                    if (!anyPreview && summary.matchSnippet == null) {
                        summary = summary.copy(matchSnippet = caseInsensitiveSnippet(summary.ocrText, tokens[0]))
                    }
                }
                s
            } else {
                val fs = fuzzy ?: return@mapNotNull null
                if (fs < minFuzzyOnly) return@mapNotNull null
                fs
            }
            score to summary
        }

        return scored.sortedWith { a, b ->
            val pa = a.second.pinOrder
            val pb = b.second.pinOrder
            when {
                pa != null && pb == null -> -1
                pa == null && pb != null -> 1
                pa != null && pb != null && pa != pb -> pa.compareTo(pb)
                a.first != b.first -> b.first.compareTo(a.first)
                else -> b.second.updatedAtMs.compareTo(a.second.updatedAtMs)
            }
        }.map { it.second }
    }

    /**
     * Ordered, non-overlapping char ranges (end exclusive) of [text] matching [rawQuery]
     * (`/regex/` or case-insensitive free-text tokens), for highlight spans.
     */
    fun highlightRanges(text: String, rawQuery: String): List<IntRange> {
        if (text.isEmpty() || rawQuery.isBlank()) return emptyList()
        val parsed = parseQuery(rawQuery)
        val raw = mutableListOf<IntRange>()
        if (parsed.regexPattern != null) {
            val re = compileRegex(parsed.regexPattern) ?: return emptyList()
            val m = re.matcher(text)
            while (m.find()) {
                if (m.start() < m.end()) raw.add(m.start() until m.end())
                if (m.end() == m.start() && m.end() >= text.length) break
            }
            return merge(raw)
        }
        val tokens = parsed.freeText.split(WS).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val lower = CharArray(text.length) { text[it].lowercaseChar() }
        for (tok in tokens) {
            val needle = CharArray(tok.length) { tok[it].lowercaseChar() }
            val n = needle.size
            if (n == 0 || n > lower.size) continue
            var idx = 0
            while (idx + n <= lower.size) {
                var eq = true
                for (k in 0 until n) if (lower[idx + k] != needle[k]) { eq = false; break }
                if (eq) {
                    raw.add(idx until idx + n)
                    idx += n
                } else {
                    idx++
                }
            }
        }
        return merge(raw)
    }

    private fun merge(ranges: List<IntRange>): List<IntRange> {
        if (ranges.isEmpty()) return ranges
        val sorted = ranges.sortedWith(compareBy<IntRange> { it.first }.thenBy { it.last })
        val out = mutableListOf<IntRange>()
        for (r in sorted) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last + 1) {
                out[out.size - 1] = last.first..maxOf(last.last, r.last)
            } else {
                out.add(r)
            }
        }
        return out
    }

    private fun caseInsensitiveSnippet(haystack: String, needleLower: String): String? {
        val first = highlightRanges(haystack, needleLower).firstOrNull() ?: return null
        return snippet(haystack, first.first, first.last + 1)
    }

    /** 24 chars before and 36 after the match, with ellipses (desktop `extract_byte_window_snippet`). */
    fun snippet(text: String, start: Int, end: Int): String {
        val before = text.substring(0, start)
        val prefixTruncated = before.length > 24
        val prefix = if (prefixTruncated) before.substring(before.length - 24) else before
        val after = text.substring(end)
        val suffixTruncated = after.length > 36
        val suffix = if (suffixTruncated) after.substring(0, 36) else after
        val sb = StringBuilder()
        if (prefixTruncated) sb.append('…')
        sb.append(prefix.trimStart())
        sb.append(text, start, end)
        sb.append(suffix.trimEnd())
        if (suffixTruncated) sb.append('…')
        return sb.toString().replace('\r', ' ').replace('\n', ' ')
    }
}
