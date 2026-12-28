package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.17 T3 — `kp status` shows what is live, after a real exit (contracts.md §2.2 "For S4.17", §6; Amendment 81; review-053
 * B1). The seam: S3.5's fixture office started as the service starts ([Serviced]) — the real mailroom, seat API, driver, facts,
 * operations and robots, S2.1's fake agent as every seat — carrying the toy's stage to its exit and its seats to `retired`; then
 * `scripts/kp status` on the service's socket, as Bora runs it.
 */
class WhatIsLiveAfterAnExitSpec : StringSpec({
    // [Views.status's Reach.Live: Engine.ended, PoolFacts.inUse · KpCommands.status's --full]
    "after the toy's stage has exited through the daemon, kp status prints neither it nor its retired seats, and kp status --full prints both".config(timeout = 10.minutes) {
        Serviced(FixtureOffice(standing = true)).use { s ->
            s.start()
            s.until("the toy's stage exited, its seats retired", seconds = 300) {
                s.fold().stage(CARRIED) == "exited" && listOf("coder-1", "reviewer-1").all { s.fold().machine("seat", it)?.state == "retired" }
            }

            val full = s.positions("status", "--full")
            // A stage's line goes on with its counters: "stage TOY/P0/S0.2: exited · proposals 1 · …".
            full.filter { it.startsWith("stage TOY/P0/S0.2: exited") } shouldHaveSize 1
            full shouldContainAll listOf("seat coder-1: retired · $CARRIED", "seat reviewer-1: retired · $CARRIED")
            full shouldContain "seat teamlead-1: ready"

            val plain = s.positions("status")
            plain.filter { "TOY/P0/S0.2" in it } shouldBe emptyList()
            full.filter { it.startsWith("seat ") && ": retired" in it }.forEach { retired -> plain shouldNotContain retired }
            plain shouldContain "seat teamlead-1: ready"
            plain.last().startsWith("left out as ended: stages ") shouldBe true
        }
    }
})

/** The lines of `kp` [args] that name a stage or a seat, and the one that counts what was left out. */
private fun Serviced.positions(vararg args: String): List<String> =
    kp(*args).text.lines().filter { it.startsWith("stage ") || it.startsWith("seat ") || it.startsWith("left out as ended: ") }
