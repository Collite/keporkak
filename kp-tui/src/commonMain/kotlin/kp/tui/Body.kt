package kp.tui

import kp.cli.Hand
import kp.cli.Row
import kp.cli.View

/**
 * One line of a screen's body. A row of an office has its [row], and an [id] when it has a key; an office's row of the overview
 * has the office it [opens].
 */
internal data class Line(val text: String, val id: RowId? = null, val row: Row? = null, val opens: Int? = null)

/** Whether a screen is a page: its text is read line by line, and nothing narrows it. */
internal val On.page: Boolean get() = this is On.Asked || this == On.Keys

/** The lines the cursor of a screen can rest on: a list's rows with a key; on a page every line, for it scrolls by them. */
internal fun stopLines(on: On, body: List<Line>): List<Line> = if (on.page) body else body.filter { it.id != null }

/** The rows of the lines the cursor of [place] can rest on, in the order they are drawn; null for a line of text. */
internal fun State.stops(place: Place): List<RowId?> = stopLines(place.on, body(place)).map { it.id }

/** The row the cursor is on. */
internal val State.row: Line? get() = stopLines(here.on, body(here)).getOrNull(here.cursor.place)?.takeIf { it.id != null }

/**
 * The hands that can be pressed here: those of the cursor's row, and on an item's page those of the inbox's row it was opened from,
 * as the office has it now. A hand is a capital letter (design §4.3): one under another key is none.
 */
internal val State.hands: List<Hand> get() =
    (((here.on as? On.Asked)?.from?.let(::row))?.hands.orEmpty() + row?.row?.hands.orEmpty()).distinct().filter { it.key.length == 1 && it.key[0] in 'A'..'Z' }

/** Whether there are rows here for `/` to narrow. */
internal val State.narrows: Boolean get() = !here.on.page && body(here.copy(narrow = null, match = null)).any { it.row != null && it.id != null }

/** Whether `0` and `1` to `9` do something here. */
internal val State.numbers: Boolean get() = offices.size > 1 && !here.on.page

/** The body of a screen, uncut: what is between the top and the foot. [times] are the offices' own, for the overview. */
internal fun State.body(place: Place, times: List<String?> = emptyList()): List<Line> = when (val on = place.on) {
    is On.First -> if (on.office == null) overview(place.narrow, times) else bands(on.office, place.narrow).reduceOrNull { all, band -> all + Line("") + band }.orEmpty()
    is On.Kind -> when {
        on.office == null -> merged(on.name, place.narrow, whole = true)
        on.name == MESSAGES -> messages(place, on.office) { view, narrow -> list(on.office, on.name, narrow, whole = true, given = view) }
        else -> list(on.office, on.name, place.narrow, whole = true)
    }
    is On.Asked -> asked(on)
    On.Keys -> keys()
}

/** The bands of an office's first screen, as many as its `hello` names. */
private fun State.bands(office: Int, narrow: String?): List<List<Line>> =
    offices[office].hello?.first.orEmpty().map { list(office, it, narrow, whole = false) }

/** How many lines each band of the screen shown has, its title among them; on a screen that is not an office's first one there is none. */
internal val State.bandSizes: List<Int> get() = (here.on as? On.First)?.office?.let { office -> bands(office, here.narrow).map { it.size } }.orEmpty()

/** Which line of this [body] of the screen shown the cursor is on. */
internal fun State.cursorLine(body: List<Line>): Int? =
    stopLines(here.on, body).getOrNull(here.cursor.place)?.let { stop -> body.indexOfFirst { it === stop } }

/** A view as a list: its title, then its rows, or its one line when there are none. It is the feed's, or the one [given]. */
private fun State.list(office: Int, name: String, narrow: String?, whole: Boolean, given: View? = null): List<Line> {
    val view = given ?: offices[office].views[name] ?: return listOf(Line(name), Line(BESIDE + offices[office].without(name)))
    val all = view.held(whole)
    val rows = all.narrowed(narrow)
    return listOf(Line(titled(view, all, rows, narrow))) + if (all.isEmpty()) listOf(Line(BESIDE + view.empty)) else rows.map { line(office, name, it) }
}

/** What stands for the view of [kind] while there is none: it is still to come, or the office's `hello` names no such kind. */
private fun Office.without(kind: String): String =
    if (hello == null || kind in hello.kinds || kind in hello.first) "not heard yet" else "no kind $kind"

/**
 * The rows of a view on its own screen, [whole]; as a band of the first screen those above the office's first line between rows: under
 * it is what the kind's own screen has more (design §4.2). With none above it the band has them all: the view is not empty (KB D-22).
 */
private fun View.held(whole: Boolean): List<Row> = rows.orEmpty().let { all -> if (whole) all else all.takeWhile { it.key != null }.ifEmpty { all } }

private fun List<Row>.narrowed(by: String?): List<Row> = if (by == null) this else filter { by in escaped(it.line) }

