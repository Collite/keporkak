package kp.daemon

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kp.engine.Datum
import kp.facts.ONE_BACK
import kp.facts.RecordedGitHub.Companion.jsonList
import kp.facts.RecordedGitHub.Companion.recorded
import kp.facts.RecordedGitHub.Companion.recordedItem
import kp.facts.TOY_STAGE
import kp.facts.pull
import kp.facts.toyCheckRuns
import kp.facts.toyPullRequests
import kp.facts.toyReviews
import kp.mailroom.Answer
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.mailroom.Status
import kp.model.Op
import kotlin.io.path.writeText
import kp.facts.Answer as Recorded

/**
 * KP/P5/S5.10 T11 (D-379, D-433, D-462; contracts.md §4 "For S5.10", Amendment 137) — the Admin's merge, done and recorded by the office.
 * On `sudo kp admin-merge <stage> --reason <text>` the office merges the stage's pull request by his word (ADMIN_MERGE-01): it passes
 * over the review, the checks' state and the unticked tasks, and the request names each as observed; GitHub's merge moves the stage to
 * merged (ADMIN_MERGE-03) and its exit goes as after any merge. A conflict or GitHub's refusal is not passed over: the stage stays
 * (ADMIN_MERGE-04). A pull request already merged — the answer of the office's merge lost — is recorded once, with no second merge
 * (ADMIN_MERGE-02). For that one and for a merge by his hand (T-126) the office observes the merge's commit, which the exit's build
 * reads ([lastOk]). No seat sends it, and unsigned it is no word of his. The seam: the office's own judgement on recorded GitHub
 * ([GitHubOffice]), its merge a fake GitHub's answer.
 */
