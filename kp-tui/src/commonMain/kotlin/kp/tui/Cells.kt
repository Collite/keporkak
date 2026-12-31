package kp.tui

/** Cuts a text to a number of cells. Natively it is [cutBy] the terminal layer's widths; [plainCut] is the module's own. */
typealias Cut = (text: String, cells: Int) -> String

/**
 * As much of [text] as fits into so many [cells], where a text has the [width] that is counted for it. A sign is not parted from what is
 * written over it or joined to it: whatever comes after a sign and takes no cell more belongs to it. A joined sign that is counted
 * wider half-way than at its beginning can be cut there, at the edge; no line is counted wider than the cells for that.
 */
fun cutBy(text: String, cells: Int, width: (String) -> Int): String {
    var used = 0
    var at = 0
    while (at < text.length) {
        var end = at + units(text, at)
        // Two plain characters in a row are two cells: there is nothing to ask.
        val own = if (text[at] in PLAIN && (end == text.length || text[end] in PLAIN)) 1 else width(text.substring(at, end))
        while (end < text.length && text[end] !in PLAIN && end - at < LONGEST_SIGN) {
            val more = end + units(text, end)
            if (width(text.substring(at, more)) > own) break
            end = more
        }
        if (used + own > cells) return text.substring(0, at)
        used += own
        at = end
    }
    return text
}

private val PLAIN = ' '..'~'

/** A family of four with a colour of skin each has 19 characters. What is longer is no sign; it is cut where it stands. */
private const val LONGEST_SIGN = 32

/** How many characters the code point has that stands here. */
private fun units(text: String, at: Int): Int = if (text[at].isHighSurrogate() && at + 1 < text.length && text[at + 1].isLowSurrogate()) 2 else 1

/** For the specs and `--print`: a code point is one cell, one of the wide East Asian ranges two. */
val plainCut: Cut = { text, cells ->
    var used = 0
    var end = 0
    while (end < text.length) {
        val next = units(text, end)
        used += if (wide(codePoint(text, end, next))) 2 else 1
        if (used > cells) break
        end += next
    }
    text.substring(0, end)
}

private fun codePoint(text: String, at: Int, units: Int): Int =
    if (units == 1) text[at].code else 0x10000 + ((text[at].code - 0xD800) shl 10) + (text[at + 1].code - 0xDC00)

private val WIDE = listOf(0x1100..0x115F, 0x2E80..0x303E, 0x3041..0xA4CF, 0xA960..0xA97F, 0xAC00..0xD7A3, 0xF900..0xFAFF, 0xFE30..0xFE6F, 0xFF00..0xFF60, 0xFFE0..0xFFE6, 0x20000..0x3FFFD)

private fun wide(codePoint: Int): Boolean = WIDE.any { codePoint in it }
