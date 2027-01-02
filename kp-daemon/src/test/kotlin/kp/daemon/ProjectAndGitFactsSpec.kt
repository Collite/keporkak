package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.engine.Datum
import kp.engine.FactRef
import kp.mailroom.Status

/**
 * KP/P3/S3.1 — the daemon asks `kp-facts` (T1's fifth sentence; T7). The office runs on a copy of master's rules whose
 * `pool/offices.yaml` names a project checkout and a main checkout the spec builds with the real `git`; its world is the
 * service's — [ProjectWorld] over the office's `project` and `repos` and the fold. Its seams are the daemon's own
 * entries: a judgement through [Office], and the `kp inbox` view. What the service says at start is `DaemonProcessSpec`'s,
 * which starts it through `main`.
 */
class ProjectAndGitFactsSpec : FreeSpec({
    "asked by a judgement and by `kp inbox`, the daemon answers a stage's three lines from a real checkout; a fact `kp-facts` does not hold stays unknown, and the judgement is written whole" {
        FactsOffice().use { office ->
            office.send("teamlead", """{"kind": "ruling-request", "stage": "KP/P3/S3.1", "subject": "a ruling", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "go on", "citation": "D-94"}}""")
            office.kp("inbox") shouldContain "   rolls: none · live: Panda · touches: kp-facts/\n"

            office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "subject": "verify T1", "args": {"task": "T1", "done": "D1", "verify": "the facts"}}""")
            office.observedOf("qa-request").filterKeys { it.startsWith("list.") || it.startsWith("stage.") } shouldBe
                mapOf("list.task_exists(id=T1)" to "true", "list.done_item_exists(id=D1)" to "true", "stage.live" to "\"Panda\"")

            office.send("teamlead", proposal("KP/P3/S3.1")) should
                refusedBy("assignment-proposal", """{"fact":"pool.seat_available","role":{"arg":"role"},"level":{"arg":"level"}}""")
            office.observedOf("assignment-proposal").filterKeys { it.startsWith("plan.") || it.startsWith("pool.") } shouldBe
                mapOf("plan.predecessors_exited" to "true", "pool.seat_available(level=senior, role=coder)" to NOT_SUPPLIED)
            office.endsWithAJudgedLine() shouldBe true
        }
    }

    "with no `git` on the path, a judgement that reads `git.branch_exists` is written whole — refused, the fact unknown — and nothing is thrown" {
        FactsOffice(path = "").use { office ->
            office.send("coder-1", """{"kind": "started", "stage": "KP/P3/S3.1", "subject": "started"}""") should refusedBy("started", """{"fact":"git.branch_exists"}""")

            // KP S6.7 T1: asked and not read — its cause beside "unknown", where "not supplied" stood before.
            office.observedOf("started").getValue("git.branch_exists") shouldContain """{"unknown":"could not be read","cause":"""
            office.observedOf("started").getValue("git.branch_exists") shouldContain "no `git` on the path"
            office.journal.joinToString("\n") shouldContain "git.branch_exists"
            office.journal.joinToString("\n") shouldContain "no `git` on the path"
            office.endsWithAJudgedLine() shouldBe true
        }
        FactsOffice().use { office ->
            office.send("coder-1", """{"kind": "started", "stage": "KP/P3/S3.1", "subject": "started"}""")
            office.observedOf("started") shouldBe mapOf("git.branch_exists" to "true")
        }
    }

    "a judgement whose rule names no phase, effort or office reads them from the message's stage and the daemon's own office — a merge's stray changes, a stage exit's STATUS entries, a phase exit's last stage, chart and entries: each the fixture's, none unknown" {
        // A merge reads the reviewer's review and the checks on the head (D-108): the head reviewed and green.
        val walk = TableFacts(Walk.read(checkout.resolve("rules/walks/h1-prime.yaml")).facts).also { table ->
            table.set(mapOf("pr.head" to kp.engine.Datum.Text("028e9e2dece9c94f65f3c0da144e6f2ce3c9f013"), "pr.review_on" to kp.engine.Datum.Text("approved"),
                "ci.state" to kp.engine.Datum.Text("green")))
        }
        FactsOffice(beside = walk, states = mapOf("KP/P3/S3.1" to "passed")).use { office ->
            office.edit(office.project, "tasks-p3-s3.1-facts.md") { it.replace(Regex("(?m)^- \\[ \\] (T[0-9]+ .*)$"), "- [x] $1\n      done 1a2b3c4") }
            office.edit(office.keporkak, "README.md") { "$it changed\n" }

            office.send("teamlead", """{"kind": "merge", "stage": "KP/P3/S3.1", "subject": "merge S3.1"}""").status shouldBe Status.DELIVERED
            office.observedOf("merge")["git.stray_changes"] shouldBe "1"
            office.office.state.machine("stage", "KP/P3/S3.1")?.state shouldBe "frozen"
            // KP S6.7 T7: the merge asks whether the stage builds the office; this office names no checkout of its own, so the fact is
            // unknown and said once in the journal — and `not` of it lets the merge through, as on an office before the swap.
            office.journal.filterNot { "stage.builds_the_office" in it }.shouldBeEmpty()
        }
        FactsOffice(beside = walk, states = mapOf("KP/P3/S3.1" to "merged")).use { office ->
            office.edit(office.project, "tasks-p3-s3.1-facts.md") { it.replace("live: Panda", "live: none") }

            office.send("teamlead", """{"kind": "stage-exit", "stage": "KP/P3/S3.1", "subject": "S3.1 exits"}""").status shouldBe Status.DELIVERED
            // S5.17 (D-480): an exit observes its own entry, and not the count of entries — the TeamLead rolls STATUS itself.
            office.observedOf("stage-exit").filterKeys { it.startsWith("status.") } shouldBe mapOf("status.entry_present" to "true")
            // The exit goes on after its answer: its three operations end and T-45 fires, whose `office.build` asks
            // `stage.builds_the_office` (S4.26) — unknown on this fixture, a daemon that names no checkout of its own, and
            // said in the journal. Whether that line is there yet when the journal is read here was a race (D-294, D-302:
            // runs 49629486500 and 49848893106). So the exit is waited for, and that one line is the exit's, not this case's.
            val settled = System.nanoTime() + 30_000_000_000
            while (office.office.state.machine("stage", "KP/P3/S3.1")?.state != "exited" && System.nanoTime() < settled) Thread.sleep(20)
            office.office.state.machine("stage", "KP/P3/S3.1")?.state shouldBe "exited"
            office.journal.filterNot { it.startsWith("facts: stage.builds_the_office for KP/P3/S3.1 is unknown") }.shouldBeEmpty()
        }
        FactsOffice(beside = walk, states = mapOf("KP/P3/S3.1" to "exited")).use { office ->
            office.edit(office.project, "plan.md") { it.replace("S3.1[S3.1 Facts]", "S3.1[S3.1 Facts — exited]") }

            office.send("teamlead", """{"kind": "phase-exit-request", "stage": "KP/P3/S3.1", "subject": "P3 exits", "args": {"attest": ["floors_checked"]}}""") should
                refusedBy("phase-exit-request", """{"fact":"log.count","kind":"retro-report","scope":"phase","where":{"mode":"phase-retro"},"gt":0}""")
            // KP S5.9 T11: and whether the phase was handed over — the engine's, from the fold: never, here.
            office.observedOf("phase-exit-request").filterKeys { !it.startsWith("log.") } shouldBe
                mapOf("phase.handed_over" to "false", "plan.last_stage_exited" to "true", "plan.chart_fresh" to "true")
            office.journal.shouldBeEmpty()
        }
    }

    "a stage-exit with nine entries in STATUS is delivered: the count of entries holds no exit (S5.17, D-480)" {
        val walk = TableFacts(Walk.read(checkout.resolve("rules/walks/h1-prime.yaml")).facts)
        FactsOffice(beside = walk, states = mapOf("KP/P3/S3.1" to "merged")).use { office ->
            office.edit(office.project, "tasks-p3-s3.1-facts.md") { it.replace("live: Panda", "live: none") }
            office.edit(office.project, "STATUS.md") { status ->
                status + (1..7).joinToString("") { "- **2026-11-2${it + 1} — S2.$it an earlier stage** — exited\n" }
            }
            office.world.observe(FactRef("status.entries", mapOf("effort" to Datum.Text("KP"))), "KP/P3/S3.1") shouldBe Datum.of(9)

            office.send("teamlead", """{"kind": "stage-exit", "stage": "KP/P3/S3.1", "subject": "S3.1 exits"}""").status shouldBe Status.DELIVERED
            office.observedOf("stage-exit").filterKeys { it.startsWith("status.") } shouldBe mapOf("status.entry_present" to "true")
            val settled = System.nanoTime() + 30_000_000_000
            while (office.office.state.machine("stage", "KP/P3/S3.1")?.state != "exited" && System.nanoTime() < settled) Thread.sleep(20)
            office.office.state.machine("stage", "KP/P3/S3.1")?.state shouldBe "exited"
        }
    }

    "the log's word reaches `kp-facts` through the fold: a stage the overview ticks is past until the log holds it in another state" {
        FactsOffice(beside = TableFacts(Walk.read(checkout.resolve("rules/walks/h1-prime.yaml")).facts)).use { office ->
            val wave = FactRef("plan.wave_of", mapOf("stage" to Datum.Text("KP/P3/S3.1")))

            office.world.observe(wave, "KP/P3/S3.1") shouldBe Datum.Text("past")
            office.send("teamlead", proposal("KP/P3/S3.1")).status shouldBe Status.DELIVERED
            office.office.state.machine("stage", "KP/P3/S3.1")?.state shouldBe "proposed"
            office.world.observe(wave, "KP/P3/S3.1") shouldBe Datum.Text("current")
        }
    }
})
