package kp.tui

import kp.cli.Row

/** The next state after [event], and what is to be done. */
fun update(state: State, event: Event): Next = when (event) {
    is Event.Heard -> Next(state.hearing(event))
    is Event.TooLong -> Next(state.copy(said = "${state.offices[event.office].name}: a line longer than a megabyte is left out"))
    is Event.Sized -> Next(state.copy(size = event.size))
    is Event.Pressed -> pressed(state, event.key).let { it.copy(effects = it.effects + (state.reads - it.state.reads)) }
    is Event.Written -> Next(state.written(event))
    is Event.Brought -> Next(state.brought(event))
    is Event.Ended -> Next(state.office(event.office) { it.ending(event, state.now) })
    is Event.Tick -> ticked(state, state.copy(now = event.at, offices = state.offices.map { it.waiting(event.at, state.now) }))
}

/** The time has gone on from [before] to [after]: a feed that is due is started, and one is ended whose office has turned out to be mute. */
private fun ticked(before: State, after: State): Next = Next(after, before.offices.mapIndexedNotNull { at, was ->
    when {
        was.due(after.now) -> Effect.StartFeed(at)
        after.offices[at].mute && !was.mute -> Effect.End(at, FEED_WORDS)
        else -> null
    }
})

/** With the office [at] this place changed; a place with no office changes nothing. */
private fun State.office(at: Int, change: (Office) -> Office): State =
    if (at !in offices.indices) this else copy(offices = offices.toMutableList().also { it[at] = change(it[at]) })

private fun State.hearing(event: Event.Heard): State {
    val told = told(event.line) ?: return this
    val next = office(event.office) { it.hearing(told, now) }
    if (told !is Told.Shown || told.view.name != MESSAGES) return next.settled()
    val held = offices.getOrNull(event.office)?.views?.get(MESSAGES)
    return next.copy(stack = stack.map { it.sliding(event.office, held, told.view) }).settled()
}

/** What the screens wait for: when a key takes one of them away, its child is ended. */
private val State.reads: Set<Effect.End> get() = stack.flatMap { it.reads }.toSet()

/** Whether the office is asked this already: the same question twice is one child. */
internal fun State.waitsFor(office: Int, words: List<String>): Boolean = Effect.End(office, words) in reads

/** Every screen's cursor held on its row's key, after the rows may have changed. */
internal fun State.settled(): State = copy(stack = stack.map { it.copy(cursor = held(it.cursor, stops(it))) })

/**
 * The cursor among the rows it can rest on now. It stays on its key; when two rows have that key, on the one at its place, else on
 * the first. When its key is gone it stays at the same place in the list, or at the end of a shorter one. With no row it keeps its place.
 * On an office's row of the overview it is held only when a key has brought it there: those rows stand before any office is heard.
 */
internal fun held(cursor: Cursor, stops: List<RowId?>): Cursor {
    if (!cursor.moved && cursor.id?.view == OFFICES && stops.firstOrNull() != cursor.id) return held(Cursor(), stops)
    if (stops.isEmpty()) return cursor.copy(id = null)
    if (cursor.id != null && stops.getOrNull(cursor.place) == cursor.id) return cursor
    val found = if (cursor.id == null) -1 else stops.indexOf(cursor.id)
    val place = if (found >= 0) found else cursor.place.coerceIn(stops.indices)
    return cursor.copy(id = stops[place], place = place)
}

private fun pressed(state: State, key: Key): Next {
    val now = state.copy(said = null)
    if (key == Key.CtrlC) return Next(now, listOf(Effect.Leave(INTERRUPTED)))
    now.typing?.let { return typed(now, it, key) }
    return when (key) {
        Key.Up, Key.Typed("k") -> Next(now.moved(-1))
        Key.Down, Key.Typed("j") -> now.down(1)
        Key.PageUp -> Next(now.moved(-now.page))
        Key.PageDown -> now.down(now.page)
        Key.End -> Next(now.moved(now.stops(now.here).size))
        Key.Enter -> now.open()
        Key.Esc -> Next(now.back())
        Key.Typed(":") -> Next(now.copy(typing = Typing(':', "")))
        Key.Typed("/") -> Next(if (now.narrows) now.copy(typing = Typing('/', now.here.narrow.orEmpty())) else now)
        Key.Typed("?") -> Next(now.to(On.Keys))
        Key.Typed("d") -> now.row?.let { row -> row.row?.prints?.let { now.ask(row.id!!.office, it, Effect::Run) } } ?: Next(now)
        Key.Typed("l") -> now.row?.let { row -> row.row?.transcript?.let { now.follow(row.id!!.office, it) } } ?: Next(now)
        is Key.Typed -> Next(now.hands.firstOrNull { it.key == key.character }?.let { now.copy(said = now.answered()) } ?: now.numbered(key.character))
        else -> Next(now)
    }
}

