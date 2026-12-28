package com.labteto.dshmobile.core.markdown

/**
 * Block-level Markdown parser, pure JVM (no Android imports) so the chat
 * renderer's parsing is unit-testable in :core.
 *
 * Supports: fenced code blocks, # through #### headings, bullet and ordered
 * lists (nested by indentation), blockquotes, horizontal rules, GFM pipe
 * tables with per-column alignment, and paragraphs. Inline markup — **bold**,
 * *italic*, ~~strikethrough~~, `code`, [links](url), and bare GFM autolinks —
 * is parsed into segments the UI layer styles.
 *
 * The parser is deterministic and line-based; unknown constructs fall through
 * to paragraphs rather than being dropped.
 */

// ---- Blocks -----------------------------------------------------------------

sealed interface MdBlock {
    data class Paragraph(val lines: List<String>) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock

    /**
     * [text] is the item content without its marker; [indent] is nesting depth (0 = top).
     * [checked] is non-null for task-list items (`- [x] done`, `- [ ] todo`).
     * [ordered] says whether the parent list is numbered or bulleted — a renderer needs it to
     * pick the marker, and the parser is the only layer that knows which grammar rule matched.
     */
    data class ListItem(
        val text: String,
        val indent: Int,
        val checked: Boolean? = null,
        val ordered: Boolean = false,
    ) : MdBlock
    /**
     * A quote holds blocks, not lines: display math, fenced code and tables inside one would
     * otherwise be flattened into styled text. Nested quotes fall out of the same parse.
     */
    data class Blockquote(val blocks: List<MdBlock>) : MdBlock
    data class Code(val lang: String?, val code: String) : MdBlock
    object HorizontalRule : MdBlock

    /**
     * Display math: [tex] is what stood between `$$…$$` or `\[…\]`, on one line or across several.
     * A block whose closing delimiter never arrives is not math — it degrades to ordinary text,
     * like everything else this parser cannot make sense of.
     */
    data class Math(val tex: String) : MdBlock

    enum class Alignment { LEFT, CENTER, RIGHT }

    /**
     * [header] and each row of [rows] are cell strings in source order.
     * [alignments] has one entry per column; missing entries default to LEFT.
     */
    data class Table(
        val header: List<String>,
        val rows: List<List<String>>,
        val alignments: List<Alignment>,
    ) : MdBlock
}

// ---- Inline segments ----------------------------------------------------------

sealed interface InlineSegment {
    data class Plain(val text: String) : InlineSegment

    /**
     * Emphasis keeps what it wraps as segments rather than as one string: the content between the
     * markers follows the same grammar as the line around it, so a formula written inside bold is
     * still a formula. Holding it as text is what used to print a `**随 $M$ 增长**` reply with its
     * dollars showing — the styling layer had nothing left to recognise.
     */
    data class Bold(val segments: List<InlineSegment>) : InlineSegment
    data class Italic(val segments: List<InlineSegment>) : InlineSegment
    data class Strikethrough(val segments: List<InlineSegment>) : InlineSegment
    data class Code(val text: String) : InlineSegment
    data class Link(val text: String, val url: String) : InlineSegment

    /** Inline math: `[tex]` was written between `$…$`, `$$…$$` or `\(…\)`. */
    data class Math(val tex: String) : InlineSegment
}

// ---- Parser -------------------------------------------------------------------

private val HEADING_REGEX = Regex("^(#{1,4})\\s+(.*)$")
private val ORDERED_MARKER_REGEX = Regex("(?m)^\\s*\\d+[.)]\\s+")
private val BULLET_MARKER_REGEX = Regex("(?m)^\\s*[-*+]\\s+")
private val HR_REGEX = Regex("^\\s{0,3}([-*_])\\s*(?:\\1\\s*){2,}$")
private val TASK_REGEX = Regex("^\\[([ xX])]\\s+(.*)$")

