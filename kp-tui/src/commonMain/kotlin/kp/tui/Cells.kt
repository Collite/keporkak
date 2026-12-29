package kp.tui

/** Cuts a text to a number of cells. Natively it is the terminal layer's; [plainCut] is the module's own. */
typealias Cut = (text: String, cells: Int) -> String

/** For the specs and `--print`: a code point is one cell, one of the wide East Asian ranges two. */
val plainCut: Cut = { text, cells ->
    var used = 0
    var end = 0
    while (end < text.length) {
        val next = if (text[end].isHighSurrogate() && end + 1 < text.length && text[end + 1].isLowSurrogate()) 2 else 1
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
