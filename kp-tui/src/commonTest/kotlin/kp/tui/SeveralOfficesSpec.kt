package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** Several offices in one program (design §4.7, detailed design §8). They are named in one order and shown in that of their names. */
class SeveralOfficesSpec : FunSpec({
    fun two(height: Int = 12) = started(listOf("mac.local", "dsk"), Size(180, height)).hears(1, DSK_OF_TWO).hears(0, MAC_OF_TWO).signedIn(1)
    val foot = "<:> kind   </> narrow   <1> to <2> one office   <?> keys"

    test("the overview: the inboxes office after office, then a row for each office") {
        two() shows """
            all offices · as of 14:02:07

            dsk · inbox · 1   mac · inbox · 1
            > dsk · #4127 · B · ruling-request · KP/P5/S5.9 · from principal
              mac · m-0031 · status-report · TOY/P1/S1.2 · from teamlead-1

            offices · 2
              office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07 · Bora: present · signed in     · 1 ticket · 0 told · 1 hold · 1 stage · 5 seats
              office mac · rules 278b46af6c93 · log at seq 9120  · as of 14:02:07 · Bora: absent  · no hands      · 0 tickets · 1 told · 0 holds · 1 stage · 4 seats


            <enter> open   <d> what kp prints   <R> rule   $foot
        """
    }

    test("Enter on an office's row opens that office's first screen, as with one office; Esc comes back") {
        val mac = two().presses(Key.Down, Key.Down, Key.Down, Key.Enter)
        mac shows """
            office mac · rules 278b46af6c93 · log at seq 9120 · as of 14:02:07        Bora: absent · no hands: fence.hides: the office has no fence

            inbox · 1
            > m-0031 · status-report · TOY/P1/S1.2 · from teamlead-1

            holds · 0
              no hold is open

            stages · 1
              TOY/P1/S1.2 · building · 0:31 · coder-2 busy · 1.12 USD

            <enter> open   <d> what kp prints   <:> kind   </> narrow   <0> all offices   <1> to <2> one office   <esc> back   <?> keys
        """
        mac.presses(Key.Esc) shouldBe two().presses(Key.Down, Key.Down, Key.Down)
    }

    test("0 is all offices, 1 and 2 one, in the overview's order; a number with no office does nothing") {
        two().presses(Key.Typed("1")).here.on shouldBe On.First(1)
        two().presses(Key.Typed("2")).here.on shouldBe On.First(0)
        two().presses(Key.Typed("2"), Key.Typed("0")) shouldBe two()
        two().presses(Key.Typed("3")) shouldBe two()
        two().types(":holds").presses(Key.Typed("1")).here.on shouldBe On.Kind("holds", 1)
        two().types(":holds").presses(Key.Typed("1"), Key.Typed("0")).here.on shouldBe On.Kind("holds", null)
    }

    test("a kind of all offices: each line begins with its office, also the one that says there is nothing") {
        two(9).types(":holds") shows """
            all offices · as of 14:02:07

            dsk · holds · 1   mac · holds · 0
            > dsk · reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04
              mac · no hold is open



            <enter> open   <:> kind   </> narrow   <1> to <2> one office   <esc> back   <?> keys
        """
    }

    test("what is asked on a row is asked of its office, and the hand of a row says its own office's reason") {
        update(two(), Event.Pressed(Key.Enter)).effects shouldBe listOf(Effect.Ask(1, listOf("view", "item", "#4127")))
        update(two().presses(Key.Down), Event.Pressed(Key.Enter)).effects shouldBe listOf(Effect.Ask(0, listOf("view", "item", "m-0031")))
        val hands = MAC_OF_TWO[2].replace(""""prints"""", """"hands": [{"key": "S", "name": "seen", "words": ["seen"], "first": 0, "tail": [], "text": false}], "prints"""")
        two().hears(0, listOf(hands)).presses(Key.Down, Key.Typed("S")).said shouldBe "no hands: fence.hides: the office has no fence"
    }

    test("one office stale, one not heard, one of another feed: each says so on its row, and the others go on") {
        val state = started(listOf("mac", "dsk", "old", "new"), Size(180, 16)).hears(1, DSK_OF_TWO).hears(0, MAC_OF_TWO).hears(3, listOf("""{"hello": {"feed": 2, "office": "new"}}""")).with(0) { copy(stale = true) }
        state shows """
            all offices · as of 14:02:07

            dsk · inbox · 1   mac · inbox · 1
            > dsk · #4127 · B · ruling-request · KP/P5/S5.9 · from principal
              mac · m-0031 · status-report · TOY/P1/S1.2 · from teamlead-1
              new speaks feed 2; this kp-tui reads feed 1
              old has not been heard yet

            offices · 4
              office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07 · Bora: present · not signed in · 1 ticket · 0 told · 1 hold · 1 stage · 5 seats
              office mac · rules 278b46af6c93 · log at seq 9120  · stale — last heard 14:02:07 · Bora: absent  · no hands      · 0 tickets · 1 told · 0 holds · 1 stage · 4 seats
              new speaks feed 2; this kp-tui reads feed 1
              old has not been heard yet


            <enter> open   <d> what kp prints   <R> rule   <:> kind   </> narrow   <1> to <4> one office   <?> keys
        """
    }

    test("with one office none of it shows: no overview, no column, no numbers") {
        val one = heard(FIRST_SCREEN)
        for (digit in listOf("0", "1", "2")) one.presses(Key.Typed(digit)) shouldBe one
        one.drawn().lines.none { "all offices" in it || "one office" in it || it.startsWith("> dsk") } shouldBe true
    }
})
