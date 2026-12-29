package kp.tui

/** The next state after [event], and what is to be done. */
fun update(state: State, event: Event): Next = when (event) {
    is Event.Heard -> Next(state.hearing(event))
    is Event.Sized -> Next(state.copy(size = event.size))
    is Event.Pressed -> pressed(state, event.key)
    is Event.Brought -> Next(state)
    // When an office is stale, and when its feed is started again, is the rule of the stage that runs a feed (KB S1.2).
    is Event.Ended, Event.Tick -> Next(state)
}

private fun State.hearing(event: Event.Heard): State {
    val office = offices.getOrNull(event.office) ?: return this
    val heard = told(event.line)?.let(office::hearing) ?: return this
    return copy(offices = offices.toMutableList().also { it[event.office] = heard }).settled()
}

/** Every screen's cursor held on its row's key, after the rows may have changed. */
internal fun State.settled(): State = copy(stack = stack.map { it.copy(cursor = held(it.cursor, stops(it))) })

/**
 * The cursor among the rows it can rest on now. It stays on its key; when two rows have that key, on the one at its place, else on
 * the first. When its key is gone it stays at the same place in the list, or at the end of a shorter one. With no row it keeps its place.
 */
internal fun held(cursor: Cursor, stops: List<RowId?>): Cursor {
    if (stops.isEmpty()) return cursor.copy(id = null)
    if (cursor.id != null && stops.getOrNull(cursor.place) == cursor.id) return cursor
    val found = if (cursor.id == null) -1 else stops.indexOf(cursor.id)
    val place = if (found >= 0) found else cursor.place.coerceIn(stops.indices)
    return Cursor(stops[place], place)
}

private fun pressed(state: State, key: Key): Next {
    val now = state.copy(said = null)
    if (key == Key.CtrlC) return Next(now, listOf(Effect.Leave(INTERRUPTED)))
    now.typing?.let { return typed(now, it, key) }
    return when (key) {
        Key.Up, Key.Typed("k") -> Next(now.moved(-1))
        Key.Down, Key.Typed("j") -> Next(now.moved(1))
        Key.PageUp -> Next(now.moved(-now.page))
        Key.PageDown -> Next(now.moved(now.page))
        Key.Typed(":") -> Next(now.copy(typing = Typing(':', "")))
        else -> Next(now)
    }
}

/** How far a page is: what is left of the terminal's height beside the top, the foot and one line that stays in sight. */
private val State.page: Int get() = (size.height - 6).coerceAtLeast(1)

private fun State.moved(by: Int): State {
    val stops = stops(here).ifEmpty { return this }
    val place = (here.cursor.place + by).coerceIn(stops.indices)
    return top(here.copy(cursor = Cursor(stops[place], place)))
}

/** The screen shown is this one now. */
internal fun State.top(place: Place): State = copy(stack = stack.dropLast(1) + place)

/** One screen further; on the screen that is shown already nothing changes. */
internal fun State.to(on: On): State = if (here.on == on) this else copy(stack = stack + Place(on)).settled()

/** A key while a word is typed after `:`. */
private fun typed(state: State, typing: Typing, key: Key): Next = when (key) {
    Key.Esc -> Next(state.copy(typing = null))
    Key.Enter -> state.copy(typing = null).let { if (typing.text == QUIT) Next(it, listOf(Effect.Leave(0))) else Next(it.kind(typing.text)) }
    is Key.Typed -> Next(state.copy(typing = typing.copy(text = typing.text.with(key))))
    else -> Next(state)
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

private const val FIRST = "first"

/** Back to the first screen of the office shown. */
private fun State.first(): State {
    val first = On.First(scope)
    val at = stack.indexOfLast { it.on == first }
    return if (at >= 0) copy(stack = stack.take(at + 1)) else copy(stack = stack.take(1) + Place(first)).settled()
}
