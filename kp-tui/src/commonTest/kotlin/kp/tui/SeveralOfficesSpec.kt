package kp.tui

import io.kotest.assertions.withClue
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
        val state = started(listOf("mac", "dsk", "old", "new"), Size(180, 16)).hears(1, DSK_OF_TWO).hears(0, MAC_OF_TWO).hears(3, listOf("""{"hello": {"feed": 2, "office": "new"}}""")).with(0) { copy(stale = true) }.copy(size = Size(180, 17))
        state shows """
            all offices · as of 14:02:07
            stale — mac, last heard 14:02:07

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

    fun State.stale(vararg offices: Int) = offices.fold(this) { state, office -> state.with(office) { copy(stale = true) } }

    test("a stale office is named on the top of a kind of all offices, where it has no row of its own") {
        two(9).types(":holds").stale(0) shows """
            all offices · as of 14:02:07
            stale — mac, last heard 14:02:07

            dsk · holds · 1   mac · holds · 0
            > dsk · reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04
              mac · no hold is open


            <enter> open   <:> kind   </> narrow   <1> to <2> one office   <esc> back   <?> keys
        """
    }

    test("with every office stale there is no as of, and each is named, in the order of their names") {
        two(9).types(":holds").stale(0, 1) shows """
            all offices
            stale — dsk, last heard 14:02:07
            stale — mac, last heard 14:02:07

            dsk · holds · 1   mac · holds · 0
            > dsk · reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04
              mac · no hold is open

            <enter> open   <:> kind   </> narrow   <1> to <2> one office   <esc> back   <?> keys
        """
    }

    test("a stale office is named on the top when the inbox is longer than the terminal and the offices' rows are below it") {
        val rows = (1..20).joinToString { """{"key": "#$it", "line": "#$it · A · stage-exit"}""" }
        val long = """{"view": {"name": "inbox", "seq": 48212, "title": "inbox · 20", "empty": "", "rows": [$rows]}}"""
        two(14).hears(1, listOf(long)).stale(0) shows """
            all offices · as of 14:02:07
            stale — mac, last heard 14:02:07

            dsk · inbox · 20   mac · inbox · 1
            > dsk · #1 · A · stage-exit
              dsk · #2 · A · stage-exit
              dsk · #3 · A · stage-exit
              dsk · #4 · A · stage-exit
              dsk · #5 · A · stage-exit
              dsk · #6 · A · stage-exit
              dsk · #7 · A · stage-exit
              dsk · #8 · A · stage-exit

            <:> kind   </> narrow   <1> to <2> one office   <?> keys
        """
    }

    test("neither stale nor the office's name nor as of is cut by a narrow terminal") {
        val state = two().stale(0)
        state.copy(size = Size(40, 12)).drawn().lines.take(3) shouldBe listOf("all offices · as of 14:02:07", "stale — mac, last heard 14:02:07", "")
        state.copy(size = Size(20, 12)).drawn().lines.take(4) shouldBe listOf("all offices", "as of 14:02:07", "stale — mac, last he", "")
    }

    test("a very long line of one office's head takes nothing from the top") {
        val kept = " · kept daemon 0.9.1, built at the exit of KP/P5/S5.16 — its swap waits for the seats coder-9, reviewer-5 and teamlead-1"
        val head = DSK_OF_TWO[1].replace("log at seq 48211", "log at seq 48211$kept")
        two().hears(1, listOf(head)).stale(0).copy(size = Size(80, 12)).drawn().lines.take(3) shouldBe
            listOf("all offices · as of 14:02:07", "stale — mac, last heard 14:02:07", "")
    }

    test("a page of text scrolls to its last line also under a top of three lines") {
        val end = two(12).presses(Key.Typed("?")).stale(0, 1).presses(*Array(30) { Key.PageDown }).drawn()
        end.lines.subList(8, 10) shouldBe listOf("  A, D, R, S             the hands: approve, decline, rule, seen", "  0, 1 to 9              all offices, one office")
    }

    test("the time over all offices is the oldest of those that are not stale") {
        fun at(office: Int, lines: List<String>) = two().hears(office, listOf(lines[1].replace("13:02:07Z", "13:01:55Z")))
        for ((office, lines) in listOf(0 to MAC_OF_TWO, 1 to DSK_OF_TWO)) withClue(office) {
            at(office, lines).drawn().lines.take(2) shouldBe listOf("all offices · as of 14:01:55", "")
            at(office, lines).stale(office).drawn().lines.take(2) shouldBe listOf("all offices · as of 14:02:07", "stale — ${listOf("mac", "dsk")[office]}, last heard 14:01:55")
        }
    }

    test("a kind that an office does not have is said so; one that has not come yet is not heard yet") {
        val five = started(listOf("mac.local", "dsk"), Size(120, 9)).hears(0, MAC_OF_TWO).hears(1, AS_DSK_FEEDS)
        five.types(":holds") shows """
            all offices · as of 14:02:07

            mac · holds · 0
              dsk · no kind holds
              mac · no hold is open



            <:> kind   <1> to <2> one office   <esc> back   <?> keys
        """
        five.types(":holds").presses(Key.Typed("1")) shows """
            office dsk · rules 278b46af6c93 · log at seq 51007
            as of 20:41:30        Bora: present · no hands: this office gives no sitting yet

            holds
              no kind holds



            <:> kind   <0> all offices   <1> to <2> one office   <esc> back   <?> keys
        """
        five.types(":seats").drawn().lines.subList(2, 5) shouldBe listOf("dsk · seats · 1", "> dsk · seat coder-12: idle · KT/P3/S3.2", "  mac · not heard yet")
    }

    test("an office's inbox in the overview is its kind of that name, wherever its first screen has it; without one it says so (D-22)") {
        fun first(kinds: String) = listOf(DSK_OF_TWO[0].replace(""""first": ["inbox", "holds", "stages"]""", """"first": [$kinds]""")) + DSK_OF_TWO.drop(1)
        fun overview(dsk: List<String>) = started(listOf("mac.local", "dsk"), Size(180, 12)).hears(1, dsk).hears(0, MAC_OF_TWO).drawn().lines.subList(2, 5)
        val both = listOf("dsk · inbox · 1   mac · inbox · 1", "> dsk · #4127 · B · ruling-request · KP/P5/S5.9 · from principal", "  mac · m-0031 · status-report · TOY/P1/S1.2 · from teamlead-1")
        overview(DSK_OF_TWO) shouldBe both
        overview(first(""""plan", "inbox"""")) shouldBe both
        overview(first("")) shouldBe both
        val none = first("").map { it.replace(""""kinds": ["inbox", """, """"kinds": [""") }.filter { """"name": "inbox"""" !in it }
        overview(none).take(2) shouldBe listOf("mac · inbox · 1", "  dsk · no kind inbox")
    }

    test("with one office none of it shows: no overview, no column, no numbers") {
        val one = heard(FIRST_SCREEN)
        for (digit in listOf("0", "1", "2")) one.presses(Key.Typed(digit)) shouldBe one
        one.drawn().lines.none { "all offices" in it || "one office" in it || it.startsWith("> dsk") } shouldBe true
    }
})
