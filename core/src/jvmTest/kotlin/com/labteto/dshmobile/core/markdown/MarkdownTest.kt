package com.labteto.dshmobile.core.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {

    @Test
    fun parsesGfmTableWithAlignments() {
        val blocks = parseMarkdown(
            """
            | Name  | Age | Score |
            |:------|:---:|------:|
            | Ada   | 36  | 99.5  |
            | Alan  | 41  | 87.0  |
            """.trimIndent(),
        )
        assertEquals(1, blocks.size)
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf("Name", "Age", "Score"), table.header)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Ada", "36", "99.5"), table.rows[0])
        assertEquals(
            listOf(MdBlock.Alignment.LEFT, MdBlock.Alignment.CENTER, MdBlock.Alignment.RIGHT),
            table.alignments,
        )
    }

    @Test
    fun plainPipeTableDefaultsToLeftAlignment() {
        val blocks = parseMarkdown(
            """
            | a | b |
            | - | - |
            | 1 | 2 |
            """.trimIndent(),
        )
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf(MdBlock.Alignment.LEFT, MdBlock.Alignment.LEFT), table.alignments)
    }

    @Test
    fun pipeLineWithoutSeparatorIsNotATable() {
        val blocks = parseMarkdown("| just a line with pipes | and more |")
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is MdBlock.Paragraph)
    }

    @Test
    fun shortRowDoesNotCrashAndMissingCellsAreEmpty() {
        val blocks = parseMarkdown(
            """
            | a | b | c |
            | - | - | - |
            | 1 |
            """.trimIndent(),
        )
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf("1", "", ""), table.rows[0])
    }

    @Test
    fun nestedListItemsCarryIndentDepth() {
        val blocks = parseMarkdown(
            """
            - top one
              - child one
            - top two
            """.trimIndent(),
        )
        val items = blocks.filterIsInstance<MdBlock.ListItem>()
        assertEquals(3, items.size)
        assertEquals("top one", items[0].text)
        assertEquals(0, items[0].indent)
        assertEquals("child one", items[1].text)
        assertEquals(1, items[1].indent)
        assertEquals("top two", items[2].text)
    }

    @Test
    fun orderedListStripsMarker() {
        val blocks = parseMarkdown("1. first\n2. second\n3. third")
        val items = blocks.filterIsInstance<MdBlock.ListItem>()
        assertEquals(listOf("first", "second", "third"), items.map { it.text })
    }

    @Test
    fun horizontalRuleIsRecognized() {
        val blocks = parseMarkdown("before\n\n---\n\nafter")
        assertEquals(3, blocks.size)
        assertTrue(blocks[1] is MdBlock.HorizontalRule)
    }

    @Test
    fun fencedCodeKeepsPipesAndHeadingsVerbatim() {
        val blocks = parseMarkdown(
            """
            ```text
            | not | a | table |
            # not a heading
            ```
            """.trimIndent(),
        )
        assertEquals(1, blocks.size)
        val code = blocks[0] as MdBlock.Code
        assertTrue(code.code.contains("| not | a | table |"))
        assertTrue(code.code.contains("# not a heading"))
    }

    @Test
    fun inlineSegmentsParseBoldItalicCodeLinkAndStrike() {
        val segments = parseInlineSegments("a **b** *c* `d` ~~e~~ [f](https://x.y)")
        assertEquals(
            listOf(
                InlineSegment.Plain("a "),
                InlineSegment.Bold(listOf(InlineSegment.Plain("b"))),
                InlineSegment.Plain(" "),
                InlineSegment.Italic(listOf(InlineSegment.Plain("c"))),
                InlineSegment.Plain(" "),
                InlineSegment.Code("d"),
                InlineSegment.Plain(" "),
                InlineSegment.Strikethrough(listOf(InlineSegment.Plain("e"))),
                InlineSegment.Plain(" "),
                InlineSegment.Link("f", "https://x.y"),
            ),
            segments,
        )
    }

    @Test
    fun unmatchedCodeBacktickStaysLiteral() {
        val segments = parseInlineSegments("a ` b")
        assertEquals(listOf(InlineSegment.Plain("a ` b")), segments)
    }

    @Test
    fun boldRequiresNonEmptyContent() {
        val segments = parseInlineSegments("x ** y")
        assertEquals(listOf(InlineSegment.Plain("x ** y")), segments)
    }

    @Test
    fun headingLevelAndText() {
        val blocks = parseMarkdown("### Title with **bold** ###")
        val heading = blocks[0] as MdBlock.Heading
        assertEquals(3, heading.level)
        assertEquals("Title with **bold**", heading.text)
    }

    @Test
    fun blockquoteCollectsConsecutiveLines() {
        val blocks = parseMarkdown("> one\n> two\n\npara")
        val quote = blocks[0] as MdBlock.Blockquote
        val paragraph = quote.blocks.single() as MdBlock.Paragraph
        assertEquals(listOf("one", "two"), paragraph.lines)
    }

    @Test
    fun blockquoteCarriesDisplayMathAndNestedQuotes() {
        val blocks = parseMarkdown("> $$\n> x^2\n> $$\n>\n> > inner")
        val quote = blocks[0] as MdBlock.Blockquote
        assertEquals("x^2", (quote.blocks[0] as MdBlock.Math).tex)
        val nested = quote.blocks[1] as MdBlock.Blockquote
        assertEquals("inner", ((nested.blocks.single() as MdBlock.Paragraph).lines).single())
    }

    // ---- Task lists -----------------------------------------------------------

    @Test
    fun taskListItemChecked() {
        val blocks = parseMarkdown("- [x] done thing")
        val item = blocks[0] as MdBlock.ListItem
        assertEquals("done thing", item.text)
        assertEquals(true, item.checked)
    }

    @Test
    fun taskListItemUnchecked() {
        val blocks = parseMarkdown("- [ ] open thing")
        val item = blocks[0] as MdBlock.ListItem
        assertEquals("open thing", item.text)
        assertEquals(false, item.checked)
    }

    @Test
    fun taskListItemUpperCaseX() {
        val blocks = parseMarkdown("* [X] also done")
        val item = blocks[0] as MdBlock.ListItem
        assertEquals("also done", item.text)
        assertEquals(true, item.checked)
    }

    @Test
    fun orderedTaskListItem() {
        val blocks = parseMarkdown("1. [x] first step\n2. [ ] second step")
        val first = blocks[0] as MdBlock.ListItem
        val second = blocks[1] as MdBlock.ListItem
        assertEquals(true, first.checked)
        assertEquals(false, second.checked)
    }

    @Test
    fun nonTaskListItemHasNullChecked() {
        val blocks = parseMarkdown("- regular item")
        val item = blocks[0] as MdBlock.ListItem
        assertNull(item.checked)
    }

    // ---- Emphasis nesting ------------------------------------------------------

    @Test
    fun aFormulaInsideBoldIsStillAFormula() {
        val segments = parseInlineSegments("**随 \$M\$ 增长反而下降**")
        assertEquals(
            listOf(
                InlineSegment.Bold(
                    listOf(
                        InlineSegment.Plain("随 "),
                        InlineSegment.Math("M"),
                        InlineSegment.Plain(" 增长反而下降"),
                    ),
                ),
            ),
            segments,
        )
    }

    @Test
    fun emphasisNestingKeepsCodeAndLinks() {
        val segments = parseInlineSegments("**see `x` and [y](https://x.y)**")
        assertEquals(
            listOf(
                InlineSegment.Bold(
                    listOf(
                        InlineSegment.Plain("see "),
                        InlineSegment.Code("x"),
                        InlineSegment.Plain(" and "),
                        InlineSegment.Link("y", "https://x.y"),
                    ),
                ),
            ),
            segments,
        )
    }

    @Test
    fun italicsAndStrikethroughNestTheSameWay() {
        assertEquals(
            listOf(InlineSegment.Italic(listOf(InlineSegment.Math("x")))),
            parseInlineSegments("*\$x\$*"),
        )
        assertEquals(
            listOf(InlineSegment.Strikethrough(listOf(InlineSegment.Math("x")))),
            parseInlineSegments("~~\$x\$~~"),
        )
    }

    // ---- Autolinks -------------------------------------------------------------

    @Test
    fun `bare http links in prose become links`() {
        val page = "http://192.168.0.2:8080/"
        val apk = "http://192.168.0.2:8080/dsh-v0.16.0-sqzwx.20-debug-r2.apk"
        assertEquals(
            listOf(
                InlineSegment.Plain("下载页："),
                InlineSegment.Link(page, page),
                InlineSegment.Plain("\nAPK 直链："),
                InlineSegment.Link(apk, apk),
            ),
            parseInlineSegments("下载页：$page\nAPK 直链：$apk"),
        )
    }

    @Test
    fun `autolinks end before cjk punctuation and emoji like the desktop parser`() {
        assertEquals(
            listOf(
                InlineSegment.Plain("工作台还在 "),
                InlineSegment.Link("http://127.0.0.1:8790/", "http://127.0.0.1:8790/"),
                InlineSegment.Plain("。建议先彩排；如果超过 18 分钟"),
            ),
            parseInlineSegments("工作台还在 http://127.0.0.1:8790/。建议先彩排；如果超过 18 分钟"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("见 "),
                InlineSegment.Link("https://example.com", "https://example.com"),
                InlineSegment.Plain("，然后"),
            ),
            parseInlineSegments("见 https://example.com，然后"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("（"),
                InlineSegment.Link("https://example.com/a?b=1", "https://example.com/a?b=1"),
                InlineSegment.Plain("）"),
            ),
            parseInlineSegments("（https://example.com/a?b=1）"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("见 "),
                InlineSegment.Link("www.example.com/a", "http://www.example.com/a"),
                InlineSegment.Plain(".。"),
            ),
            parseInlineSegments("见 www.example.com/a.。"),
        )
        assertEquals(
            listOf(
                InlineSegment.Link("https://a.com/x", "https://a.com/x"),
                InlineSegment.Plain("、"),
                InlineSegment.Link("https://b.com/y", "https://b.com/y"),
                InlineSegment.Plain("。"),
            ),
            parseInlineSegments("https://a.com/x、https://b.com/y。"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("（"),
                InlineSegment.Link("www.example.com/a", "http://www.example.com/a"),
                InlineSegment.Plain("）后"),
            ),
            parseInlineSegments("（www.example.com/a）后"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("😀参见（"),
                InlineSegment.Link("https://example.com/a_(b)", "https://example.com/a_(b)"),
                InlineSegment.Plain("），再看"),
            ),
            parseInlineSegments("😀参见（https://example.com/a_(b)），再看"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("加入群聊："),
                InlineSegment.Link(
                    "https://qm.qq.com/cgi-bin/qm/qr?k=Abc%2BDef%2Fghi%3D%3D&authKey=tok%252Fvalue%253D&noverify=0",
                    "https://qm.qq.com/cgi-bin/qm/qr?k=Abc%2BDef%2Fghi%3D%3D&authKey=tok%252Fvalue%253D&noverify=0",
                ),
                InlineSegment.Plain("，欢迎。"),
            ),
            parseInlineSegments("加入群聊：https://qm.qq.com/cgi-bin/qm/qr?k=Abc%2BDef%2Fghi%3D%3D&authKey=tok%252Fvalue%253D&noverify=0，欢迎。"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("[x "),
                InlineSegment.Link("https://example.com/docs/Kit?s=K", "https://example.com/docs/Kit?s=K"),
                InlineSegment.Plain("。后"),
            ),
            parseInlineSegments("[x https://example.com/docs/Kit?s=K。后"),
        )
        for (prefix in listOf("", "[x ")) {
            val before = if (prefix.isEmpty()) emptyList() else listOf(InlineSegment.Plain(prefix))
            assertEquals(
                before + listOf(
                    InlineSegment.Link("https://example.com/a", "https://example.com/a"),
                    InlineSegment.Plain("😀下一句"),
                ),
                parseInlineSegments(prefix + "https://example.com/a😀下一句"),
            )
            assertEquals(
                before + listOf(
                    InlineSegment.Link("https://example.com/a", "https://example.com/a"),
                    InlineSegment.Plain("\u3000下一句"),
                ),
                parseInlineSegments(prefix + "https://example.com/a\u3000下一句"),
            )
            assertEquals(
                before + listOf(
                    InlineSegment.Link("https://example.com/a𝒳b", "https://example.com/a𝒳b"),
                    InlineSegment.Plain(" ok"),
                ),
                parseInlineSegments(prefix + "https://example.com/a𝒳b ok"),
            )
        }
        assertEquals(
            listOf(
                InlineSegment.Link("https://zh.wikipedia.org/wiki/中文", "https://zh.wikipedia.org/wiki/中文"),
                InlineSegment.Plain("（消歧义）"),
            ),
            parseInlineSegments("https://zh.wikipedia.org/wiki/中文（消歧义）"),
        )
    }

    @Test
    fun `autolinks nest in emphasis and leave following markdown to the inline grammar`() {
        assertEquals(
            listOf(
                InlineSegment.Link("https://example.com/a", "https://example.com/a"),
                InlineSegment.Plain("，"),
                InlineSegment.Bold(listOf(InlineSegment.Plain("下一句"))),
            ),
            parseInlineSegments("https://example.com/a，**下一句**"),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("预览在 "),
                InlineSegment.Bold(listOf(
                    InlineSegment.Link("https://example.com/a", "https://example.com/a"),
                )),
                InlineSegment.Plain("（PR #1）"),
            ),
            parseInlineSegments("预览在 **https://example.com/a**（PR #1）"),
        )
    }

    @Test
    fun `bare links keep letters punctuation authored links and angle autolinks`() {
        val wiki = "https://zh.wikipedia.org/wiki/中文_(消歧义)?q=a,b"
        assertEquals(
            listOf(
                InlineSegment.Link(wiki, wiki),
                InlineSegment.Plain(" ok"),
            ),
            parseInlineSegments("$wiki ok"),
        )
        assertEquals(
            listOf(InlineSegment.Link("https://example.com/。a", "https://example.com/。a")),
            parseInlineSegments("<https://example.com/。a>"),
        )
        assertEquals(
            listOf(InlineSegment.Link("link", "https://example.com/。a")),
            parseInlineSegments("[link](https://example.com/。a)"),
        )
    }

    @Test
    fun `www and email autolinks match gfm literals`() {
        assertEquals(
            listOf(
                InlineSegment.Plain("Mixed "),
                InlineSegment.Strikethrough(listOf(InlineSegment.Plain("gone"))),
                InlineSegment.Plain(" text with "),
                InlineSegment.Link("www.example.com", "http://www.example.com"),
                InlineSegment.Plain(" literal and "),
                InlineSegment.Link("user@example.com", "mailto:user@example.com"),
                InlineSegment.Plain(" email."),
            ),
            parseInlineSegments("Mixed ~~gone~~ text with www.example.com literal and user@example.com email."),
        )
        assertEquals(
            listOf(
                InlineSegment.Plain("联系 "),
                InlineSegment.Link("user@example.com", "mailto:user@example.com"),
                InlineSegment.Plain("."),
            ),
            parseInlineSegments("联系 user@example.com."),
        )
        assertEquals(
            listOf(InlineSegment.Plain("user@localhost")),
            parseInlineSegments("user@localhost"),
        )
    }

    @Test
    fun `code math and other schemes stay literal`() {
        assertEquals(
            listOf(InlineSegment.Code("https://example.com/token")),
            parseInlineSegments("`https://example.com/token`"),
        )
        assertEquals(
            listOf(InlineSegment.Code("curl https://example.com/token")),
            parseInlineSegments("`curl https://example.com/token`"),
        )
        assertEquals(
            listOf(InlineSegment.Math("https://example.com/token")),
            parseInlineSegments("\$https://example.com/token\$"),
        )
        assertEquals(
            listOf(InlineSegment.Plain("javascript:alert(1) file:///etc/passwd")),
            parseInlineSegments("javascript:alert(1) file:///etc/passwd"),
        )
        assertEquals(
            listOf(InlineSegment.Plain("xhttps://example.com awww.example.com")),
            parseInlineSegments("xhttps://example.com awww.example.com"),
        )
    }

    @Test
    fun `complete http inline code and safe link schemes use the desktop contract`() {
        val local = "http://127.0.0.1:3199/?demo=1"
        val remote = "https://example.com/preview?q=one%20two#result"
        assertEquals(local, inlineCodeHttpUrl(local))
        assertEquals(remote, inlineCodeHttpUrl(remote))
        assertEquals("https://example.com", safeLinkUrl(" https://example.com "))
        assertEquals("mailto:user@example.com", safeLinkUrl("mailto:user@example.com"))
        assertNull(inlineCodeHttpUrl("curl $local"))
        assertNull(inlineCodeHttpUrl("javascript:alert(1)"))
        assertNull(inlineCodeHttpUrl("mailto:dev@example.com"))
        assertNull(inlineCodeHttpUrl("  $local  "))
        assertNull(inlineCodeHttpUrl("http://"))
        assertNull(safeLinkUrl("javascript:alert(1)"))
        assertNull(safeLinkUrl("file:///etc/passwd"))
        assertNull(safeLinkUrl("mailto:"))
        assertNull(safeLinkUrl("mailto:user name@example.com"))
    }

    // ---- safeHttpUrl ----------------------------------------------------------

    @Test
    fun safeHttpUrlAcceptsHttpAndHttps() {
        assertEquals("https://example.com", safeHttpUrl("https://example.com"))
        assertEquals("http://localhost:3080", safeHttpUrl("http://localhost:3080"))
        assertEquals("https://example.com/path?q=1", safeHttpUrl("  https://example.com/path?q=1  "))
    }

    @Test
    fun safeHttpUrlRejectsOtherSchemes() {
        assertNull(safeHttpUrl("javascript:alert(1)"))
        assertNull(safeHttpUrl("file:///etc/passwd"))
        assertNull(safeHttpUrl("ftp://example.com"))
        assertNull(safeHttpUrl("mailto:user@example.com"))
        assertNull(safeHttpUrl(""))
    }

    @Test
    fun safeHttpUrlRejectsEmptyAndWhitespace() {
        assertNull(safeHttpUrl(""))
        assertNull(safeHttpUrl("   "))
    }

    // ---- Tables and math ------------------------------------------------------

    @Test
    fun tableCellKeepsPipeInsideMathAndCode() {
        val blocks = parseMarkdown(
            "| a | b |\n|---|---|\n| $\\left| x \\right| \\le 1$ | `a|b` |",
        )
        val table = blocks[0] as MdBlock.Table
        val row = table.rows.single()
        assertEquals("$\\left| x \\right| \\le 1$", row[0])
        assertEquals("`a|b`", row[1])
    }

    @Test
    fun tableRowDropsCellsPastTheHeader() {
        val blocks = parseMarkdown("| a | b |\n|---|---|\n| 1 | 2 | 3 |")
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf("1", "2"), table.rows.single())
    }
}
