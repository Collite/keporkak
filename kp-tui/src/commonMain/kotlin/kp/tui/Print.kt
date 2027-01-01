package kp.tui

import kp.cli.NO_DAEMON

/** Exit 1: `--print` was given no such view. */
const val NO_VIEW = 1

/** Exit 4: `--print` reached no office. */
const val NO_OFFICE = 4

/** The last word of `--print` that means: the office is on the standard input, one frame a line, as `kp feed` prints them. */
internal const val ON_INPUT = "-"

/** What `--print` asks for: a view with its [words], of the [office]. */
data class Printed(val words: List<String>, val office: String)

/**
 * `kp-tui --print <view> [<word>…] -`: the screen of that view after the frames of [input], without its foot and uncut, through the
 * same [update] and [screen] as on a terminal.
 */
internal fun printed(words: List<String>, input: List<String>, offset: (Long) -> Int): Entry {
    val heard = input.fold(started(listOf(ON_INPUT), UNCUT)) { state, line -> update(state, Event.Heard(0, line)).state }
    val office = heard.offices.single()
    val name = words.joinToString(" ")
    if (office.otherFeed != null) return failed(otherFeed(office), NO_VIEW)
    val view = office.views[name] ?: return failed("the frames hold no view $name", NO_VIEW)
    return written(heard, heard.screenOf(name) ?: On.Asked(0, listOf(VIEW) + words, view = view), offset)
}

private val UNCUT = Size(Int.MAX_VALUE, 0)

private fun failed(why: String, exit: Int) = Entry(err = "$PROGRAM: ${escaped(why)}\n", exit = exit)

/** The screen where a view of this [name] is fed: the first, where the office says so, or the kind's own. Null when it is not fed. */
private fun State.screenOf(name: String): On? = offices.single().hello?.let { hello ->
    if (hello.goes?.get(name) == FIRST) On.First(0) else On.Kind(name, 0).takeIf { name in hello.kinds }
}

/** The screen as text. Of an office that was asked for a view alone there is no head, and so no top. */
private fun written(state: State, on: On, offset: (Long) -> Int): Entry {
    val shown = state.copy(stack = listOf(Place(on))).settled()
    val body = shown.body(shown.here).size
    // One line of a top that always fits, an empty one, the body, and the two of the foot, which are left out.
    val drawn = screen(shown, Size(Int.MAX_VALUE, 1 + 1 + body + 2), plainCut, times(shown, offset)).lines.dropLast(2)
    val lines = if (state.offices.single().head == null) drawn.drop(2) else drawn
    return Entry(out = lines.joinToString("") { it + "\n" }, exit = 0)
}

/**
 * `kp-tui --print <view> [<word>…] [-- <office>]` on its way: [does] is to be done now, and with an [entry] it is over. A word alone may
 * name a kind that is fed, and the office's `hello` says so: then its feed is read until that screen is whole. Anything else is
 * asked once. It waits two beats for the office, each time it asks (KB D-22).
 */
class Printing private constructor(
    private val words: List<String>, private val state: State, private val since: Long, val does: List<Effect>, val entry: Entry?,
) {
    constructor(printed: Printed) : this(
        printed.words, started(listOf(printed.office), UNCUT), 0,
        listOf(if (printed.words.size == 1) Effect.StartFeed(0) else Effect.Ask(0, listOf(VIEW) + printed.words)), null,
    )

    private val office: Office get() = state.offices.single()

    /** After what has happened. [offset] as for [entry]. */
    fun after(event: Event, offset: (Long) -> Int): Printing {
        val next = update(state, event).state
        val office = next.offices.single()
        val on = next.screenOf(words.first())
        fun over(entry: Entry) = Printing(words, next, since, emptyList(), entry)
        return when {
            event is Event.Brought -> over(brought(event, next, offset))
            event is Event.Ended -> over(failed(ended(office, event), exitOf(event.code)))
            office.otherFeed != null -> over(failed(otherFeed(office), NO_VIEW))
            next.now - since >= 2 * office.beat -> over(failed("${office.name} has not answered in ${2 * office.beat / 1000} seconds", NO_OFFICE))
            words.size > 1 || office.hello == null || since > 0 -> Printing(words, next, since, emptyList(), null)
            on == null -> Printing(words, next, maxOf(next.now, 1), listOf(Effect.End(0, FEED_WORDS), Effect.Ask(0, listOf(VIEW) + words)), null)
            office.head != null && (if (on is On.First) office.hello.first else words).all { it in office.views } -> over(written(next, on, offset))
            else -> Printing(words, next, since, emptyList(), null)
        }
    }

    private fun brought(event: Event.Brought, state: State, offset: (Long) -> Int): Entry {
        val view = event.lines.firstNotNullOfOrNull { (told(it) as? Told.Shown)?.view }
        if (view != null) return written(state, On.Asked(0, event.words, view = view), offset)
        val said = event.lines.ifEmpty { listOf("${office.name} printed nothing and ended with ${event.code}") }
        return Entry(err = said.joinToString("") { escaped(it) + "\n" }, exit = exitOf(event.code))
    }

    /** No `kp` that answers, no daemon behind it or no machine at all: no office. Anything else is an office's own answer. */
    private fun exitOf(code: Int): Int = if (code == NO_DAEMON || code == UNREACHED || code == NOT_STARTED) NO_OFFICE else NO_VIEW
}

/** The words of an office's feed. */
val FEED_WORDS: List<String> = listOf("feed")

/** The exit a shell gives for a program that cannot be started. */
const val NOT_STARTED = 127
