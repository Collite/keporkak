package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.fold
import kp.engine.settled
import kp.model.parseLine

/**
 * KP/P5/S5.5 T11 (D-460; architecture.md §10.9) — a message refused at a spent cap is counted in the indicators' file, by the budget and
 * the subject it was refused for, beside the open holds S5.6 counts; it opens no hold. The seam: what the file holds of a folded log.
 */
class TheIndicatorsCountTheSpentCapsSpec : StringSpec({
    "two refusals at the TeamLead's spent status reports and one at a stage's stops are counted; a refusal of no budget is not, and no hold opens" {
        val lines = listOf(
            """{"event":"refused","id":"m-dsk-000001","rule":"status-report","requirement":"max_fires: {gauge: status_reports} = 6, bora (preset), window: day","budget":{"budget":"status_reports","subject":"teamlead-1","owner":"bora"}}""",
            """{"event":"refused","id":"m-dsk-000002","rule":"status-report","requirement":"max_fires: {gauge: status_reports} = 6, bora (preset), window: day","budget":{"budget":"status_reports","subject":"teamlead-1","owner":"bora"}}""",
            """{"event":"refused","id":"m-dsk-000003","rule":"stop","requirement":"max_fires: 2, window: stage","budget":{"budget":"stops","subject":"KP/P5/S5.5","owner":"teamlead"}}""",
            """{"event":"refused","id":"m-dsk-000004","rule":"T-20","requirement":"a guard"}""",
        ).mapIndexed { index, line -> parseLine("""{"v":1,"seq":${index + 1},"at":"2026-12-31T10:00:00Z",""" + line.removePrefix("{")) }

        OfficeOperations.indicators("dsk", fold(lines).settled()).toString() shouldBe
            """{"office":"dsk","holds_open_by_owner":{},"holds_open":0,"refused_at_a_spent_cap":{"status_reports teamlead-1":2,"stops KP/P5/S5.5":1}}"""
    }
})
