package com.labteto.dshmobile.core.markdown

import kotlin.text.CharCategory

/**
 * GFM autolink literals for the chat renderer, matching DSH's web and desktop Markdown grammar.
 *
 * The GFM extension recognises bare `http(s)` URLs, `www.` domains and email addresses, and DSH
 * additionally ends a literal before CJK punctuation/symbols and astral emoji. Angle-bracket
 * autolinks and complete HTTP(S) inline code are handled alongside the same supported schemes.
 * Code spans that are not entirely a URL and math are never promoted.
 */

private val ABSOLUTE_HTTP_URL = Regex("""^https?://[^\s<>/?#]+(?:[/?#][^\s<>]*)?$""", RegexOption.IGNORE_CASE)

private const val URL_TRAILING_PUNCTUATION = "!\"'*.,:;?_~]"

/** An http(s) link or a mailto address; other schemes stay inert. */
fun safeLinkUrl(raw: String): String? {
    val url = raw.trim()
    if (url.isEmpty()) return null
    if (safeHttpUrl(url) != null) return url
    if (!url.startsWith("mailto:", ignoreCase = true)) return null
    if (url.any { it.isWhitespace() }) return null
    if (url.substring("mailto:".length).isEmpty()) return null
    return url
}

/** The complete absolute HTTP(S) URL of an inline-code token, or null when it is not one. */
fun inlineCodeHttpUrl(raw: String): String? {
    if (raw.isEmpty() || raw.trim() != raw) return null
    return raw.takeIf { ABSOLUTE_HTTP_URL.matches(it) }
}

private data class AutolinkMatch(val end: Int, val segment: InlineSegment.Link)

/** Split plain text at autolink literals, leaving everything else as ordinary [InlineSegment.Plain]. */
internal fun linkifyPlainText(text: String): List<InlineSegment> {
    if (text.isEmpty()) return emptyList()
    val segments = mutableListOf<InlineSegment>()
    var plainStart = 0
    var cursor = 0
    while (cursor < text.length) {
        val match = autolinkAt(text, cursor)
        if (match == null) {
            cursor++
            continue
        }
        if (cursor > plainStart) segments += InlineSegment.Plain(text.substring(plainStart, cursor))
        segments += match.segment
        cursor = match.end
        plainStart = match.end
    }
    if (plainStart < text.length) segments += InlineSegment.Plain(text.substring(plainStart))
    return segments
}

private fun autolinkAt(text: String, start: Int): AutolinkMatch? {
    return angleLinkAt(text, start)
        ?: emailLinkAt(text, start)
        ?: urlLinkAt(text, start)
}

/** `<https://…>` and `<mailto:…>`; CommonMark autolinks allow punctuation inside the angle. */
private fun angleLinkAt(text: String, start: Int): AutolinkMatch? {
    if (text[start] != '<') return null
    val close = text.indexOf('>', start + 1)
    if (close <= start + 1) return null
    val inner = text.substring(start + 1, close)
    if (inner.any { it.isWhitespace() || it == '<' }) return null
    val url = when {
        inner.startsWith("http://", ignoreCase = true) || inner.startsWith("https://", ignoreCase = true) ->
            inlineCodeHttpUrl(inner)
        inner.startsWith("mailto:", ignoreCase = true) -> safeLinkUrl(inner)
        else -> null
    } ?: return null
    return AutolinkMatch(close + 1, InlineSegment.Link(inner, url))
}

private fun emailLinkAt(text: String, start: Int): AutolinkMatch? {
    if (!isEmailAtext(text[start])) return null
    if (start > 0) {
        val previous = text[start - 1]
        if (previous == '/' || isEmailAtext(previous)) return null
    }
    var cursor = start
    while (cursor < text.length && isEmailAtext(text[cursor])) cursor++
    if (cursor == start || cursor >= text.length || text[cursor] != '@') return null
    cursor++
    val domainStart = cursor
    var dots = 0
    var labelStart = cursor
    while (cursor < text.length) {
        val ch = text[cursor]
        when {
            isEmailDomainChar(ch) -> cursor++
            ch == '.' -> {
                if (cursor == domainStart) return null
                if (cursor + 1 >= text.length || !isEmailDomainChar(text[cursor + 1])) break
                dots++
                cursor++
                labelStart = cursor
            }
            else -> break
        }
    }
    if (dots == 0 || cursor <= labelStart) return null
    val email = text.substring(start, cursor)
    return AutolinkMatch(cursor, InlineSegment.Link(email, "mailto:$email"))
}

