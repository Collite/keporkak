package kp.tui

import kp.cli.Head
import kp.cli.Hello
import kp.cli.Row
import kp.cli.View

/** One office, and what it was last heard to say. */
data class Office(
    /** As it was named at the start; its feed gives the name that is shown. */
    val word: String,
    val hello: Hello? = null,
    /** The last head; null while the office has not been heard. */
    val head: Head? = null,
    /** The views last heard, by name, each whole. */
    val views: Map<String, View> = emptyMap(),
    /** The feed this office speaks, when it is not the one read here: nothing more of it is read. */
    val otherFeed: Int? = null,
    /** It cannot be told that this is the office's latest; since when is the last head's time. */
    val stale: Boolean = false,
    /** How its feed ended last; null again with the next head. */
    val ended: Event.Ended? = null,
    /** When its feed is to be started, by [State.now]; null while it runs. */
    val starts: Long? = 0,
    /** When its last head came, by [State.now]. */
    private val came: Long = 0,
    /** How long its feed has run without the `hello` of an office that was never heard, in milliseconds. */
    private val waited: Long = 0,
    /** Its `kp` runs and says nothing: it may be too old to know the feed. That feed is ended, and none is started again (KB D-23). */
    val mute: Boolean = false,
    /** This program may send the Admin's answers to it. */
    val signedIn: Boolean = false,
    /** The name an office of another feed gave. */
    private val said: String? = null,
) {
    val name: String get() = said ?: hello?.office ?: if (here(word)) "this machine" else word

    /** The office's beat in milliseconds; before its `hello`, and for a beat this program cannot read, [BEAT]. */
    internal val beat: Long get() = hello?.beat?.removeSuffix("s")?.takeIf { it != hello.beat }?.toIntOrNull()?.takeIf { it > 0 }?.times(1000L) ?: BEAT

    /** Its feed ended at [now]: it is started again a beat later, as often as it ends. */
    internal fun ending(ended: Event.Ended, now: Long): Office = if (mute) this else copy(stale = true, ended = ended, starts = now + beat)

    /** Whether its feed is to be started [now]. */
    internal fun due(now: Long): Boolean = starts != null && now >= starts

    /** It is [now]: a feed that is due runs, and an office with no head for two beats is stale (`kb/contracts.md` §3). */
    internal fun waiting(now: Long, since: Long): Office {
        // An office that has spoken since the program's start knows the feed: it can be stale, and not mute.
        val silent = if (starts != null || hello != null || otherFeed != null || now - since > AWAKE) 0 else waited + now - since
        return copy(
            starts = starts.takeIf { !due(now) }, stale = stale || starts == null && head != null && now - came >= 2 * beat,
            waited = silent, mute = mute || silent >= TOO_OLD,
        )
    }

    internal fun hearing(told: Told, now: Long): Office = when (told) {
        // A new hello begins a new feed: every view comes again, and one the office no longer has is not kept.
        is Told.Greeting -> copy(hello = told.hello, said = null, otherFeed = null, views = views.filterKeys { it in told.hello.kinds || it in told.hello.first })
        is Told.OtherFeed -> Office(word, otherFeed = told.feed, starts = starts, said = told.office)
        is Told.Position -> if (otherFeed != null) this else copy(head = told.head, stale = false, ended = null, came = now)
        is Told.Shown -> if (otherFeed != null) this else copy(views = views + (told.view.name to told.view))
    }
}

/** Five seconds: the beat of an office that has not said its own. */
private const val BEAT = 5_000L

/**
 * So long an office that was never heard may say nothing before its `kp` is taken for one that is too old. ssh needs most of it to find
 * that a connection it still held is dead, 15 seconds of its own questions and up to 10 more, and ends then: such an office cannot be
 * reached, and is tried again. What is said here is said for good, so ssh has to come first.
 */
private const val TOO_OLD = 30_000L

/**
 * A tick comes at least once a second. One that comes much later came after a sleep of the machine: no office could be heard in it, and
 * ssh begins its questions anew. So the silence is counted from there.
 */
private const val AWAKE = 2_000L

/** Which row of the screens a row is, the same from frame to frame: its office, its view and the office's own key. */
data class RowId(val office: Int, val view: String, val key: String)

/** Where the cursor is: on the row [id], which was last at [place] among those it can rest on; [moved] when a key has brought it there. */
data class Cursor(val id: RowId? = null, val place: Int = 0, val moved: Boolean = false)

/**
 * One screen of the stack, with its own cursor and, after `/`, the text its rows are narrowed by. On an office's messages, what it was
 * asked for besides: those that [match] the text, and [older] ones.
 */
data class Place(val on: On, val cursor: Cursor = Cursor(), val narrow: String? = null, val match: Match? = null, val older: Older? = null)

/** What a screen is of. An office of null is all offices. */
sealed interface On {
    /** The first screen: of one office its bands, of all of them the overview. */
    data class First(val office: Int?) : On

    /** A kind's own screen. */
    data class Kind(val name: String, val office: Int?) : On

    /**
     * What the office was asked once: [words] is the command. [lines] is null while it is waited for. [from] is the row it was opened on.
     * Of a transcript, [runs] while more of it may come, [follows] while its end is kept in sight, and then the exit it [ended] with.
     */
    data class Asked(
        val office: Int, val words: List<String>, val lines: List<String>? = null, val view: View? = null, val from: RowId? = null,
        val runs: Boolean = false, val follows: Boolean = runs, val ended: Int? = null,
    ) : On {
        val waits: Boolean get() = lines == null && view == null
    }

    /** The keys. */
    data object Keys : On
}

/** What is being typed after `:` or `/`. */
data class Typing(val sign: Char, val text: String)

/** What the program knows. */
data class State(
    /** In the order they were named. */
    val offices: List<Office>,
    val size: Size,
    /** The screens Esc goes back through; the last is the one shown. */
    val stack: List<Place>,
    val typing: Typing? = null,
    /** One line the program has to say; the next key takes it away. */
    val said: String? = null,
    /** The time since the program's start, as the last tick gave it, in milliseconds. */
    val now: Long = 0,
    /** How the terminal cuts a text: a key that turns a page must know how many lines the top takes there. */
    val cut: Cut = plainCut,
) {
    val here: Place get() = stack.last()

    /** The places of the offices in the order of their names: the overview's. */
    val byName: List<Int> get() = offices.indices.sortedBy { offices[it].name }

    /** The offices a screen of [office] is about: that one, or all. */
    fun of(office: Int?): List<Int> = if (office != null) listOf(office) else byName

    /** The row [id] as its office's view now has it. */
    fun row(id: RowId): Row? = offices.getOrNull(id.office)?.views?.get(id.view)?.rows?.firstOrNull { it.key == id.key }
}

/** The program's state at its start: the offices as they were named, in that order. */
fun started(offices: List<String>, size: Size, cut: Cut = plainCut): State =
    State(offices.map { Office(it) }, size, listOf(Place(On.First(if (offices.size == 1) 0 else null))), cut = cut)