/**
 * A title as the office wrote it; where not all rows are shown, how many of how many, as it wrote that; and under a narrowing how
 * many of the rows held here match — the one count this program makes.
 */
private fun titled(view: View, all: List<Row>, rows: List<Row>, narrow: String?): String =
    view.title + view.shown?.takeIf { it.size == 2 }?.let { (some, of) -> " · $some of $of" }.orEmpty() +
        if (narrow == null) "" else " · ${rows.count { it.key != null }} of ${all.count { it.key != null }} matching"

internal fun line(office: Int, view: String, row: Row, before: String = ""): Line = Line(before + row.line, row.key?.let { RowId(office, view, it) }, row)

/**
 * All offices (design §4.7): their inboxes, office after office in the order of their names, then a row for each. The one kind this
 * program knows by its name is the inbox (KB D-22).
 */
private fun State.overview(narrow: String?, times: List<String?>): List<Line> =
    merged("inbox", narrow, whole = false) + Line("") + Line("offices · ${offices.size}") + rows(times)

/** One kind of every office: each office's title, then its rows, each beginning with the office. */
private fun State.merged(kind: String, narrow: String?, whole: Boolean): List<Line> {
    val titles = ArrayList<String>()
    val lines = ArrayList<Line>()
    for (at in byName) {
        val office = offices[at]
        val view = office.views[kind]
        if (office.head == null || view == null) {
            lines += Line(BESIDE + if (office.head == null) silent(office) else "${office.name} · ${office.without(kind)}")
            continue
        }
        val all = view.held(whole)
        val rows = all.narrowed(narrow)
        titles += "${office.name} · " + titled(view, all, rows, narrow)
        lines += if (all.isEmpty()) listOf(Line(BESIDE + "${office.name} · ${view.empty}")) else rows.map { line(at, kind, it, "${office.name} · ") }
    }
    return listOf(Line(mergedTitle(titles))) + lines
}

/** The title over the rows of several offices: each office's own. The counts are the offices'; this program adds none of its own. */
private fun mergedTitle(titles: List<String>): String = titles.joinToString("   ")

/** Of the overview's rows for the offices: no view of an office has this name. */
internal const val OFFICES = ""

/** A row for each office: what its own top line has, in that order, then its counts. */
private fun State.rows(times: List<String?>): List<Line> {
    val heard = offices.filter { it.head != null }
    fun column(text: (Office) -> String): (Office) -> String = heard.maxOfOrNull { text(it).length }.let { width -> { office -> text(office).padEnd(width ?: 0) } }
    val position = column { it.head!!.line }
    val presence = column { it.head!!.presence }
    return byName.map { at ->
        val office = offices[at]
        val text = if (office.head == null) silent(office)
        else listOf(position(office), asOf(office, times.getOrNull(at)), presence(office), sign(office).padEnd(NOT_SIGNED_IN.length), office.head.counts).joinToString(" · ")
        Line(text, RowId(at, OFFICES, office.word), opens = at)
    }
}

/** What was asked once: what it waits for, then the view, or the lines as `kp` printed them. */
private fun State.asked(on: On.Asked): List<Line> {
    val command = "kp " + on.words.joinToString(" ")
    if (on.waits) return listOf(Line("waiting for $command on ${offices[on.office].name}"))
    val view = on.view ?: return listOf(Line(command)) + on.lines.orEmpty().map { Line(it) }
    val rows = view.rows.orEmpty()
    val name = view.name
    val typed = (view.typed.orEmpty() + on.from?.let(::row)?.typed.orEmpty()).distinct()
    return listOf(Line(titled(view, rows, rows, null))) + view.lines.orEmpty().map { Line(it) } +
        rows.flatMap { row -> listOf(line(on.office, name, row)) + row.typed.orEmpty().map { Line(TYPED + it) } } +
        (if (rows.isEmpty() && view.lines.isNullOrEmpty()) listOf(Line(BESIDE + view.empty)) else emptyList()) +
        if (typed.isEmpty()) emptyList() else listOf(Line("")) + typed.map { Line(TYPED + it) }
}

/** The keys of design §4.3, and the one that follows a transcript again. */
private fun State.keys(): List<Line> = ("""
    keys
      : and a kind's word    goes to that kind
      :q, Ctrl-C             leaves
      arrows, j, k           move the cursor; page up and page down, by a page
      End                    goes to the end; a transcript is followed again
      Enter                  goes into the row
      Esc                    goes back one screen; ends what / has narrowed
      d                      shows what kp prints of the row
      l                      on a seat: its transcript
      /                      narrows the list by the text typed
      ?                      the keys
      A, D, R, S             the hands: approve, decline, rule, seen
""".trimIndent() + if (offices.size > 1) "\n  0, 1 to 9              all offices, one office" else "").lines().map { Line(it) }

/** What stands before a row the cursor is not on, before the one it is on, and before a command that is shown to type. */
internal const val BESIDE = "  "
internal const val CURSOR = "> "
private const val TYPED = "    "
