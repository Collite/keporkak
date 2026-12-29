package kp.tui

/**
 * [text] with every character that is not shown as itself written out, in the form `kp show` has for it (`printable`, kp-daemon's
 * `Views.kt`): the controls, the format characters — among them those that reorder text — and the two separators. A backslash is
 * left alone: the office has escaped its lines already, and its escapes are to be read as it wrote them.
 */
internal fun escaped(text: String): String =
    if (text.none { it.category in UNPRINTED }) text
    else buildString { for (c in text) if (c.category in UNPRINTED) append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c) }

private val UNPRINTED = setOf(CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)
