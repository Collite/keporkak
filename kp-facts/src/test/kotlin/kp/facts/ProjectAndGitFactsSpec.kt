package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.walk

/**
 * KP/P3/S3.1 — facts from the project and git. One spec per sentence of the stage list's T1, at `kp-facts`' one entry: a
 * fact's name and parameters in; a value with its evidence, or unknown with what was missing, out — on checkouts the
 * specs build in temp folders with the real `git` and dated commits ([Office]). Each observation is held to have changed
 * nothing in any checkout: its status, its refs, its object count and its index are what they were. The fifth sentence —
 * the daemon asks them — is `kp-daemon`'s `ProjectAndGitFactsSpec`.
 */
class ProjectAndGitFactsSpec : FreeSpec({
    "every fact Amendment 32 defines is answered and has a spec named after it, and Amendment 62's two, Amendment 70's one and Amendment 104's three; the one not read yet is unknown, with the amendment's reason" {
        val amendment32 = listOf(
            "plan.predecessors_exited", "plan.stage_has_list", "plan.last_stage_exited", "plan.in_current_wave", "plan.wave_of", "plan.chart_fresh",
            "list.fence_complete", "list.stop_conditions", "list.tasks_open", "list.tasks_total", "list.task_exists", "list.done_item_exists",
            "list.found_untriaged", "list.lines", "stage.rolls", "stage.live", "stage.touches", "stage.cut_at",
            "status.entry_present", "status.entries", "register.fresh", "project.clean_and_pushed", "project.proof_files",
            "git.branch_exists", "git.stray_changes",
        )
        // A list as it stood (Amendment 62, S4.10): recorded with a delivery, and compared with since.
        val amendment62 = listOf("list.sections", "list.sections_changed")
        // What can be proposed (Amendment 70, S4.13): reported when it changes, and read when a rule asks.
        val amendment70 = listOf("plan.proposable")
        // A qa-report's fixture (Amendment 85, S4.1): a path inside the project checkout that is there.
        val amendment85 = listOf("fixture.exists")
        // The office's own chores (Amendment 104, S4.26): read through the office's own install.
        val amendment104 = listOf("office.keeps_runs", "office.install_owed", "stage.builds_the_office")
        // The pin stage (Amendment 118, S4.5): the list's head says whether its stage moves a pin, and the adapter's.
        val amendment118 = listOf("list.moves_pin", "stage.moves_the_adapter")
        // S4.34: the swap a kept daemon is owed; `office.work_in_flight` is the engine's (its source is L alone).
        val amendment121 = listOf("office.swap_owed")
        // S5.17 T5 (Bora's yes, m-dsk-031140): a coder's `STUCK:` lines, which TL-2 hears.
        val s517 = listOf("list.found_stuck")
        // S5.4 T13 (D-483): what the daemon's watch reports, asked through the world as well.
        val s54 = listOf("plan.unproposed_for")
        // S5.6 T14 (Amendment 130, RET-3): the phase's row of the plan says open-ended.
        val s56 = listOf("plan.open_ended")
        // S5.11 (Amendment 133): whether a stage's repository has the office's gate, and the specs a repository takes out.
        val s511 = listOf("stage.office_gate", "specs.taken_out")
        // KP S5.9 T1 (Amendment 136): a phase's hand-over, as the office reads its front matter.
        val s59 = listOf("handover.goal", "handover.done", "handover.stages", "handover.border", "handover.checks", "handover.budget", "handover.positions", "handover.planned_under",
            "handover.passes", "done.changed", "done.before", "done.after", "list.kind", "plan.testing_exited", "handover.done_answered",
            "list.tests_without_level", "list.gate_tests")
        // KP S5.10 (Amendment 137): the stage's repository, which a delegation's pattern reads.
        val s510 = listOf("stage.repository")
        val office = Office(tempdir())

        ProjectFacts.ANSWERED.keys.sorted() shouldBe (amendment32 + amendment62 + amendment70 + amendment85 + amendment104 + amendment118 + amendment121 + s517 + s54 + s56 + s511 + s59 + s510).sorted()
        // git.pin_files_touched is read since S4.5 (Amendment 118), from GitHub: none waits.
        ProjectFacts.NOT_READ_YET.keys.sorted() shouldBe emptyList()
        specNames() shouldContainAll amendment32 + amendment62 + amendment70 + amendment85 + amendment104 + amendment118 + amendment121 + s517 + s56 + s510 + ProjectFacts.NOT_READ_YET.keys
        office.observe("git.pin_files_touched", "pr" to "Collite/keporkak#50").missing!! shouldContain "kp-facts does not read 'git.pin_files_touched'"
    }

    "a stage's wave, on a plan with two stages side by side and one behind both: past, current, next and later — from the log, from the overview's tick, and the log's word where both speak" {
        val office = Office(tempdir())
        office.project.write("plan.md", """
            | stage | after | goal |
            |---|---|---|
            | **S5.1 A** | — | beside B |
            | **S5.2 B** | — | beside A |
            | **S5.3 C** | S5.1, S5.2 | after both |
            | **S5.4 D** | S5.3 | after C |
        """.trimIndent() + "\n")
        office.project.write("tasks-overview.md", "- [ ] **P5 · Five**\n")
        fun waves() = listOf("KP/P5/S5.1", "KP/P5/S5.2", "KP/P5/S5.3", "KP/P5/S5.4").map { office.observe("plan.wave_of", "stage" to it).value }

        office.log.exited("KP/P5/S5.1", "2026-11-20T09:00:00Z")
        waves() shouldBe listOf("past", "current", "next", "later")

        office.log.exited("KP/P5/S5.2", "2026-11-20T10:00:00Z")
        waves() shouldBe listOf("past", "past", "current", "next")

        office.log.states.clear()
        office.project.write("tasks-overview.md", "- [ ] **P5 · Five**\n  - [x] S5.1 A — done\n")
        waves() shouldBe listOf("past", "current", "next", "later")

        office.log.states["KP/P5/S5.1"] = "building"
        waves() shouldBe listOf("current", "current", "next", "later")
        office.observe("plan.predecessors_exited", "stage" to "KP/P5/S5.3").value shouldBe false
    }

    "a list's tasks: none, one, several with the last one open; ticked with no `done <sha>`, and `done <sha>` with no tick, are open" {
        val office = Office(tempdir())
        fun tasks(vararg lines: String): List<Any?> {
            office.project.write("tasks-p3-s3.1-facts.md", (listOf("# KP-keporkak-P3 · S3.1", "## Tasks") + lines + listOf("## DONE")).joinToString("\n", postfix = "\n"))
            return listOf("list.tasks_total", "list.tasks_open").map { office.observe(it, "stage" to "KP/P3/S3.1").value }
        }

        tasks() shouldBe listOf(0, 0)
        tasks("- [ ] T1 — specs") shouldBe listOf(1, 1)
        tasks("- [x] T1 — specs", "      done 1a2b3c4", "- [x] T2 — shape", "      done 5d6e7f8", "- [ ] T3 — plan") shouldBe listOf(3, 1)
        tasks("- [x] T1 — specs", "      done 1a2b3c4", "- [x] T2 — shape", "      done 5d6e7f8", "- [x] T3 — plan") shouldBe listOf(3, 1)
        tasks("- [x] T1 — specs", "      done 1a2b3c4", "- [x] T2 — shape", "      done 5d6e7f8", "- [ ] T3 — plan", "      done 9a8b7c6") shouldBe listOf(3, 1)
        tasks("- [x] T1 — specs", "      done 1a2b3c4", "- [x] T2 — shape", "      done 5d6e7f8", "- [x] T3 — plan", "      done 9a8b7c6") shouldBe listOf(3, 0)
    }

    "the main checkouts: no change, a change in one, changes in two summed; an untracked file is counted and an ignored one not; the project checkout's changes are not counted" {
        val office = Office(tempdir())
        office.toy.write(".gitignore", "build/\n").commit("2026-11-02T09:00:00+01:00")
        office.project.write("mail/KP/p3-s3.1.jsonl", "{\"v\":1,\"seq\":1}\n").write("tasks-p3-s3.1-facts.md", "- [ ] T1\n").commit("2026-11-02T09:00:00+01:00")
        fun stray() = office.observe("git.stray_changes", "office" to "panda").value

        stray() shouldBe 0
        office.project.write("mail/KP/p3-s3.1.jsonl", "{\"v\":1,\"seq\":1}\n{\"v\":1,\"seq\":2}\n").write("tasks-p3-s3.1-facts.md", "- [x] T1\n      done 1a2b3c4\n")
        stray() shouldBe 0
        office.keporkak.write("README.md", "keporkak, changed\n")
        stray() shouldBe 1
        office.toy.write("README.md", "kp-toy, changed\n")
        stray() shouldBe 2
        office.toy.write("NEW.md", "untracked\n").write("build/out.txt", "ignored\n")
        stray() shouldBe 3
    }

    "the observers write nothing: after a fact is read, every checkout's status, refs, object count and index are what they were" {
        val office = Office(tempdir())
        office.project.write("tasks-p3-s3.1-facts.md", "# KP-keporkak-P3 · S3.1 — facts (PR: feat/facts)\nrolls: none · live: none · touches: none\n")
            .write("STATUS.md", "# KP — status\n").commit("2026-11-19T08:26:12+01:00")
        office.project.write("tasks-p3-s3.1-facts.md", "# KP-keporkak-P3 · S3.1 — facts (PR: feat/facts)\nrolls: none · live: none · touches: none\nchanged\n")
        office.keporkak.write("README.md", "changed\n")
        office.project.touch("STATUS.md")
        office.toy.touch("README.md")

        val before = listOf(office.project, office.keporkak, office.toy).map { it.state() }
        val answers = ProjectFacts.ANSWERED.keys.sorted().map { fact -> office.facts().observe(fact, mapOf("stage" to "KP/P3/S3.1", "phase" to "KP/P3", "effort" to "KP", "office" to "panda", "id" to "T1")) }

        listOf(office.project, office.keporkak, office.toy).map { it.state() } shouldBe before
        answers.size shouldBe 58 // Amendment 32's 25, Amendment 62's two, Amendment 70's one, Amendment 85's one, Amendment 104's three, Amendment 118's two, Amendment 121's one, S5.17's one, S5.4's one, S5.6's one, S5.11's two, S5.9's seventeen and S5.10's one
    }

    "with no `git` on the path, a fact read through git is unknown and says so; nothing is thrown" {
        val office = Office(tempdir(), path = "")
        office.project.write("tasks-p3-s3.1-facts.md", "# KP-keporkak-P3 · S3.1 — facts (PR: feat/facts)\n")
        office.log.placed("KP/P3/S3.1", "keporkak", "feat/facts")

        office.observe("git.branch_exists", "stage" to "KP/P3/S3.1").missing!! shouldContain "no `git` on the path"
        office.observe("git.stray_changes", "office" to "panda").missing!! shouldContain "no `git` on the path"
        office.observe("list.lines", "stage" to "KP/P3/S3.1").value shouldBe 1
    }
})

/**
 * The names of `kp-facts`' specs, each read from its test sources: a spec is named after the fact it is about when its
 * name begins with that fact in backticks.
 */
private fun specNames(): Set<String> {
    val sources = Path.of(System.getProperty("kp.root")).resolve("kp-facts/src/test/kotlin")
    val named = Regex("""^\s*"`([a-z_]+\.[a-z_]+)`[^"]*" \{""", RegexOption.MULTILINE)
    return sources.walk().filter { it.isRegularFile() && it.toString().endsWith(".kt") }
        .flatMap { source -> named.findAll(source.readText()).map { it.groupValues[1] } }.toSet()
}
