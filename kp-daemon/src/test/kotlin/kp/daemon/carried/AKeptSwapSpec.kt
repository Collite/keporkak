package kp.daemon.carried

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Op
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.34 T4 — the kept swap is asked by another stage's exit (contracts.md §7, §9 "For S4.34", Amendment 121). The seam:
 * S4.26's chores on the fixture office ([Chores]) — the real mailroom, seats, facts and operations, a faked `systemctl` and
 * `just`, the real helper `scripts/office-swap.py` — its pool naming the toy's effort under `installs`, and a KP stage in flight
 * beside the toy's: a stage of an effort that builds nothing.
 */
class AKeptSwapSpec : StringSpec({
    // KP/P4/S4.34 T4 (contracts.md §7, §9 "For S4.34", Amendment 121): first the red, on master itself — T-106 asked the swap at once
    // and it waited on the stage in flight. Now: the toy's stage, the effort the office installs, exits while a KP stage is building;
    // the daemon is built and kept, no swap asked (T-106). The KP stage exits — it builds nothing — and its exit asks the kept swap
    // (T-45, office.swap_owed): one swap, to the toy's commit, the helper's request naming the build's stage and the asking
    // message; the start after records it for that message (T-108), and the install owed ends. While it was owed — the gap — TL-1
    // woke the TeamLead to propose for no effort.
    // [T-106 under work in flight: no swap · T-45 asks the kept swap · swapped to the kept build · the start records it for the asker · T-108]
    "a stage that builds the office exits while another is building: the daemon is kept; the other's exit asks the swap, which goes to the kept build".config(timeout = 10.minutes) {
        Chores(installs = "TOY", inFlight = KEPT_BY).use { c ->
            val s = c.serviced
            s.start()
            c.ownedWhileMerged()
            c.exitNow()
            s.until("the toy's stage's daemon built", seconds = 300) { c.ended("office.build").isNotEmpty() }
            val built = c.ended("office.build").single()
            (built.phase to built.text("sha")) shouldBe ("ok" to c.merged())
            s.until("T-106 judged") { s.lines().filterIsInstance<kp.model.Transition>().any { it.rule == "T-106" } }
            withClue("a swap asked under a stage in flight") { c.ops("office.swap").shouldBeEmpty() }
            c.calls().shouldBeEmpty()
            c.owed() shouldBe true
            // T7: what Bora sees — the kept daemon, its commit, since when, and what holds its swap; on the board too.
            val kept = "kept daemon ${c.merged().take(12)}, built at the exit of $CARRIED, since ${built.at.value} — its swap waits for $KEPT_BY building"
            s.kp("status").text.lines().first() shouldContain kept
            s.until("the board shows the kept daemon") { runCatching { java.net.URI("http://127.0.0.1:${c.office.ports[1]}/").toURL().readText() }.getOrDefault("").contains(kept.substringBefore(" — ")) }

            s.stop()
            c.merge(KEPT_BY)
            s.start()
            val exit = c.exit(KEPT_BY)
            c.swapped()
            val asked = kotlinx.serialization.json.Json.parseToJsonElement(c.own.swap.resolve("request.json").readText()) as kotlinx.serialization.json.JsonObject
            listOf("stage", "cause", "to").map { (asked[it] as JsonPrimitive).content } shouldBe listOf(CARRIED, exit, c.merged())
            c.helper() shouldBe 0
            s.start()
            s.until("the kept swap's result recorded at the start") { c.ended("office.swap").isNotEmpty() }

            withClue("one swap, asked by the KP stage's exit") { c.ops("office.swap").filter { it.phase == "requested" }.map { it.cause } shouldBe listOf(exit) }
            val swap = c.ended("office.swap").single()
            listOf(swap.cause, swap.phase, swap.text("sha")) shouldBe listOf(exit, "ok", c.merged())
            s.lines().filterIsInstance<kp.model.Transition>().filter { it.cause == exit && it.machine == "stage" }.map { it.rule } shouldContain "T-108"
            c.ops("office.build").filter { it.phase == "requested" }.size shouldBe 1
            c.own.runs() shouldBe c.merged()
            s.until("the install no longer owed") { c.owed() == false }
            withClue("a wake to propose while the install was owed") { c.proposalWakes(after = c.owedSince()).filter { it.seq.toLong() < swap.seq.toLong() }.shouldBeEmpty() }
        }
    }
})

/** The KP stage in flight beside the toy's. */
private const val KEPT_BY = "KP/P9/S9.1"

private fun Op.text(name: String): String? = (result?.get(name) as? JsonPrimitive)?.contentOrNull
