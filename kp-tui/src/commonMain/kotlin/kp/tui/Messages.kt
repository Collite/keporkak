package kp.tui

import kp.cli.Row
import kp.cli.View

/*
 * The messages of one office on their own screen (project kb/architecture.md §4.2). The feed holds the newest alone; what is older,
 * and what matches a text in the whole log, the office is asked for. Their order is the office's.
 */

/** The kind that `kp view` answers for with `--before` and `--match` (`kb/contracts.md` §4). */
internal const val MESSAGES = "messages"

/** The messages of the whole log that match a [text]: the [view] the office gave, or what it [said] in its place; neither while it is asked. */
data class Match(val text: String, val view: View? = null, val said: List<String>? = null) {
    internal val words: List<String> get() = listOf(VIEW, MESSAGES, "--match", text)
}

/**
 * What the office gave below the rows of the screen, in the order it was asked. [before] is the key it is asked with now; [said] what
 * it said in place of rows, and with [all] there are no more.
 */
data class Older(val rows: List<Row> = emptyList(), val before: String? = null, val said: List<String> = emptyList(), val all: Boolean = false)

/** The command that is waited for below, or null. */
private val Place.asksOlder: List<String>? get() = older?.before?.let { listOf(VIEW, MESSAGES, "--before", it) + match?.words.orEmpty().drop(2) }

/** What this screen waits for: the questions it has asked that are not answered, and a transcript that is still written. */
internal val Place.reads: List<Effect.End> get() = when (on) {
    is On.Asked -> if (on.waits || on.runs) listOf(Effect.End(on.office, on.words)) else emptyList()
    is On.Kind -> listOfNotNull(match?.takeIf { it.view == null && it.said == null }?.words, asksOlder).map { Effect.End(on.office!!, it) }
    else -> emptyList()
}

/** The office whose messages alone this screen shows, or null. */
private val Place.office: Int? get() = (on as? On.Kind)?.takeIf { it.name == MESSAGES }?.office

/** Asks the office, unless it is asked this already. */
internal fun State.asking(place: Place, effect: Effect.Ask): Next =
    Next(top(place).settled(), if (waitsFor(effect.office, effect.words)) emptyList() else listOf(effect))

/** Enter after `/` and a text: on an office's messages it is asked for those of its whole log that match. */
internal fun State.matching(text: String): Next {
    val office = here.office
    if (office == null || text.isEmpty()) return Next(this)
    val match = Match(text)
    return asking(here.copy(match = match, older = null), Effect.Ask(office, match.words))
}

/** Down on the last row of an office's messages: it is asked for older ones, until it has none. */
internal fun State.older(): Next {
    val office = here.office ?: return Next(this)
    val below = here.older ?: Older()
    val view = if (here.match != null) here.match!!.view else offices[office].views[MESSAGES].takeIf { here.narrow == null }
    // With no `shown` the view holds them all.
    val last = (view?.takeIf { it.shown != null }?.rows.orEmpty() + below.rows).lastOrNull { it.key != null }?.key
    if (last == null || below.all) return Next(this)
    val place = here.copy(older = below.copy(before = last, said = emptyList()))
    return asking(place, Effect.Ask(office, place.asksOlder!!))
}

/** The answer to a question of this screen's, or the screen as it was. */
internal fun Place.answered(event: Event.Brought, view: View?): Place {
    if (office == null || office != event.office) return this
    val said = event.lines.ifEmpty { listOf("it printed nothing and ended with ${event.code}") }
    return when (event.words) {
        asksOlder -> copy(older = when {
            view == null -> older!!.copy(before = null, said = said)
            view.rows.isNullOrEmpty() -> older!!.copy(before = null, said = listOf(view.empty), all = true)
            else -> older!!.copy(before = null, rows = older.rows + view.rows.orEmpty())
        })
        match?.words -> if (match!!.view != null || match.said != null) this
            else copy(match = if (view == null) match.copy(said = said) else match.copy(view = view), cursor = if (view == null) cursor else Cursor())
        else -> this
    }
}

/**
 * The feed gives the newest anew: a row that was held and no longer is now stands first among the older ones, so that none is
 * missing between them. When the two do not meet, the older ones go: what is between them is not known.
 */
internal fun Place.sliding(at: Int, held: View?, now: View): Place {
    if (older == null || match != null || office != at) return this
    val rows = held?.rows.orEmpty() + older.rows
    val last = now.rows?.lastOrNull { it.key != null }?.key
    val meets = if (last == null) -1 else rows.indexOfLast { it.key == last }
    return copy(older = if (meets < 0) null else older.copy(rows = rows.drop(meets + 1)))
}

/** The body of the screen, from what the feed holds of it: the office's rows as a list draws them. */
internal fun State.messages(place: Place, at: Int, list: (view: View?, narrow: String?) -> List<Line>): List<Line> {
    val name = offices[at].name
    val match = place.match
    val above = when {
        match == null -> list(null, place.narrow)
        match.view != null -> list(match.view, null)
        else -> (match.said ?: listOf("$name is asked for the messages of its whole log that match ${match.text}")).map { Line(it) } + list(null, place.narrow)
    }
    val older = place.older ?: return above
    return above + (if (older.rows.isEmpty()) emptyList() else listOf(Line("older"))) + older.rows.map { line(at, MESSAGES, it) } +
        (older.said + listOfNotNull("$name is asked for older ones".takeIf { older.before != null })).map { Line(BESIDE + it) }
}
