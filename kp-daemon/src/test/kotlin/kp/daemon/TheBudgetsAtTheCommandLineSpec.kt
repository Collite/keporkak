package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.model.BudgetRecord
import kp.model.Delivered

private val ROOT = Peer("root")
private const val STAGE = "KP/P2/S2.1"
private const val REPORT = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "in review", "after_approval": "the exit"}}"""

/**
 * KP/P5/S5.5 T7, T8, T10 (contracts.md §6 "For S5.5", Amendment 131) — the budgets at the Admin's command line: `kp budgets`, the view
 * of the table (the budget · its owner · left of the allotment · the light · the window's end); `kp budget <name>`, one budget with
 * its last movements; `sudo kp budget <name> +n` and `sudo kp budget reset-day`, each the kind sent signed and judged as any message;
 * and the line `lights:` of `kp status`. The seam: `kp` on a test office, its log read back.
 */
class TheBudgetsAtTheCommandLineSpec : FreeSpec({
    "kp budgets lists each budget spent from, and kp status names those whose light is on" {
        TestOffice().use { office ->
            office.kp("budgets").text.lines() shouldContain "no budget has been spent from yet"
            office.kp("status").text.lines() shouldContain "lights: none"

            repeat(5) { office.send("teamlead", REPORT) }

            office.kp("budgets").text.lines().single { it.startsWith("status_reports") } shouldStartWith
                "status_reports · teamlead · bora · 1 of 6 left · light on · ends "
            office.kp("budgets").text shouldContain "may top it up: the Admin — sudo kp budget status_reports +1 teamlead"
            office.kp("status").text.lines() shouldContain "lights: status_reports teamlead 1 of 6 left, bora's"
        }
    }

    "sudo kp budget <name> +n sends top-up signed: the delivery and the budget's record are on the log, and kp budget prints the movement" {
        TestOffice().use { office ->
            val sent = office.kp("budget", "stops", "+1", STAGE, peer = ROOT)

            sent.code shouldBe 0
            sent.text shouldStartWith "delivered "
            val lines = office.office.lines().map { it.entry }
            val record = lines.filterIsInstance<BudgetRecord>().single()
            listOf(record.budget, record.subject, record.moved, record.left) shouldBe listOf("stops", STAGE, 1L, 3L)
            lines.filterIsInstance<Delivered>().single { it.id == record.cause }.to shouldBe listOf("mailroom")
            val page = office.kp("budget", "stops").text.lines()
            page.first() shouldStartWith "stops · $STAGE · teamlead · 3 of 3 left · light off · ends with the stage"
            page[1] shouldContain "spent 0 · moved 1 · by top-up"
        }
    }

    "unsigned, the Admin's top-up is refused: nothing of his to give; a name the rules do not hold, exit 1 with one line" {
        TestOffice().use { office ->
            office.kp("budget", "stops", "+1", STAGE).code shouldBe 1
            office.office.lines().map { it.entry }.filterIsInstance<BudgetRecord>() shouldBe emptyList()
            office.kp("budget", "nothing").let { (it.code to it.text.trim()) } shouldBe (1 to "kp: the rules name no budget nothing — kp budgets lists those spent from")
            office.kp("budget", "stops", "two", "three").code shouldBe ControlSocket.USAGE
        }
    }

    "sudo kp budget reset-day writes one record for each budget of the day's window: each seat's that holds one, and the office's" {
        TestOffice().use { office ->
            repeat(2) { office.send("teamlead", REPORT) }

            office.kp("budget", "reset-day", peer = ROOT).code shouldBe 0

            val reset = office.office.lines().map { it.entry }.filterIsInstance<BudgetRecord>().filter { it.reset }
            reset.map { listOf(it.budget, it.subject, it.left, it.ceiling) } shouldBe
                listOf(listOf("status_reports", "teamlead", 6L, 6L), listOf("retro_wakes", "office", 6L, 6L), listOf("reaper_wakes", "office", 3L, 3L), listOf("deputy_acts", "office", 10L, 10L))
        }
    }
})
