package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kp.model.Message

/**
 * KP/P4/S4.12 T1 — the worked edit played (D-176, D-181, D-188, D-189; contracts.md §2.2 "For S4.12", Amendment 75). The
 * seam: the daemon as a hero plays each of the edit's two walks — the real loader, log, engine, mailroom and robots on a
 * throwaway project — each step checked as it is played, and `scripts/check-rules.py --trace` gives the walker's end beside
 * it. With master's rules before the edit each walk fails on both: POOL-4 sends no `ruling-request` and no POOL-19 resumes
 * the seat; a triage that finds `Retro notes` changed is refused.
 */
class TheWorkedEditOfS412Spec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    /** [walk] in every order, each step as its file says, each order ending as the walker's: the ends' stages. */
    fun stages(walk: String): List<Map<String, String>> {
        val orders = Orders.of(walk).also(HeroReport::orders)
        orders.played.filter { it.end != it.walkers } shouldBe emptyList()
        return orders.played.map { it.end.stages }.distinct()
    }

    /** The messages [walk] sent, played once to its end, of [kinds]: each as `<kind> <by> → <to>`. */
    fun sent(walk: String, vararg kinds: String): List<String> = Hero(walk).use { hero ->
        hero.rest()
        hero.office.counted().filterIsInstance<Message>().filter { it.kind in kinds }.map { "${it.kind} ${it.by} → ${it.to.value}" }
    }

    "the two walks of the edit, each played on the daemon as the walker plays it" - {
        "a seat paused for its refusals reaches Bora: POOL-4 sends pause and a ruling-request, Bora's ruling cleared resumes the seat" {
            stages("a-seat-paused-for-its-refusals-reaches-bora") shouldBe listOf(mapOf("S9.9" to "re_review"))
        }
        "a Retro note does not block a triage: the stage is building again" {
            stages("a-retro-note-does-not-block-a-triage") shouldBe listOf(mapOf("S9.9" to "building"))
        }
    }

    "what the walker does not play: the robots' sends, past the walk's steps" - {
        "Bora's ruling cleared, naming the seat and no cause, is answered by POOL-19 alone: one resume, to the paused seat, and none from POOL-6" {
            sent("a-seat-paused-for-its-refusals-reaches-bora", "pause", "resume", "ruling-request") shouldBe listOf(
                "pause robot:POOL-4 → reviewer-1", "ruling-request robot:POOL-4 → bora", "resume robot:POOL-19 → reviewer-1",
            )
        }
    }
})