private fun urlLinkAt(text: String, start: Int): AutolinkMatch? {
    val scheme = when {
        text.startsWith("https://", start, ignoreCase = true) -> 8
        text.startsWith("http://", start, ignoreCase = true) -> 7
        else -> 0
    }
    if (scheme > 0) {
        if (start > 0 && isAsciiAlpha(text[start - 1])) return null
        return scanUrl(text, start, start + scheme, urlPrefix = "")
    }
    if (!text.startsWith("www.", start, ignoreCase = true)) return null
    if (start > 0) {
        val previous = text[start - 1]
        if (isAsciiAlnum(previous) || previous == '.') return null
    }
    return scanUrl(text, start, start + 4, urlPrefix = "http://")
}

private fun scanUrl(text: String, start: Int, bodyStart: Int, urlPrefix: String): AutolinkMatch? {
    if (!isHostStart(text, bodyStart)) return null
    var end = bodyStart
    while (end < text.length) {
        val codePoint = codePointAt(text, end)
        if (isUrlEnd(codePoint)) break
        end += if (codePoint > 0xFFFF) 2 else 1
    }
    end = trimUrlTrail(text, bodyStart, end)
    if (end <= bodyStart) return null
    val display = text.substring(start, end)
    return AutolinkMatch(end, InlineSegment.Link(display, urlPrefix + display))
}

private fun trimUrlTrail(text: String, start: Int, end: Int): Int {
    var end = end
    while (end > start) {
        val last = text[end - 1]
        if (last == ')') {
            var open = 0
            var close = 0
            for (index in start until end) {
                when (text[index]) {
                    '(' -> open++
                    ')' -> close++
                }
            }
            if (close > open) {
                end--
                continue
            }
            break
        }
        if (last in URL_TRAILING_PUNCTUATION) {
            end--
            continue
        }
        break
    }
    return end
}

private fun isHostStart(text: String, index: Int): Boolean {
    if (index >= text.length) return false
    val codePoint = codePointAt(text, index)
    if (codePoint <= 0x7F) return isAsciiAlnum(codePoint.toChar())
    if (codePoint > 0xFFFF) return !isAstralSymbol(codePoint)
    return isUrlCategory(Char(codePoint).category)
}

private fun isUrlEnd(codePoint: Int): Boolean {
    if (codePoint <= 0x20 || codePoint == 0x7F) return true
    if (codePoint < 0x80) return codePoint == '<'.code || codePoint == '>'.code
    if (codePoint > 0xFFFF) return isAstralSymbol(codePoint)
    return !isUrlCategory(Char(codePoint).category)
}

private fun isUrlCategory(category: CharCategory): Boolean = when (category) {
    CharCategory.UPPERCASE_LETTER,
    CharCategory.LOWERCASE_LETTER,
    CharCategory.TITLECASE_LETTER,
    CharCategory.MODIFIER_LETTER,
    CharCategory.OTHER_LETTER,
    CharCategory.NON_SPACING_MARK,
    CharCategory.ENCLOSING_MARK,
    CharCategory.COMBINING_SPACING_MARK,
    CharCategory.DECIMAL_DIGIT_NUMBER,
    CharCategory.LETTER_NUMBER,
    CharCategory.OTHER_NUMBER -> true
    else -> false
}

/** The supplementary planes DSH treats as punctuation/symbols rather than URL text. */
private fun isAstralSymbol(codePoint: Int): Boolean =
    codePoint in 0x1F000..0x1FAFF ||
        codePoint in 0x10100..0x1010F ||
        codePoint in 0x1D100..0x1D1FF ||
        codePoint in 0x1D300..0x1D35F ||
        codePoint in 0x1D800..0x1DAAF

private fun codePointAt(text: String, index: Int): Int {
    val high = text[index]
    if (high.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
        return 0x10000 + ((high.code - 0xD800) shl 10) + (text[index + 1].code - 0xDC00)
    }
    return high.code
}

private fun isEmailAtext(ch: Char): Boolean =
    ch == '+' || ch == '-' || ch == '.' || ch == '_' || isAsciiAlnum(ch)

private fun isEmailDomainChar(ch: Char): Boolean = ch == '-' || ch == '_' || isAsciiAlnum(ch)

private fun isAsciiAlpha(ch: Char): Boolean = ch in 'A'..'Z' || ch in 'a'..'z'

private fun isAsciiAlnum(ch: Char): Boolean = isAsciiAlpha(ch) || ch in '0'..'9'
