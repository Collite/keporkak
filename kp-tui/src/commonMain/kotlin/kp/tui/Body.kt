package kp.tui

import kp.cli.Row
import kp.cli.View

/**
 * One line of a screen's body. A row of an office has its [row]; it has an [id] when it has a key, and only on such a line the
 * cursor rests — but on a page of text, where every line can be the first one shown.
 */
internal data class Line(val text: String, val id: RowId? = null, val row: Row? = null)

/** The rows the cursor of [place] can rest on, in the order they are drawn. */
internal fun State.stops(place: Place): List<RowId?> = stopLines(body(place)).map { it.id }

internal fun stopLines(body: List<Line>): List<Line> = body.filter { it.id != null }

/** The body of a screen, uncut: what is between the top and the foot. */
internal fun State.body(place: Place): List<Line> = when (val on = place.on) {
    is On.First -> bands(on.office ?: 0)
    is On.Kind -> list(on.office ?: 0, on.name, whole = true)
    is On.Asked -> emptyList()
    On.Keys -> emptyList()
}

/** The bands of an office's first screen, as many as its `hello` names, an empty line between them. */
private fun State.bands(office: Int): List<Line> =
    offices[office].hello?.first.orEmpty().map { list(office, it, whole = false) }.reduceOrNull { all, band -> all + Line("") + band }.orEmpty()

/**
 * A view as a list: its title, then its rows, or its one line when there are none. Not [whole] it is a band of the first screen,
 * which ends where the office's first line between rows stands: under it is what the kind's own screen has more (design §4.2).
 */
private fun State.list(office: Int, name: String, whole: Boolean): List<Line> {
    val view = offices[office].views[name] ?: return listOf(Line(name), Line(BESIDE + "not heard yet"))
    val all = view.rows.orEmpty()
    val rows = if (whole) all else all.takeWhile { it.key != null }
    return listOf(Line(titled(view))) + if (rows.isEmpty()) listOf(Line(BESIDE + view.empty)) else rows.map { line(office, name, it) }
}

/** A title as the office wrote it; and, where not all rows are shown, how many of how many, as it wrote that. */
private fun titled(view: View): String = view.title + view.shown?.takeIf { it.size == 2 }?.let { (some, all) -> " · $some of $all" }.orEmpty()

private fun line(office: Int, view: String, row: Row): Line = Line(row.line, row.key?.let { RowId(office, view, it) }, row)

/** What stands before a row the cursor is not on, and before the one it is on. */
internal const val BESIDE = "  "
internal const val CURSOR = "> "