fun parseMarkdown(markdown: String): List<MdBlock> {
    val parsed = mutableListOf<MdBlock>()
    val lines = markdown.replace("\r\n", "\n").split("\n")
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        // Display math is recognised before the block grammar because its delimiters are the only
        // thing that can span lines without being a list, a table or a fence.
        val math = readDisplayMath(lines, i)
        if (math != null) {
            parsed += MdBlock.Math(math.first)
            i = math.second
            continue
        }
        when {
            trimmed.startsWith("```") -> {
                val lang = trimmed.removePrefix("```").trim().ifEmpty { null }
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    code.append(lines[i]).append('\n')
                    i++
                }
                i++ // skip closing fence (or run off the end)
                parsed += MdBlock.Code(lang, code.toString().trimEnd('\n'))
            }
            HR_REGEX.matches(trimmed) -> {
                parsed += MdBlock.HorizontalRule
                i++
            }
            HEADING_REGEX.matches(trimmed) -> {
                val match = HEADING_REGEX.matchEntire(trimmed)!!
                parsed += MdBlock.Heading(match.groupValues[1].length, headingText(match.groupValues[2]))
                i++
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") -> {
                while (i < lines.size && isListLine(lines[i], ordered = false)) {
                    parsed += listLine(lines[i], ordered = false)
                    i++
                }
            }
            ORDERED_MARKER_REGEX.containsMatchIn(trimmed) -> {
                while (i < lines.size && isListLine(lines[i], ordered = true)) {
                    parsed += listLine(lines[i], ordered = true)
                    i++
                }
            }
            trimmed.startsWith(">") -> {
                val quote = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    quote += lines[i].trim().removePrefix(">").trim()
                    i++
                }
                parsed += MdBlock.Blockquote(parseMarkdown(quote.joinToString("\n")))
            }
            trimmed.startsWith("|") && lines.getOrNull(i + 1)?.let { isTableSeparator(it) } == true -> {
                val headerCells = splitTableRow(trimmed)
                val alignments = parseAlignments(splitTableRow(lines[i + 1]), headerCells.size)
                i += 2 // header + separator
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                    rows += splitTableRow(lines[i].trim(), headerCells.size)
                    i++
                }
                parsed += MdBlock.Table(headerCells, rows, alignments)
            }
            line.isBlank() -> i++
            else -> {
                val para = mutableListOf(line.trim())
                i++
                while (i < lines.size && lines[i].isNotBlank() && !isSpecialLine(lines[i])) {
                    para += lines[i].trim()
                    i++
                }
                parsed += MdBlock.Paragraph(para)
            }
        }
    }
    return parsed
}

/**
 * Reads a display-math block starting at [start], or null when this line does not open one.
 *
 * Only two shapes count, because both are unambiguous and neither can swallow the text around
 * them: a delimiter alone on its line, closed by the matching delimiter alone on a later line;
 * or the whole formula on one line, `$$…$$`, with nothing after it. Anything else — an opening
 * `$$` that never closes, `$$x$$ and then some prose` — stays ordinary text.
 *
 * @return the TeX and the index of the first line after the block.
 */
private fun readDisplayMath(lines: List<String>, start: Int): Pair<String, Int>? {
    val line = lines[start].trim()
    for ((open, close) in listOf("$$" to "$$", "\\[" to "\\]")) {
        if (line == open) {
            var end = start + 1
            while (end < lines.size && lines[end].trim() != close) end++
            if (end >= lines.size) return null
            val tex = lines.subList(start + 1, end).joinToString("\n").trim()
            return if (tex.isEmpty()) null else tex to end + 1
        }
        if (line.length > open.length + close.length && line.startsWith(open) && line.endsWith(close)) {
            val tex = line.substring(open.length, line.length - close.length).trim()
            return if (tex.isEmpty()) null else tex to start + 1
        }
    }
    return null
}

/** `:---` → LEFT, `:--:` → CENTER, `---:` → RIGHT; anything else → LEFT. */
private fun parseAlignments(separatorCells: List<String>, columnCount: Int): List<MdBlock.Alignment> =
    List(columnCount) { index ->
        val cell = separatorCells.getOrNull(index).orEmpty()
        when {
            cell.startsWith(":") && cell.endsWith(":") && cell.length >= 2 -> MdBlock.Alignment.CENTER
            cell.endsWith(":") -> MdBlock.Alignment.RIGHT
            else -> MdBlock.Alignment.LEFT
        }
    }