/** Enter: where the row says (`kb/contracts.md` §4, `enter`). A form this program does not know leads nowhere. */
private fun State.open(): Next {
    val line = row ?: return Next(this)
    line.opens?.let { return Next(to(On.First(it))) }
    val office = line.id!!.office
    val leads = line.row.leads() ?: return Next(this)
    val words = leads.drop(1)
    return when (leads.first()) {
        VIEW -> if (words.size == 1 && words[0] in offices[office].views) Next(to(On.Kind(words[0], office))) else ask(office, leads, Effect::Ask, line.id)
        RUN -> ask(office, words, Effect::Run)
        else -> follow(office, words[0])
    }
}

internal const val VIEW = "view"
private const val RUN = "run"
private const val TRANSCRIPT = "transcript"

/** Where Enter leads from this row, when it is a form of the contract. */
internal fun Row?.leads(): List<String>? = this?.enter?.takeIf { it.size > 1 && (it[0] == VIEW || it[0] == RUN || it[0] == TRANSCRIPT && it.size == 2) }

/** A screen that waits for what the office is asked once. */
private fun State.ask(office: Int, words: List<String>, effect: (Int, List<String>) -> Effect, from: RowId? = null): Next =
    if (!words.all(::sendable)) Next(copy(said = "nothing is asked: a word of this row holds a control character"))
    else effect(office, words).let { asked ->
        // A transcript comes in pieces: a second screen of one that runs begins with what has come already.
        val came = stack.map { it.on }.filterIsInstance<On.Asked>().firstOrNull { it.runs && it.office == office && it.words == words }?.lines
        Next(to(On.Asked(office, words, came, from = from, runs = asked is Effect.Follow)), if (waitsFor(office, words)) emptyList() else listOf(asked))
    }

private fun State.follow(office: Int, seat: String): Next = ask(office, listOf(TRANSCRIPT, seat, "--follow"), Effect::Follow)

/** The lines of a read, on every screen that waits for them. A view is read as the feed's are; what is none is shown as it was printed. */
private fun State.brought(event: Event.Brought): State {
    val view = if (event.words.firstOrNull() == VIEW) event.lines.firstNotNullOfOrNull { (told(it) as? Told.Shown)?.view } else null
    val lines = if (view != null) null else event.lines.ifEmpty { listOf("it printed nothing and ended with ${event.code}") }
    return copy(stack = stack.map { place ->
        val on = place.on
        when {
            on !is On.Asked -> place.answered(event, view)
            on.office != event.office || on.words != event.words -> place
            on.runs -> place.with(on.copy(lines = on.lines?.plus(event.lines) ?: lines, runs = false, ended = event.code))
            on.waits -> place.copy(on = on.copy(lines = lines, view = view)).let { it.copy(cursor = Cursor(place = begins(it))) }
            else -> place
        }
    }).settled()
}

/** One more line of a transcript, on every screen that follows it. */
private fun State.written(event: Event.Written): State = copy(stack = stack.map { place ->
    val on = place.on
    if (on !is On.Asked || !on.runs || on.office != event.office || on.words != event.words) place
    else {
        val lines = on.lines.orEmpty() + event.line
        // A transcript that is followed for days is not kept whole; the line in sight stays where it is.
        if (lines.size <= KEPT) place.with(on.copy(lines = lines))
        else place.copy(cursor = place.cursor.copy(place = (place.cursor.place - 1).coerceAtLeast(0))).with(on.copy(lines = lines.drop(1)))
    }
})

private const val KEPT = 10_000

/** The screen with this transcript on it: its last line is in sight while it is followed. */
private fun Place.with(on: On.Asked): Place = copy(on = on, cursor = if (on.follows) Cursor(place = on.lines.orEmpty().size) else cursor)

/** Where a page that has come is opened: at its beginning, and where all of it is in sight, on its first row. */
private fun State.begins(page: Place): Int {
    val stops = stops(page)
    return if (stops.size > top(page).room) 0 else stops.indexOfFirst { it != null }.coerceAtLeast(0)
}

/** Esc: a narrowing ends first; then one screen back; at the first screen nothing. */
private fun State.back(): State = when {
    here.narrow != null -> narrowed(null)
    stack.size > 1 -> copy(stack = stack.dropLast(1))
    else -> this
}

private fun State.narrowed(by: String?): State = top(here.copy(narrow = by?.ifEmpty { null }, match = null, older = null)).settled()

/** What a hand says in a stage that signs in to nothing: the office's reason where it gives no sitting, else that this is not built. */
private fun State.answered(): String {
    val head = scope?.let { offices[it].head } ?: row?.id?.let { offices[it.office].head }
    return if (head?.sitting?.gives == false) noHands(head) else "the sign-in is not built yet: nothing is sent"
}

/** With several offices `0` shows all of them and `1` to `9` one, in the overview's order. */
private fun State.numbered(digit: String): State {
    if (!numbers) return this
    val number = digit.singleOrNull()?.takeIf { it in '0'..'9' }?.digitToInt() ?: return this
    val office = if (number == 0) null else byName.getOrNull(number - 1) ?: return this
    return when (val on = here.on) {
        is On.Kind -> if (on.office == office) this else top(Place(on.copy(office = office))).settled()
        else -> copy(stack = stack.take(1)).to(On.First(office))
    }
}

