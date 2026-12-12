package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.engine.Datum
import kp.facts.Answer
import kp.facts.TOY_HEAD
import kp.facts.filedIssue
import kp.facts.pull
import kp.facts.toyPullRequests
import kp.mailroom.Status
import kp.model.Op

/**
 * KP/P4/S4.17 T1 — a follow-up is filed once (contracts.md §2.2 "For S4.17", §7; Amendment 81, amending 37 and 41). In S4.16's
 * review the `re-verdict` carried its `verdict`'s two follow-ups again, and each was filed twice (#108, #109). The seam: the
 * service's office on GitHub ([ActingOffice]) — the real mailroom judges the reviewer's messages, the daemon's
 * [GitHubOperations] files the issues in front of the fake GitHub, which numbers them 7, 8 and 9 in the order asked.
 */
class AFollowUpIsFiledOnceSpec : StringSpec({
    "a re-verdict repeats its verdict's two follow-ups word for word and adds a third: one issue is filed, and the result gives the earlier two numbers in their place" {
        ActingOffice(mapOf("TOY/P0/S0.1" to "in_review"), table = REPAIRED).use { office ->
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null))
            office.github.onRequests("POST", "/repos/Collite/kp-toy/issues",
                Answer(201, filedIssue("number" to 7)), Answer(201, filedIssue("number" to 8)), Answer(201, filedIssue("number" to 9)))

            office.send("reviewer-1", """{"kind": "verdict", "stage": "TOY/P0/S0.1", "subject": "FIX FIRST", "args": {"verdict": "FIX FIRST", "sha": "$TOY_HEAD",
                "blockers": [{"id": "B1"}], "follow_ups": ["The hero's end has no negative case", "#104's bound has no case"]}}""").status shouldBe Status.DELIVERED
            office.awaitResults("issue.file", 1)
            val verdict = office.idOf("verdict")
            office.send("coder-1", """{"kind": "repair-done", "stage": "TOY/P0/S0.1", "subject": "repaired", "args": {"verdict": "$verdict"}}""").status shouldBe Status.DELIVERED
            office.send("reviewer-1", """{"kind": "re-verdict", "stage": "TOY/P0/S0.1", "subject": "PASS-FU", "args": {"verdict": "PASS-FU", "sha": "$TOY_HEAD",
                "blockers": [], "new_findings": [], "reviewed": ["B1"],
                "follow_ups": ["The hero's end has no negative case", "#104's bound has no case", "kp show's head line is unpinned"]}}""").status shouldBe Status.DELIVERED
            office.awaitResults("issue.file", 2)

            office.ops("issue.file").filterNot { it.startsWith("requested") } shouldBe listOf("""ok {"numbers":[7,8]}""", """ok {"numbers":[7,8,9]}""")
            office.github.requests.filter { it.method == "POST" }.map { Json.parseToJsonElement(it.body).jsonObject.getValue("title").jsonPrimitive.content } shouldBe
                listOf("The hero's end has no negative case", "#104's bound has no case", "kp show's head line is unpinned")
        }
    }

    // S4.21 T6 (#129 = #128): a follow-up said again in other words — the first's beginning, its space and full stop otherwise —
    // is filed once; one that shares only its first word with an earlier one is filed.
    "a re-verdict says the verdict's follow-up again as its beginning, and another again with other spaces and a full stop: neither is filed again; one that shares only a first word is" {
        ActingOffice(mapOf("TOY/P0/S0.1" to "in_review"), table = REPAIRED).use { office ->
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null))
            office.github.onRequests("POST", "/repos/Collite/kp-toy/issues",
                Answer(201, filedIssue("number" to 128)), Answer(201, filedIssue("number" to 130)), Answer(201, filedIssue("number" to 131)))

            office.send("reviewer-1", """{"kind": "verdict", "stage": "TOY/P0/S0.1", "subject": "FIX FIRST", "args": {"verdict": "FIX FIRST", "sha": "$TOY_HEAD",
                "blockers": [{"id": "B1"}], "follow_ups": ["$EARLY_PATH; AWriterThatCannotWriteSpec covers only spentNow's untold", "Office.start reads the log twice"]}}""").status shouldBe Status.DELIVERED
            office.awaitResults("issue.file", 1)
            val verdict = office.idOf("verdict")
            office.send("coder-1", """{"kind": "repair-done", "stage": "TOY/P0/S0.1", "subject": "repaired", "args": {"verdict": "$verdict"}}""").status shouldBe Status.DELIVERED
            office.send("reviewer-1", """{"kind": "re-verdict", "stage": "TOY/P0/S0.1", "subject": "PASS-FU", "args": {"verdict": "PASS-FU", "sha": "$TOY_HEAD",
                "blockers": [], "new_findings": [], "reviewed": ["B1"],
                "follow_ups": ["$EARLY_PATH", "Office.start  reads the log\ttwice.", "Office.start writes no line before the fold"]}}""").status shouldBe Status.DELIVERED
            office.awaitResults("issue.file", 2)

            office.ops("issue.file").filterNot { it.startsWith("requested") } shouldBe listOf("""ok {"numbers":[128,130]}""", """ok {"numbers":[128,130,131]}""")
            office.github.requests.filter { it.method == "POST" }.map { Json.parseToJsonElement(it.body).jsonObject.getValue("title").jsonPrimitive.content } shouldBe
                listOf("$EARLY_PATH; AWriterThatCannotWriteSpec covers only spentNow's untold", "Office.start reads the log twice", "Office.start writes no line before the fold")
        }
    }

    // S4.23 T7 (#132): the other way round — a follow-up that begins with one filed earlier for the stage, words added after it,
    // is the same follow-up and is not filed again (GitHubOperations.earlier, `said.startsWith(it)`).
    "a re-verdict says the verdict's follow-up again with words added after it: it is not filed again, and the result gives the earlier number in its place" {
        ActingOffice(mapOf("TOY/P0/S0.1" to "in_review"), table = REPAIRED).use { office ->
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null))
            office.github.onRequests("POST", "/repos/Collite/kp-toy/issues", Answer(201, filedIssue("number" to 132)), Answer(201, filedIssue("number" to 133)))

            office.send("reviewer-1", """{"kind": "verdict", "stage": "TOY/P0/S0.1", "subject": "FIX FIRST", "args": {"verdict": "FIX FIRST", "sha": "$TOY_HEAD",
                "blockers": [{"id": "B1"}], "follow_ups": ["$EARLY_PATH"]}}""").status shouldBe Status.DELIVERED
            office.awaitResults("issue.file", 1)
            val verdict = office.idOf("verdict")
            office.send("coder-1", """{"kind": "repair-done", "stage": "TOY/P0/S0.1", "subject": "repaired", "args": {"verdict": "$verdict"}}""").status shouldBe Status.DELIVERED
            office.send("reviewer-1", """{"kind": "re-verdict", "stage": "TOY/P0/S0.1", "subject": "PASS-FU", "args": {"verdict": "PASS-FU", "sha": "$TOY_HEAD",
                "blockers": [], "new_findings": [], "reviewed": ["B1"],
                "follow_ups": ["$EARLY_PATH; AWriterThatCannotWriteSpec covers only spentNow's untold", "Office.start writes no line before the fold"]}}""").status shouldBe Status.DELIVERED
            office.awaitResults("issue.file", 2)

            office.ops("issue.file").filterNot { it.startsWith("requested") } shouldBe listOf("""ok {"numbers":[132]}""", """ok {"numbers":[132,133]}""")
            office.github.requests.filter { it.method == "POST" }.map { Json.parseToJsonElement(it.body).jsonObject.getValue("title").jsonPrimitive.content } shouldBe
                listOf(EARLY_PATH, "Office.start writes no line before the fold")
        }
    }
}) {
    private companion object {
        /** #129's text, the beginning of #128's (S4.20's review). */
        const val EARLY_PATH = "#124's early path in Office.start (a write failing during the fold, before the office exists) has no spec"

        /** What the repair's judgement observes: a commit since the verdict, CI green on it, a response line for B1. */
        val REPAIRED: Map<String, Datum> = mapOf(
            "pr.head" to Datum.Text(TOY_HEAD),
            "pr.commits_since" to Datum.of(1),
            "ci.state" to Datum.Text("green"),
            "pr.blocker_responses" to Datum.Items(listOf(Datum.Text("B1"))),
            "pr.review_on" to Datum.Text("approved"),
        )
    }
}

/** Waits, at most 30 s, until the log holds [count] results of [op]. */
private fun ActingOffice.awaitResults(op: String, count: Int) {
    val end = System.nanoTime() + 30_000_000_000
    var version = office.changes.version()
    while (office.counted().filterIsInstance<Op>().count { it.op == op && it.phase != "requested" } < count) {
        if (System.nanoTime() > end) throw AssertionError("waited 30s for $count results of $op; its records: ${ops(op)}")
        version = office.changes.await(version, 100)
    }
}
