package kp.tui

/** The longest line that is read; a longer one is no frame of an office that is well. */
internal const val LONGEST_LINE = 1 shl 20

/** What a pipe has brought and is no whole line yet; [over]: it is of a line longer than [LONGEST_LINE], whose rest is passed over. */
class Rest(internal val bytes: ByteArray = ByteArray(0), internal val over: Boolean = false)

/** The lines a pipe has brought to their end, what is left, and whether one of the lines was too long and is not among them. */
class Pieces(val lines: List<String>, val rest: Rest, val tooLong: Boolean)

/**
 * The bytes a pipe has brought, after what was left of the last time. A pipe breaks a line anywhere, also inside a character: only
 * a whole line is read as text. [ended]: nothing comes after these, and what is left is a line too.
 */
fun pieces(rest: Rest, came: ByteArray, ended: Boolean = false): Pieces {
    val lines = ArrayList<String>()
    var left = rest
    var tooLong = false
    var from = 0
    while (from < came.size) {
        val end = came.indexOf('\n'.code.toByte(), from)
        val until = if (end < 0) came.size else end
        val more = left.bytes.size + until - from
        val over = left.over || more > LONGEST_LINE
        if (over && !left.over) tooLong = true
        left = Rest(if (over) ByteArray(0) else left.bytes + came.copyOfRange(from, until), over)
        if (end < 0) break
        if (!over) lines += left.bytes.decodeToString()
        left = Rest()
        from = end + 1
    }
    if (ended && left.bytes.isNotEmpty()) lines += left.bytes.decodeToString()
    return Pieces(lines, if (ended) Rest() else left, tooLong)
}

private fun ByteArray.indexOf(byte: Byte, from: Int): Int = (from until size).firstOrNull { this[it] == byte } ?: -1
