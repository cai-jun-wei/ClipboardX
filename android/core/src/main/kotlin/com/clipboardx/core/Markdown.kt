package com.clipboardx.core

/**
 * A small, dependency-free Markdown parser for GitHub release notes.
 *
 * It turns Markdown into a flat list of [MdBlock]s whose text is a list of styled [MdSpan]s,
 * which the Android UI turns into Compose `AnnotatedString`s. Pure JVM so it is unit-tested
 * without a device. It covers what release bodies actually use (ATX headings, nested `-`/`*`/`+`
 * and ordered lists, `**bold**`, `*italic*`, `` `code` ``, `[text](url)`, `<url>` and bare URLs,
 * fenced code, quotes, horizontal rules) and is deliberately not a full CommonMark implementation.
 */
object Markdown {

    /** A run of text with its inline styles. [url] is set for links. */
    data class MdSpan(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val strike: Boolean = false,
        val url: String? = null,
    )

    sealed class MdBlock {
        data class Heading(val level: Int, val spans: List<MdSpan>) : MdBlock()
        data class Paragraph(val spans: List<MdSpan>) : MdBlock()
        /** One list item. [depth] 0 is top level; [marker] is `null` for bullets, else "1." etc. */
        data class ListItem(val depth: Int, val marker: String?, val spans: List<MdSpan>) : MdBlock()
        data class Quote(val spans: List<MdSpan>) : MdBlock()
        data class CodeBlock(val text: String) : MdBlock()
        data object Rule : MdBlock()
    }

    private val HEADING = Regex("""^ {0,3}(#{1,6})(?:[ \t]+(.*?))?(?:[ \t]+#+)?[ \t]*$""")
    private val RULE = Regex("""^ {0,3}([-*_])(?:[ \t]*\1){2,}[ \t]*$""")
    private val LIST = Regex("""^([ \t]*)([-*+]|\d{1,9}[.)])(?:[ \t]+(.*))?$""")
    private val FENCE = Regex("""^ {0,3}(`{3,}|~{3,}).*$""")
    private val QUOTE = Regex("""^ {0,3}>[ ]?(.*)$""")

    /** GitHub's auto-generated footer: `**Full Changelog**: https://github.com/o/r/compare/a...b`. */
    private val FULL_CHANGELOG = Regex("""^\s*\*\*Full Changelog\*\*\s*:\s*<?(https?://\S+?)>?\s*$""", RegexOption.IGNORE_CASE)

