package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.parseLine

/**
 * KP/P4/S4.6 T7 — the cap (contracts.md §9 "For S4.6", Amendment 119): `POOL-23` sends a scheduled seat's `session-report` on
 * `pool.scheduled_owed` only while fewer than `scheduled_starts` (12) were sent for that seat in `scheduled_window` (24h). The
 * one case the walks cannot reach — a walk's counts come from the messages it walks. The seam: the engine's reaction to the
 * report of the fact — which has no message, so the count by seat reads the seat the report names — on a log that holds the
 * earlier reports.
 */
class TheScheduledCapSpec : StringSpec({
    val engine = supervised()
    val owed = Trigger.Changed("pool.scheduled_owed", mapOf("seat" to Datum.Text("reaper-1"), "role" to Datum.Text("reaper")))
    val facts = table("now" to NOW, "pool.scheduled_owed(seat=reaper-1, role=reaper)" to true)

    /** What `POOL-23` sends on the report, after [reports] — each `<seat> <at>` — were delivered. */
    fun sends(vararg reports: Pair<String, String>): List<String> {
        val lines = reports.mapIndexed { n, (seat, at) ->
            val id = "m-panda-${"%06d".format(n + 1)}"
            listOf(
                """{"v":1,"seq":${2 * n + 1},"at":"$at","id":"$id","thread":"$id","from":"pool","to":"teamlead","kind":"session-report","subject":"session-report",""" +
                    """"created":"$at","by":"robot:POOL-23","args":{"seat":"$seat","role":"reaper"}}""",
                """{"v":1,"seq":${2 * n + 2},"at":"$at","event":"delivered","id":"$id","to":["teamlead"],"class":"A"}""",
            )
        }.flatten().map(::parseLine)
        return engine.react(folded(lines), owed, facts).sends.map { "${it.rule}: ${it.kind} to ${it.to} ${Datum.of(it.args).json()}" }
    }

    "with eleven sent for the seat in the day's window, POOL-23 sends the twelfth" {
        sends(*Array(11) { "reaper-1" to "2026-11-15T0${it % 10}:00:00Z" }) shouldBe
            listOf("""POOL-23: session-report to teamlead {"seat":"reaper-1","role":"reaper"}""")
    }

    "with twelve sent for the seat in the day's window, POOL-23 sends no thirteenth" {
        sends(*Array(12) { "reaper-1" to "2026-11-15T0${it % 10}:00:00Z" }) shouldBe emptyList()
    }

    "twelve for another seat, or twelve older than the window, hold none back" {
        sends(*Array(12) { "retro-1" to "2026-11-15T0${it % 10}:00:00Z" }) shouldBe
            listOf("""POOL-23: session-report to teamlead {"seat":"reaper-1","role":"reaper"}""")
        sends(*Array(12) { "reaper-1" to "2026-11-14T0${it % 10}:00:00Z" }) shouldBe
            listOf("""POOL-23: session-report to teamlead {"seat":"reaper-1","role":"reaper"}""")
    }
})
