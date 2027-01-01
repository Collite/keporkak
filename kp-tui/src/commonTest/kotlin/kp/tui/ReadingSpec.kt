package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** What a line of a feed is to the program (`kb/contracts.md` §0, §3, §4, §8). */
class ReadingSpec : FunSpec({
    test("a line that is no frame, or a frame of a kind this program does not know, is passed over") {
        val before = heard(FIRST_SCREEN)
        for (line in listOf("", "kp: no daemon answers", "{", "[1]", "7", """{"frame": {}}""", """{"weather": {"seq": 1}}""", """{"view": 3}""", """{"view": {"name": "inbox"}}""", """{"hello": "dsk"}""")) {
            withClue(line) { before.hears(0, listOf(line)) shouldBe before }
        }
    }

    test("a field this program does not know is passed over, in a hello, a head, a view, a row and a hand") {
        val known = heard(FIRST_SCREEN)
        val more = FIRST_SCREEN.map { line -> line.replace("\"feed\": 1", "\"feed\": 1, \"new\": [1]").replace("\"seq\":", "\"new\": {\"a\": 1}, \"seq\":").replace("\"key\":", "\"new\": null, \"key\":") }
        heard(more) shouldBe known
    }

    test("an office whose hello names another feed is one line, and nothing more of it is read") {
        val other = """{"hello": {"feed": 2, "office": "dsk", "bands": {"now": ["inbox"]}}}"""
        val state = heard(listOf(other) + FIRST_SCREEN.drop(1), Size(80, 5))
        state shows """
            dsk speaks feed 2; this kp-tui reads feed 1



            <:> kind   <?> keys
        """
        // It has been brought up to date since: its feed begins again.
        state.hears(0, FIRST_SCREEN).copy(size = Size(120, 13)).drawn() shouldBe heard(FIRST_SCREEN).drawn()
    }

    test("a view whose name is empty, with rows and then with none, does not end the program") {
        val hello = """{"hello": {"feed": 1, "office": "dsk", "beat": "5s", "kinds": ["", "inbox"], "first": ["", "inbox"]}}"""
        fun nameless(rows: String) = """{"view": {"name": "", "seq": 1, "title": "t", "empty": "none", "rows": [$rows]}}"""
        val state = heard(listOf(hello, FIRST_SCREEN[1], nameless("""{"key": "a", "line": "a"}""")))
        state.drawn().lines.subList(2, 4) shouldBe listOf("t", "> a")
        state.hears(0, listOf(nameless(""))).drawn().lines.subList(2, 4) shouldBe listOf("t", "  none")
    }

    test("a hello of another feed that names no office is shown under the word it was started with") {
        heard(listOf("""{"hello": {"feed": 7}}""")).drawn().lines.first() shouldBe "dsk speaks feed 7; this kp-tui reads feed 1"
    }

    test("a hello without goes: every kind has a screen of its own") {
        val without = FIRST_SCREEN.map { it.replace(""", "goes": {"inbox": "first", "stages": "first"}""", "") }
        heard(without, Size(120, 7)).types(":stages") shows """
            office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · not signed in

            stages · 1
            > KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100


            <enter> open   <d> what kp prints   <:> kind   </> narrow   <esc> back   <?> keys
        """
    }

    test("a head without a sitting is read as one that gives it: not signed in, and no word of hands") {
        val without = FIRST_SCREEN.map { it.replace(""", "sitting": {"gives": true, "accepted": ["fence.written-and-run"]}""", "") }
        heard(without).drawn().lines.first() shouldBe
            "office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · not signed in"
    }
})
