package com.clipboardx.core

import com.clipboardx.core.Markdown.MdBlock
import com.clipboardx.core.Markdown.MdSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("markdown/$name")!!.readBytes().toString(Charsets.UTF_8)

    private fun text(spans: List<MdSpan>) = spans.joinToString("") { it.text }

    // ---- the real v0.4.1 release body (GitHub releases API) ------------------------------------

    @Test
    fun `v0_4_1 release body renders without raw markdown`() {
        val blocks = Markdown.parse(fixture("release-v0.4.1.md"))

        val headings = blocks.filterIsInstance<MdBlock.Heading>()
        assertEquals(2, headings.size)
        assertTrue(headings.all { it.level == 3 })
        assertTrue(text(headings[0].spans).startsWith("📱 安卓"))
        assertTrue(text(headings[1].spans).startsWith("🧪 测试"))

        val items = blocks.filterIsInstance<MdBlock.ListItem>()
        assertEquals(8, items.size)
        assertTrue(items.all { it.depth == 0 && it.marker == null })

        // `**后台捕获**` is bold, without the asterisks
        val first = items[0].spans
        val bold = first.single { it.bold }
        assertEquals("后台捕获", bold.text)
        assertTrue(first.filter { !it.bold }.none { it.bold || it.italic || it.code })

        // `canRetrieveWindowContent=false` is inline code, without backticks
        val code = items[1].spans.single { it.code }
        assertEquals("canRetrieveWindowContent=false", code.text)

        // The Full Changelog footer becomes a short link
        val last = blocks.last() as MdBlock.Paragraph
        assertEquals(listOf(MdSpan("完整变更记录", url = "https://github.com/cai-jun-wei/ClipboardX/compare/v0.4.0...v0.4.1")), last.spans)

        // No Markdown syntax survives anywhere in the rendered text
        val plain = blocks.joinToString("\n") { b ->
            when (b) {
                is MdBlock.Heading -> text(b.spans)
                is MdBlock.Paragraph -> text(b.spans)
                is MdBlock.ListItem -> text(b.spans)
                is MdBlock.Quote -> text(b.spans)
                is MdBlock.CodeBlock -> b.text
                MdBlock.Rule -> ""
            }
        }
        for (raw in listOf("###", "**", "`", "Full Changelog")) assertFalse("raw '$raw' left in: $plain", plain.contains(raw))
        assertFalse(plain.lines().any { it.startsWith("- ") })
    }

    @Test
    fun `full changelog footer can be dropped`() {
        val blocks = Markdown.parse(fixture("release-v0.4.1.md"), fullChangelogLabel = null)
        assertTrue(blocks.last() is MdBlock.ListItem)
        assertTrue(blocks.none { b -> b is MdBlock.Paragraph && b.spans.any { it.url?.contains("/compare/") == true } })
    }

    @Test
    fun `CRLF bodies parse the same as LF`() {
        val lf = fixture("release-v0.4.1.md")
        assertEquals(Markdown.parse(lf), Markdown.parse(lf.replace("\n", "\r\n")))
    }

    // ---- blocks ----------------------------------------------------------------------------

    @Test
    fun headings() {
        val b = Markdown.parse("# One\n## Two ##\n###Not a heading\n#### Four")
        assertEquals(MdBlock.Heading(1, listOf(MdSpan("One"))), b[0])
        assertEquals(MdBlock.Heading(2, listOf(MdSpan("Two"))), b[1])
        assertEquals(MdBlock.Paragraph(listOf(MdSpan("###Not a heading"))), b[2])
        assertEquals(MdBlock.Heading(4, listOf(MdSpan("Four"))), b[3])
    }

    @Test
    fun `nested bullet and ordered lists`() {
        val md = """
            - top
              - child
                - grandchild
              - child 2
            * star
            + plus
            1. one
            2) two
               - under two
        """.trimIndent()
        val items = Markdown.parse(md).map { it as MdBlock.ListItem }
        assertEquals(listOf(0, 1, 2, 1, 0, 0, 0, 0, 1), items.map { it.depth })
        assertEquals(listOf(null, null, null, null, null, null, "1.", "2.", null), items.map { it.marker })
        assertEquals("grandchild", text(items[2].spans))
    }

    @Test
    fun `four-space and tab nesting`() {
        val items = Markdown.parse("- a\n    - b\n\t\t- c\n- d").map { it as MdBlock.ListItem }
        assertEquals(listOf(0, 1, 2, 0), items.map { it.depth })
    }

    @Test
    fun `list item lazy continuation joins the item`() {
        val b = Markdown.parse("- first line\n  wraps here\n- second")
        assertEquals(2, b.size)
        assertEquals("first line\nwraps here", text((b[0] as MdBlock.ListItem).spans))
    }

    @Test
    fun `paragraphs split on blank lines and keep line breaks`() {
        val b = Markdown.parse("line one\nline two\n\n\npara two")
        assertEquals(listOf(MdBlock.Paragraph(listOf(MdSpan("line one\nline two"))), MdBlock.Paragraph(listOf(MdSpan("para two")))), b)
    }

    @Test
    fun `horizontal rules`() {
        val b = Markdown.parse("above\n\n---\n\n***\n_ _ _\nbelow")
        assertEquals(listOf(MdBlock.Rule, MdBlock.Rule, MdBlock.Rule), b.filter { it == MdBlock.Rule })
        assertEquals(5, b.size)
    }

    @Test
    fun `fenced code and quotes`() {
        val b = Markdown.parse("```kotlin\nval x = **1**\n```\n> quoted *text*")
        assertEquals(MdBlock.CodeBlock("val x = **1**"), b[0])
        assertEquals(MdBlock.Quote(listOf(MdSpan("quoted "), MdSpan("text", italic = true))), b[1])
    }

    @Test
    fun `html comments are hidden`() {
        assertEquals(listOf(MdBlock.Paragraph(listOf(MdSpan("visible")))), Markdown.parse("<!-- hidden\nstill -->\nvisible"))
    }

    // ---- inline ----------------------------------------------------------------------------

    @Test
    fun `bold italic code`() {
        assertEquals(
            listOf(MdSpan("a "), MdSpan("b", bold = true), MdSpan(" "), MdSpan("c", italic = true), MdSpan(" "), MdSpan("d", code = true), MdSpan(" "), MdSpan("e", bold = true, italic = true)),
            Markdown.inline("a **b** *c* `d` ***e***"),
        )
        assertEquals(listOf(MdSpan("x", bold = true), MdSpan(" "), MdSpan("y", italic = true)), Markdown.inline("__x__ _y_"))
        assertEquals(listOf(MdSpan("gone", strike = true)), Markdown.inline("~~gone~~"))
    }

    @Test
    fun `nested emphasis`() {
        assertEquals(
            listOf(MdSpan("bold ", bold = true), MdSpan("both", bold = true, italic = true), MdSpan(" bold", bold = true)),
            Markdown.inline("**bold *both* bold**"),
        )
    }

    @Test
    fun `stray markers stay literal`() {
        assertEquals(listOf(MdSpan("2 * 3 * 4 and snake_case_name and a ** b")), Markdown.inline("2 * 3 * 4 and snake_case_name and a ** b"))
        assertEquals(listOf(MdSpan("unclosed `tick and **bold")), Markdown.inline("unclosed `tick and **bold"))
        assertEquals(listOf(MdSpan("*literal*")), Markdown.inline("\\*literal\\*"))
    }

    @Test
    fun `code spans keep markdown literal`() {
        assertEquals(listOf(MdSpan("**not bold** [x](y)", code = true)), Markdown.inline("`**not bold** [x](y)`"))
        assertEquals(listOf(MdSpan("a ` b", code = true)), Markdown.inline("`` a ` b ``"))
    }

    @Test
    fun links() {
        assertEquals(
            listOf(MdSpan("see "), MdSpan("the docs", url = "https://example.com/a_(b)"), MdSpan(".")),
            Markdown.inline("see [the docs](https://example.com/a_(b) \"title\")."),
        )
        assertEquals(listOf(MdSpan("bold link", bold = true, url = "https://x.io")), Markdown.inline("[**bold link**](https://x.io)"))
        assertEquals(listOf(MdSpan("[not a link]")), Markdown.inline("[not a link]"))
    }

    @Test
    fun autolinks() {
        assertEquals(
            listOf(MdSpan("by @me in "), MdSpan("https://github.com/o/r/pull/12", url = "https://github.com/o/r/pull/12")),
            Markdown.inline("by @me in https://github.com/o/r/pull/12"),
        )
        assertEquals(
            listOf(MdSpan("https://a.b/c", url = "https://a.b/c"), MdSpan(".")),
            Markdown.inline("https://a.b/c."),
        )
        assertEquals(
            listOf(MdSpan("（"), MdSpan("https://a.b/中", url = "https://a.b/中"), MdSpan("）。")),
            Markdown.inline("（https://a.b/中）。"),
        )
        assertEquals(listOf(MdSpan("https://x.y/z", url = "https://x.y/z")), Markdown.inline("<https://x.y/z>"))
        val noLink = Markdown.inline("xhttps://nope")
        assertNull(noLink.single().url)
    }

    @Test
    fun `typical github generated notes`() {
        val md = """
            ## What's Changed
            * Fix crash by @alice in https://github.com/o/r/pull/3
            * **Docs**: update README by @bob in https://github.com/o/r/pull/4

            ## New Contributors
            * @bob made their first contribution in https://github.com/o/r/pull/4

            **Full Changelog**: https://github.com/o/r/compare/v1.0.0...v1.1.0
        """.trimIndent()
        val b = Markdown.parse(md, "完整变更记录")
        assertEquals(MdBlock.Heading(2, listOf(MdSpan("What's Changed"))), b[0])
        val item = b[2] as MdBlock.ListItem
        assertEquals(MdSpan("Docs", bold = true), item.spans[0])
        assertEquals("https://github.com/o/r/pull/4", item.spans.last().url)
        assertEquals(MdBlock.Paragraph(listOf(MdSpan("完整变更记录", url = "https://github.com/o/r/compare/v1.0.0...v1.1.0"))), b.last())
    }
}
