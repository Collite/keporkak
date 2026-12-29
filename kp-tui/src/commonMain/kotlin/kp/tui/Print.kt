package kp.tui

/** Exit 1: `--print` was given no such view. */
const val NO_VIEW = 1

/** The last word of `--print` that means: the office is on the standard input, one frame a line, as `kp feed` prints them. */
internal const val ON_INPUT = "-"

/**
 * `kp-tui --print <view> [<word>…] -`: the screen of that view after the frames of [input], without its foot and uncut, through the
 * same [update] and [screen] as on a terminal.
 */
internal fun printed(words: List<String>, input: List<String>, offset: (Long) -> Int): Entry {
    val heard = input.fold(started(listOf(ON_INPUT), Size(Int.MAX_VALUE, 0))) { state, line -> update(state, Event.Heard(0, line)).state }
    val office = heard.offices.single()
    val name = words.joinToString(" ")
    if (office.otherFeed != null) return Entry(err = "$PROGRAM: ${escaped(silent(office))}\n", exit = NO_VIEW)
    val view = office.views[name] ?: return Entry(err = "$PROGRAM: the frames hold no view ${escaped(name)}\n", exit = NO_VIEW)
    val on = when {
        office.hello?.goes?.get(name) == FIRST -> On.First(0)
        office.hello?.kinds.orEmpty().contains(name) -> On.Kind(name, 0)
        else -> On.Asked(0, listOf("view") + words, view = view)
    }
    val shown = heard.copy(stack = listOf(Place(on))).settled()
    val body = shown.body(shown.here).size
    // One line of a top that always fits, an empty one, the body, and the two of the foot, which are left out.
    val drawn = screen(shown, Size(Int.MAX_VALUE, 1 + 1 + body + 2), plainCut, times(shown, offset))
    return Entry(out = drawn.lines.dropLast(2).joinToString("") { it + "\n" }, exit = 0)
}
