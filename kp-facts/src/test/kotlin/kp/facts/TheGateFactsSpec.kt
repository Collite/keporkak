package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.facts.RecordedGitHub.Companion.checkRuns
import kp.facts.RecordedGitHub.Companion.jsonList
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * KP S5.11 T5, T7, T8, T10 — the facts of the office's gate (contracts.md §4, §7 "For S5.11", Amendment 133): a run the office
 * dispatched, the commit it ran on, `kp-merger`'s status on a commit, master's whole check, the specs a checkout takes out and
 * whether a stage's repository has the office's gate. The seam is `kp-facts`' entries in front of the local GitHub ([Toy]) and on
 * the office's checkouts ([Office]); GitHub's answers are shaped as its REST reference documents them — the toy has no such run yet.
 */
class TheGateFactsSpec : FreeSpec({
    "`gate.run`, `nightly.run`, `nightly.taken_out` and `run.commit` read the run itself: pending while it runs, green when it ended success, red otherwise, and the commit it ran on — no stage is read" {
        Toy(tempdir()).use { toy ->
            val runs = "/repos/Collite/kp-toy/actions/runs/19911"
            fun run(status: String, conclusion: String?) = toy.github.on(runs, answer = Answer(200, buildJsonObject {
                put("id", 19911); put("status", status); put("conclusion", conclusion?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
                put("head_sha", TOY_HEAD); put("head_branch", TOY_BRANCH)
            }.toString()))
            fun read(fact: String) = toy.facts().observe(fact, mapOf("repo" to "kp-toy", "run" to "19911", "spec" to "lib:ASpec", "issue" to "182")).value

            run("in_progress", null)
            listOf("gate.run", "nightly.run", "nightly.taken_out").map(::read) shouldBe listOf("pending", "pending", "pending")
            run("completed", "success")
            read("gate.run") shouldBe "green"
            run("completed", "cancelled")
            read("nightly.run") shouldBe "red"
            run("completed", "failure")
            read("nightly.taken_out") shouldBe "red"
            read("run.commit") shouldBe TOY_HEAD
            (toy.facts().observe("gate.run", mapOf("repo" to "kp-toy", "run" to "the last")) as Observation.Unknown).missing shouldBe "the parameter 'run' is 'the last', which is no run's id"
        }
    }

    "`pr.gate` is the last kp/gate on a commit by kp-merger: green, red, pending — none when it wrote none; another's status of that context is not read" {
        Toy(tempdir()).use { toy ->
            val statuses = "/repos/Collite/kp-toy/commits/$TOY_HEAD/statuses"
            fun status(state: String, by: String, context: String = "kp/gate") = buildJsonObject {
                put("state", state); put("context", context); put("updated_at", "2027-01-01T09:00:00Z"); putJsonObject("creator") { put("login", by) }
            }
            fun gate() = toy.observe("pr.gate", "sha" to TOY_HEAD).value

            toy.github.on(statuses, answer = Answer(200, jsonList()))
            gate() shouldBe "none"
            toy.github.on(statuses, answer = Answer(200, jsonList(status("success", "a-person"), status("success", "kp-merger[bot]", context = "ci"))))
            gate() shouldBe "none"
            toy.github.on(statuses, answer = Answer(200, jsonList(status("failure", "kp-merger[bot]"), status("success", "kp-merger[bot]"))))
            gate() shouldBe "red"
            toy.github.on(statuses, answer = Answer(200, jsonList(status("success", "kp-merger[bot]"), status("pending", "kp-merger[bot]"))))
            gate() shouldBe "green"
            toy.github.on(statuses, answer = Answer(200, jsonList(status("pending", "kp-merger[bot]"))))
            gate() shouldBe "pending"
        }
    }

    "`master.check` is the check runs of the default branch's head, as `ci.state` reads a sha's" {
        Toy(tempdir()).use { toy ->
            toy.github.on("/repos/Collite/kp-toy", answer = Answer(200, """{"default_branch":"master"}"""))
            toy.github.on("/repos/Collite/kp-toy/commits/master", answer = Answer(200, """{"sha":"$TOY_HEAD"}"""))
            fun check(conclusion: String) = toy.checkRuns(TOY_HEAD, checkRuns(buildJsonObject { put("name", "check"); put("status", "completed"); put("conclusion", conclusion) }))

            check("failure")
            toy.facts().observe("master.check", mapOf("repo" to "kp-toy")).let { it.value shouldBe "red"; (it as Observation.Value).evidence shouldContain "master at ${TOY_HEAD.take(7)}" }
            check("success")
            toy.facts().observe("master.check", mapOf("repo" to "kp-toy")).value shouldBe "green"
        }
    }

    "`specs.taken_out` names each spec whose case is taken out by its mark, with the issue it names; a mark that names no issue is none" {
        val office = Office(tempdir())
        office.toy.write("lib/src/test/kotlin/toy/AClockSpec.kt", """
            |class AClockSpec : StringSpec({
            |    // Taken out on Bora's word (D-312): it fails by chance in CI. Collite/kp-toy#7 names it and what puts it back.
            |    "ticks".config(enabled = false) { }
            |})
            |""".trimMargin())
        office.toy.write("lib/src/test/kotlin/toy/ASwapSpec.kt", """
            |class ASwapSpec : StringSpec({
            |    // Taken out (D-312): it fails by timing — the second line names
            |    // the issue, Collite/kp-toy#12.
            |    "swaps".config(enabled = false) { }
            |    // Taken out, with no issue: the lint's to refuse.
            |    "waits".config(enabled = false) { }
            |})
            |""".trimMargin())
        office.toy.write("lib/build/tmp/ACopySpec.kt", "// Taken out. Collite/kp-toy#99\n")
        office.toy.write("lib/src/main/kotlin/toy/Clock.kt", "// Taken out. Collite/kp-toy#98\n")
        office.observe("specs.taken_out", "repo" to "kp-toy").value shouldBe listOf("lib:AClockSpec#7", "lib:ASwapSpec#12")
    }

    "`specs.taken_out` of this repository names S5.6's swap spec, taken out by its mark with #182 (T11), beside the specs D-312 took out" {
        val found = takenOut(java.nio.file.Path.of(System.getProperty("kp.root")))
        found.contains("kp-daemon:AStageHoldsTheSwapSpec#182") shouldBe true
        found.contains("kp-daemon:GoingOnAfterAStopSpec#182") shouldBe true
    }

    "`stage.office_gate` is true for a stage whose repository the rules name, false for another and for the one the office is installed from, whatever the rules name (D-450)" {
        Toy(tempdir()).use { toy ->
            val facts = ProjectFacts(toy.office.checkouts, toy.office.log, Git(System.getenv("PATH")))
            facts.observe("stage.office_gate", mapOf("stage" to TOY_STAGE, "repos" to listOf("kp-toy"))).value shouldBe true
            facts.observe("stage.office_gate", mapOf("stage" to TOY_STAGE, "repos" to listOf("keporkak"))).value shouldBe false
            // Named on no repository, as the rules ship: false, whatever the record — a stage with none included.
            facts.observe("stage.office_gate", mapOf("stage" to "TOY/P0/S0.7", "repos" to emptyList<String>())).value shouldBe false
            val installed = toy.office.checkouts.copy(own = OwnInstall(toy.office.toy.dir, toy.office.project.dir))
            ProjectFacts(installed, toy.office.log, Git(System.getenv("PATH"))).observe("stage.office_gate", mapOf("stage" to TOY_STAGE, "repos" to listOf("kp-toy"))).let {
                it.value shouldBe false
                (it as Observation.Value).evidence shouldContain "builds the office"
            }
        }
    }

    "`stage.repository` is the repository the stage's worktree.create record names — what a delegation's pattern reads (KP S5.10); unknown with none" {
        Toy(tempdir()).use { toy ->
            val facts = ProjectFacts(toy.office.checkouts, toy.office.log, Git(System.getenv("PATH")))
            facts.observe("stage.repository", mapOf("stage" to TOY_STAGE)).value shouldBe "kp-toy"
            facts.observe("stage.repository", mapOf("stage" to "TOY/P0/S0.7")).missing!! shouldContain "has no worktree.create"
        }
    }
})
