package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The hero of design §5, its first leg: `kp-tui dsk` is open on the Mac while reviewer-5's pass on KP/P4/S4.14 is refused a third
 * time. What the office feeds, in order; what Bora sees; and the first keys he presses. It ends before any sign-in.
 */
class TheHeroSpec : FunSpec({
    fun head(seq: Int, at: String, presence: String = "Bora: absent") =
        """{"head": {"seq": $seq, "at": "2026-12-06T$at:00Z", "line": "office dsk · rules 278b46af6c93 · log at seq $seq", "presence": "$presence", "counts": "", "sitting": {"gives": true}}}"""
    fun view(name: String, title: String, empty: String, vararg rows: String) = """{"view": {"name": "$name", "seq": 1, "title": "$title", "empty": "$empty", "rows": [${rows.joinToString()}]}}"""
    fun inbox(vararg rows: String) = view("inbox", "inbox · ${rows.size}", "nothing waits for Bora", *rows)
    fun stage(state: String) = view("stages", "stages · 1", "no stage is in flight", """{"key": "KP/P4/S4.14", "line": "KP/P4/S4.14 · $state · reviewer-5 stuck", "enter": ["run", "status", "KP/P4/S4.14"]}""")
    val stuck = """{"key": "h-9", "line": "reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:01", "enter": ["view", "hold", "h-9"]}"""
    val solved = """{"line": "solved in the last day"}, {"key": "h-9", "line": "reviewer-5 stuck ← budget refusals spent · solved by teamlead"}"""
    val ticket = """{"key": "#4131", "line": "#4131 · B · ruling-request · KP/P4/S4.14 · from principal", "enter": ["view", "item", "#4131"], "prints": ["show", "4131"], "hands": [{"key": "R", "name": "rule", "words": ["rule", "4131"], "first": 1, "tail": ["seat=reviewer-5"], "text": true, "default": "cleared", "reaches": "principal", "signed": "signed by Bora"}, {"key": "D", "name": "decline", "words": ["decline", "4131"], "first": 0, "tail": [], "text": true, "reaches": "principal", "signed": "signed by Bora"}]}"""

    test("a stall below him comes and goes with nothing pressed; the next one comes up to him, and he opens it") {
        val quiet = started(listOf("dsk"), Size(110, 13)).hears(0, listOf(FIRST_SCREEN[0], head(301, "09:00"), inbox(), view("holds", "holds · 0", "no hold is open"), stage("review")))

        // The third refusal: the office records a hold whose release is the TeamLead's.
        val stands = quiet.hears(0, listOf(head(310, "09:12"), view("holds", "holds · 1", "no hold is open", stuck), stage("re_review")))
        stands shows """
            office dsk · rules 278b46af6c93 · log at seq 310 · as of 10:12:00        Bora: absent · not signed in

            inbox · 0
              nothing waits for Bora

            holds · 1
              reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:01

            stages · 1
            > KP/P4/S4.14 · re_review · reviewer-5 stuck


            <enter> open   <:> kind   </> narrow   <?> keys
        """

        // The TeamLead tops the budget up: the hold stands under what was solved. With no open one above that line the band shows it too (D-22).
        val released = stands.hears(0, listOf(head(315, "09:20"), view("holds", "holds · 0", "no hold is open", solved)))
        released.drawn().lines.subList(5, 8) shouldBe listOf("holds · 0", "  solved in the last day", "  reviewer-5 stuck ← budget refusals spent · solved by teamlead")
        released.types(":holds").drawn().lines.subList(2, 5) shouldBe
            listOf("holds · 0", "  solved in the last day", "> reviewer-5 stuck ← budget refusals spent · solved by teamlead")

        // When it comes up the line to him: the ticket is in the inbox while the hold still stands.
        val his = stands.hears(0, listOf(head(340, "09:55"), inbox(ticket)))
        his shows """
            office dsk · rules 278b46af6c93 · log at seq 340 · as of 10:55:00        Bora: absent · not signed in

            inbox · 1
              #4131 · B · ruling-request · KP/P4/S4.14 · from principal

            holds · 1
              reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:01

            stages · 1
            > KP/P4/S4.14 · re_review · reviewer-5 stuck


            <enter> open   <:> kind   </> narrow   <?> keys
        """

        // The cursor has stayed on the stage's row; two rows up is the ticket. Enter asks for the item.
        val on = his.presses(Key.Up, Key.Up)
        val asked = update(on, Event.Pressed(Key.Enter))
        asked.effects shouldBe listOf(Effect.Ask(0, listOf("view", "item", "#4131")))

        val item = """{"view": {"name": "item #4131", "seq": 340, "title": "#4131", "empty": "", "lines": ["#4131 · B · ruling-request · KP/P4/S4.14 · from principal", "   tried: a top-up, a second pass", "   default: cleared", "   sudo kp rule 4131 <outcome> [text] seat=reviewer-5", "   sudo kp decline 4131 <reason>"], "typed": ["sudo kp reverse 4129"]}}"""
        val page = update(asked.state, Event.Brought(0, listOf("view", "item", "#4131"), listOf(item), 0)).state
        page shows """
            office dsk · rules 278b46af6c93 · log at seq 340 · as of 10:55:00        Bora: absent · not signed in

            #4131
            #4131 · B · ruling-request · KP/P4/S4.14 · from principal
               tried: a top-up, a second pass
               default: cleared
               sudo kp rule 4131 <outcome> [text] seat=reviewer-5
               sudo kp decline 4131 <reason>

                sudo kp reverse 4129


            <R> rule   <D> decline   <:> kind   <esc> back   <?> keys
        """

        update(page, Event.Pressed(Key.Typed("R"))) shouldBe Next(page.copy(said = "the sign-in is not built yet: nothing is sent"))
    }
})
