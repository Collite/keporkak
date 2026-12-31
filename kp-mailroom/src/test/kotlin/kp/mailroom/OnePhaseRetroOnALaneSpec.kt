package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import kp.engine.Datum

/**
 * KP/P5/S5.6 T14 — one phase retro on an open-ended phase (contracts.md §4 "For S5.6", Amendment 130, RET-3; the Principal's
 * ruling-request m-dsk-032890): on a phase whose plan row says open-ended (P6), every exit is no last one — a stage's exit asks the
 * stage retro only. A phase whose row does not say so is woken for its retro at its last exit, as before.
 */
class OnePhaseRetroOnALaneSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    fun exitOf(openEnded: Boolean): Office =
        Office(walk = "H-2-prime", seed = "merged", robots = true, at = "2026-11-13T22:00:00Z", counters = """{"fix_rounds": 1}""").apply {
            facts.set("status.entry_present", true)
            facts.set("plan.last_stage_exited", true)
            facts.set("plan.open_ended", openEnded)
            send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")
        }
    fun Office.modes(): List<String> = operations.requested.filter { it.operation == "seat.wake" }.mapNotNull { (it.with.fields["mode"] as? Datum.Text)?.value }

    "the exit of a stage of an open-ended phase wakes the stage retro only" {
        val modes = exitOf(openEnded = true).modes()

        modes shouldContain "stage-retro"
        modes shouldNotContain "phase-retro"
    }

    "the last exit of a phase whose row does not say open-ended wakes its phase retro, as before" {
        exitOf(openEnded = false).modes() shouldContain "phase-retro"
    }
})
