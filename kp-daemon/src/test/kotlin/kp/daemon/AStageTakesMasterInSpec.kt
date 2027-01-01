package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kp.facts.ONE_BACK
import kp.facts.RecordedGitHub.Companion.jsonList
import kp.facts.RecordedGitHub.Companion.recorded
import kp.facts.RecordedGitHub.Companion.recordedItem
import kp.facts.TOY_HEAD
import kp.facts.TOY_STAGE
import kp.facts.byTheReviewer
import kp.facts.pull
import kp.facts.toyCheckRuns
import kp.facts.toyCompare
import kp.facts.toyPullRequests
import kp.facts.toyReviews
import kp.mailroom.Answer
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.mailroom.Status
import java.util.concurrent.atomic.AtomicInteger
import kp.facts.Answer as Recorded

/**
 * KP S6.6 T4 — a stage takes master in after its review passed, and the office can merge it. S5.8 passed, its merge failed
 * for a conflict with master, and its coder's `master-taken` was refused: T-117 counts the branch's new commits from the
 * head the take-master's judgement observed, and T-116 observed none (`"observed": {}`, record 36687), so the count was
 * always unknown. S5.17's walk of this step supplied `pr.commits_since` as a fact and never read a head. Here the judgement
 * is the office's own ([GitHubOffice]): `kp-facts` reads the toy's pull request from recorded GitHub, the head the
 * take-master observed from the log, and GitHub's comparison of the two.
 */
class AStageTakesMasterInSpec : FreeSpec({
    "passed, a merge refused for a conflict, take-master, master-taken counted from the head the take-master observed, the reviewer's word, merged" {
        val merges = AtomicInteger()
        // The first merge conflicts with master; the one after master was taken in goes through.
        val operations = Operations { request, done ->
            if (request.operation == "git.merge" && merges.incrementAndGet() == 1) done(OperationResult.Failed("the pull request conflicts with master"))
            else done(OperationResult.Ok())
        }
        GitHubOffice(states = mapOf(TOY_STAGE to "passed"), operations = operations, checkouts = true).use { office ->
            // The passed head: ONE_BACK, approved by the reviewer, CI green.
            fun at(head: String) {
                office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null, "merged" to false, "head.sha" to head))
                office.github.toyCheckRuns(head, recorded("check-runs.json"))
                office.github.toyReviews(byTheReviewer(head, "APPROVED", "2026-11-21T08:30:00Z"))
                // It touches no pin file.
                office.github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Recorded(200, jsonList(recordedItem("compare.json", "files.0", "filename" to "README.md"))))
            }
            at(ONE_BACK)

            office.send("teamlead-1", """{"kind": "merge", "stage": "$TOY_STAGE", "subject": "merge", "args": {}}""").delivered()
            until("the failed merge judged") { office.office.counted().any { it is kp.model.Op && it.op == "git.merge" && it.phase == "failed" } }
            office.state(TOY_STAGE) shouldBe "passed"

            val take = office.send("teamlead-1", """{"kind": "take-master", "to": "coder-1", "stage": "$TOY_STAGE", "subject": "take master in", "args": {}}""").delivered()
            take.transition shouldBe "T-116"

            // The coder merges origin/master and pushes: the head moves on, two commits past the one the take-master observed.
            at(TOY_HEAD)
            office.github.toyCompare(ONE_BACK, TOY_HEAD, Recorded(200, recorded("compare.json")))
            val taken = office.send("coder-1", """{"kind": "master-taken", "stage": "$TOY_STAGE", "subject": "master taken", "args": {"take": "${take.id}"}}""").delivered()
            taken.transition shouldBe "T-117"
            office.observedOf("take-master")["pr.head"] shouldBe "\"$ONE_BACK\""
            office.observedOf("master-taken")["pr.commits_since(message=${take.id})"] shouldBe "2"

            val word = office.send("reviewer-1", """{"kind": "re-verdict", "stage": "$TOY_STAGE", "subject": "re-verdict", "args":
                {"verdict": "PASS", "sha": "$TOY_HEAD", "blockers": [], "new_findings": [], "follow_ups": [], "reviewed": []}}""").delivered()
            office.state(TOY_STAGE) shouldBe "passed"

            office.send("teamlead-1", """{"kind": "merge", "stage": "$TOY_STAGE", "subject": "merge", "args": {}}""").delivered()
            // The merge's result is judged when the performer answers, after the message's own judgement.
            until("the stage merged") { office.state(TOY_STAGE) == "merged" }
            merges.get() shouldBe 2
        }
    }
})

/** The answer, delivered: a refusal fails the case with its rule and what failed. */
private fun Answer.delivered(): Answer = also { withClue("$this") { status shouldBe Status.DELIVERED } }

/** Waits, at most 30 seconds, until [holds]; then fails naming [what]. */
private fun until(what: String, holds: () -> Boolean) {
    val end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
    while (!holds()) {
        check(System.nanoTime() < end) { "$what: not within 30 s" }
        Thread.sleep(50)
    }
}
