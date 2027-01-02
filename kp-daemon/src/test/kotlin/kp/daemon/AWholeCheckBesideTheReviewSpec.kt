package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kp.engine.Datum
import kp.facts.RecordedGitHub
import kp.facts.TOY_BRANCH
import kp.facts.TOY_STAGE
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult

/**
 * KP/P6/S6.7 T6 — the whole check beside the review, on the repository that builds the office (contracts.md §7 "For S6.7",
 * Amendment 138, amending 133). On the fake GitHub, the office's GitHub operations ([ActingOffice]) with kp-toy as the repository
 * the daemon is installed from: `workflow.dispatch` of GitHub's own `check-full.yml`, purpose `whole`, is asked of GitHub on the
 * stage's branch with no input, as `kp-merger`, and names its run; the office's gate is still never run there (D-450) — GitHub is
 * asked nothing. The office writes no status: the run and its verdict are GitHub's.
 */
class AWholeCheckBesideTheReviewSpec : FreeSpec({
    val dispatches = "/repos/Collite/kp-toy/actions/workflows/check-full.yml/dispatches"
    fun dispatch(workflow: String, purpose: String) = OperationRequest("workflow.dispatch", "m-panda-000009", Datum.Fields(mapOf(
        "stage" to Datum.Text(TOY_STAGE), "workflow" to Datum.Text(workflow), "purpose" to Datum.Text(purpose))))

    "on the repository that builds the office, the whole check is started on the stage's branch, with no input, and its run is named" {
        ActingOffice(mapOf(TOY_STAGE to "building"), apps = MERGER_DISPATCHES, own = kp.daemon.seats.Seats.home("~/Dev/keporkak/kp-toy")).use { office ->
            office.github.onRequests("POST", dispatches, kp.facts.Answer(200, """{"workflow_run_id": 9001, "html_url": "https://github.com/Collite/kp-toy/actions/runs/9001"}"""))
            val done = office.perform(dispatch("check-full.yml", "whole"))
            done.shouldBeInstanceOf<OperationResult.Ok>()
            (done.result.fields["run"] as Datum.Text).value shouldBe "9001"
            (done.result.fields["purpose"] as Datum.Text).value shouldBe "whole"
            (done.result.fields["stage"] as Datum.Text).value shouldBe TOY_STAGE
            val asked = office.github.requests.single { it.method == "POST" && it.target == dispatches }
            asked.body shouldContain "\"ref\":\"$TOY_BRANCH\""
            asked.body shouldContain "\"inputs\":{}"
            // No status is written: the run and its verdict are GitHub's (D-450).
            office.github.requests.filter { it.target.contains("/statuses") }.shouldBeEmpty()
        }
    }

    "a whole run's failed jobs are run again there, the same run; a run again that is not the whole check's is not, and GitHub is asked nothing (T8)" {
        ActingOffice(mapOf(TOY_STAGE to "passed"), apps = MERGER_DISPATCHES, own = kp.daemon.seats.Seats.home("~/Dev/keporkak/kp-toy")).use { office ->
            val rerun = "/repos/Collite/kp-toy/actions/runs/9001/rerun-failed-jobs"
            office.github.onRequests("POST", rerun, kp.facts.Answer(201, "{}"))
            fun again(purpose: String) = OperationRequest("workflow.rerun", "m-panda-000011", Datum.Fields(mapOf("stage" to Datum.Text(TOY_STAGE),
                "repo" to Datum.Text("kp-toy"), "run" to Datum.Text("9001"), "purpose" to Datum.Text(purpose))))

            val done = office.perform(again("whole"))
            done.shouldBeInstanceOf<OperationResult.Ok>()
            done.result.fields.mapValues { (it.value as Datum.Text).value } shouldBe mapOf("run" to "9001", "repo" to "kp-toy", "purpose" to "whole", "stage" to TOY_STAGE)
            office.github.requests.single { it.method == "POST" }.target shouldBe rerun

            val gate = office.perform(again("gate"))
            gate.shouldBeInstanceOf<OperationResult.Failed>()
            gate.reason shouldContain "builds the office"
            office.github.requests.count { it.method == "POST" } shouldBe 1
        }
    }

    "the office's gate is never run there: its dispatch fails, and GitHub is asked nothing" {
        ActingOffice(mapOf(TOY_STAGE to "building"), apps = MERGER_DISPATCHES, own = kp.daemon.seats.Seats.home("~/Dev/keporkak/kp-toy")).use { office ->
            val done = office.perform(dispatch("gate.yml", "gate"))
            done.shouldBeInstanceOf<OperationResult.Failed>()
            done.reason shouldContain "builds the office: its required check stays GitHub's own"
            office.github.requests.filter { it.method == "POST" }.shouldBeEmpty()
        }
    }
})

/** kp-merger as the Admin's steps for the gate left it (office/README.md §29): Actions, to write — what a dispatch asks of its token. */
private val MERGER_DISPATCHES = THE_APPS.map { if (it.identity == "kp-merger") it.copy(holds = it.holds + mapOf("actions" to "write")) else it }
