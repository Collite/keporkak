package kp.daemon.hero

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kp.daemon.checkout
import kp.model.BudgetRecord
import kp.model.Fact
import kp.model.Message
import kp.model.Transition
import java.nio.file.Files
import kotlin.io.path.createDirectories

/**
 * KP/P5/S5.9 T15 and the DONE's rehearsal (contracts.md §4, §6, §7 "For S5.9", Amendment 136; architecture.md §10.12): one phase from
 * end to end on kp-toy's project — TOY/P2 handed over, one stage proposed, a re-plan that adds a stage and changes a done sentence,
 * its reverse, the light, the stop, a top-up, the exit — played by the hero's harness through the daemon as it runs: the real loader,
 * log, engine, mailroom and robots, the Admin at the socket. Its record, `build/rehearsals/s5.9-the-phase.txt`, shows each of the
 * eight steps and what the office wrote at it. A slow case: its parts are the fast walks of rules/walks/ (S5.9 T3 to T12).
 */
class ThePhaseFromEndToEndSpec : StringSpec({
    "a phase handed over, proposed, re-planned and reversed, lit, stopped, topped up and exited — its record shows the eight steps" {
        Hero("the-phase-from-end-to-end").use { hero ->
            val record = ArrayList<String>()
            fun step(title: String, through: Int, check: () -> Unit) {
                val told = hero.through(through)
                check()
                record += "== $title (through step $through)"
                record += told.map { "   $it" }
            }
            fun phase() = hero.log().lines.filterIsInstance<Transition>().lastOrNull { it.machine == "phase" && it.subject == "TOY/P2" }?.to
            fun budgets(name: String) = hero.log().lines.filterIsInstance<BudgetRecord>().filter { it.budget == name && it.subject == "TOY/P2" }

            step("1. handed over", 3) { phase() shouldBe "handed_over" }
            step("2. one stage proposed", 4) { budgets("phase_stages").last().left shouldBe 1L }
            step("3. a re-plan that adds a stage and changes a done sentence", 8) {
                hero.log().lines.filterIsInstance<Message>().map { it.kind } shouldContain "done-changed"
            }
            step("4. its reverse", 10) {
                hero.log().lines.filterIsInstance<Transition>().map { it.rule } shouldContain "PHASE-15"
            }
            // The light went on at the first proposal — the last unit of two: its fact, and the Pool's robot's tell to the Principal.
            record += "== 5. the light (at step 4)"
            val lit = hero.log().lines.filterIsInstance<Fact>().filter { it.fact == "budget.lit" }
            lit.map { it.json["params"].toString() }.single() shouldBe """{"budget":"phase_stages","subject":"TOY/P2","owner":"principal","left":1,"ceiling":2,"type":"sudo kp budget phase_stages +1 TOY/P2"}"""
            val told = hero.log().lines.filterIsInstance<Message>().filter { it.kind == "budget-light" }
            // To the budget's owner, the role (POOL-25's `to: {trigger: owner}`), as a stage's light goes to the TeamLead.
            told.map { it.to.value } shouldBe listOf("principal")
            record += "   budget.lit: phase_stages of TOY/P2, 1 of 2 left; budget-light to ${told.single().to.value}"
            step("6. the stop", 11) { phase() shouldBe "stopped" }
            step("7. a top-up", 12) { phase() shouldBe "handed_over" }
            step("8. the exit", 18) { phase() shouldBe "exited" }
            hero.rest()

            val folder = checkout.resolve("build/rehearsals").createDirectories()
            Files.writeString(folder.resolve("s5.9-the-phase.txt"), record.joinToString("\n") + "\n")
            (1..8).map { "== $it. " }.filter { title -> record.none { it.startsWith(title) } } shouldBe emptyList()
        }
    }
})
