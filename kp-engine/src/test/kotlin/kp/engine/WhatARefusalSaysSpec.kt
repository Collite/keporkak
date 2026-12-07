package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.engine.Trigger.Arrival

/**
 * KP/P4/S4.12 T1, T4 — a refusal says what was lacking (D-176, D-177; contracts.md §2.2 "For S4.12", Amendment 75). The
 * seam: the engine judging a message, as the mailroom hands it one. A form the rules give an argument — a list's items, an
 * object's required fields — is said in the refusal's words; where a kind has arrows from the stage's state and none holds,
 * `requirement` names each arrow with the first requirement it lacked, while `rule` and `failed` stay the first arrow's.
 * reviewer-4 and reviewer-5 each lost three refusals and their day to these forms (S4.13, S4.14).
 */
class WhatARefusalSaysSpec : StringSpec({
    val inReview = folded(log(move("stage", STAGE, "ready_for_review", "in_review")))
    val reReview = folded(log(move("stage", STAGE, "fix_round", "re_review")))
    val facts = table("now" to NOW, "pr.head" to "abc", "pr.review_on(sha=abc)" to "approved")

    "a verdict whose blockers are strings is refused with words that say a list of objects, each with id, was wanted" {
        val verdict = message("verdict", from = "reviewer-1", to = "coder-1", args = """{"verdict": "FIX FIRST", "sha": "abc", "blockers": ["B1"]}""")

        supervised().judge(inReview, Arrival(verdict), facts) should refusedBy("verdict", "args: 'blockers' is not array: a list of objects, each with id")
    }

    "a re-verdict whose reviewed are objects is refused with words that say a list of strings was wanted" {
        val reVerdict = message("re-verdict", from = "reviewer-1", to = "coder-1",
            args = """{"verdict": "PASS", "sha": "abc", "blockers": [], "reviewed": [{"id": "B1"}]}""")

        supervised().judge(reReview, Arrival(reVerdict), facts) should refusedBy("re-verdict", "args: 'reviewed' is not array: a list of strings")
    }

    "a scalar's words are as before: a string is a string" {
        val stopped = folded(log(move("stage", STAGE, "building", "stopped")))
        val triage = message("triage", from = "principal", to = "coder", args = """{"outcome": "drop", "found": 7}""")

        supervised().judge(stopped, Arrival(triage), table("now" to NOW)) should refusedBy("triage", "args: 'found' is not string")
    }

    "in re_review, a re-verdict PASS-FU that lists a closed blocker: the requirement names each arrow of re-verdict from the state and what it lacked; its rule and failed are the first arrow's, as before" {
        val reVerdict = message("re-verdict", from = "reviewer-1", to = "coder-1",
            args = """{"verdict": "PASS-FU", "sha": "abc", "blockers": [{"id": "B1"}], "reviewed": ["B1"]}""")

        val blocked = folded(log(
            move("stage", STAGE, "fix_round", "re_review"),
            *sent("m-panda-000001", "verdict", from = "reviewer-1", to = "coder-1", args = """{"verdict": "FIX FIRST", "sha": "a", "blockers": [{"id": "B1"}]}"""),
        ))

        val decision = supervised().judge(blocked, Arrival(reVerdict), facts)

        decision should refusedBy("T-21", "{arg: verdict, eq: FIX FIRST}")
        val requirement = decision.requirement!!
        requirement shouldStartWith master.lifecycle.machines.values.flatMap { it.transitions }.single { it.id == "T-21" }.guard!!
        requirement shouldContain "none of re-verdict's arrows from re_review holds:"
        requirement shouldContain "T-21 lacks {arg: verdict, eq: FIX FIRST}"
        requirement shouldContain "T-23 lacks {arg: blockers, eq: []}"
        val named = Regex("(T-[0-9]+) lacks").findAll(requirement).map { it.groupValues[1] }.toList()
        named shouldBe master.lifecycle.machines.values.flatMap { it.transitions }
            .filter { it.kind == "re-verdict" && it.from == "re_review" && it.on == kp.rules.Event.MESSAGE }.map { it.id }
    }
})
