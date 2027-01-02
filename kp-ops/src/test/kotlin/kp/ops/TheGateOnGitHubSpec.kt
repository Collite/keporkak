package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.facts.Answer
import kp.facts.RecordedGitHub

/** `kp-merger` as the gate needs it (architecture.md §10.8): Actions and Commit statuses, to write — the Admin's to grant. */
val KP_MERGER_WITH_THE_GATE = KP_MERGER.copy(holds = KP_MERGER.holds + mapOf("actions" to "write", "statuses" to "write"))

/**
 * KP S5.11 T4, T5 — the office's gate on GitHub (contracts.md §7 "For S5.11", Amendment 133; D-443): `workflow.dispatch` starts a
 * code repository's workflow with the tests named as input and answers the run's id; `gate.status` writes `kp/gate` on a commit. Both
 * as `kp-merger`, each with a token minted for its one permission. The seam is `kp-ops`' performers in front of the local GitHub
 * ([FakeApps] and [RecordedGitHub] on one port); GitHub's answers are those its REST reference documents (no recording of the toy:
 * its workflow takes no input yet — SC-1).
 */
class TheGateOnGitHubSpec : FreeSpec({
    "a dispatch asks GitHub once for the workflow on the ref with the tests as input and the run's details: ok with the run's id and page; the token is minted for actions: write alone" {
        Local(KP_MERGER_WITH_THE_GATE).use { local ->
            local.github.onRequests("POST", "/repos/Collite/kp-toy/actions/workflows/gate.yml/dispatches",
                Answer(200, """{"workflow_run_id":19911,"run_url":"https://api.github.com/repos/Collite/kp-toy/actions/runs/19911","html_url":"https://github.com/Collite/kp-toy/actions/runs/19911"}"""))

            local.dispatch().perform(Dispatch("Collite/kp-toy", "gate.yml", "feat/toy-a-stage", mapOf("tests" to "lib:ALibrarySpec lib:AContainerSpec"))) shouldBe
                Performed.Ok(mapOf("run" to "19911", "url" to "https://github.com/Collite/kp-toy/actions/runs/19911"))
            val asked = local.github.requests.single { it.method == "POST" }
            Json.parseToJsonElement(asked.body).jsonObject.let { body ->
                body["ref"]!!.jsonPrimitive.content shouldBe "feat/toy-a-stage"
                body["inputs"]!!.jsonObject["tests"]!!.jsonPrimitive.content shouldBe "lib:ALibrarySpec lib:AContainerSpec"
                body["return_run_details"]!!.jsonPrimitive.content shouldBe "true"
            }
            local.apps.issued.last().permissions shouldBe mapOf("actions" to "write")
            local.apps.issued.last().repositories shouldBe listOf("kp-toy")
        }
    }

    "a dispatch GitHub refuses, answers with no run, or that has no ref: failed — nothing is watched" {
        Local(KP_MERGER_WITH_THE_GATE).use { local ->
            local.github.onRequests("POST", "/repos/Collite/kp-toy/actions/workflows/gate.yml/dispatches",
                Answer(422, """{"message":"Workflow does not have 'workflow_dispatch' trigger"}"""), Answer(204, ""))
            val dispatch = Dispatch("Collite/kp-toy", "gate.yml", "feat/toy-a-stage", mapOf("tests" to "lib:ALibrarySpec"))

            local.dispatch().perform(dispatch) shouldBe Performed.Failed("GitHub answered 422 to POST /repos/Collite/kp-toy/actions/workflows/gate.yml/dispatches: Workflow does not have 'workflow_dispatch' trigger")
            local.dispatch().perform(dispatch) shouldBe Performed.Failed("GitHub answered 204 to POST /repos/Collite/kp-toy/actions/workflows/gate.yml/dispatches")
            local.dispatch().perform(dispatch.copy(ref = "")) shouldBe Performed.Failed("no ref is named to run gate.yml on — GitHub was asked nothing")
        }
    }

    "kp-merger without Actions: write — the Admin's grant not made — cannot dispatch: failed, with why, and GitHub's workflow is not asked" {
        Local(KP_MERGER).use { local ->
            val failed = local.dispatch().perform(Dispatch("Collite/kp-toy", "gate.yml", "feat/toy-a-stage", emptyMap())) as Performed.Failed
            failed.reason shouldContain "The permissions requested are not granted to this installation"
            local.github.requests.none { it.target.contains("/dispatches") } shouldBe true
        }
    }

    "a run's failed jobs are asked again once, its cancelled ones among them — the same run, with a token for actions: write alone; GitHub's refusal is failed, a run that is no number asks GitHub nothing (KP S6.7 T8)" {
        Local(KP_MERGER_WITH_THE_GATE).use { local ->
            local.github.onRequests("POST", "/repos/Collite/keporkak/actions/runs/19930/rerun-failed-jobs", Answer(201, "{}"),
                Answer(403, """{"message":"This workflow run cannot be retried"}"""))

            local.rerun().perform("Collite/keporkak", "19930") shouldBe Performed.Ok(mapOf("run" to "19930"))
            local.apps.issued.last().permissions shouldBe mapOf("actions" to "write")
            local.apps.issued.last().repositories shouldBe listOf("keporkak")
            local.rerun().perform("Collite/keporkak", "19930") shouldBe
                Performed.Failed("GitHub answered 403 to POST /repos/Collite/keporkak/actions/runs/19930/rerun-failed-jobs: This workflow run cannot be retried")
            local.rerun().perform("Collite/keporkak", "") shouldBe Performed.Failed("'' is no run's id — GitHub was asked nothing")
            local.github.requests.count { it.method == "POST" } shouldBe 2
        }
    }

    "the status kp/gate is written on the commit the run ran on, with the run's page; written twice, it is the same status; a state GitHub does not take, or no commit, asks GitHub nothing" {
        Local(KP_MERGER_WITH_THE_GATE).use { local ->
            val sha = "4fa12ab0c0ffee00000000000000000000000001"
            local.github.onRequests("POST", "/repos/Collite/kp-toy/statuses/$sha", Answer(201, """{"state":"success","context":"kp/gate"}"""), Answer(201, """{"state":"success","context":"kp/gate"}"""))
            val status = GateStatus("Collite/kp-toy", sha, "success", "the gate's run 19911 passed", "https://github.com/Collite/kp-toy/actions/runs/19911")

            local.status().perform(status) shouldBe Performed.Ok(mapOf("state" to "success", "sha" to sha))
            local.status().perform(status) shouldBe Performed.Ok(mapOf("state" to "success", "sha" to sha))
            local.github.requests.filter { it.method == "POST" }.map { Json.parseToJsonElement(it.body).jsonObject }.forEach { body ->
                body["context"]!!.jsonPrimitive.content shouldBe "kp/gate"
                body["state"]!!.jsonPrimitive.content shouldBe "success"
                body["target_url"]!!.jsonPrimitive.content shouldBe "https://github.com/Collite/kp-toy/actions/runs/19911"
            }
            local.apps.issued.last().permissions shouldBe mapOf("statuses" to "write")

            (local.status().perform(status.copy(state = "green")) as Performed.Failed).reason shouldStartWith "'green' is no state of a commit status"
            (local.status().perform(status.copy(sha = "head-1")) as Performed.Failed).reason shouldBe "'head-1' is no commit — GitHub was asked nothing"
            local.github.requests.count { it.method == "POST" } shouldBe 2
        }
    }

    "a spec taken out ran apart: its result is written once as a comment on the issue its mark names; a number that is none asks GitHub nothing" {
        Local(KP_MERGER_WITH_THE_GATE).use { local ->
            local.github.onRequests("POST", "/repos/Collite/kp-toy/issues/182/comments", Answer(201, """{"id":7001,"body":"…"}"""))

            local.comment().perform("Collite/kp-toy", "182", "The office's nightly ran `lib:ASpec` apart: **failed** — run 19912.") shouldBe Performed.Ok(mapOf("comment" to "7001"))
            Json.parseToJsonElement(local.github.requests.single { it.method == "POST" }.body).jsonObject["body"]!!.jsonPrimitive.content shouldContain "**failed**"
            local.apps.issued.last().permissions shouldBe mapOf("issues" to "write")
            local.comment().perform("Collite/kp-toy", "", "…") shouldBe Performed.Failed("'' is no issue's number — GitHub was asked nothing")
        }
    }
})

/** The local GitHub: the App endpoints, with [merger] as it holds its permissions, and the repository's. */
private class Local(merger: FakeApp) : AutoCloseable {
    private val keys = kotlin.io.path.createTempDirectory("kp-gate-keys")
    private val server = RecordedGitHub.local()
    val github = RecordedGitHub(server)
    val apps = FakeApps(server, keys).also { it.add(merger) }

    init {
        server.start()
    }

    private val app = App("kp-merger", merger.id, merger.installation)

    fun dispatch() = WorkflowDispatch(GitHubApps(keys, github.api), app, github.api)
    fun rerun() = WorkflowRerun(GitHubApps(keys, github.api), app, github.api)

    fun status() = GateStatusWrite(GitHubApps(keys, github.api), app, github.api)

    fun comment() = IssueComment(GitHubApps(keys, github.api), app, github.api)

    override fun close() {
        server.stop(0)
        keys.toFile().deleteRecursively()
    }
}
