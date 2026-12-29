package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P3/S3.6 T1 — `just hero` plays every order (Bora reads this). The seam: the daemon as a hero plays a walk — the real
 * loader, log, engine, mailroom and robots on a throwaway project — once per order of the events a step marks as
 * unordered, each order on a daemon of its own; and `scripts/check-rules.py --trace`, whose `END` line gives the walker's
 * end of each order. An end here is every stage's state and every seat's.
 */
class TheOrdersSpec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    "events a walk marks as unordered are played through the mailroom in every order, each ending as the walker's" - {
        "a fixture walk with three of them — a killed seat's two end reports and the kill's result — in its six orders" {
            val orders = Orders.of("a-killed-seats-ends").also(HeroReport::orders)

            orders.played.map { it.labels } shouldBe listOf(
                listOf("process-gone", "protocol-closed", "killed"), listOf("process-gone", "killed", "protocol-closed"),
                listOf("protocol-closed", "process-gone", "killed"), listOf("protocol-closed", "killed", "process-gone"),
                listOf("killed", "process-gone", "protocol-closed"), listOf("killed", "protocol-closed", "process-gone"),
            )
            orders.played.map { it.end.stages to it.end.seats }.distinct() shouldBe listOf(mapOf("S3.6" to "building") to mapOf("coder-1" to "ready"))
            orders.played.filter { it.end != it.walkers } shouldBe emptyList()
        }
        "every walk on master that marks unordered events or binds two seats to a stage" {
            val walks = Orders.ofTheWalksOnMaster().onEach(HeroReport::orders)

            // S5.17: a passed stage whose reviewer retired binds a second reviewer to confirm master.
            // S3.4: two seats of a stage dying past the cap — the first's two reports in either order, the second's death a
            // step of its own that fires T-82 (D-118; review-038 B1).
            // S4.8: two seats of a stage end with the daemon at the cap. S4.16: the TeamLead's and the Principal's seats, each sent
            // a compact at a stage's exit.
            walks.map { it.walk } shouldBe listOf("a-passed-stage-whose-reviewer-retired-gets-one-to-confirm-master", "a-second-seat-dies-past-the-cap", "a-standing-seat-is-compacted-at-a-stages-exit", "seat-deaths-paused-D-81",
                "seat-ends-by-operation-D-85", "two-seats-end-with-the-daemon-at-the-cap")
            walks.map { it.played.size } shouldBe listOf(1, 2, 1, 1, 6, 1)
            walks.flatMap { it.played }.filter { it.end != it.walkers } shouldBe emptyList()
        }
    }
})
