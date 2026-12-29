package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The states of design §4.6 that need no clock, and what no office can write to the terminal (architecture §4.3). */
class StatesSpec : FunSpec({
    test("an office that has not been heard yet is one line, and the program can be left") {
        started(listOf("dsk"), Size(60, 5)) shows """
            dsk has not been heard yet



            <:> kind   <?> keys
        """
        started(listOf("dsk"), Size(60, 5)).types(":holds").said shouldBe "no kind is known yet: no office has been heard"
        update(started(listOf("dsk"), Size(60, 5)).presses(Key.Typed(":"), Key.Typed("q")), Event.Pressed(Key.Enter)).effects shouldBe listOf(Effect.Leave(0))
    }

    test("an office that cannot be reached is one line with the reason; one that was heard keeps its last screen, stale") {
        started(listOf("dsk"), Size(80, 5)).with { copy(unreached = "ssh: no route to host") }.drawn().lines.first() shouldBe
            "dsk cannot be reached: ssh: no route to host — it is tried again"
        val stale = heard(FIRST_SCREEN).with { copy(unreached = "ssh: no route to host", stale = true) }
        stale.drawn().lines shouldBe
            listOf("office dsk · rules 278b46af6c93 · log at seq 48211 · stale — last heard 14:02:07        Bora: present · not signed in") + heard(FIRST_SCREEN).drawn().lines.drop(1)
    }

    test("an office with an empty log shows the top, and for each kind its one line") {
        val rows = Regex(""""rows": \[.*]}}""")
        val empty = heard(AS_DSK_FEEDS.map { it.replace(rows, "\"rows\": []}}") }, Size(140, 10))
        empty.drawn().lines.subList(2, 7) shouldBe listOf("inbox · 1", "  nothing waits for Bora", "", "stages · 1", "  no stage is live")
        for ((word, line) in listOf(":seats" to "  no seat is in use", ":messages" to "  the log holds no message", ":plan" to "  the office reads no plan")) {
            withClue(word) { empty.types(word).drawn().lines[3] shouldBe line }
        }
    }

    test("a time is read by hand: over midnight, a leap day, a clock behind UTC, half an hour, another form as it came") {
        clock("2026-12-25T23:30:00Z") { 3600 } shouldBe "00:30:00"
        clock("2028-02-29T00:15:09Z") { -3600 } shouldBe "23:15:09"
        clock("2026-06-01T04:00:00Z") { 19_800 } shouldBe "09:30:00"
        clock("yesterday") { 3600 } shouldBe "yesterday"
        val asked = ArrayList<Long>()
        for (at in listOf("1970-01-01T00:00:00Z", "2028-02-29T00:00:00Z", "2028-03-01T00:00:00Z", "2026-12-25T13:02:07Z")) clock(at) { asked += it; 0 }
        asked shouldBe listOf(0L, 1_835_395_200L, 1_835_481_600L, 1_798_203_727L)
    }

    // An escape sequence that clears the screen, a carriage return, a right-to-left override, a bell.
    val foul = "a\u001b[2Jb\rc\u202Ed\u0007e"
    val clean = """a\u001b[2Jb\u000dc\u202ed\u0007e"""

    test("no control character and none that reorders text reaches the terminal, in any string of any screen") {
        val json = """a\u001b[2Jb\rc\u202Ed\u0007e"""
        val hello = """{"hello": {"feed": 1, "office": "$json", "beat": "5s", "kinds": ["inbox", "$json"], "first": ["inbox", "$json"]}}"""
        val head = """{"head": {"seq": 1, "at": "$json", "line": "$json", "presence": "$json", "counts": "$json", "sitting": {"gives": false, "reason": "$json"}}}"""
        val row = """{"key": "a", "line": "$json", "enter": ["run", "$json"], "hands": [{"key": "R", "name": "$json", "words": [], "first": 0, "tail": [], "text": false}]}"""
        val inbox = """{"view": {"name": "inbox", "seq": 1, "title": "$json", "empty": "", "rows": [$row]}}"""
        val nothing = """{"view": {"name": "$json", "seq": 1, "title": "t", "empty": "$json", "rows": []}}"""
        val page = """{"view": {"name": "p", "seq": 1, "title": "$json", "empty": "", "lines": ["$json"], "typed": ["$json"]}}"""
        val state = heard(listOf(hello, head, inbox, nothing), Size(400, 14))
        val asked = state.presses(Key.Enter)
        val screens = listOf(
            state, state.types(":x"), state.presses(Key.Typed("R")), asked,
            update(asked, Event.Brought(0, listOf(foul), listOf(foul), 0)).state,
            state.copy(stack = listOf(Place(On.Asked(0, listOf("view", "p"), view = (told(page) as Told.Shown).view)))),
            started(listOf(foul), Size(400, 5)), started(listOf("dsk"), Size(400, 5)).with { copy(unreached = foul) },
            heard(listOf("""{"hello": {"feed": 2, "office": "$json"}}"""), Size(400, 5)),
            started(listOf(foul, "b"), Size(400, 20)).hears(0, listOf(hello, head, inbox, nothing)),
        )
        for ((at, screen) in screens.withIndex()) withClue(at) {
            val text = screen.drawn().lines.joinToString("")
            text.filter { it.category in setOf(CharCategory.CONTROL, CharCategory.FORMAT) } shouldBe ""
            (clean in text) shouldBe true
        }
        state.drawn().lines.take(7) shouldBe listOf("$clean · as of $clean        $clean · no hands: $clean", "", clean, "> $clean", "", "t", "  $clean")
    }

    test("an escape the office has written is read as it wrote it") {
        heard(FIRST_SCREEN.take(2) + """{"view": {"name": "inbox", "seq": 1, "title": "", "empty": "", "rows": [{"key": "a", "line": "it wrote \\u001b[2J and a \\\\ too"}]}}""").drawn().lines[3] shouldBe
            """> it wrote \u001b[2J and a \\ too"""
    }

    test("the cut is of what is shown: an escape is as wide as its six characters") {
        heard(FIRST_SCREEN.take(2) + """{"view": {"name": "inbox", "seq": 1, "title": "", "empty": "", "rows": [{"key": "a", "line": "\u001b\u001b"}]}}""", Size(10, 14)).drawn().lines[4] shouldBe """> \u001b\u"""
    }
})
