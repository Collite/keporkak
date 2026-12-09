package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kp.model.Fact

/**
 * KP/P4/S4.16 T1 — `seat.cost` as a stage's share (D-188, D-201; contracts.md §2.2 "For S4.16", §4.4, Amendment 79). The first
 * figure an agent reports after its session is started or loaded is written whatever it is, then one per whole dollar, and
 * the last at the session's end: so the log holds a figure at each end of a stage, and `just times` takes their difference.
 * The seam: the daemon's [kp.daemon.Reports] on a fixture office ([PoolOffice]), told what the seats tell them of the driver —
 * each figure, whether it is the first of its process and whether the session ended.
 */
class AStagesShareOfASeatsCostSpec : StringSpec({
    "an agent whose session is loaded reports 27.10 USD, then 27.60, then 28.30: the log holds 27.10 and 28.30" {
        PoolOffice(reporting = true).use { office ->
            val reports = office.reports!!
            reports.cost("teamlead-1", null, JsonPrimitive(27.10), "the agent's own reckoning", ended = false, first = true)
            reports.cost("teamlead-1", null, JsonPrimitive(27.60), "the agent's own reckoning", ended = false)
            reports.cost("teamlead-1", null, JsonPrimitive(28.30), "the agent's own reckoning", ended = false)
            office.costs("teamlead-1") shouldBe listOf("27.1", "28.3")
        }
    }
    "a seat started reports 0.40 USD, then 0.90, and its session ends: the log holds 0.40 — the first of its process, whatever it is — and 0.90 at the end" {
        PoolOffice(reporting = true).use { office ->
            val reports = office.reports!!
            reports.cost("coder-1", S31, JsonPrimitive(0.40), "the agent's own reckoning", ended = false, first = true)
            reports.cost("coder-1", S31, JsonPrimitive(0.90), "the agent's own reckoning", ended = false)
            office.costs("coder-1") shouldBe listOf("0.4")
            reports.cost("coder-1", S31, JsonPrimitive(0.90), "the agent's own reckoning; the session ended", ended = true)
            office.costs("coder-1") shouldBe listOf("0.4", "0.9")
        }
    }
    "a session loaded after the daemon wrote a figure in the same dollar: its first is written again, as the stage's end needs a figure" {
        PoolOffice(reporting = true).use { office ->
            val reports = office.reports!!
            reports.cost("principal-1", null, JsonPrimitive(30.81), "the agent's own reckoning", ended = false, first = true)
            reports.cost("principal-1", null, JsonPrimitive(30.95), "the agent's own reckoning", ended = false, first = true)
            office.costs("principal-1") shouldBe listOf("30.81", "30.95")
        }
    }
}) {
    private companion object {
        const val S31 = "KP/P3/S3.1"
    }
}

/** The `seat.cost` figures written of [seat], in order, as the log holds them. */
private fun PoolOffice.costs(seat: String): List<String> =
    office.counted().filterIsInstance<Fact>().filter { it.fact == "seat.cost" && it.subject == seat }.map { (it.value as JsonPrimitive).content }
