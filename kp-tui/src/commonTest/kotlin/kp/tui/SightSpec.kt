package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** An office's first screen whose bands do not all fit into the terminal (Collite/keporkak#258; KB S1.3). */
class SightSpec : FunSpec({
    fun rows(count: Int) = (1..count).joinToString { """{"key": "m-$it", "line": "told $it"}""" }
    fun inbox(count: Int) = """{"view": {"name": "inbox", "seq": 1, "title": "inbox · $count", "empty": "nothing waits for Bora", "rows": [${rows(count)}]}}"""
    fun told(count: Int, height: Int = 18) = heard(FIRST_SCREEN + inbox(count), Size(120, height))
    fun State.on(): String = drawn().let { it.lines[it.cursor!!] }
    fun State.downs(times: Int): State = presses(*Array(times) { Key.Down })
    val below = listOf(
        "", "holds · 1", "  reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04",
        "", "stages · 1", "  KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100",
    )
    fun State.bands() = drawn().lines.drop(2).dropLast(2)

    test("a long inbox leaves every other band in sight, and takes the lines they do not need") {
        told(40).bands() shouldBe listOf("inbox · 40", "> told 1") + (2..7).map { "  told $it" } + below
        // Where all of it fits nothing is different.
        told(7).bands() shouldBe listOf("inbox · 7", "> told 1") + (2..7).map { "  told $it" } + below
        told(6).bands() shouldBe listOf("inbox · 6", "> told 1") + (2..6).map { "  told $it" } + below + ""
    }

    test("the cursor goes down through every row in the office's order and up again, and is always in sight") {
        val lines = (1..40).map { "> told $it" } + listOf(below[2], below[5]).map { "> " + it.drop(2) }
        val down = (1..41).runningFold(told(40)) { state, _ -> state.presses(Key.Down) }
        down.map { it.on() } shouldBe lines
        (1..41).runningFold(down.last()) { state, _ -> state.presses(Key.Up) }.map { it.on() } shouldBe lines.reversed()
        for (state in down) state.drawn().lines.let { all ->
            all.size shouldBe 18
            for (title in listOf("inbox · 40", "holds · 1", "stages · 1")) withClue("$title, ${state.on()}") { all.count { it == title } shouldBe 1 }
        }
    }

    test("in the long band the cursor is in the middle of what is shown; from another band its beginning is shown") {
        told(40).downs(20).bands() shouldBe listOf("inbox · 40") + (18..20).map { "  told $it" } + "> told 21" + (22..24).map { "  told $it" } + below
        told(40).downs(39).bands() shouldBe listOf("inbox · 40") + (34..39).map { "  told $it" } + "> told 40" + below
        told(40).downs(40).bands().take(8) shouldBe listOf("inbox · 40") + (1..7).map { "  told $it" }
    }

    test("two long bands: the one without the cursor keeps three rows") {
        val stages = """{"view": {"name": "stages", "seq": 1, "title": "stages · 9", "empty": "", "rows": [${(1..9).joinToString { """{"key": "s-$it", "line": "stage $it"}""" }}]}}"""
        val both = heard(FIRST_SCREEN + inbox(40) + stages, Size(120, 18))
        both.bands() shouldBe listOf("inbox · 40", "> told 1") + (2..5).map { "  told $it" } + below.take(4) + "stages · 9" + (1..3).map { "  stage $it" }
        both.downs(41).bands() shouldBe listOf("inbox · 40") + (1..3).map { "  told $it" } + below.take(4) + "stages · 9" + "> stage 1" + (2..5).map { "  stage $it" }
    }

    test("a page is one of the cursor's band, with one line of the last in sight") {
        told(40).presses(Key.PageDown).on() shouldBe "> told 7"
        told(40).presses(Key.PageDown, Key.PageDown, Key.PageUp).on() shouldBe "> told 7"
        told(40).presses(Key.End).on() shouldBe "> " + below[5].drop(2)
    }

    test("a row that comes or goes above the cursor, and a narrowing") {
        val on = told(40).downs(20)
        on.hears(0, listOf(inbox(30))).let { it.on() shouldBe "> told 21"; it.bands().takeLast(6) shouldBe below }
        // Its row is gone and the list is shorter: the cursor is at its end, as on every screen.
        on.hears(0, listOf(inbox(3))).on() shouldBe "> " + below[5].drop(2)
        told(40).types("/told 1").bands().take(3) shouldBe listOf("inbox · 40 · 11 of 40 matching", "> told 1", "  told 10")
    }

    test("a terminal too low for three rows of each band has the one list, as it always had") {
        // The bands need four, two and two lines and the two between them: ten, and four more for the top and the foot.
        told(40, 13).bands() shouldBe listOf("inbox · 40", "> told 1") + (2..8).map { "  told $it" }
        told(40, 14).bands() shouldBe listOf("inbox · 40", "> told 1", "  told 2", "  told 3") + below
        for (height in 1..13) for (downs in listOf(0, 20, 41)) withClue("$height, $downs") { told(40, height).downs(downs).drawn().lines.size shouldBe height }
    }

    test("the overview of several offices and a kind's own screen are one list still") {
        sight(emptyList(), 3, 5) shouldBe null
        told(40).types(":holds").bandSizes shouldBe emptyList()
        started(listOf("mac", "dsk"), Size(120, 12)).bandSizes shouldBe emptyList()
    }
})
