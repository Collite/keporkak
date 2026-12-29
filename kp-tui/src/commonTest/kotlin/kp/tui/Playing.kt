package kp.tui

import io.kotest.matchers.shouldBe

/** An hour ahead of UTC, as Prague is in December. */
const val HOUR = 3600

/** The program after one office, `dsk`, has fed it these [lines]. */
fun heard(lines: List<String>, size: Size = Size(120, 13)): State = started(listOf("dsk"), size).hears(0, lines)

fun State.hears(office: Int, lines: List<String>): State = lines.fold(this) { state, line -> update(state, Event.Heard(office, line)).state }

/** A sitting stands: nothing in this stage can sign in, so a spec of a drawing that shows it says so by hand. */
fun State.signedIn(): State = this

fun State.drawn(): Drawn = screen(this, size, plainCut, times(this) { HOUR })

/** The whole screen is this drawing. */
infix fun State.shows(drawing: String) = drawn().lines.joinToString("\n") shouldBe drawing.trimIndent().trim('\n')
