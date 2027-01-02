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

    "`pr.whole_check` after a start that failed, or one still in flight, is none on a head with no run — not not_asked (review-098 B2)" {
        Toy(tempdir()).use { toy ->
            toy.github.on("/repos/Collite/kp-toy/actions/workflows/check-full.yml/runs", "head_sha" to TOY_HEAD,
                answer = Answer(200, buildJsonObject { put("total_count", 0); put("workflow_runs", buildJsonArray { }) }.toString()))
            fun check() = toy.observe("pr.whole_check", "sha" to TOY_HEAD).value
            check() shouldBe "not_asked"
            toy.log.lines += kp.model.parseLine("""{"v":1,"seq":1,"at":"2027-01-02T09:00:00Z","event":"op","op":"workflow.dispatch","phase":"requested","cause":"m-panda-000001","with":{"stage":"$TOY_STAGE","workflow":"check-full.yml","purpose":"whole"}}""")
            check() shouldBe "none"
            toy.log.lines += kp.model.parseLine("""{"v":1,"seq":2,"at":"2027-01-02T09:00:01Z","event":"op","op":"workflow.dispatch","phase":"failed","cause":"m-panda-000001","reason":"GitHub answered 403"}""")
            check() shouldBe "none"
        }
    }

    "`whole.again` counts the runs of a run's failed jobs the office asked; a run asked again is pending until GitHub shows that attempt (T8)" {
        Toy(tempdir()).use { toy ->
            toy.github.on("/repos/Collite/kp-toy/actions/runs/9001", answer = Answer(200, run(9001, "completed", "failure").toString()))
            fun read() = toy.facts().observe("whole.run", mapOf("stage" to TOY_STAGE, "repo" to "kp-toy", "run" to "9001"))
            fun again(run: String = "9001") = toy.facts().observe("whole.again", mapOf("stage" to TOY_STAGE, "repo" to "kp-toy", "run" to run)).value
            read().value shouldBe "red"
            again() shouldBe 0
            toy.log.lines += kp.model.parseLine("""{"v":1,"seq":1,"at":"2027-01-02T09:00:00Z","event":"op","op":"workflow.rerun","phase":"requested","cause":"whole.run","with":{"stage":"$TOY_STAGE","repo":"kp-toy","run":"9001","purpose":"whole"}}""")
            toy.log.lines += kp.model.parseLine("""{"v":1,"seq":2,"at":"2027-01-02T09:00:01Z","event":"op","op":"workflow.rerun","phase":"ok","cause":"whole.run","result":{"run":"9001","repo":"kp-toy","purpose":"whole","stage":"$TOY_STAGE"}}""")
            again() shouldBe 1
            again("9002") shouldBe 0
            // GitHub still shows the first attempt's end: not this one's.
            read().let { it.value shouldBe "pending"; (it as Observation.Value).evidence shouldContain "attempt 1, of 2 asked" }
            toy.github.on("/repos/Collite/kp-toy/actions/runs/9001", answer = Answer(200, run(9001, "completed", "failure", attempt = 2).toString()))
            read().value shouldBe "red"
        }
    }

    "`whole.run` of run '' is a start GitHub did not make — not_started from the log; `whole.again` counts the starts asked again since the last from a review (T8)" {
        Toy(tempdir()).use { toy ->
            fun read() = toy.facts().observe("whole.run", mapOf("stage" to TOY_STAGE, "repo" to "kp-toy", "run" to ""))
            fun again() = toy.facts().observe("whole.again", mapOf("stage" to TOY_STAGE, "repo" to "kp-toy", "run" to "")).value
            fun start(seq: Int, cause: String, again: Boolean, phase: String, tail: String) {
                toy.log.lines += kp.model.parseLine("""{"v":1,"seq":$seq,"at":"2027-01-02T09:00:00Z","event":"op","op":"workflow.dispatch","phase":"requested","cause":"$cause","with":{"stage":"$TOY_STAGE","workflow":"check-full.yml","purpose":"whole"${if (again) ""","again":"not_started"""" else ""}}}""")
                toy.log.lines += kp.model.parseLine("""{"v":1,"seq":${seq + 1},"at":"2027-01-02T09:00:01Z","event":"op","op":"workflow.dispatch","phase":"$phase","cause":"$cause",$tail}""")
            }
            (read() is Observation.Unknown) shouldBe true
            start(1, "m-panda-000001", again = false, phase = "failed", tail = """"reason":"GitHub answered 422"""")
            read().let { it.value shouldBe "not_started"; (it as Observation.Value).evidence shouldContain "GitHub answered 422" }
            again() shouldBe 0
            start(3, "whole.run", again = true, phase = "failed", tail = """"reason":"GitHub answered 500"""")
            again() shouldBe 1
            // A new head to review starts afresh; once started, run '' has a run.
            start(5, "m-panda-000009", again = false, phase = "ok", tail = """"result":{"run":"9003","url":"","repo":"kp-toy","purpose":"whole","stage":"$TOY_STAGE"}""")
            again() shouldBe 0
            (read() is Observation.Unknown) shouldBe true
        }
    }

    "`whole.red_cases` names each job that did not pass, its failed steps and GitHub's annotations on it, then the run's page (T8)" {
        Toy(tempdir()).use { toy ->
            toy.github.on("/repos/Collite/kp-toy/actions/runs/9001/jobs", answer = Answer(200, """{"total_count":2,"jobs":[
                {"id":71,"name":"full","status":"completed","conclusion":"failure","steps":[{"name":"Set up job","conclusion":"success"},{"name":"Run just check","conclusion":"failure"}]},
                {"id":72,"name":"lint","status":"completed","conclusion":"success","steps":[]}]}"""))
            toy.github.on("/repos/Collite/kp-toy/check-runs/71/annotations", answer = Answer(200, """[
                {"path":".github","annotation_level":"failure","title":"","message":"Process completed with exit code 1."},
                {"path":"kp-daemon/src/test/kotlin/kp/daemon/TheLoopSpec.kt","annotation_level":"failure","title":"TheLoopSpec","message":"a refused message is written with its refusal"},
                {"path":"README.md","annotation_level":"warning","title":"","message":"not a case"}]"""))
            toy.facts().observe("whole.red_cases", mapOf("stage" to TOY_STAGE, "repo" to "kp-toy", "run" to "9001")).value shouldBe
                "job full: failure at Run just check\n  Process completed with exit code 1.\n  kp-daemon/src/test/kotlin/kp/daemon/TheLoopSpec.kt: TheLoopSpec: a refused message is written with its refusal\nthe log: https://github.com/Collite/kp-toy/actions/runs/9001"
        }
    }
})
