package kp.daemon.hero

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.daemon.checkout
import kp.model.BudgetRecord
import java.nio.file.Files

/**
 * KP/P5/S5.5 T15 (the DONE's rehearsals) — a stage with a fix round, played on the daemon from its walk as a rehearsal plays it: `kp
 * budgets` prints the stage's fix-round budget with one unit spent, and `kp status` its line `lights:`; `sudo kp budget` then moves
 * units, and both records — the delivery of the signed `top-up` and the budget's — are on the log. What each printed is kept under
 * build/rehearsals/ for the planned stop's document.
 */
class ARehearsalShowsTheBudgetsSpec : StringSpec({
    "a stage's first fix round: kp budgets shows one of its two spent and its light on; sudo kp budget adds one, both records on the log" {
        // A live stage verified again after its one fix round (S4.10's walk): one FIX FIRST, T-20, as a stage meets one.
        Hero("a-live-stage-with-a-fix-round-is-verified-again").use { hero ->
            hero.rest()
            val budgets = hero.kp("budgets").text
            val status = hero.kp("status").text
            val stage = hero.office.state.budgets.keys.single { it.first == "fix_rounds" }.second
            val added = hero.kp("budget", "fix_rounds", "+1", stage, root = true).text
            val page = hero.kp("budget", "fix_rounds").text

            budgets.lines().single { it.startsWith("fix_rounds") } shouldStartWith "fix_rounds · $stage · teamlead · 1 of 2 left · light on · ends with the stage"
            status shouldContain "lights: fix_rounds $stage 1 of 2 left, teamlead's"
            added shouldStartWith "delivered "
            val records = hero.log().lines.filterIsInstance<BudgetRecord>()
            records.filter { it.budget == "fix_rounds" }.map { listOf(it.spent, it.moved, it.left) } shouldBe listOf(listOf(1L, 0L, 1L), listOf(0L, 1L, 2L))
            val folder = checkout.resolve("build/rehearsals").also { Files.createDirectories(it) }
            Files.writeString(folder.resolve("s5.5-budgets.txt"),
                "$ kp budgets\n$budgets\n$ kp status\n$status\n$ sudo kp budget fix_rounds +1 $stage\n$added\n$ kp budget fix_rounds\n$page")
        }
    }
})
