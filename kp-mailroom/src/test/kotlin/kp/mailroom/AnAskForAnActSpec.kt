package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Held
import kp.model.Released

/**
 * KP/P5/S5.6 T11 — an ask for an act (contracts.md §4 "For S5.6", Amendment 130; first look, choice 2): a seat that needs the Admin to do
 * something that is no ruling sends a `ruling-request` whose `type` is the act and whose answer is `done`. FLAG_THREAD-07 declares a
 * hold on its thread, whose release is the Admin's; his answer lets it go. Any other ruling-request is as before: FLAG_THREAD-08.
 */
class AnAskForAnActSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }
    fun ask(default: String) = """{"kind": "ruling-request", "stage": "$STAGE", "subject": "an act", "args": {"happened": "the token ran out",
        |"work": "fine", "type": ["the act the spec names"], "default": "$default", "citation": "contracts.md §4"}}""".trimMargin()

    "a ruling-request whose answer is done is a hold on its thread, the Admin's to release, naming the act; his answer lets it go" {
        val office = Office()

        val asked = office.send("teamlead", ask("done"))

        asked.status shouldBe Status.DELIVERED
        val held = office.readBack().records<Held>().single()
        listOf(held.id, held.by, held.source, held.owner, held.what) shouldBe
            listOf(asked.id, "FLAG_THREAD-07", "effect", "bora", "an act teamlead asks of the Admin: the act the spec names")

        office.bora("""{"kind": "ruling", "stage": "$STAGE", "re": "${asked.id}", "subject": "done", "args": {"outcome": "done"}}""")

        val released = office.readBack().records<Released>().single()
        listOf(released.held, released.solved) shouldBe listOf(held.seq.toLong(), "bora")
        office.mailroom.state.holds shouldBe emptyMap()
    }

    "a ruling-request that asks for a ruling — its default no act done — opens no hold, as before" {
        val office = Office()

        office.send("teamlead", ask("wait")).status shouldBe Status.DELIVERED

        office.readBack().records<Held>() shouldBe emptyList()
    }
})
