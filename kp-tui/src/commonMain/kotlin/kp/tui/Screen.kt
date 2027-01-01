package kp.tui

/** The lines to show, and which of them is the cursor's row. */
data class Drawn(val lines: List<String>, val cursor: Int?)

/**
 * The screen of [state] at [size]: the top, the body, the foot, the last always on the last line. [times] has for each office the
 * time its last head was made, as this machine's clock shows it ([times]). No line is wider than [size] and none is wrapped.
 */
fun screen(state: State, size: Size, cut: Cut, times: List<String?>): Drawn {
    // The one way a text of an office, or of anybody, comes to the screen: escaped, then cut.
    fun shown(text: String): String = cut(escaped(text), size.width)
    val top = top(state, times) { shown(it) == escaped(it) }.map(::shown)
    val foot = listOf(state.said ?: state.followed().orEmpty(), foot(state)).map(::shown)
    val room = (size.height - top.size - 1 - foot.size).coerceAtLeast(0)
    val body = state.body(state.here, times)
    val stops = stopLines(state.here.on, body)
    val at = stops.getOrNull(state.here.cursor.place)?.let { stop -> body.indexOfFirst { it === stop } }
    // A page is shown from its place on; elsewhere the cursor stands in the window's middle, but at the two ends of the list.
    val from = if (at == null) 0 else (if (state.here.on.page) at else at - room / 2).coerceIn(0, (body.size - room).coerceAtLeast(0))
    val window = body.drop(from).take(room).mapIndexed { index, line -> shown(marked(line, from + index == at)) }
    // On a terminal too low for all of it the body goes first, then the empty line, then what is said, then the keys.
    val under = foot.takeLast((size.height - top.size).coerceIn(0, foot.size))
    val lines = top + (listOf("") + window + List(room - window.size) { "" }).take((size.height - top.size - under.size).coerceAtLeast(0)) + under
    return Drawn(lines.take(size.height), at?.takeIf { body[it].id != null && room > 0 }?.let { it - from + top.size + 1 })
}

private fun marked(line: Line, here: Boolean): String = if (line.row == null && line.id == null) line.text else (if (here && line.id != null) CURSOR else BESIDE) + line.text

/** Of a transcript whose end is not kept in sight: why. */
private fun State.followed(): String? = (here.on as? On.Asked)?.let {
    when {
        it.ended != null -> "it is no longer followed: kp ended with ${it.ended}"
        it.runs && !it.follows -> "it is not followed: what is written now comes below"
        else -> null
    }
}

/** The keys that do something here and on this row, in the drawings' order. */
private fun foot(state: State): String {
    state.typing?.let { return it.sign + it.text }
    val line = state.row
    val row = line?.row
    return listOfNotNull(
        "<enter> open".takeIf { row.leads() != null || line?.opens != null },
        "<d> what kp prints".takeIf { row?.prints != null },
        "<l> transcript".takeIf { row?.transcript != null },
        *state.hands.map { "<${it.key}> ${it.name}" }.toTypedArray(),
        "<end> follow".takeIf { (state.here.on as? On.Asked)?.let { it.runs && !it.follows } == true },
        "<:> kind",
        "</> narrow".takeIf { state.narrows },
        "<0> all offices".takeIf { state.numbers && state.scope != null },
        "<1> to <${minOf(state.offices.size, 9)}> one office".takeIf { state.numbers },
        (if (state.here.narrow != null) "<esc> all rows" else "<esc> back").takeIf { state.here.narrow != null || state.stack.size > 1 },
        "<?> keys".takeIf { state.here.on != On.Keys },
    ).joinToString("   ")
}
