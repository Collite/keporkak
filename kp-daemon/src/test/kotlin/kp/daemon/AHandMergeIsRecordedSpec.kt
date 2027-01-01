package kp.daemon

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.facts.ONE_BACK
import kp.facts.RecordedGitHub.Companion.jsonList
import kp.facts.RecordedGitHub.Companion.recorded
import kp.facts.RecordedGitHub.Companion.recordedItem
import kp.facts.TOY_HEAD
import kp.facts.TOY_STAGE
import kp.facts.byTheReviewer
import kp.facts.pull
import kp.facts.toyCheckRuns
import kp.facts.toyPullRequests
import kp.facts.toyReviews
import kp.mailroom.Answer
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.mailroom.Status
import kotlin.io.path.writeText
import kp.facts.Answer as Recorded

/**
 * KP S6.6 T5 (contracts.md §4 "For S6.6", Amendment 135) — a merge the Admin did by hand is recorded. S5.8 stood in `taking_master`
 * with its pull request merged by his hand (`57f1c7e`), and no arrow moved it: its exit was refused. On the Admin's signed
 * `ruling` with outcome `merged` and the merge's commit, a stage in `passed` (T-126) or `taking_master` (T-127) whose pull request
 * the office observes as merged moves to `merged`, the commit on the log; not observed as merged, the ruling is refused, what
 * was observed on its record. No seat sends it. The judgement is the office's own ([GitHubOffice]): the toy's pull request
 * read from recorded GitHub.
 */
class AHandMergeIsRecordedSpec : FreeSpec({
    "a stage in taking_master whose take-master observed no head, as S5.8's: its exit is refused with the line to type; a seat's ruling, and the Admin's while the pull request is not merged, are refused; merged, his word moves it to merged and its exit goes" {
        GitHubOffice(states = mapOf(TOY_STAGE to "passed"), records = S5_8_STANDS, checkouts = true).use { office ->
            office.state(TOY_STAGE) shouldBe "taking_master"
            office.github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Recorded(200, jsonList(recordedItem("compare.json", "files.0", "filename" to "README.md"))))
            // Closed by hand, not merged.
            office.github.toyPullRequests(pull("state" to "closed", "closed_at" to "2026-11-21T08:40:00Z", "merged_at" to null, "merged" to false, "head.sha" to TOY_HEAD))

            // The TeamLead wrote the stage's STATUS entry, as before an exit: what stage-exit asks of every state holds, and in
            // taking_master no arrow of it leads on — the refusal is the kind's own words, with the line the Admin types.
            office.project.resolve("toy/STATUS.md").writeText("# TOY\n\n- **2026-11-21 — S0.1 The skeleton** merged by the Admin's hand.\n")
            val exit = office.send("teamlead-1", """{"kind": "stage-exit", "stage": "$TOY_STAGE", "subject": "exit", "args": {}}""")
            exit should refusedBy("stage-exit", EXIT_WORDS)
            exit.requirement!! shouldStartWith "merged|released|deployed→exited | "
            exit.requirement!! shouldContain "in passed or taking_master, a pull request the Admin merged by hand: his word first, sudo kp rule " +
                "<a message id of the stage> merged commit=<the merge's commit>"

            val word = """{"kind": "ruling", "re": "$TAKE", "stage": "$TOY_STAGE", "subject": "ruling re $TAKE", "args": {"outcome": "merged", "commit": "$MERGE"}}"""
            // No seat sends it.
            office.send("teamlead-1", word) should refusedBy("ruling", "from: bora")
            // Unsigned, it is no word of the Admin's.
            office.admin(word, signed = false) should refusedBy("ruling", """{"signed":"bora"}""")
            // Signed, but the pull request was closed and not merged: refused, what was observed on its record.
            office.admin(word) should refusedBy("ruling", NOT_MERGED)
            office.observedOf("ruling")["pr.merged"] shouldBe "false"
            office.state(TOY_STAGE) shouldBe "taking_master"

            // Merged by the Admin's hand.
            office.github.toyPullRequests(pull("state" to "closed", "closed_at" to "2026-11-21T08:40:00Z", "merged_at" to "2026-11-21T08:40:00Z", "merged" to true, "head.sha" to TOY_HEAD))
            val ruled = office.admin(word).delivered()
            ruled.transition shouldBe "T-127"
            office.state(TOY_STAGE) shouldBe "merged"
            office.observedOf("ruling")["pr.merged"] shouldBe "true"
            // The merge's commit is on the log, in the Admin's word.
            office.office.counted().filterIsInstance<kp.model.Message>().last { it.kind == "ruling" }.json["args"]!!.jsonObject["commit"]!!.jsonPrimitive.content shouldBe MERGE

            // Its exit then goes as any other: it is judged from merged.
            val exited = office.send("teamlead-1", """{"kind": "stage-exit", "stage": "$TOY_STAGE", "subject": "exit", "args": {}}""")
            withClue("$exited") { (if (exited.status == Status.DELIVERED) exited.transition else exited.rule) shouldBe "T-44" }
        }
    }

    "a stage in passed whose merge by the office failed, merged by the Admin's hand: his word moves it to merged (T-126)" {
        val operations = Operations { request, done ->
            if (request.operation == "git.merge") done(OperationResult.Failed("the pull request conflicts with master")) else done(OperationResult.Ok())
        }
        GitHubOffice(states = mapOf(TOY_STAGE to "passed"), operations = operations, checkouts = true).use { office ->
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null, "merged" to false, "head.sha" to ONE_BACK))
            office.github.toyCheckRuns(ONE_BACK, recorded("check-runs.json"))
            office.github.toyReviews(byTheReviewer(ONE_BACK, "APPROVED", "2026-11-21T08:30:00Z"))
            office.github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Recorded(200, jsonList(recordedItem("compare.json", "files.0", "filename" to "README.md"))))
            val merge = office.send("teamlead-1", """{"kind": "merge", "stage": "$TOY_STAGE", "subject": "merge", "args": {}}""").delivered()
            office.state(TOY_STAGE) shouldBe "passed"

            val word = """{"kind": "ruling", "re": "${merge.id}", "stage": "$TOY_STAGE", "subject": "ruling re ${merge.id}", "args": {"outcome": "merged", "commit": "$MERGE"}}"""
            // Still open: refused.
            office.admin(word) should refusedBy("ruling", NOT_MERGED)
            office.state(TOY_STAGE) shouldBe "passed"

            office.github.toyPullRequests(pull("state" to "closed", "closed_at" to "2026-11-21T08:40:00Z", "merged_at" to "2026-11-21T08:40:00Z", "merged" to true, "head.sha" to ONE_BACK))
            office.admin(word).delivered().transition shouldBe "T-126"
            office.state(TOY_STAGE) shouldBe "merged"
        }
    }
})

