package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

/**
 * KP/P5/S5.9 T3 and DONE (contracts.md §4 "For S5.9", Amendment 136; architecture.md §10.5, §10.12): the hand-over is the Admin's own
 * kind. A seat's — the Principal's, the TeamLead's, a coder's — is refused for its sender, `from: bora`, before any requirement of the
 * kind is read; so is the Admin's spoken for the Principal (his `as-role`, then the Principal's message by his CLI): `as` stands over
 * who sends, and the kind is sent by no role. The walks a-hand-over-sent-by-a-seat-is-refused and
 * a-hand-over-spoken-for-a-role-or-unsigned-is-refused hold the same through a judgement, naming the kind.
 */
class AHandOverIsTheAdminsOwnSpec : StringSpec({
    val args = """{"file": "kp/phase-p7.md", "phase": "KP/P7", "positions": {}, "budget": {"stages": "4"}}"""
    val facts = table("now" to NOW, "handover.passes(phase=KP/P7)" to true)

    "a seat's hand-over is refused for its sender — the Principal's, the TeamLead's, a coder's — and so is the Admin's spoken for the Principal" {
        val seats = listOf("principal-1", "teamlead-1", "coder-1").map { seat ->
            seat to supervised().judge(State(), Arrival(message("hand-over", from = seat, to = "principal", args = args, stage = "KP/P7/S7.1")), facts).refusal()
        }
        val spoken = "the Principal, by the Admin's CLI" to supervised().judge(State(),
            Arrival(message("hand-over", from = "principal-1", to = "principal", args = args, stage = "KP/P7/S7.1", by = "bora-cli")), facts).refusal()

        (seats + spoken).map { (who, refusal) -> who to refusal } shouldBe listOf("principal-1", "teamlead-1", "coder-1", "the Principal, by the Admin's CLI")
            .map { it to ("hand-over" to "from: bora") }
    }
})
