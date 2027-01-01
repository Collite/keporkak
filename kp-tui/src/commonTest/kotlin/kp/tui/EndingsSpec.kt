package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The reason a feed's end is shown with, and what a read that failed shows (KB S1.2 T5; review-091 E1 to E3). */
class EndingsSpec : FunSpec({
    test("a line as one says it has no carriage return, and an empty one says nothing") {
        said("No route to host\r") shouldBe "No route to host"
        said("a  b ") shouldBe "a  b"
        for (nothing in listOf("", "\r", "  \r")) said(nothing) shouldBe null
    }

    test("at 255 it is ssh that ended, and its word on the error stream goes first") {
        reason(255, "Welcome to dsk", "No route to host") shouldBe "No route to host"
        reason(255, "Welcome to dsk", null) shouldBe "Welcome to dsk"
    }

    test("at any other exit it is kp that ended: what it printed goes before a notice of ssh's") {
        reason(1, "the office feeds eight already", "Warning: the key exchange is an old one") shouldBe "the office feeds eight already"
        reason(127, null, "sh: kp: command not found") shouldBe "sh: kp: command not found"
        reason(0, null, null) shouldBe null
    }

    test("a frame is never the reason, whatever it is of") {
        for (frame in listOf(FIRST_SCREEN.first(), """{"head": {"at": "?"}}""", "{}")) {
            reason(0, frame, null) shouldBe null
            reason(4, frame, "kp: no daemon answers") shouldBe "kp: no daemon answers"
            reason(255, frame, null) shouldBe null
        }
        reason(1, "{ is no frame", null) shouldBe "{ is no frame"
    }

    test("a feed that ends after its hello alone says how it ended, and no frame") {
        val ended = live(FIRST_SCREEN.take(1)).ends(0, reason(0, FIRST_SCREEN.first(), null))
        ended.drawn().lines.first() shouldBe "dsk: its feed ended with 0 — it is tried again"
    }

    test("a read that went well shows what was printed; one that failed shows the error stream under it") {
        shownOf(0, listOf("a", ""), listOf("a notice of ssh's")) shouldBe listOf("a", "")
        shownOf(1, listOf("kp: the office holds no seat x"), emptyList()) shouldBe listOf("kp: the office holds no seat x")
        shownOf(255, emptyList(), listOf("No route to host\r", "\r")) shouldBe listOf("No route to host")
    }

    test("a line longer than a megabyte is said, with the office's name, until the next key") {
        val told = update(live(), Event.TooLong(0)).state
        told.said shouldBe "dsk: a line longer than a megabyte is left out"
        told.presses(Key.Down).said shouldBe null
    }
})
