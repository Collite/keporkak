package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.5 T2 — `stage.probes_failed` (contracts.md §7 "For S4.5", Amendment 118): a fact of the log, so the engine's
 * own (its source is exactly L), read from the record of the stage's last `office.conformance`. True only after `ok`
 * whose result's `probes` is `failed`; false while none has ended, false after `failed`; never unknown for a stage.
 */
class TheProbesOfAConformanceSpec : StringSpec({
    val failed = "{fact: stage.probes_failed}"
    // `eq: false`, not `not:` — a `not` holds on an unknown fact too, and "never unknown" is what is held here.
    val notFailed = "{fact: stage.probes_failed, eq: false}"
    fun op(cause: String, phase: String, rest: String = "") = """{"event":"op","op":"office.conformance","phase":"$phase","cause":"$cause"$rest}"""
    fun merge(id: String, stage: String = STAGE) = sent(id, "merge", from = "teamlead", to = "daemon", stage = stage)
    fun okWith(probes: String) = ""","result":{"report":"/scratch/handshakes/conformance.md","probes":"$probes"}"""

    "ok, and its probes failed: true" {
        val state = folded(log(*merge("m-panda-000001"), op("m-panda-000001", "requested"), op("m-panda-000001", "ok", okWith("failed"))))
        requiring(failed).failure(state = state) shouldBe null
    }
    "ok, and its probes passed: false" {
        val state = folded(log(*merge("m-panda-000001"), op("m-panda-000001", "requested"), op("m-panda-000001", "ok", okWith("passed"))))
        requiring(notFailed).failure(state = state) shouldBe null
    }
    "failed — the handshake, or the office could not try it: false" {
        val state = folded(log(*merge("m-panda-000001"), op("m-panda-000001", "requested"), op("m-panda-000001", "failed", ""","reason":"handshake: tools"""")))
        requiring(notFailed).failure(state = state) shouldBe null
    }
    "none has ended — none asked, one still running, or another stage's: false, never unknown" {
        requiring(notFailed).failure(state = State()) shouldBe null
        requiring(notFailed).failure(state = folded(log(*merge("m-panda-000001"), op("m-panda-000001", "requested")))) shouldBe null
        val other = folded(log(*merge("m-panda-000001", stage = "KP/P1/S1.9"), op("m-panda-000001", "requested"), op("m-panda-000001", "ok", okWith("failed"))))
        requiring(notFailed).failure(state = other) shouldBe null
    }
    "at T-114's own judgement the fact reads the result that fires it, not an earlier one" {
        fun passed(earlier: String, now: String) = folded(log(
            move("stage", STAGE, "in_review", "passed"),
            *merge("m-panda-000001"), op("m-panda-000001", "requested"), op("m-panda-000001", "ok", okWith(earlier)),
            *merge("m-panda-000003"), op("m-panda-000003", "requested"), op("m-panda-000003", "ok", okWith(now)),
        ))
        val nudge = "T-114"
        fun nudges(state: State) = supervised().judge(state, Trigger.Result("m-panda-000003", "office.conformance", ok = true), table("now" to NOW))
            .effects.filterIsInstance<Requested.Emit>().filter { it.kind == "nudge" }.map { (it.args["rule"] as Datum.Text).value }

        nudges(passed(earlier = "failed", now = "passed")) shouldBe emptyList()
        nudges(passed(earlier = "passed", now = "failed")) shouldBe listOf(nudge)
    }
})
