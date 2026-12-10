package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Message
import kp.model.Op

/**
 * KP/P4/S4.17 T1 — the worked edit played (D-205, D-216; contracts.md §2.2 "For S4.17", Amendment 81). The seam: the daemon
 * as a hero plays each walk — the real loader, log, engine, mailroom and robots on a throwaway project — each step checked as
 * it is played, and `scripts/check-rules.py --trace` gives the walker's end beside it. With master's rules before the edit
 * each walk fails: the compaction fires at the exit's sending, and `unplanned-stage-ahead` refuses a stage of the current wave.
 * The exits from `released` and `deployed` (`T-49`, `T-52`), each after a failed push (`T-87`, `T-88`), are walks of this
 * spec's own (`src/test/resources/walks/`): the fixture office reaches neither state.
 */
class TheWorkedEditOfS417Spec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    "the walks of the edit, played on the daemon as the walker plays them" - {
        "a stage has exited: nothing is compacted at the exit's sending; the exit's own nudge fires POOL-20 and POOL-21, and both standing seats stand ready" {
            val orders = Orders.of("a-standing-seat-is-compacted-at-a-stages-exit").also(HeroReport::orders)
            orders.played.filter { it.end != it.walkers } shouldBe emptyList()
            orders.played.map { it.end.stages to it.end.seats }.distinct() shouldBe
                listOf(mapOf("S9.9" to "exited") to mapOf("teamlead-1" to "ready", "principal-1" to "ready"))
        }
        "a stage of the current wave without a list is told to Bora; one further off is refused" {
            val orders = Orders.of("a-stage-of-the-current-wave-without-a-list-is-told").also(HeroReport::orders)
            orders.played.filter { it.end != it.walkers } shouldBe emptyList()
            // The refusal the walk's first step expects is left out of the end, on both sides.
            orders.played.map { it.end.delivered }.distinct() shouldBe listOf(mapOf("unplanned-stage-ahead" to 1))
        }
    }

    "an exit from released and one from deployed, each sent again after a failed push: one compact a seat, and both seats stand ready" - {
        listOf("released", "deployed").forEach { from ->
            "from $from" {
                val walk = "a-standing-seat-is-compacted-once-at-an-exit-from-$from"
                val orders = Orders.of(walk).also(HeroReport::orders)
                orders.played.filter { it.end != it.walkers } shouldBe emptyList()
                orders.played.map { it.end.stages to it.end.seats }.distinct() shouldBe
                    listOf(mapOf("S9.9" to "exited") to mapOf("teamlead-1" to "ready", "principal-1" to "ready"))
                Hero(walk).use { hero ->
                    hero.rest()
                    val lines = hero.office.counted()
                    fun Message.arg(name: String) = (args?.get(name) as? JsonPrimitive)?.contentOrNull
                    lines.filterIsInstance<Message>().filter { it.kind == "compact" }.map { "${it.by} → ${it.arg("seat")}" } shouldBe
                        listOf("robot:POOL-20 → teamlead-1", "robot:POOL-21 → principal-1")
                    // The failed push's record keeps why it failed (#98 item 3): the reason the walk gave it, as the player performed it.
                    lines.filterIsInstance<Op>().filter { it.op == "project.commit_push" && it.phase != "requested" }.map { "${it.phase}: ${it.reason}" } shouldBe
                        listOf("failed: the push to origin was refused: ! [rejected] HEAD -> main (fetch first)", "ok: null")
                }
            }
        }
    }
})
