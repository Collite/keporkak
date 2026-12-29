package kp.tui

/** The lines to show, and which of them is the cursor's row. */
data class Drawn(val lines: List<String>, val cursor: Int?)

/**
 * The screen of [state] at [size]: the top, the body, the foot, the last always on the last line. [times] has for each office the
 * time its last head was made, as this machine's clock shows it ([times]). No line is wider than [size] and none is wrapped.
 */
fun screen(state: State, size: Size, cut: Cut, times: List<String?>): Drawn {
    val top = top(state, size.width, cut, times).map { cut(it, size.width) }
    val foot = listOf(cut(state.said.orEmpty(), size.width), cut(foot(state), size.width))
    val room = (size.height - top.size - 1 - foot.size).coerceAtLeast(0)
    val body = state.body(state.here)
    val at = cursorLine(state, body)
    // The window follows the cursor, which stands in its middle but at the two ends of the list.
    val from = if (at == null) 0 else (at - room / 2).coerceIn(0, (body.size - room).coerceAtLeast(0))
    val shown = body.drop(from).take(room).mapIndexed { index, line -> cut(marked(line, from + index == at), size.width) }
    val lines = top + "" + shown + List(room - shown.size) { "" } + foot
    return Drawn(lines.take(size.height), at?.let { it - from + top.size + 1 }?.takeIf { room > 0 })
}

private fun marked(line: Line, here: Boolean): String = if (line.row == null) line.text else (if (here) CURSOR else BESIDE) + line.text

/** The line of the body the cursor is on: null when there is no row for it. */
private fun cursorLine(state: State, body: List<Line>): Int? {
    val stops = body.indices.filter { body[it].id != null }
    return stops.getOrNull(state.here.cursor.place)
}

/** The keys that do something here and on this row, in the drawings' order. */
private fun foot(state: State): String {
    state.typing?.let { return it.sign + it.text }
    val row = stopLines(state.body(state.here)).getOrNull(state.here.cursor.place)?.row
    return listOfNotNull(
        "<enter> open".takeIf { row?.enter != null },
        "<d> what kp prints".takeIf { row?.prints != null },
        "<l> transcript".takeIf { row?.transcript != null },
        *row?.hands.orEmpty().map { "<${it.key}> ${it.name}" }.toTypedArray(),
        "<:> kind",
        "</> narrow".takeIf { row != null },
        "<esc> back".takeIf { state.stack.size > 1 },
        "<?> keys",
    ).joinToString("   ")
}