private fun headingText(raw: String): String = raw.trim().trimEnd('#').trim()

private fun isListLine(line: String, ordered: Boolean): Boolean {
    val trimmed = line.trimStart()
    return if (ordered) ORDERED_MARKER_REGEX.containsMatchIn(trimmed)
    else trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")
}

private fun listLine(line: String, ordered: Boolean): MdBlock.ListItem {
    val indent = line.length - line.trimStart().length
    var content = if (ordered) {
        ORDERED_MARKER_REGEX.replace(line.trim(), "")
    } else {
        line.trimStart().removePrefix("- ").removePrefix("* ").removePrefix("+ ")
    }
    // Task-list items: `- [x] done` or `1. [ ] todo`
    val task = TASK_REGEX.matchEntire(content.trim())
    if (task != null) {
        content = task.groupValues[2].trim()
        return MdBlock.ListItem(
            content,
            indent / 2,
            checked = task.groupValues[1].lowercase() == "x",
            ordered = ordered,
        )
    }
    return MdBlock.ListItem(content.trim(), indent / 2, ordered = ordered)
}

private fun isSpecialLine(line: String): Boolean {
    val trimmed = line.trimStart()
    return trimmed.startsWith("```") ||
        trimmed.startsWith("$$") ||
        trimmed.startsWith("\\[") ||
        HR_REGEX.matches(trimmed) ||
        HEADING_REGEX.matches(trimmed) ||
        trimmed.startsWith("- ") ||
        trimmed.startsWith("* ") ||
        trimmed.startsWith("+ ") ||
        ORDERED_MARKER_REGEX.containsMatchIn(trimmed) ||
        trimmed.startsWith(">") ||
        (trimmed.startsWith("|") && isTableSeparator(line))
}

/** A separator row is only pipes, dashes, colons and spaces — at least one dash. */
private fun isTableSeparator(line: String): Boolean {
    val trimmed = line.trim()
    if (!trimmed.contains('-')) return false
    return trimmed.replace(Regex("[|:\\-\\s]"), "").isEmpty()
}

/**
 * Splits `| a | b | c |` into the three cell strings, trimming each.
 *
 * A `|` that belongs to the cell's own content is not a separator: `\\|` is an escaped pipe, and a
 * pipe inside `$…$` or a backtick span is part of the formula or the code — a matrix or `\\left|`
 * in a cell would otherwise split the row into columns that do not exist.
 *
 * [expectedCount] pads short rows with empty cells so every row lines up under the header (a
 * harness may truncate trailing empty cells), and drops the ones past it, which is what the GFM
 * tables every other client draws do.
 */
private fun splitTableRow(line: String, expectedCount: Int? = null): List<String> {
    val trimmed = line.trim().removePrefix("|").removeSuffix("|")
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    var math = false
    var code = false
    var i = 0
    while (i < trimmed.length) {
        val c = trimmed[i]
        val next = trimmed.getOrNull(i + 1)
        when {
            c == '\\' && next == '|' -> {
                cell.append('|')
                i += 2
            }
            c == '`' -> {
                code = !code
                cell.append(c)
                i++
            }
            c == '$' && !code -> {
                math = !math
                cell.append(c)
                i += if (next == '$') 2 else 1
                if (next == '$') cell.append('$')
            }
            c == '|' && !math && !code -> {
                cells += cell.toString().trim()
                cell.clear()
                i++
            }
            else -> {
                cell.append(c)
                i++
            }
        }
    }
    cells += cell.toString().trim()
    val padded = when {
        expectedCount == null -> cells
        cells.size < expectedCount -> cells + List(expectedCount - cells.size) { "" }
        cells.size > expectedCount -> cells.take(expectedCount)
        else -> cells
    }
    return padded
}

// ---- Inline parser -------------------------------------------------------------