/** The lines there are for the body: the terminal's height without the top, the empty line under it and the foot. */
private val State.room: Int get() = (size.height - topLines - 3).coerceAtLeast(0)

/** How far a page is: one line of the last stays in sight. On a first screen that is not all in sight it is a page of the cursor's band. */
private val State.page: Int get() = ((sight(bandSizes, cursorLine(body(here)), room)?.rows ?: room) - 1).coerceAtLeast(1)

private fun State.moved(by: Int): State {
    val stops = stops(here).ifEmpty { return this }
    val place = if (here.on.page) scrolled(stops, by) else (here.cursor.place + by).coerceIn(stops.indices)
    val moved = here.copy(cursor = Cursor(stops[place], place, moved = true))
    val on = here.on
    // Whoever scrolls back in a transcript reads there; at its end it is followed again.
    return top(if (on is On.Asked && on.runs) moved.with(on.copy(follows = place >= stops.size - room)) else moved)
}

/** Down, and at the last row of an office's messages the question for older ones. */
private fun State.down(by: Int): Next = moved(by).let { if (it.here.cursor.place == here.cursor.place) older() else Next(it) }

/**
 * The place on a page: the first line that is shown, down to the one that leaves the page full, and below it the rows alone. So each
 * step scrolls the page or moves the mark, and on a page that is all in sight there is only the mark.
 */
private fun State.scrolled(stops: List<RowId?>, by: Int): Int {
    val full = (stops.size - room).coerceAtLeast(0)
    val places = stops.indices.filter { stops[it] != null || full > 0 && it <= full }.ifEmpty { return 0 }
    val from = here.cursor.place.let { if (stops[it] == null) minOf(it, full) else it }
    return if (by > 0) places.firstOrNull { it >= from + by } ?: places.last() else places.lastOrNull { it <= from + by } ?: places.first()
}

/** The screen shown is this one now. */
internal fun State.top(place: Place): State = copy(stack = stack.dropLast(1) + place)

/** One screen further; on the screen that is shown already nothing changes. */
internal fun State.to(on: On): State =
    if (here.on == on) this else copy(stack = stack + Place(on).let { if (on is On.Asked) it.with(on) else it }).settled()

/** A key while a word is typed after `:`, or a text after `/`, which narrows as it is typed. */
private fun typed(state: State, typing: Typing, key: Key): Next = if (typing.sign == '/') state.narrowing(typing, key) else when (key) {
    Key.Esc -> Next(state.copy(typing = null))
    Key.Enter -> state.copy(typing = null).let { if (typing.text == QUIT) Next(it, listOf(Effect.Leave(0))) else Next(it.kind(typing.text)) }
    is Key.Typed -> Next(state.copy(typing = typing.copy(text = typing.text.with(key))))
    else -> Next(state)
}

private fun State.narrowing(typing: Typing, key: Key): Next = when (key) {
    Key.Esc -> Next(copy(typing = null).narrowed(null))
    Key.Enter -> copy(typing = null).matching(typing.text)
    Key.Up -> Next(moved(-1))
    Key.Down -> Next(moved(1))
    is Key.Typed -> Next(typing.text.with(key).let { copy(typing = typing.copy(text = it)).narrowed(it) })
    else -> Next(this)
}

private const val QUIT = "q"

/** A typed text after one character more; the key that erases takes the last one away. */
private fun String.with(key: Key.Typed): String = when {
    key.character == "\u007f" || key.character == "\b" -> dropLast(if (length > 1 && last().isLowSurrogate()) 2 else 1)
    key.character.any { it.isISOControl() } -> this
    else -> this + key.character
}

/** The office a screen is about: the one it shows, or null when it shows all. */
internal fun On.office(): Int? = when (this) {
    is On.First -> office
    is On.Kind -> office
    is On.Asked -> office
    On.Keys -> null
}

/** The office of the screen shown; the page of the keys is about what is under it. */
internal val State.scope: Int? get() = if (offices.size == 1) 0 else stack.last { it.on != On.Keys }.on.office()

/** Where `:` and a [word] lead: to the first screen where the office says so, else to the kind's own; a word that is none says so. */
private fun State.kind(word: String): State {
    val greeted = of(scope).mapNotNull { offices[it].hello }
    if (greeted.any { it.goes?.get(word) == FIRST }) return first()
    if (greeted.any { word in it.kinds }) return to(On.Kind(word, scope))
    val kinds = greeted.flatMap { it.kinds }.distinct()
    return copy(said = if (kinds.isEmpty()) "no kind is known yet: no office has been heard" else "no kind $word — the kinds are ${kinds.joinToString(", ")}")
}

internal const val FIRST = "first"

/** Back to the first screen of the office shown. */
private fun State.first(): State {
    val first = On.First(scope)
    val at = stack.indexOfLast { it.on == first }
    return if (at >= 0) copy(stack = stack.take(at + 1)) else copy(stack = stack.take(1) + Place(first)).settled()
}
