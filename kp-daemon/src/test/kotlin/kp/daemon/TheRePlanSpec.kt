package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.ops.Performed
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val ROOT = Peer("root")

/**
 * KP/P5/S5.9 T7, T8, T9 (contracts.md §4, §6, §7 "For S5.9", Amendment 136; D-427): `sudo kp replan <file> --reason <text>` sends the
 * Admin's `re-plan` about the list's stage — refused in a phase never handed over, unsigned refused; `--completed` records a stage
 * not started as done by his word, and `kp` says so. The operations: `replan.commit_push` commits and pushes for the re-plan and names
 * its file; `plan.refresh` writes the phase's block of the plan and pushes, a plan with rows of the phase outside it failing in the
 * reader's words. The seam: `kp` on a test office whose facts are a table; the operations on a throwaway project, the push faked.
 */
class TheRePlanSpec : FreeSpec({
    fun byPhase(phase: String, vararg pairs: Pair<String, String>) = Datum.Fields(mapOf(phase to Datum.Fields(pairs.associate { (key, value) -> key to Datum.Text(value) })))
    fun handOver(office: TestOffice) {
        office.facts.set(mapOf("handover.passes" to Datum.Bool(true), "handover.positions" to byPhase("TOY/P0"),
            "handover.budget" to byPhase("TOY/P0", "stages" to "4", "reserve" to "1", "tokens" to "20000000", "days" to "6"),
            "list.fence_complete" to Datum.Bool(true), "list.tasks_total" to Datum.of(8), "list.lines" to Datum.of(120), "list.tests_without_level" to Datum.of(0)))
        office.kp("handover", "toy/phase-p0.md", peer = ROOT).text shouldStartWith "delivered "
    }

    "a re-plan before the phase was handed over is refused; after it, delivered; unsigned refused; a word that is no list named" {
        TestOffice().use { office ->
            office.facts.set(mapOf("list.fence_complete" to Datum.Bool(true), "list.tasks_total" to Datum.of(8), "list.lines" to Datum.of(120), "list.tests_without_level" to Datum.of(0)))
            office.kp("replan", "toy/tasks-p0-s0.1-skeleton.md", "--reason", "the module layout", peer = ROOT).text shouldStartWith "refused "
            handOver(office)
            office.kp("replan", "toy/tasks-p0-s0.1-skeleton.md", "--reason", "the module layout").text shouldStartWith "refused "
            val delivered = office.kp("replan", "toy/tasks-p0-s0.1-skeleton.md", "--reason", "the module layout", peer = ROOT).text
            delivered shouldStartWith "delivered "
            delivered shouldContain "PHASE-09"
            val message = office.messages().last { it.kind == "re-plan" }
            message.stage?.value shouldBe "TOY/P0/S0.1"
            message.args?.get("file").toString() shouldBe "\"toy/tasks-p0-s0.1-skeleton.md\""
            office.kp("replan", "toy/plan.md", "--reason", "x", peer = ROOT).text shouldContain "is no stage list of the project"
            office.kp("replan", "toy/tasks-p0-s0.1-skeleton.md", peer = ROOT).text shouldStartWith "kp: kp replan <file>"
        }
    }

    "--completed: the stage not started recorded as done by the Admin's word, the list's guards skipped, and kp says so" {
        TestOffice().use { office ->
            handOver(office)
            office.facts.set(mapOf("list.fence_complete" to Datum.Bool(false)))
            val done = office.kp("replan", "toy/tasks-p0-s0.2-smoke.md", "--completed", "--reason", "done by hand", peer = ROOT).text
            done shouldContain "T-132"
            done shouldContain "TOY/P0/S0.2 recorded as done by the Admin's word: the list's guards were skipped"
            office.office.state.stage("TOY/P0/S0.2") shouldBe "exited"
        }
    }

    "replan.commit_push pushes for the re-plan and names its file; plan.refresh writes the phase's block and pushes, or names what is wrong" {
        val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "replan-")
        val toy = project.resolve("toy").createDirectories()
        toy.resolve("plan.md").writeText("# TOY — plan\n")
        toy.resolve("phase-p2.md").writeText("---\ngoal: Format\ndone:\n  - D1: S2.1 exited\nstages: [S2.1]\nborder: none\nchecks: {}\n" +
            "budget:\n  stages: 2\n  reserve: 1\n  tokens: 100\n  days: 3\nplanned_under: 1a2b3c4\n---\n")
        toy.resolve("tasks-p2-s2.1-format.md").writeText("# TOY-kp-toy-P2 · S2.1 — Format\nrolls: none · live: none · touches: none\n")
        val pushed = ArrayList<String>()
        val operations = PhaseOperations(project, { mapOf("KP" to ".", "TOY" to "toy") }, "panda", { cause -> Performed.Ok(mapOf("sha" to "c0ffee").also { pushed += cause }) }, {})
        fun request(operation: String, vararg with: Pair<String, String>) = OperationRequest(operation, "m-panda-000009", Datum.Fields(with.associate { (key, value) -> key to Datum.Text(value) }))

        (operations.replan(request("replan.commit_push", "stage" to "TOY/P2/S2.1", "file" to "toy/tasks-p2-s2.1-format.md")) as OperationResult.Ok).result shouldBe
            Datum.Fields(mapOf("sha" to Datum.Text("c0ffee"), "file" to Datum.Text("toy/tasks-p2-s2.1-format.md")))
        operations.refresh(request("plan.refresh", "stage" to "TOY/P2/S2.1")).shouldBeOk()
        toy.resolve("plan.md").readText() shouldContain "| **S2.1 Format** | — | toy/tasks-p2-s2.1-format.md |"
        pushed shouldBe listOf("re-plan of TOY/P2/S2.1 (toy/tasks-p2-s2.1-format.md), m-panda-000009", "the plan of TOY/P2 written again, m-panda-000009")

        toy.resolve("plan.md").writeText("# TOY — plan\n| stage | after |\n|---|---|\n| **S2.1 Format** | — |\n")
        (operations.refresh(request("plan.refresh", "phase" to "TOY/P2")) as OperationResult.Failed).reason shouldBe
            "the block of TOY/P2 cannot be written: toy/plan.md#L4: rows of P2 outside the office's block — a phase handed over has its rows written by the office"
    }

    "KP S5.9 T10: done.restore puts back the sentences the reversed copy names, leaves the rest, pushes; sentences changed again since are named" {
        val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "restore-")
        val list = project.resolve("toy").createDirectories().resolve("tasks-p2-s2.1-format.md")
        list.writeText("# S2.1 — Format\n## Tasks\n- [x] T1 — a task changed by the re-plan\n## DONE\n- the format is canonical and round-trips\n")
        val copy = kp.engine.Delivery("m-panda-000007", "done-changed", "mailroom", "bora", "TOY/P2/S2.1", "m-panda-000005", "m-panda-000005", "effect:PHASE-09",
            Datum.Fields(mapOf("re_plan" to Datum.Text("m-panda-000005"),
                "before" to Datum.Fields(mapOf("toy/tasks-p2-s2.1-format.md" to Datum.Text("## DONE\n- the format is canonical"))),
                "after" to Datum.Fields(mapOf("toy/tasks-p2-s2.1-format.md" to Datum.Text("## DONE\n- the format is canonical and round-trips"))))), "C", "2027-01-02T09:00:00Z")
        val reverse = kp.engine.Delivery("m-panda-000009", "reverse", "bora", "mailroom", "TOY/P2/S2.1", "m-panda-000005", "m-panda-000007", "bora-cli",
            Datum.Fields(emptyMap()), "B", "2027-01-02T10:00:00Z", signed = true)
        val state = kp.engine.State(delivered = mapOf(copy.id to copy, reverse.id to reverse))
        val pushed = ArrayList<String>()
        val operations = PhaseOperations(project, { mapOf("TOY" to "toy") }, "panda", { cause -> Performed.Ok(mapOf("sha" to "c0ffee")).also { pushed += cause } }, {}, { state })

        operations.restore(OperationRequest("done.restore", "m-panda-000009", Datum.Fields(emptyMap()))).shouldBeOk()
        list.readText() shouldBe "# S2.1 — Format\n## Tasks\n- [x] T1 — a task changed by the re-plan\n## DONE\n- the format is canonical\n"
        pushed shouldBe listOf("the done sentences put back, m-panda-000009")
        (operations.restore(OperationRequest("done.restore", "m-panda-000009", Datum.Fields(emptyMap()))) as OperationResult.Failed).reason shouldBe
            "toy/tasks-p2-s2.1-format.md: its done sentences changed again since m-panda-000007 — nothing was put back"
    }

    "KP S5.9 T11: phase.close_records puts the phase's records into the project at its exit — the indicators, its retro, its reviews, its kept runs" {
        val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "records-")
        val toy = project.resolve("toy").createDirectories()
        toy.resolve("review-004.md").writeText("# Review of TOY/P2/S2.1\n")
        toy.resolve("review-005.md").writeText("# Review of TOY/P3/S3.1\n")
        toy.resolve("retro-p2.md").writeText("# The retro of P2\n")
        project.resolve("rehearsals/s2.1-run").createDirectories()
        val approval = kp.engine.Delivery("m-panda-000011", "approval", "bora", "teamlead", "TOY/P2/S2.9", "m-panda-000010", "m-panda-000010", "bora-cli",
            Datum.Fields(emptyMap()), "A", "2027-01-05T09:00:00Z", signed = true)
        val operations = PhaseOperations(project, { mapOf("TOY" to "toy") }, "panda", { Performed.Ok() }, {}, { kp.engine.State(delivered = mapOf(approval.id to approval)) })

        (operations.closeRecords(OperationRequest("phase.close_records", "m-panda-000011", Datum.Fields(emptyMap()))) { "{\"holds\":[]}" } as OperationResult.Ok).result shouldBe
            Datum.Fields(mapOf("file" to Datum.Text("toy/phase-p2-records.md")))
        toy.resolve("phase-p2-records.md").readText() shouldBe "# TOY/P2 — its records, put into the project at its exit (m-panda-000011)\n\n" +
            "## The indicators, as they stood\n```json\n{\"holds\":[]}\n```\n\n## The retro's report\n- retro-p2.md\n\n## The reviews of its stages\n- review-004.md\n\n" +
            "## The kept runs\n- rehearsals/s2.1-run/\n"
    }

    "KP S5.9 T10: kp reverse with one word sends the Admin's reverse of that copy, with no digest item; two words, as before" {
        TestOffice().use { office ->
            office.kp("reverse", peer = ROOT).text shouldStartWith "kp: kp reverse <digest item> minor|serious · kp reverse <a changed done sentence's copy>"
            office.kp("reverse", "m-panda-999999", peer = ROOT).text shouldContain "kp: no message m-panda-999999"
        }
    }
})

private fun OperationResult.shouldBeOk() = (this is OperationResult.Ok) shouldBe true
