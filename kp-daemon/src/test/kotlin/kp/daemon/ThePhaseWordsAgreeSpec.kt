package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.readText

/**
 * KP/P5/S5.9 T14 — the words of the phase: its page (`docs/wow/97-the-phase.md`), `office/README.md` §31, `kp help`, the Principal's
 * and the TeamLead's personas and the planning skill agree — the Admin's four lines are in the page, the README and the help; the
 * page says what a hand-over is, what the Principal may do alone and what stops for the Admin; the Principal's persona says it writes
 * the lists and the plan's rows of an effort with a phase handed over only, and asks its exit; the TeamLead's that it asks no more.
 */
class ThePhaseWordsAgreeSpec : StringSpec({
    val lines = listOf("kp handover <file> --dry", "sudo kp handover <file>", "sudo kp replan <file> [--completed] --reason <text…>", "sudo kp reverse <copy>")

    "the Admin's four lines are on the page, in the README's section and in kp help" {
        val page = checkout.resolve("docs/wow/97-the-phase.md").readText()
        val readme = checkout.resolve("office/README.md").readText().substringAfter("## 31. The phase")
        lines.filter { it !in page } shouldBe emptyList()
        lines.filter { it !in readme } shouldBe emptyList()
        TestOffice().use { office ->
            val help = office.kp("help").text.lines().map { it.trim() }
            lines.filter { line -> help.none { it.startsWith(line) } } shouldBe emptyList()
        }
    }

    "the page says what a hand-over is, the Admin's lines, what the Principal may do alone and what stops for the Admin" {
        val page = checkout.resolve("docs/wow/97-the-phase.md").readText()
        listOf("PH-1 What a hand-over is.", "PH-2 The Admin's four lines.", "PH-3 What the Principal may do alone.", "PH-4 What stops for the Admin.")
            .filter { it !in page } shouldBe emptyList()
    }

    "the personas and the skill agree: the Principal writes the lists, the plan's rows of a phase handed over only, and asks its exit" {
        val principal = checkout.resolve("agents/principal/AGENT.md").readText()
        val teamlead = checkout.resolve("agents/teamlead/AGENT.md").readText()
        val skill = checkout.resolve("skills/planning/SKILL.md").readText()
        listOf("**You write its lists yourself**", "You write the plan's rows (`plan.md`) of an effort with a phase handed over, and of no\nother",
            "**You ask the phase's exit** (`phase-exit-request`)").filter { it !in principal } shouldBe emptyList()
        ("a phase handed over (S5.9) is the Principal's to ask" in teamlead) shouldBe true
        listOf("## 5. A phase handed over", "The Principal writes the plan's rows of an effort with a phase handed over, and of no other.")
            .filter { it !in skill } shouldBe emptyList()
    }
})
