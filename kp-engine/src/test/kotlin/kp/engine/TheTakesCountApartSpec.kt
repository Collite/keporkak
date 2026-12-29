package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

/**
 * KP/P5/S5.4 T12 (D-483; contracts.md §4 "For S5.4", Amendment 129) — `re-verdict`'s cap counts the takes apart from the fix rounds:
 * a `re-verdict` in reply to a `master-taken` is counted among those, against `max_fires_in_reply_to: {master-taken: 2}`; any
 * other among the others, against `max_fires: 4`. Two takes and three fix rounds fit: the fifth `re-verdict` of such a stage is
 * delivered, where master's single count of four refused it. The seam: the engine's admission — what holds for every kind, the
 * caps among it — on a stage whose log holds the re-verdicts already given.
 */
class TheTakesCountApartSpec : StringSpec({
    val args = """{"verdict": "PASS", "sha": "head", "blockers": [], "reviewed": []}"""
    fun repair(n: Int) = sent("m-panda-%06d".format(10 + n), "repair-done", from = "coder-1", to = "reviewer", args = """{"verdict": "m-panda-000001"}""")
    fun take(n: Int) = sent("m-panda-%06d".format(20 + n), "master-taken", from = "coder-1", to = "reviewer", args = """{"take": "m-panda-000002"}""")
    fun reVerdict(n: Int, re: String) = sent("m-panda-%06d".format(30 + n), "re-verdict", from = "reviewer-1", to = "coder-1", args = args, re = re)
    fun asking(re: String) = Arrival(message("re-verdict", from = "reviewer-1", to = "coder-1", args = args, re = re, id = "m-panda-000099"))
    val facts = table("now" to NOW)

    // Three fix rounds' re-verdicts and one take's: the stage's fourth and fifth re-verdict is the second take's.
    val threeAndOne = folded(log(*repair(1), *repair(2), *repair(3), *take(1), *take(2),
        *reVerdict(1, "m-panda-000011"), *reVerdict(2, "m-panda-000012"), *reVerdict(3, "m-panda-000013"), *reVerdict(4, "m-panda-000021")))

    "two takes and three fix rounds fit: the fifth re-verdict, the second take's, is admitted" {
        supervised().admit(threeAndOne, asking("m-panda-000022"), facts) shouldBe null
    }

    "on master's single count of four, that fifth re-verdict was refused" {
        val single = ruleSet(Edit("rules/message-kinds.yaml", "    max_fires_in_reply_to:  # S5.4 (D-483): a confirmation after a take counts apart from the fix rounds' re-verdicts\n      master-taken: 2\n", ""))
        supervised(single).admit(threeAndOne, asking("m-panda-000022"), facts)!! should refusedBy("re-verdict", "max_fires: 4, window: stage")
    }

    "the fix rounds' re-verdicts are counted among themselves: a fifth of them is refused by max_fires" {
        val four = folded(log(*repair(1), *repair(2), *repair(3), *repair(4), *take(1),
            *reVerdict(1, "m-panda-000011"), *reVerdict(2, "m-panda-000012"), *reVerdict(3, "m-panda-000013"), *reVerdict(4, "m-panda-000014"), *reVerdict(5, "m-panda-000021")))
        supervised().admit(four, asking("m-panda-000014"), facts)!! should refusedBy("re-verdict", "max_fires: 4, window: stage")
    }

    "the takes' re-verdicts are counted among themselves: a third of them is refused by its own cap" {
        val two = folded(log(*repair(1), *take(1), *take(2), *take(3), *reVerdict(1, "m-panda-000021"), *reVerdict(2, "m-panda-000022")))
        supervised().admit(two, asking("m-panda-000023"), facts)!! should refusedBy("re-verdict", "max_fires_in_reply_to: {master-taken: 2}, window: stage")
    }
})
