package kp.tui

import io.kotest.matchers.shouldBe

/** An hour ahead of UTC, as Prague is in December. */
const val HOUR = 3600

/** The program after one office, `dsk`, has fed it these [lines]. */
fun heard(lines: List<String>, size: Size = Size(120, 13)): State = started(listOf("dsk"), size).hears(0, lines)

fun State.hears(office: Int, lines: List<String>): State = lines.fold(this) { state, line -> update(state, Event.Heard(office, line)).state }

/** A sitting stands: nothing in this stage can sign in, so a spec of a drawing that shows it says so by hand. */
fun State.signedIn(office: Int = 0): State = with(office) { copy(signedIn = true) }

/** The office as a spec needs it, where only a later stage brings it there. */
fun State.with(office: Int = 0, change: Office.() -> Office): State = copy(offices = offices.mapIndexed { at, it -> if (at == office) it.change() else it })

fun State.drawn(): Drawn = screen(this, size, plainCut, times(this) { HOUR })

/** The whole screen is this drawing. */
infix fun State.shows(drawing: String) = drawn().lines.joinToString("\n") shouldBe drawing.trimIndent().trim('\n')

fun State.presses(vararg keys: Key): State = keys.fold(this) { state, key -> update(state, Event.Pressed(key)).state }

/** The [text] typed character by character; one that begins with `:` is ended with Enter. */
fun State.types(text: String): State = text.fold(this) { state, character -> state.presses(Key.Typed(character.toString())) }
    .let { if (text.startsWith(":")) it.presses(Key.Enter) else it }
