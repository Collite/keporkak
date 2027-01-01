package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.should
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.facts.Answer
import kp.facts.RecordedGitHub.Companion.jsonList
import kp.facts.RecordedGitHub.Companion.recorded
import kp.facts.TOY_HEAD
import kp.facts.TOY_STAGE
import kp.facts.byTheReviewer
import kp.facts.toyCheckRuns
import kp.facts.toyReviews
import kp.facts.pull
import kp.facts.toyPullRequests
import kp.mailroom.Status

/**
 * KP S5.11 T12, on a fixture (the Admin's steps are not made yet: the ruleset on kp-toy, the engine's root step, kp-merger's Actions
 * and Commit statuses, and kp-toy's workflows — SC-1): the office's gate on `Collite/kp-toy`, played through the daemon on master's
 * rules — what a rehearsal on kp-toy would show, with GitHub one local server ([ActingOffice]) that answers as its REST reference
 * documents. The coder's `component-request` dispatches the gate's run (T-121); QA's `component-report` passes on the head; the
 * TeamLead's `merge` is refused while `kp/gate` is not green; the daemon's watch ([Reports]) reads the run ended, `kp-merger` writes
 * `kp/gate` success on the commit it ran on (T-122); the status read back from GitHub is green, and the merge goes. No token is in
 * the log, the journal or anything the daemon printed. The run with containers on the second engine is `kp-ops`' ContainerRunSpec
 * on a fake engine, and the slow spec's on the real one (tests/test_s5_11_a_container_reads_no_secret.py).
 */
class TheGateOnAFixtureSpec : FreeSpec({
    "on a fixture of kp-toy: the hand-off dispatches the gate, the merge waits for kp/gate, the daemon writes it when the run ended green on the head, and the merge goes" {
        ActingOffice(mapOf(TOY_STAGE to "passed"), fromGitHub = setOf("pr.head", "pr.review_on", "ci.state", "pr.gate", "gate.run", "run.commit"), fromProject = setOf("stage.office_gate"),
            apps = THE_APPS.map { if (it.identity == "kp-merger") it.copy(holds = it.holds + mapOf("actions" to "write", "statuses" to "write")) else it },
            rules = ::theGateOnKpToy).use { office ->
            val github = office.github
            github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null))
            github.toyCheckRuns(TOY_HEAD, recorded("check-runs.json"))
            github.toyReviews(byTheReviewer(TOY_HEAD, "APPROVED", "2026-11-22T08:30:00Z"))
            github.onRequests("POST", "/repos/Collite/kp-toy/actions/workflows/gate.yml/dispatches",
                Answer(200, """{"workflow_run_id":19911,"run_url":"https://api.github.com/repos/Collite/kp-toy/actions/runs/19911","html_url":"https://github.com/Collite/kp-toy/actions/runs/19911"}"""))
            fun run(status: String, conclusion: String?) = github.on("/repos/Collite/kp-toy/actions/runs/19911",
                answer = Answer(200, """{"id":19911,"status":"$status","conclusion":${conclusion?.let { "\"$it\"" } ?: "null"},"head_sha":"$TOY_HEAD","head_branch":"feat/toy-kp-toy-p0-s0.1-skeleton"}"""))
            val statuses = "/repos/Collite/kp-toy/commits/$TOY_HEAD/statuses"
            github.on(statuses, answer = Answer(200, jsonList()))
            github.onRequests("POST", "/repos/Collite/kp-toy/statuses/$TOY_HEAD", Answer(201, """{"state":"success","context":"kp/gate"}"""))
            github.onRequests("PUT", "/repos/Collite/kp-toy/pulls/1/merge", Answer(200, recorded("merge-200.json")))
            val reports = Reports(office.office, null, kp.daemon.seats.PoolFacts("panda") { }, journal = { office.journal += it },
                github = { fact, stage -> office.world.observation(fact, stage) })

            val printed = printedDuring {
                office.send("coder", """{"kind": "component-request", "stage": "$TOY_STAGE", "subject": "the component run",
                    "args": {"sha": "$TOY_HEAD", "tests": "lib:ALibrarySpec", "ran": "unit-tests-and-lints", "gate": "lib:AGateSpec"}}""").status shouldBe Status.DELIVERED
                office.awaitResult("workflow.dispatch")
                office.send("qa", """{"kind": "component-report", "stage": "$TOY_STAGE", "re": "${office.idOf("component-request")}", "subject": "passed",
                    "args": {"outcome": "pass", "sha": "$TOY_HEAD", "report": "~/Dev/_scratch/containers/toy-p0-s0.1/m-1.log"}}""").status shouldBe Status.DELIVERED

                run("in_progress", null)
                reports.watched()
                office.send("teamlead", MERGE_THE_TOY) should refusedBy("merge", GATE_GREEN)

                run("completed", "success")
                reports.watched()
                office.awaitResult("gate.status")
                github.on(statuses, answer = Answer(200, """[{"state":"success","context":"kp/gate","updated_at":"2027-01-01T09:00:00Z","creator":{"login":"kp-merger[bot]"}}]"""))
                office.send("teamlead", MERGE_THE_TOY).status shouldBe Status.DELIVERED
                office.awaitResult("git.merge")
            }

            val dispatched = Json.parseToJsonElement(github.requests.single { it.method == "POST" && it.target.endsWith("/dispatches") }.body).jsonObject
            dispatched["ref"]!!.jsonPrimitive.content shouldBe kp.facts.TOY_BRANCH
            dispatched["inputs"]!!.jsonObject["tests"]!!.jsonPrimitive.content shouldBe "lib:AGateSpec"
            office.ops("workflow.dispatch").last() shouldStartWith "ok "
            val status = Json.parseToJsonElement(github.requests.single { it.method == "POST" && it.target.contains("/statuses/") }.body).jsonObject
            status["context"]!!.jsonPrimitive.content shouldBe "kp/gate"
            status["state"]!!.jsonPrimitive.content shouldBe "success"
            office.ops("git.merge").last() shouldStartWith "ok "
            office.state() shouldBe "merged"
            val tokens = office.apps.issued.map { it.token }.also { it.shouldNotBeEmpty() }
            tokens.filter { token -> (listOf(printed, office.logText()) + office.journal).any { token in it } }.shouldBeEmpty()
        }
    }
})

/** The rules as they will be once the Admin's steps are made: the office's gate given to kp-toy (office/README.md §29). */
private fun theGateOnKpToy(root: java.nio.file.Path) {
    for (file in listOf("rules/message-kinds.yaml", "rules/stage-lifecycle.yaml")) {
        val path = root.resolve(file)
        val text = path.toFile().readText()
        check("repos: []" in text) { "$file names the office's gate on no repository as the spec reads it" }
        path.toFile().writeText(text.replace("repos: []", "repos: [kp-toy]"))
    }
}

/** The guard of merge's requirement that kp/gate be green on the head, where the repository has the office's gate — as a refusal names it. */
private const val GATE_GREEN = """{"any":[{"not":{"fact":"stage.office_gate","repos":["kp-toy"]}},{"fact":"pr.gate","sha":{"fact":"pr.head"},"eq":"green"}]}"""