class AnAdminMergeSpec : FreeSpec({
    fun merging(result: () -> OperationResult) = Operations { request, done -> done(if (request.operation == "git.merge") result() else OperationResult.Ok()) }
    fun word(reason: String = "the review stalled; I read the diff myself") =
        """{"kind": "admin-merge", "stage": "$TOY_STAGE", "subject": "admin-merge $TOY_STAGE", "args": {"reason": "$reason"}}"""

    "a stage in passed, its checks red and its review none: merged by the Admin's word, what it passed over recorded, and its exit goes" {
        GitHubOffice(states = mapOf(TOY_STAGE to "passed"), operations = merging { OperationResult.Ok(Datum.Fields(mapOf("sha" to Datum.Text(MERGED)))) }, checkouts = true).use { office ->
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null, "merged" to false, "head.sha" to ONE_BACK))
            office.github.toyCheckRuns(ONE_BACK, recorded("check-runs.json"))
            office.github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Recorded(200, jsonList(recordedItem("compare.json", "files.0", "filename" to "README.md"))))

            // No seat sends it; unsigned it is no word of the Admin's.
            office.send("teamlead-1", word()) should refusedBy("admin-merge", "from: bora")
            office.admin(word(), signed = false) should refusedBy("admin-merge", """{"signed":"bora"}""")

            val merged = office.admin(word()).delivered()
            merged.transition shouldBe "ADMIN_MERGE-01"
            until("the merge's result") { office.state(TOY_STAGE) == "merged" }
            // What it passed over is on the request, each as the judgement observed it, with his reason.
            val asked = office.office.counted().filterIsInstance<Op>().last { it.op == "git.merge" && it.phase == "requested" }
            asked.with!!.keys.containsAll(listOf("passed_over_review", "passed_over_checks", "passed_over_tasks_open")) shouldBe true
            (asked.with!!["reason"] as JsonPrimitive).content shouldBe "the review stalled; I read the diff myself"
            lastOk(office.office.counted(), TOY_STAGE, "git.merge", "sha") shouldBe MERGED

            office.project.resolve("toy/STATUS.md").writeText("# TOY\n\n- **2026-11-21 — S0.1 The skeleton** merged by the Admin's word.\n")
            val exited = office.send("teamlead-1", """{"kind": "stage-exit", "stage": "$TOY_STAGE", "subject": "exit", "args": {}}""")
            withClue("$exited") { (if (exited.status == Status.DELIVERED) exited.transition else exited.rule) shouldBe "T-44" }
        }
    }

    "a conflict is not passed over: the merge fails and the stage stays in passed" {
        GitHubOffice(states = mapOf(TOY_STAGE to "passed"), operations = merging { OperationResult.Failed("conflict: Pull Request has merge conflicts") }, checkouts = true).use { office ->
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null, "merged" to false, "head.sha" to ONE_BACK))
            office.admin(word()).delivered().transition shouldBe "ADMIN_MERGE-01"
            office.state(TOY_STAGE) shouldBe "passed"
            // The merge's result comes on the operation's own lane: waited for, bounded.
            until("git.merge's failed result") { office.office.counted().filterIsInstance<Op>().any { it.op == "git.merge" && it.phase == "failed" } }
            office.state(TOY_STAGE) shouldBe "passed"
        }
    }

    "a pull request already merged — the answer lost: recorded once, no second merge; the exit's build finds the observed commit" {
        GitHubOffice(states = mapOf(TOY_STAGE to "passed"), operations = merging { error("no second merge is asked") }, checkouts = true).use { office ->
            office.github.toyPullRequests(pull("state" to "closed", "closed_at" to "2026-11-21T08:40:00Z", "merged_at" to "2026-11-21T08:40:00Z", "merged" to true,
                "head.sha" to ONE_BACK, "merge_commit_sha" to MERGED))
            office.admin(word()).delivered().transition shouldBe "ADMIN_MERGE-02"
            office.state(TOY_STAGE) shouldBe "merged"
            office.office.counted().filterIsInstance<Op>().none { it.op == "git.merge" } shouldBe true
            lastOk(office.office.counted(), TOY_STAGE, "git.merge", "sha") shouldBe MERGED
            // A second word is refused: the stage is merged, and nothing is merged twice.
            office.admin(word()) should refusedBy("ADMIN_MERGE-01", """{"not":{"fact":"stage.state","in":["merged","released"]}}""")
        }
    }

    "a merge by the Admin's hand (T-126): the office observes its commit too, which the exit's build reads" {
        GitHubOffice(states = mapOf(TOY_STAGE to "passed"), operations = merging { OperationResult.Failed("conflict: Pull Request has merge conflicts") }, checkouts = true).use { office ->
            // The TeamLead's merge, which the office's merge could not do: the item the Admin's ruling answers, as in S6.6's case.
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null, "merged" to false, "head.sha" to ONE_BACK))
            office.github.toyCheckRuns(ONE_BACK, recorded("check-runs.json"))
            office.github.toyReviews(kp.facts.byTheReviewer(ONE_BACK, "APPROVED", "2026-11-21T08:30:00Z"))
            office.github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Recorded(200, jsonList(recordedItem("compare.json", "files.0", "filename" to "README.md"))))
            val merge = office.send("teamlead-1", """{"kind": "merge", "stage": "$TOY_STAGE", "subject": "merge", "args": {}}""").delivered()
            office.github.toyPullRequests(pull("state" to "closed", "closed_at" to "2026-11-21T08:40:00Z", "merged_at" to "2026-11-21T08:40:00Z", "merged" to true,
                "head.sha" to ONE_BACK, "merge_commit_sha" to MERGED))
            val ruling = """{"kind": "ruling", "re": "${merge.id}", "stage": "$TOY_STAGE", "subject": "merged by hand", "args": {"outcome": "merged", "commit": "$MERGED"}}"""
            office.admin(ruling).delivered().transition shouldBe "T-126"
            lastOk(office.office.counted(), TOY_STAGE, "git.merge", "sha") shouldBe MERGED
            office.observedOf("ruling").keys.any { it.startsWith("pr.merge_commit") } shouldBe true
        }
    }
})

/** The commit GitHub merged the toy's pull request as, in this spec. */
private const val MERGED = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678"

/** Waits, at most 30 seconds, until [holds]; then fails naming [what]. */
private fun until(what: String, holds: () -> Boolean) {
    val end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
    while (!holds()) {
        check(System.nanoTime() < end) { "$what: not within 30 s" }
        Thread.sleep(50)
    }
}

/** The answer, delivered: a refusal fails the case with its rule and what failed. */
private fun Answer.delivered(): Answer = also { withClue("$this") { status shouldBe Status.DELIVERED } }