/** The merge's commit the Admin names: S5.8's, `57f1c7e`, in the toy's stead. */
private const val MERGE = "57f1c7e3a9c1d2b4e5f60718293a4b5c6d7e8f90"

/** What the kind `ruling` asks of outcome merged, as its refusal names it (S6.6 T5). */
private const val NOT_MERGED = """{"any":[{"not":{"arg":"outcome","eq":"merged"}},{"fact":"pr.merged"}]}"""

/** `stage-exit`'s words, which its refusal prints in a state no arrow of it leaves: the line the Admin types. */
private const val EXIT_WORDS = "merged|released|deployed→exited | in passed or taking_master, a pull request the Admin merged by hand: his word first, " +
    "sudo kp rule <a message id of the stage> merged commit=<the merge's commit> (S6.6, T-126, T-127)"

/** The take-master S5.8's log holds, delivered by T-116 with nothing observed (record 36687). */
private const val TAKE = "m-panda-900116"

/** S5.8's log as it stands: a take-master delivered with `"observed": {}`, the stage moved to `taking_master`. */
private val S5_8_STANDS = listOf(
    """{"v":1,"at":"2026-11-20T08:00:00Z","id":"$TAKE","thread":"$TAKE","from":"teamlead-1","to":"coder-1","cc":["reviewer"],"kind":"take-master","stage":"$TOY_STAGE","subject":"take-master $TOY_STAGE","args":{},"created":"2026-11-20T08:00:00Z","by":"seat:teamlead-1"}""",
    """{"v":1,"at":"2026-11-20T08:00:00Z","event":"delivered","id":"$TAKE","to":["coder-1","reviewer-1"],"class":"A","rule":"T-116","observed":{}}""",
    """{"v":1,"at":"2026-11-20T08:00:00Z","event":"transition","machine":"stage","subject":"$TOY_STAGE","from":"passed","to":"taking_master","rule":"T-116","cause":"$TAKE"}""",
)

/** The answer, delivered: a refusal fails the case with its rule and what failed. */
private fun Answer.delivered(): Answer = also { withClue("$this") { status shouldBe Status.DELIVERED } }
