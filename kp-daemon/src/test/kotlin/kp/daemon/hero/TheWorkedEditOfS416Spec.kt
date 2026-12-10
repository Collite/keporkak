package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Message
import kp.model.Op

/**
 * KP/P4/S4.16 T1 — the worked edit played (D-200, D-201, D-202; contracts.md §2.2 "For S4.16", Amendment 79). The seam: the
 * daemon as a hero plays the edit's walk — the real loader, log, engine, mailroom and robots on a throwaway project — each
 * step checked as it is played, and `scripts/check-rules.py --trace` gives the walker's end beside it. With master's rules
 * before the edit the walk fails at its first step: no `POOL-20`, no `POOL-21`, no `compact`.
 */
class TheWorkedEditOfS416Spec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    "the walk of the edit, played on the daemon as the walker plays it" - {
        "a stage exits: POOL-20 and POOL-21 each send a compact with the cause stage exited, each seat.compact is asked — since S4.17 at the exit's own nudge, so both seats stand ready" {
            val orders = Orders.of("a-standing-seat-is-compacted-at-a-stages-exit").also(HeroReport::orders)
            orders.played.filter { it.end != it.walkers } shouldBe emptyList()
            orders.played.map { it.end.stages to it.end.seats }.distinct() shouldBe
                listOf(mapOf("S9.9" to "exited") to mapOf("teamlead-1" to "ready", "principal-1" to "ready"))
        }
    }

    "what the walker does not play: each compact's sender, addressee and arguments, and the operation it asks" - {
        "one compact to each standing seat, by its rule, with the cause; seat.compact asked for each seat, once" {
            Hero("a-standing-seat-is-compacted-at-a-stages-exit").use { hero ->
                hero.rest()
                val lines = hero.office.counted()
                val compacts = lines.filterIsInstance<Message>().filter { it.kind == "compact" }
                fun Message.arg(name: String) = (args?.get(name) as? JsonPrimitive)?.contentOrNull
                compacts.map { "${it.by} → ${it.to.value}: ${it.arg("seat")}, ${it.arg("cause")}" } shouldBe listOf(
                    "robot:POOL-20 → teamlead: teamlead-1, stage exited", "robot:POOL-21 → principal: principal-1, stage exited",
                )
                lines.filterIsInstance<Op>().filter { it.op == "seat.compact" && it.phase == "requested" }
                    .map { (it.with?.get("seat") as? JsonPrimitive)?.contentOrNull } shouldBe listOf("teamlead-1", "principal-1")
            }
        }
    }
})
