package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

private const val TOP = "office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · not signed in"

private const val ITEM = """{"view": {"name": "item #4127", "seq": 48211, "title": "#4127", "empty": "", "lines": ["#4127 · B · ruling-request · KP/P5/S5.9 · from principal", "   default: cleared", "   sudo kp rule 4127 <outcome> [text] seat=reviewer-5", "", "The reviewer's form was refused three times."], "typed": ["sudo kp reverse 4131"]}}"""
private const val HOLD = """{"view": {"name": "hold h-77", "seq": 48211, "title": "hold h-77", "empty": "", "rows": [{"key": "reviewer-5", "line": "reviewer-5 stuck", "enter": ["run", "status", "reviewer-5"]}, {"key": "KP/P5/S5.9", "line": "← KP/P5/S5.9 re_review", "enter": ["view", "stage", "KP/P5/S5.9"]}], "typed": ["kp budget top-up reviewer-5 refusals 3"]}}"""

/** Enter, `d`, `l`, Esc, `/` and `?`; a page; a hand in a stage that signs in to nothing (design §4.1 to §4.4, §4.6). */
class LookingSpec : FunSpec({
    fun first(height: Int = 13) = heard(FIRST_SCREEN, Size(120, height))
    fun State.asks(key: Key) = update(this, Event.Pressed(key)).effects
    fun State.brought(words: String, vararg lines: String, code: Int = 0) = update(this, Event.Brought(0, words.split(" "), lines.toList(), code)).state

    test("Enter leads where the row says: a view asked once, kp words, a transcript, or a view that is held") {
        first().asks(Key.Enter) shouldBe listOf(Effect.Ask(0, listOf("view", "item", "#4127")))
        first().types(":stages").presses(Key.Down, Key.Down, Key.Down).asks(Key.Enter) shouldBe listOf(Effect.Run(0, listOf("status", "KP/P5/S5.9")))
        first().types(":seats").asks(Key.Enter) shouldBe listOf(Effect.Follow(0, listOf("transcript", "coder-9", "--follow")))
        val leads = """{"view": {"name": "inbox", "seq": 1, "title": "inbox · 1", "empty": "", "rows": [{"key": "a", "line": "the seats", "enter": ["view", "seats"]}]}}"""
        update(first().hears(0, listOf(leads)), Event.Pressed(Key.Enter)).let { it.effects to it.state.here.on } shouldBe (emptyList<Effect>() to On.Kind("seats", 0))
    }

    test("d asks what the row prints, l the seat's transcript") {
        first().asks(Key.Typed("d")) shouldBe listOf(Effect.Run(0, listOf("show", "4127")))
        first().types(":seats").asks(Key.Typed("l")) shouldBe listOf(Effect.Follow(0, listOf("transcript", "coder-9", "--follow")))
    }

    test("the screen that waits says what for; what comes is shown as kp printed it; Esc goes back to the row") {
        val waits = first(8).presses(Key.Down, Key.Typed("d"))
        waits shows """
            $TOP

            waiting for kp show m-0512 on dsk




            <:> kind   <esc> back   <?> keys
        """
        waits.brought("show m-0512", "m-0512 · status-report", "body:", "   | all is well") shows """
            $TOP

            kp show m-0512
            m-0512 · status-report
            body:
               | all is well

            <:> kind   <esc> back   <?> keys
        """
        waits.brought("show m-0512", "late").presses(Key.Esc) shouldBe first(8).presses(Key.Down)
        waits.brought("show m-0511", "of another") shouldBe waits
        waits.brought("show m-0512", code = 4).drawn().lines[3] shouldBe "it printed nothing and ended with 4"
    }

    test("a key that does nothing on this row does nothing, quietly, and is not in the foot") {
        val solved = first().types(":holds").presses(Key.Down)
        solved.drawn().lines.last() shouldBe "<enter> open   <:> kind   </> narrow   <esc> back   <?> keys"
        for (key in listOf(Key.Typed("d"), Key.Typed("l"), Key.Typed("R"), Key.Typed("x"), Key.Typed("0"), Key.Typed("1"), Key.Left, Key.Right)) {
            withClue(key) { update(solved, Event.Pressed(key)) shouldBe Next(solved) }
        }
        val budgets = first().types(":budgets")
        for (key in listOf(Key.Enter, Key.Typed("/"), Key.Down)) withClue(key) { update(budgets, Event.Pressed(key)) shouldBe Next(budgets) }
        for (form in listOf("""["dance", "a"]""", """["view"]""", """["transcript"]""", "[]")) {
            val odd = first().hears(0, listOf("""{"view": {"name": "inbox", "seq": 1, "title": "", "empty": "", "rows": [{"key": "a", "line": "a", "enter": $form}]}}"""))
            withClue(form) { update(odd, Event.Pressed(Key.Enter)) shouldBe Next(odd); odd.drawn().lines.last() shouldBe "<:> kind   </> narrow   <?> keys" }
        }
    }

    test("a row whose words hold a control character asks nothing, says so, and the program goes on") {
        for (field in listOf(""""enter": ["view", "item", "a\u0000b"]""", """"enter": ["run", "status", "a\nb"]""", """"enter": ["transcript", "a\u0000b"]""")) withClue(field) {
            val odd = first().hears(0, listOf("""{"view": {"name": "inbox", "seq": 1, "title": "", "empty": "", "rows": [{"key": "a", "line": "a", $field}]}}"""))
            update(odd, Event.Pressed(Key.Enter)) shouldBe Next(odd.copy(said = "nothing is asked: a word of this row holds a control character"))
        }
        val odd = first().hears(0, listOf("""{"view": {"name": "inbox", "seq": 1, "title": "", "empty": "", "rows": [{"key": "a", "line": "a", "prints": ["show", "\u0000"], "transcript": "\u0007"}]}}"""))
        for (key in listOf("d", "l")) update(odd, Event.Pressed(Key.Typed(key))) shouldBe Next(odd.copy(said = "nothing is asked: a word of this row holds a control character"))
    }

    test("Esc goes back one screen, and at the first screen does nothing") {
        val deep = first().types(":holds").types(":seats").presses(Key.Typed("?"))
        deep.presses(Key.Esc) shouldBe first().types(":holds").types(":seats")
        deep.presses(Key.Esc, Key.Esc) shouldBe first().types(":holds")
        deep.presses(Key.Esc, Key.Esc, Key.Esc, Key.Esc) shouldBe first()
    }

    test("? shows the keys, as a screen") {
        first(17).presses(Key.Typed("?")) shows """
            $TOP

            keys
              : and a kind's word    goes to that kind
              :q, Ctrl-C             leaves
              arrows, j, k           move the cursor; page up and page down, by a page
              End                    goes to the end; a transcript is followed again
              Enter                  goes into the row
              Esc                    goes back one screen; ends what / has narrowed
              d                      shows what kp prints of the row
              l                      on a seat: its transcript
              /                      narrows the list by the text typed
              ?                      the keys
              A, D, R, S             the hands: approve, decline, rule, seen


            <:> kind   <esc> back
        """
    }

    test("an item's page: its lines, its commands to type, and in the foot the hands of its inbox row") {
        val page = first(13).presses(Key.Enter).brought("view item #4127", ITEM)
        page shows """
            $TOP

            #4127
            #4127 · B · ruling-request · KP/P5/S5.9 · from principal
               default: cleared
               sudo kp rule 4127 <outcome> [text] seat=reviewer-5

            The reviewer's form was refused three times.

                sudo kp reverse 4131


            <R> rule   <:> kind   <esc> back   <?> keys
        """
        // The ticket has been answered elsewhere: the page stays, its hands go.
        page.hears(0, listOf("""{"view": {"name": "inbox", "seq": 2, "title": "inbox · 0", "empty": "nothing waits for Bora", "rows": []}}"""))
            .drawn().lines.last() shouldBe "<:> kind   <esc> back   <?> keys"
    }

    test("a hold's page: its chain as rows, each leading where it says, and the command the office names") {
        val page = first(9).presses(Key.Down, Key.Down, Key.Enter).brought("view hold h-77", HOLD)
        page shows """
            $TOP

            hold h-77
            > reviewer-5 stuck
              ← KP/P5/S5.9 re_review

                kp budget top-up reviewer-5 refusals 3

            <enter> open   <:> kind   <esc> back   <?> keys
        """
        page.asks(Key.Enter) shouldBe listOf(Effect.Run(0, listOf("status", "reviewer-5")))
        page.presses(Key.Down).asks(Key.Enter) shouldBe listOf(Effect.Ask(0, listOf("view", "stage", "KP/P5/S5.9")))
    }

    test("a page longer than the terminal scrolls, to its last line and back") {
        val page = first(9).presses(Key.Typed("d")).brought("show 4127", *Array(20) { "line ${it + 1}" })
        page.drawn().lines.subList(2, 7) shouldBe listOf("kp show 4127", "line 1", "line 2", "line 3", "line 4")
        page.presses(Key.Down).drawn().lines[2] shouldBe "line 1"
        page.presses(Key.PageDown).drawn().lines[2] shouldBe "line 4"
        val end = page.presses(*Array(30) { Key.PageDown })
        end.drawn().lines.subList(2, 7) shouldBe listOf("line 16", "line 17", "line 18", "line 19", "line 20")
        end.drawn().cursor shouldBe null
        end.presses(*Array(30) { Key.PageUp }).drawn() shouldBe page.drawn()
    }

    test("at a long page's end the first key back scrolls, under a top of one line and of two") {
        for (width in listOf(120, 90)) withClue(width) {
            val end = first(9).copy(size = Size(width, 9)).presses(Key.Typed("d")).brought("show 4127", *Array(20) { "line ${it + 1}" }).presses(*Array(30) { Key.Down })
            val shown = end.drawn().lines.filter { it.startsWith("line ") }
            shown.last() shouldBe "line 20"
            end.presses(Key.Up).drawn().lines.filter { it.startsWith("line ") } shouldBe listOf("line ${19 - shown.size + 1}") + shown.dropLast(1)
        }
    }

    test("a page that is all in sight keeps its mark on a row: past the last one, and before the first, nothing moves") {
        val page = first(9).presses(Key.Down, Key.Down, Key.Enter).brought("view hold h-77", HOLD)
        page.presses(Key.Down, Key.Down, Key.Down).drawn() shouldBe page.presses(Key.Down).drawn()
        page.presses(Key.PageDown).drawn() shouldBe page.presses(Key.Down).drawn()
        page.presses(Key.Up).drawn() shouldBe page.drawn()
        page.presses(Key.Down, Key.Down, Key.Up).drawn() shouldBe page.drawn()
    }

    test("a page with lines and rows that is longer than the terminal opens at its beginning; each Down scrolls it or moves its mark, to the last row") {
        val lines = (1..6).joinToString { "\"line $it\"" }
        val long = """{"view": {"name": "hold h-77", "seq": 1, "title": "hold h-77", "empty": "", "lines": [$lines], "rows": [{"key": "a", "line": "row a"}, {"line": "between"}, {"key": "b", "line": "row b"}]}}"""
        val page = first(9).presses(Key.Down, Key.Down, Key.Enter).brought("view hold h-77", long)
        val screens = generateSequence(page) { it.presses(Key.Down) }.take(9).map { it.drawn().lines.subList(2, 7) }.toList()
        screens.first() shouldBe listOf("hold h-77", "line 1", "line 2", "line 3", "line 4")
        screens[5] shouldBe listOf("line 5", "line 6", "  row a", "  between", "  row b")
        screens[6] shouldBe listOf("line 5", "line 6", "> row a", "  between", "  row b")
        screens[7] shouldBe listOf("line 5", "line 6", "  row a", "  between", "> row b")
        screens[8] shouldBe screens[7]
        screens.take(8).toSet().size shouldBe 8
        page.presses(*Array(8) { Key.Down }).presses(*Array(8) { Key.Up }).drawn() shouldBe page.drawn()
    }

    test("a hand where the office gives no sitting says the office's reason, in one line; where it gives one, that the sign-in is not built") {
        val closed = first().hears(0, listOf(FIRST_SCREEN[1].replace("""{"gives": true, "accepted": ["fence.written-and-run"]}""", """{"gives": false, "reason": "fence.hides: not shown"}""")))
        update(closed, Event.Pressed(Key.Typed("R"))) shouldBe Next(closed.copy(said = "no hands: fence.hides: not shown"))
        update(first(), Event.Pressed(Key.Typed("R"))) shouldBe Next(first().copy(said = "the sign-in is not built yet: nothing is sent"))
        val page = first().presses(Key.Enter).brought("view item #4127", ITEM)
        update(page, Event.Pressed(Key.Typed("R"))) shouldBe Next(page.copy(said = "the sign-in is not built yet: nothing is sent"))
        first().presses(Key.Typed("R")).drawn().lines.takeLast(2).first() shouldBe "the sign-in is not built yet: nothing is sent"
    }

    test("a hand the office gives under a key that is no capital letter is none: no lower-case key writes") {
        val low = first().hears(0, listOf("""{"view": {"name": "inbox", "seq": 1, "title": "", "empty": "", "rows": [{"key": "a", "line": "a", "hands": [{"key": "r", "name": "rule", "words": ["rule"], "first": 0, "tail": [], "text": false}]}]}}"""))
        update(low, Event.Pressed(Key.Typed("r"))) shouldBe Next(low)
        low.drawn().lines.last() shouldBe "<:> kind   </> narrow   <?> keys"
    }

    test("/ narrows the rows by their line as it is typed, and the titles say how many of how many are matching") {
        val typing = first().types("/rul")
        typing shows """
            $TOP

            inbox · 2 · 1 of 2 matching
            > #4127 · B · ruling-request · KP/P5/S5.9 · from principal

            holds · 1 · 0 of 1 matching

            stages · 1 · 0 of 1 matching




            /rul
        """
        typing.presses(Key.Enter).drawn().lines.last() shouldBe "<enter> open   <d> what kp prints   <R> rule   <:> kind   </> narrow   <esc> all rows   <?> keys"
        first().types("/m-0").drawn().let { it.lines[it.cursor!!] } shouldBe "> m-0512 · status-report · KP/P5/S5.9 · from teamlead-1"
    }

    test("Esc ends the narrowing and the rows are whole again; the next Esc goes back") {
        val holds = first().types(":holds")
        holds.types("/coder").drawn().lines.subList(2, 5) shouldBe listOf("holds · 1 · 1 of 2 matching", "> coder-9 waits ← grant asked of principal · solved by principal", "")
        // The cursor stays on the row it was on under the narrowing.
        holds.types("/coder").presses(Key.Esc).drawn() shouldBe holds.presses(Key.Down).drawn()
        // After Enter the next Esc ends the narrowing and stays on the screen, also on the first one.
        for (screen in listOf(holds to "/coder", first() to "/m-0")) withClue(screen.second) {
            val (whole, text) = screen
            whole.types(text).presses(Key.Enter).drawn().lines shouldNotBe whole.drawn().lines
            whole.types(text).presses(Key.Enter, Key.Esc).drawn() shouldBe whole.presses(Key.Down).drawn()
        }
        holds.types("/coder").presses(Key.Enter, Key.Esc, Key.Esc) shouldBe first()
    }

    test("a view that comes while the list is narrowed is narrowed too") {
        val more = FIRST_SCREEN[2].replace("m-0512 · status-report", "m-0512 · ruling-report").replace("inbox · 2", "inbox · 3")
        first().types("/ruling").hears(0, listOf(more)).drawn().lines.subList(2, 5) shouldBe
            listOf("inbox · 3 · 2 of 2 matching", "> #4127 · B · ruling-request · KP/P5/S5.9 · from principal", "  m-0512 · ruling-report · KP/P5/S5.9 · from teamlead-1")
    }
})
