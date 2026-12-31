package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.5 T9 (D-417; architecture.md §10.3) — a turn's tokens are booked to the budget the kind that woke the seat names, by the
 * table `turns` of the engagement; the default is the stage's (`turns`, only counted); the management budget is apart — a turn of the
 * TeamLead's or the Principal's seat woken by a kind it lists, or by a robot's wake of its own seat. The seam: the engine, on master's table.
 */
class WhereATurnIsBookedSpec : StringSpec({
    val stage = "KP/P5/S5.5"

    "a kind the table books to management wakes a seat of its roles: the TeamLead's turn is its management's" {
        supervised().booked("review-request", "teamlead-1", stage) shouldBe ("management" to "teamlead-1")
        supervised().booked("grant-request", "principal-1", null) shouldBe ("management" to "principal-1")
    }

    "the same kind waking a seat of no role of that budget books to the stage's: a coder's turn is the stage's" {
        supervised().booked("tell", "coder-1", stage) shouldBe ("turns" to stage)
        supervised().booked("verdict", "coder-1", stage) shouldBe ("turns" to stage)
    }

    "a robot's wake of its own seat books where `wake` says: the TeamLead woken to propose is a management turn" {
        supervised().booked(null, "teamlead-1", null) shouldBe ("management" to "teamlead-1")
    }

    "a turn the default books about no stage is booked nowhere" {
        supervised().booked("verdict", "coder-1", null) shouldBe null
    }
})