fun parseInlineSegments(text: String): List<InlineSegment> {
    val segments = mutableListOf<InlineSegment>()
    val sb = StringBuilder()
    var i = 0
    fun flush() {
        if (sb.isNotEmpty()) {
            segments.addAll(linkifyPlainText(sb.toString()))
            sb.clear()
        }
    }
    while (i < text.length) {
        when {
            text.startsWith("`", i) -> {
                val end = text.indexOf('`', i + 1)
                if (end != -1) {
                    flush()
                    segments += InlineSegment.Code(text.substring(i + 1, end))
                    i = end + 1
                } else {
                    sb.append(text[i]); i++
                }
            }
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end != -1 && end > i + 2) {
                    flush()
                    segments += InlineSegment.Bold(parseInlineSegments(text.substring(i + 2, end)))
                    i = end + 2
                } else {
                    sb.append(text[i]); i++
                }
            }
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end != -1 && end > i + 2) {
                    flush()
                    segments += InlineSegment.Strikethrough(parseInlineSegments(text.substring(i + 2, end)))
                    i = end + 2
                } else {
                    sb.append(text[i]); i++
                }
            }
            text.startsWith("*", i) -> {
                val end = text.indexOf('*', i + 1)
                // A space right after the opener is not an emphasis marker
                // (e.g. "2 * 3" stays literal).
                if (end != -1 && end > i + 1 && text[i + 1] != ' ') {
                    flush()
                    segments += InlineSegment.Italic(parseInlineSegments(text.substring(i + 1, end)))
                    i = end + 1
                } else {
                    sb.append(text[i]); i++
                }
            }
            text.startsWith("[", i) -> {
                val close = text.indexOf("](", i + 1)
                if (close != -1) {
                    val end = text.indexOf(')', close + 2)
                    if (end != -1) {
                        flush()
                        segments += InlineSegment.Link(text.substring(i + 1, close), text.substring(close + 2, end))
                        i = end + 1
                    } else {
                        sb.append(text[i]); i++
                    }
                } else {
                    sb.append(text[i]); i++
                }
            }
            text.startsWith("\\(", i) || text.startsWith("\\[", i) -> {
                val close = if (text.startsWith("\\(", i)) "\\)" else "\\]"
                val end = text.indexOf(close, i + 2)
                if (end > i + 2) {
                    flush()
                    segments += InlineSegment.Math(text.substring(i + 2, end).trim())
                    i = end + 2
                } else {
                    sb.append(text[i]); i++
                }
            }
            text.startsWith("\\$", i) -> {
                // An escaped dollar is a dollar: `\$5` is a price, never the start of a formula.
                sb.append('$'); i += 2
            }
            text.startsWith("$", i) -> {
                val math = readInlineMath(text, i)
                if (math != null) {
                    flush()
                    segments += InlineSegment.Math(math.first)
                    i = math.second
                } else {
                    sb.append(text[i]); i++
                }
            }
            else -> {
                sb.append(text[i]); i++
            }
        }
    }
    flush()
    return segments
}

/**
 * Reads inline math at [start], or null when the dollar there is just a dollar.
 *
 * The two rules are the ones that keep prices readable: nothing may follow the opening `$` except
 * the formula itself, and the closing `$` may not be preceded by a space. So `costs $5 and $10`
 * stays prose — its only candidate pair ends on a space — while `$x^2$` is math. `$$…$$` works too,
 * for a display formula a model put in the middle of a sentence.
 *
 * @return the TeX and the index just past the closing delimiter.
 */
private fun readInlineMath(text: String, start: Int): Pair<String, Int>? {
    val marker = if (text.startsWith("$$", start)) "$$" else "$"
    val from = start + marker.length
    if (from >= text.length || text[from].isWhitespace()) return null
    val end = text.indexOf(marker, from)
    if (end <= from) return null
    val tex = text.substring(from, end)
    if (tex.last().isWhitespace()) return null
    return tex to end + marker.length
}

// ---- URL safety -----------------------------------------------------------------

/**
 * A URL worth opening: http(s) only, so a harness reply cannot smuggle another scheme out.
 * Returns the trimmed URL if it is safe, null otherwise.
 */
fun safeHttpUrl(raw: String): String? {
    val url = raw.trim()
    if (url.isEmpty()) return null
    val lower = url.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
    return url
}
