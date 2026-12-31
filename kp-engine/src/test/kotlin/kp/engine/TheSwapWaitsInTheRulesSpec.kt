package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.6 T4 — the swap's waits are in the rules (contracts.md §7 "For S5.6", Amendment 130; architecture.md §10.2): T-106's swap
 * waits while an operation is in flight, T-110's while a stage is or an operation is. The engine plays the swap's walks as the walker
 * does — S4.34's, whose waits now hold, and S5.6's two, where a hold is kept and let go.
 */
class TheSwapWaitsInTheRulesSpec : StringSpec({
    "the swap's walks pass through the engine with the states, the holds and the releases the walker gives" {
        for (walk in listOf("a-swap-waits-while-an-operation-is-in-flight", "a-swap-whose-performer-waits-is-tried-again", "the-office-swaps-to-its-new-daemon",
            "a-swap-that-did-not-happen-reaches-bora", "a-build-beside-work-in-flight-keeps-its-swap", "another-efforts-exit-builds-nothing-and-asks-the-kept-swap")) {
            engineTrace(walk) shouldBe walkerTrace(walk)
        }
    }

    "T-106 kept back while the keep is in flight, let go at its end: held, then released with the keep's own rule" {
        val trace = engineTrace("a-swap-waits-while-an-operation-is-in-flight")

        trace.map { listOf(it.held, it.released, it.fired) }.drop(5) shouldBe listOf(
            listOf(listOf("T-106"), emptyList(), emptyList()),
            listOf(emptyList(), listOf("T-106"), listOf("T-104", "T-106")),
            listOf(emptyList(), emptyList<String>(), listOf("T-108")),
        )
    }

    "a swap its performer answered waiting is held, and let go by the result it gives when tried again" {
        engineTrace("a-swap-whose-performer-waits-is-tried-again").map { listOf(it.held, it.released) }.takeLast(2) shouldBe
            listOf(listOf(listOf("office.swap"), emptyList()), listOf(emptyList(), listOf("office.swap")))
    }

    "the rules in force: T-106's swap waits on office.operations_in_flight, T-110's on that and on office.work_in_flight" {
        val swap = { id: String -> master.lifecycle.machines.getValue("stage").transitions.single { it.id == id }.effects.filterIsInstance<kp.rules.Effect.Do>().single() }

        swap("T-106").wait.map { render(it) } shouldBe listOf("{not: {fact: office.operations_in_flight}}")
        swap("T-110").wait.map { render(it) } shouldBe listOf("{not: {fact: office.work_in_flight}}", "{not: {fact: office.operations_in_flight}}")
    }
})