    /**
     * Parses [source]. The GitHub "Full Changelog" footer becomes a single link labelled
     * [fullChangelogLabel], or is dropped when the label is `null`.
     */
    fun parse(source: String, fullChangelogLabel: String? = "完整变更记录"): List<MdBlock> {
        val lines = stripHtmlComments(source.replace("\r\n", "\n").replace('\r', '\n')).split('\n')
        val out = ArrayList<MdBlock>()
        val para = ArrayList<String>()
        var paraIsQuote = false
        // Indents of the open list levels; empty when not inside a list.
        val listIndents = ArrayList<Int>()
        // The list item still accepting continuation lines (until a blank line or another block).
        var openItem: Triple<Int, String?, StringBuilder>? = null

        fun flushItem() {
            openItem?.let { (d, m, sb) -> out += MdBlock.ListItem(d, m, inline(sb.toString().trim())) }
            openItem = null
        }

        fun flushPara() {
            if (para.isNotEmpty()) {
                val spans = inline(para.joinToString("\n") { it.trim() })
                out += if (paraIsQuote) MdBlock.Quote(spans) else MdBlock.Paragraph(spans)
                para.clear()
            }
            paraIsQuote = false
        }

        fun flushAll() { flushItem(); flushPara() }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            i++

            if (line.isBlank()) {
                flushAll()
                continue
            }

            val fenceM = FENCE.find(line)
            if (fenceM != null) {
                flushAll(); listIndents.clear()
                val fence = fenceM.groupValues[1]
                val body = StringBuilder()
                while (i < lines.size && !lines[i].trimStart().startsWith(fence)) {
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(lines[i])
                    i++
                }
                if (i < lines.size) i++ // closing fence
                out += MdBlock.CodeBlock(body.toString())
                continue
            }

            val changelogM = FULL_CHANGELOG.find(line)
            if (changelogM != null) {
                flushAll(); listIndents.clear()
                if (fullChangelogLabel != null) {
                    out += MdBlock.Paragraph(listOf(MdSpan(fullChangelogLabel, url = trimUrl(changelogM.groupValues[1]))))
                }
                continue
            }

            val headingM = HEADING.find(line)
            if (headingM != null) {
                flushAll(); listIndents.clear()
                out += MdBlock.Heading(headingM.groupValues[1].length, inline(headingM.groupValues[2].trim()))
                continue
            }

            if (RULE.matches(line)) {
                flushAll(); listIndents.clear()
                out += MdBlock.Rule
                continue
            }

            val listM = LIST.find(line)
            if (listM != null) {
                flushAll()
                val indent = indentWidth(listM.groupValues[1])
                while (listIndents.isNotEmpty() && indent < listIndents.last()) listIndents.removeAt(listIndents.size - 1)
                if (listIndents.isEmpty() || indent > listIndents.last()) listIndents += indent
                val rawMarker = listM.groupValues[2]
                val marker = if (rawMarker[0].isDigit()) rawMarker.dropLast(1) + "." else null
                openItem = Triple(listIndents.size - 1, marker, StringBuilder(listM.groupValues[3]))
                continue
            }

            val quoteM = QUOTE.find(line)
            if (quoteM != null) {
                flushItem(); listIndents.clear()
                if (para.isNotEmpty() && !paraIsQuote) flushPara()
                paraIsQuote = true
                if (quoteM.groupValues[1].isNotBlank()) para += quoteM.groupValues[1]
                continue
            }

            // Plain text: continues an open list item (lazy continuation), else a paragraph.
            val item = openItem
            if (item != null) {
                item.third.append('\n').append(line.trim())
                continue
            }
            if (paraIsQuote) flushPara()
            listIndents.clear()
            para += line
        }
        flushAll()
        return out
    }

    /** Plain text of [blocks], for tests and accessibility. */
    fun plainText(blocks: List<MdBlock>): String = blocks.joinToString("\n") { b ->
        when (b) {
            is MdBlock.Heading -> b.spans.joinToString("") { it.text }
            is MdBlock.Paragraph -> b.spans.joinToString("") { it.text }
            is MdBlock.Quote -> b.spans.joinToString("") { it.text }
            is MdBlock.ListItem -> "  ".repeat(b.depth) + (b.marker ?: "•") + " " + b.spans.joinToString("") { it.text }
            is MdBlock.CodeBlock -> b.text
            MdBlock.Rule -> "---"
        }
    }

    // ---- inline ----------------------------------------------------------------------------

    private data class Style(val bold: Boolean = false, val italic: Boolean = false, val strike: Boolean = false, val url: String? = null)

    fun inline(text: String): List<MdSpan> = merge(InlineParser(text).parse(0, text.length, Style()))

    private class InlineParser(val s: String) {
        fun parse(from: Int, to: Int, st: Style): List<MdSpan> {
            val out = ArrayList<MdSpan>()
            val buf = StringBuilder()
            fun flush() {
                if (buf.isNotEmpty()) {
                    out += MdSpan(buf.toString(), st.bold, st.italic, false, st.strike, st.url)
                    buf.setLength(0)
                }
            }
            var i = from
            while (i < to) {
                val c = s[i]
                // backslash escape
                if (c == '\\' && i + 1 < to && s[i + 1] in ESCAPABLE) {
                    buf.append(s[i + 1]); i += 2; continue
                }
                // code span
                if (c == '`') {
                    var n = 0
                    while (i + n < to && s[i + n] == '`') n++
                    val fence = "`".repeat(n)
                    val close = findCodeClose(fence, i + n, to)
                    if (close >= 0) {
                        flush()
                        var code = s.substring(i + n, close).replace('\n', ' ')
                        if (code.length >= 2 && code.startsWith(' ') && code.endsWith(' ') && code.isNotBlank()) code = code.substring(1, code.length - 1)
                        out += MdSpan(code, st.bold, st.italic, true, st.strike, st.url)
                        i = close + n
                        continue
                    }
                    buf.append(fence); i += n; continue
                }
                // strong / emphasis / strike
                if (c == '*' || c == '_' || c == '~') {
                    var n = 0
                    while (i + n < to && s[i + n] == c) n++
                    val handled = when {
                        c == '~' && n == 2 -> delim(i, to, "~~", st) { st.copy(strike = true) }
                        c != '~' && n >= 3 -> delim(i, to, "$c$c$c", st) { st.copy(bold = true, italic = true) }
                            ?: delim(i, to, "$c$c", st) { st.copy(bold = true) }
                        c != '~' && n == 2 -> delim(i, to, "$c$c", st) { st.copy(bold = true) }
                        c != '~' && n == 1 -> delim(i, to, "$c", st) { st.copy(italic = true) }
                        else -> null
                    }
                    if (handled != null) {
                        flush(); out += handled.first; i = handled.second; continue
                    }
                    buf.append(s, i, i + n); i += n; continue
                }
                // [text](url)
                if (c == '[' && st.url == null) {
                    val link = link(i, to)
                    if (link != null) {
                        flush()
                        out += parse(link.textStart, link.textEnd, st.copy(url = link.url))
                        i = link.end
                        continue
                    }
                }
                // <https://autolink>
                if (c == '<') {
                    val gt = s.indexOf('>', i + 1)
                    if (gt in (i + 1) until to) {
                        val inner = s.substring(i + 1, gt)
                        if (AUTOLINK.matches(inner)) {
                            flush()
                            out += MdSpan(inner, st.bold, st.italic, false, st.strike, st.url ?: inner)
                            i = gt + 1
                            continue
                        }
                    }
                }
                // bare https://url
                if ((c == 'h' || c == 'H') && st.url == null && (i == from || !s[i - 1].isLetterOrDigit())) {
                    val m = BARE_URL.matchAt(s, i)
                    if (m != null && m.range.last < to) {
                        val url = trimUrl(m.value)
                        flush()
                        out += MdSpan(url, st.bold, st.italic, false, st.strike, url)
                        i += url.length
                        continue
                    }
                }
                buf.append(c)
                i++
            }
            flush()
            return out
        }

        private fun findCodeClose(fence: String, from: Int, to: Int): Int {
            var j = from
            while (j < to) {
                val k = s.indexOf(fence, j)
                if (k < 0 || k + fence.length > to) return -1
                val before = k > 0 && s[k - 1] == '`'
                val after = k + fence.length < s.length && s[k + fence.length] == '`'
                if (!before && !after) return k
                j = k + 1
                while (j < to && s[j] == '`') j++
            }
            return -1
        }

        /** Tries `open … close` delimiters at [i]; returns the inner spans and the index after the closer. */
        private fun delim(i: Int, to: Int, d: String, st: Style, inner: () -> Style): Pair<List<MdSpan>, Int>? {
            val start = i + d.length
            if (start >= to || s[start].isWhitespace()) return null
            val ch = d[0]
            // `_` must not open inside a word (snake_case_names).
            if (ch == '_' && i > 0 && s[i - 1].isLetterOrDigit()) return null
            var j = start
            while (j < to) {
                val k = s.indexOf(d, j)
                if (k < 0 || k + d.length > to) return null
                val runStart = k > start && s[k - 1] == ch
                val runEnd = k + d.length < to && s[k + d.length] == ch
                val okBefore = !s[k - 1].isWhitespace()
                val okAfter = ch != '_' || k + d.length >= s.length || !s[k + d.length].isLetterOrDigit()
                if (k > start && okBefore && okAfter && !runEnd && !(runStart && d.length == 1)) {
                    return parse(start, k, inner()) to (k + d.length)
                }
                j = k + 1
            }
            return null
        }

        private class Link(val textStart: Int, val textEnd: Int, val url: String, val end: Int)

        private fun link(i: Int, to: Int): Link? {
            var depth = 0
            var j = i
            while (j < to) {
                when (s[j]) {
                    '\\' -> j++
                    '[' -> depth++
                    ']' -> { depth--; if (depth == 0) break }
                }
                j++
            }
            if (j >= to || j + 1 >= to || s[j + 1] != '(') return null
            var k = j + 2
            var parens = 1
            while (k < to) {
                when (s[k]) {
                    '(' -> parens++
                    ')' -> { parens--; if (parens == 0) break }
                }
                k++
            }
            if (k >= to) return null
            var target = s.substring(j + 2, k).trim()
            // drop an optional "title"
            val sp = target.indexOfFirst { it.isWhitespace() }
            if (sp > 0) target = target.substring(0, sp)
            target = target.removePrefix("<").removeSuffix(">")
            if (target.isEmpty()) return null
            return Link(i + 1, j, target, k + 1)
        }
    }

    private const val ESCAPABLE = "\\`*_{}[]()#+-.!|~<>"
    private val AUTOLINK = Regex("""(?i)(https?|mailto):[^\s<>]+""")
    private val BARE_URL = Regex("""(?i)https?://[^\s<>"'`\u3000-\u303F\uFF00-\uFFEF]+""")

    /** Drops trailing punctuation that is almost always sentence punctuation, not part of the URL. */
    internal fun trimUrl(url: String): String {
        var u = url
        while (u.isNotEmpty()) {
            val last = u.last()
            u = when {
                last in ".,;:!?*_~'\"" -> u.dropLast(1)
                last == ')' && u.count { it == '(' } < u.count { it == ')' } -> u.dropLast(1)
                else -> return u
            }
        }
        return u
    }

    private fun indentWidth(ws: String): Int { var n = 0; for (ch in ws) n += if (ch == '\t') 4 else 1; return n }

    private fun stripHtmlComments(s: String): String = s.replace(Regex("(?s)<!--.*?-->"), "")

    private fun merge(spans: List<MdSpan>): List<MdSpan> {
        val out = ArrayList<MdSpan>(spans.size)
        for (sp in spans) {
            if (sp.text.isEmpty()) continue
            val prev = out.lastOrNull()
            if (prev != null && prev.copy(text = "") == sp.copy(text = "")) out[out.size - 1] = prev.copy(text = prev.text + sp.text)
            else out += sp
        }
        return out
    }
}
