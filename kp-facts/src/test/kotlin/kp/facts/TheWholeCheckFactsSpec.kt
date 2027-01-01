package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * KP/P6/S6.7 T6, T7, T8 — the facts of the whole check beside the review (contracts.md §7 "For S6.7", Amendment 138): `whole.run`,
 * a run the office started, by its id — pending, green, red, and cancelled apart; `pr.whole_check` on a head — GitHub's newest run
 * of `check-full.yml` on that commit, found by its head and its workflow, never by its time; none when the office started one and
 * none is on this head; not_asked when the log holds no whole check the office started for the stage. The seam is `kp-facts`' entry
 * in front of the local GitHub ([Toy]), its answers shaped as GitHub's REST reference documents them.
 */
class TheWholeCheckFactsSpec : FreeSpec({
    fun run(id: Long, status: String, conclusion: String?, sha: String = TOY_HEAD, attempt: Int = 1) = buildJsonObject {
        put("id", id); put("status", status); put("conclusion", conclusion?.let(::JsonPrimitive) ?: JsonNull); put("run_attempt", attempt)
        put("head_sha", sha); put("head_branch", TOY_BRANCH); put("created_at", "2027-01-02T08:0$attempt:00Z")
    }

    "`whole.run` reads the run itself: pending, green, red — and cancelled, which GitHub says apart" {
        Toy(tempdir()).use { toy ->
            fun answer(status: String, conclusion: String?) =
                toy.github.on("/repos/Collite/kp-toy/actions/runs/9001", answer = Answer(200, run(9001, status, conclusion).toString()))
            fun read() = toy.facts().observe("whole.run", mapOf("repo" to "kp-toy", "run" to "9001")).value
            answer("in_progress", null); read() shouldBe "pending"
            answer("completed", "success"); read() shouldBe "green"
            answer("completed", "failure"); read() shouldBe "red"
            answer("completed", "cancelled"); read() shouldBe "cancelled"
        }
    }

    "`pr.whole_check` on a head: not_asked before the office started one; then the newest run on that head, by its head and workflow — two heads, two runs" {
        Toy(tempdir()).use { toy ->
            val runs = "/repos/Collite/kp-toy/actions/workflows/check-full.yml/runs"
            fun on(vararg listed: kotlinx.serialization.json.JsonObject) =
                toy.github.on(runs, "head_sha" to TOY_HEAD, answer = Answer(200, buildJsonObject { put("total_count", listed.size); put("workflow_runs", buildJsonArray { listed.forEach { add(it) } }) }.toString()))
            fun check(sha: String = TOY_HEAD) = toy.observe("pr.whole_check", "sha" to sha)

            on(run(9001, "completed", "success"))
            check().value shouldBe "not_asked"
            toy.log.lines += kp.model.parseLine("""{"v":1,"seq":1,"at":"2027-01-02T08:00:00Z","event":"op","op":"workflow.dispatch","phase":"ok","cause":"m-panda-000001","result":{"run":"9001","url":"","repo":"kp-toy","purpose":"whole","stage":"$TOY_STAGE"}}""")
            on()
            check().value shouldBe "none"
            on(run(9001, "in_progress", null))
            check().value shouldBe "pending"
            // A run again on the same head — GitHub's second attempt, or a later start — is the newest; an older run of it is not read.
            on(run(9001, "completed", "failure"), run(9014, "completed", "success", attempt = 1))
            check().let { it.value shouldBe "green"; (it as Observation.Value).evidence shouldContain "run 9014" }
            // The runs are asked by the head: the fake answers only a query that names this one — for another, GitHub is asked by that.
            (check("0000000000000000000000000000000000000abc") is Observation.Unknown) shouldBe true
        }
    }
})
