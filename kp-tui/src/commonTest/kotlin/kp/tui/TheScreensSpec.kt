package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The screens of the detailed design, §7 and §8: these frames, these keys, this drawing — pasted, never built. */
class TheScreensSpec : FunSpec({
    test("the first screen: the inbox, the open holds and the stages, one list with one cursor (§7.2)") {
        heard(FIRST_SCREEN, size = Size(120, 13)).signedIn().shows(
            """
            office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · signed in

            inbox · 2
            > #4127 · B · ruling-request · KP/P5/S5.9 · from principal
              m-0512 · status-report · KP/P5/S5.9 · from teamlead-1

            holds · 1
              reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04

            stages · 1
              KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100

            <enter> open   <d> what kp prints   <R> rule   <:> kind   </> narrow   <?> keys
            """,
        )
    }

    val top = "office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · not signed in"

    test("the drawing's cursor is reported: it is on the inbox's first line") {
        heard(FIRST_SCREEN).drawn().cursor shouldBe 3
        heard(FIRST_SCREEN).presses(Key.Down, Key.Down).drawn().let { it.lines[it.cursor!!] } shouldBe "> reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04"
    }

    test("what dsk feeds since S5.16: five kinds, two bands, no hands and the office's reason") {
        heard(AS_DSK_FEEDS, Size(140, 10)) shows """
            office dsk · rules 278b46af6c93 · log at seq 51007 · as of 20:41:30        Bora: present · no hands: this office gives no sitting yet

            inbox · 1
            > 12-28 20:40 · #51002 · B · stage-exit · KT/P3/S3.2 · from teamlead-2

            stages · 1
              stage KT/P3/S3.2: in_review


            <enter> open   <d> what kp prints   <:> kind   </> narrow   <?> keys
        """
    }

    test("a band without rows has the office's own line; one that has not come yet says so") {
        val empty = """{"view": {"name": "inbox", "seq": 1, "title": "inbox · 0", "empty": "nothing waits for Bora", "rows": []}}"""
        heard(FIRST_SCREEN.take(2) + empty, Size(120, 13)) shows """
            $top

            inbox · 0
              nothing waits for Bora

            holds
              not heard yet

            stages
              not heard yet


            <:> kind   <?> keys
        """
    }

    test("a band ends at the view's first row with no key; one that has none above it shows all its rows, never that there is nothing (D-22)") {
        val office = FIRST_SCREEN[0].replace(""""first": ["inbox", "holds", "stages"]""", """"first": ["plan", "holds", "budgets"]""")
        heard(listOf(office) + FIRST_SCREEN.drop(1), Size(120, 15)) shows """
            $top

            plan · 2 stages
              KP/P5 · 1 of 2 exited
                 KP/P5/S5.8 · exited · after S5.7
                 KP/P5/S5.9 · re_review · after S5.8

            holds · 1
            > reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04

            budgets · 1
              refusals · reviewer-5 · 3 given · 3 spent · light on · teamlead tops it up


            <enter> open   <d> what kp prints   <:> kind   </> narrow   <?> keys
        """
    }

    test("a top that does not fit takes two lines, and the second begins with as of, or with stale") {
        val narrow = heard(FIRST_SCREEN, Size(60, 6)).signedIn()
        narrow.drawn().lines.take(3) shouldBe listOf("office dsk · rules 278b46af6c93 · log at seq 48211", "as of 14:02:07        Bora: present · signed in", "")
        narrow.with { copy(stale = true) }.copy(size = Size(40, 6)).drawn().lines.take(3) shouldBe
            listOf("office dsk · rules 278b46af6c93 · log at", "stale — last heard 14:02:07        Bora:", "")
    }

    test("a line longer than the terminal is cut at its edge and never wrapped, a wide character counted as two cells") {
        val wide = """{"view": {"name": "inbox", "seq": 1, "title": "inbox · 1", "empty": "", "rows": [{"key": "a", "line": "鯨鯨鯨鯨 čtyři velryby 🐋 a dost"}]}}"""
        val state = heard(FIRST_SCREEN.take(2) + wide, Size(60, 12))
        state.drawn().lines[4] shouldBe "> 鯨鯨鯨鯨 čtyři velryby 🐋 a dost"
        state.copy(size = Size(9, 12)).drawn().lines[4] shouldBe "> 鯨鯨鯨"
        state.copy(size = Size(10, 12)).drawn().lines[4] shouldBe "> 鯨鯨鯨鯨"
        state.copy(size = Size(12, 12)).drawn().lines.map { it.length <= 12 }.toSet() shouldBe setOf(true)
    }

    test("a list longer than the terminal scrolls with the cursor; the top and the foot stay") {
        val rows = (1..30).joinToString { """{"key": "k$it", "line": "seat $it"}""" }
        val seats = """{"view": {"name": "seats", "seq": 1, "title": "seats · 30", "empty": "", "rows": [$rows]}}"""
        val state = heard(FIRST_SCREEN.take(2) + seats, Size(120, 10)).types(":seats")
        state shows """
            $top

            seats · 30
            > seat 1
              seat 2
              seat 3
              seat 4
              seat 5

            <:> kind   </> narrow   <esc> back   <?> keys
        """
        state.presses(Key.PageDown, Key.PageDown, Key.PageDown) shows """
            $top

              seat 13
              seat 14
              seat 15
            > seat 16
              seat 17
              seat 18

            <:> kind   </> narrow   <esc> back   <?> keys
        """
        state.presses(*Array(40) { Key.Down }).drawn().let { it.lines[7] to it.cursor } shouldBe ("> seat 30" to 7)
    }

    test("the foot is on the last line of a terminal of any height, below a top that is never cut away") {
        val foot = "<enter> open   <d> what kp prints   <R> rule   <:> kind   </> narrow   <?> keys"
        val state = heard(FIRST_SCREEN)
        fun at(height: Int, state: State) = state.copy(size = Size(120, height)).drawn().lines
        for (height in 2..20) withClue(height) { at(height, state).let { it.size to it.last() } shouldBe (height to foot) }
        at(5, state) shouldBe listOf(top, "", "> #4127 · B · ruling-request · KP/P5/S5.9 · from principal", "", foot)
        at(4, state) shouldBe listOf(top, "", "", foot)
        at(3, state.types(":whale")) shouldBe listOf(top, "no kind whale — the kinds are inbox, holds, stages, seats, messages, budgets, plan", foot)
        at(2, state) shouldBe listOf(top, foot)
        at(1, state) shouldBe listOf(top)
    }

    test("the holds' own screen: the open ones, the office's line between, and what was solved (§7.3)") {
        val holds = heard(FIRST_SCREEN, Size(120, 9)).types(":holds")
        holds shows """
            $top

            holds · 1
            > reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04
              solved in the last day
              coder-9 waits ← grant asked of principal · solved by principal


            <enter> open   <d> what kp prints   <:> kind   </> narrow   <esc> back   <?> keys
        """
        holds.presses(Key.Down).drawn().cursor shouldBe 5
    }

    test("the seats, the messages with how many of how many, the budgets and the plan (§7.3)") {
        heard(FIRST_SCREEN, Size(120, 7)).types(":seats") shows """
            $top

            seats · 2
            > coder-9 · idle · KP/P5/S5.9 · opus · high · 3.10 USD
              reviewer-5 · ready · KP/P5/S5.9 · opus · high · 2.74 USD

            <enter> open   <d> what kp prints   <l> transcript   <:> kind   </> narrow   <esc> back   <?> keys
        """
        heard(FIRST_SCREEN, Size(120, 7)).types(":messages") shows """
            $top

            messages · 48211 · 2 of 48211
            > m-0512 · status-report · KP/P5/S5.9 · teamlead-1 → bora · 13:58
              m-0511 · ruling-request · KP/P5/S5.9 · principal → bora · 13:57

            <enter> open   <d> what kp prints   <:> kind   </> narrow   <esc> back   <?> keys
        """
        heard(FIRST_SCREEN, Size(120, 7)).types(":budgets") shows """
            $top

            budgets · 1
              refusals · reviewer-5 · 3 given · 3 spent · light on · teamlead tops it up


            <:> kind   <esc> back   <?> keys
        """
        heard(FIRST_SCREEN, Size(120, 8)).types(":plan") shows """
            $top

            plan · 2 stages
              KP/P5 · 1 of 2 exited
            >    KP/P5/S5.8 · exited · after S5.7
                 KP/P5/S5.9 · re_review · after S5.8

            <enter> open   <d> what kp prints   <:> kind   </> narrow   <esc> back   <?> keys
        """
    }

    test(":inbox and :stages lead to the first screen, from anywhere") {
        val first = heard(FIRST_SCREEN)
        for (word in listOf(":inbox", ":stages")) first.types(":holds").types(":seats").types(word) shouldBe first
    }

    test("a word that is no kind says so in one line and stays; the next key takes the line away") {
        val lost = heard(FIRST_SCREEN, Size(120, 7)).types(":seats").types(":budget")
        lost shows """
            $top

            seats · 2
            > coder-9 · idle · KP/P5/S5.9 · opus · high · 3.10 USD
              reviewer-5 · ready · KP/P5/S5.9 · opus · high · 2.74 USD
            no kind budget — the kinds are inbox, holds, stages, seats, messages, budgets, plan
            <enter> open   <d> what kp prints   <l> transcript   <:> kind   </> narrow   <esc> back   <?> keys
        """
        lost.presses(Key.Down).said shouldBe null
    }

    test("a word is seen as it is typed, can be mended, and Esc leaves it") {
        val typing = heard(FIRST_SCREEN).presses(Key.Typed(":"), Key.Typed("h"), Key.Typed("x"))
        typing.drawn().lines.last() shouldBe ":hx"
        typing.presses(Key.Typed("\u007f")).drawn().lines.last() shouldBe ":h"
        typing.presses(Key.Esc) shouldBe heard(FIRST_SCREEN)
    }

    test(":q leaves with 0; Ctrl-C with 130, also while a word is typed") {
        val state = heard(FIRST_SCREEN).presses(Key.Typed(":"), Key.Typed("q"))
        update(state, Event.Pressed(Key.Enter)).effects shouldBe listOf(Effect.Leave(0))
        update(state, Event.Pressed(Key.CtrlC)).effects shouldBe listOf(Effect.Leave(130))
        update(heard(FIRST_SCREEN), Event.Pressed(Key.CtrlC)).effects shouldBe listOf(Effect.Leave(130))
    }

    test("the kinds are the office's: one it gains is gone to by its own word") {
        val hello = """{"hello": {"feed": 1, "office": "dsk", "beat": "5s", "kinds": ["inbox", "whales"], "first": ["inbox"]}}"""
        val whales = """{"view": {"name": "whales", "seq": 1, "title": "whales · 1", "empty": "", "rows": [{"key": "w", "line": "a whale"}]}}"""
        heard(listOf(hello, FIRST_SCREEN[1], whales)).types(":whales").drawn().lines.subList(2, 4) shouldBe listOf("whales · 1", "> a whale")
    }
})
