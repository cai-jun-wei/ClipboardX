package com.clipboardx.sync.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import java.util.Calendar

/** Token colors of the desktop lexical highlighter (`history/preview.rs::SyntaxTokenKind`). */
enum class SyntaxToken { Muted, Purple, Green, Amber }

private val KEYWORDS = setOf(
    "fn", "let", "mut", "pub", "struct", "enum", "impl", "return", "async", "await", "const", "function",
    "import", "export", "def", "class", "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "true", "false",
    "null", "None", "Some", "Ok", "Err",
)

/** Kotlin port of the desktop `tokenize_syntax`: ordered, non-overlapping char ranges (end exclusive). */
fun tokenizeSyntax(text: String, isJson: Boolean): List<Triple<Int, Int, SyntaxToken>> {
    val out = ArrayList<Triple<Int, Int, SyntaxToken>>()
    val len = text.length
    var i = 0
    while (i < len) {
        val b = text[i]
        if (!isJson && ((b == '/' && i + 1 < len && text[i + 1] == '/') || b == '#')) {
            val start = i
            while (i < len && text[i] != '\n') i++
            out += Triple(start, i, SyntaxToken.Muted)
            continue
        }
        if (b == '"' || (!isJson && b == '\'')) {
            val quote = b
            val start = i
            i++
            while (i < len) {
                if (text[i] == '\\' && i + 1 < len) { i += 2; continue }
                if (text[i] == quote) { i++; break }
                if (text[i] == '\n') break
                i++
            }
            if (i > len) i = len
            var look = i
            while (look < len && text[look] == ' ') look++
            val isKey = isJson && look < len && text[look] == ':'
            out += Triple(start, i, if (isKey) SyntaxToken.Purple else SyntaxToken.Green)
            continue
        }
        if (b in '0'..'9' && (i == 0 || (!text[i - 1].isAsciiAlnum() && text[i - 1] != '_'))) {
            val start = i
            while (i < len && (text[i].isAsciiAlnum() || text[i] == '.')) i++
            out += Triple(start, i, SyntaxToken.Amber)
            continue
        }
        if (b.isAsciiAlpha() || b == '_') {
            val start = i
            while (i < len && (text[i].isAsciiAlnum() || text[i] == '_')) i++
            if (text.substring(start, i) in KEYWORDS) out += Triple(start, i, SyntaxToken.Purple)
            continue
        }
        i++
    }
    return out
}

private fun Char.isAsciiAlpha() = this in 'a'..'z' || this in 'A'..'Z'
private fun Char.isAsciiAlnum() = isAsciiAlpha() || this in '0'..'9'

fun highlightCode(text: String, isJson: Boolean, p: CxPalette): AnnotatedString = buildAnnotatedString {
    append(text)
    for ((s, e, k) in tokenizeSyntax(text, isJson)) {
        val c: Color = when (k) {
            SyntaxToken.Muted -> p.textMuted
            SyntaxToken.Purple -> p.purple
            SyntaxToken.Green -> p.green
            SyntaxToken.Amber -> p.amber
        }
        addStyle(SpanStyle(color = c), s, e)
    }
}

/** Local `MM/DD HH:MM` (desktop `format_clip_time`). */
fun formatClipTime(ms: Long, cal: Calendar = Calendar.getInstance()): String {
    cal.timeInMillis = ms
    return "%02d/%02d %02d:%02d".format(
        cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE),
    )
}

/** One foldable block in pretty-printed JSON: opener line, closer line, direct child count. */
data class FoldBlock(val open: Int, val close: Int, val isObject: Boolean, val children: Int)

/**
 * Fold map for 2-space pretty JSON (Gson / desktop `JsonFoldView`): every line that ends in `{`/`[`
 * and whose closer sits on a later line. Keyed by opener line index.
 */
fun jsonFoldBlocks(lines: List<String>): Map<Int, FoldBlock> {
    val out = HashMap<Int, FoldBlock>()
    val stack = ArrayDeque<Int>()
    for ((i, raw) in lines.withIndex()) {
        val t = raw.trim()
        if ((t.startsWith("}") || t.startsWith("]")) && stack.isNotEmpty()) {
            val open = stack.removeLast()
            val childIndent = lines.getOrNull(open + 1)?.let { it.length - it.trimStart().length } ?: 0
            var n = 0
            for (j in open + 1 until i) {
                val l = lines[j]
                val lt = l.trimStart()
                if (lt.isNotEmpty() && lt[0] != '}' && lt[0] != ']' && l.length - lt.length == childIndent) n++
            }
            out[open] = FoldBlock(open, i, lines[open].trimEnd().endsWith("{"), n)
        }
        val e = t.trimEnd()
        if (e.endsWith("{") || e.endsWith("[")) stack.addLast(i)
    }
    return out
}

/** A visible line of the folded JSON view; [folded] lines show `{…}` and hide up to the closer. */
data class FoldLine(val number: Int, val text: String, val block: FoldBlock?, val folded: Boolean)

fun visibleFoldLines(lines: List<String>, blocks: Map<Int, FoldBlock>, folded: Set<Int>): List<FoldLine> {
    val out = ArrayList<FoldLine>()
    var i = 0
    while (i < lines.size) {
        val b = blocks[i]
        if (b != null && i in folded) {
            val closeTail = lines[b.close].trim().drop(1) // "," after the closer, if any
            val head = lines[i].trimEnd()
            out += FoldLine(i + 1, head + "…" + (if (b.isObject) "}" else "]") + closeTail, b, true)
            i = b.close + 1
        } else {
            out += FoldLine(i + 1, lines[i], b, false)
            i++
        }
    }
    return out
}
