package kp.daemon.seats

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.daemon.Reports
import kp.daemon.write
import kp.daemon.refusedBy
import io.kotest.matchers.should
import io.kotest.matchers.string.shouldContain
import kp.engine.Datum
import kp.mailroom.FactSource
import kp.model.Envelope
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import java.time.Instant
import kotlin.io.path.deleteExisting
import kotlin.io.path.readText

/**
 * KP/P4/S4.13 T1 — the two facts the daemon reports for the rules (contracts.md §2.2, §4.4, Amendment 70) and the robots that
 * answer them: `plan.proposable` and the TeamLead's `TL-1`; `stage.quiet_for` and the pool's `POOL-18`. The seam: the daemon
 * on a fixture office whose world is the service's ([PoolOffice]: KP's plan with `S3.1`, its list cut, after `—`), its
 * [Reports] told what the service tells them — the seats have started, the watch — on the daemon's clock, which the spec
 * moves. A robot's wake is the operation `seat.wake` with its role, mode and rule, requested on the log.
 */
class AStageThatCanMoveIsToldSpec : FreeSpec({
    "plan.proposable: reported when the seats have started and when it changes; TL-1 wakes the TeamLead's seat in propose" - {
        "a start that finds a stage to propose reports 1, and TL-1 asks the wake once; the watch reports nothing more" {
            PoolOffice(reporting = true).use { office ->
                val reports = office.reports!!
                reports.started()
                reports.seated()
                office.reported(PROPOSABLE) shouldBe listOf("effort=KP 1")
                office.records().filterIsInstance<Fact>().single { it.fact == PROPOSABLE }.evidence shouldBe
                    "plan.md: planned, with a list and their predecessors exited — S3.1 (plan.md#L5)"
                office.wakes() shouldBe listOf("teamlead propose TL-1")
                reports.watched()
                reports.watched()
                office.reported(PROPOSABLE) shouldBe listOf("effort=KP 1")
                office.wakes() shouldBe listOf("teamlead propose TL-1")
            }
        }
        "0 with no list; the list cut, the watch reports 1 and TL-1 wakes once; a proposal refused changes nothing and wakes no second time" {
            PoolOffice(reporting = true).use { office ->
                office.project.resolve("tasks-p3-s3.1-facts.md").deleteExisting()
                val reports = office.reports!!
                reports.started()
                reports.seated()
                office.reported(PROPOSABLE) shouldBe listOf("effort=KP 0")
                office.wakes() shouldBe emptyList()

                write(office.project, "tasks-p3-s3.1-facts.md", "# KP · S3.1 — Facts\nrolls: none  ·  live: none  ·  touches: kp-facts/\n")
                reports.watched()
                office.reported(PROPOSABLE) shouldBe listOf("effort=KP 0", "effort=KP 1")
                office.wakes() shouldBe listOf("teamlead propose TL-1")

                // The TeamLead's proposal, refused: it names no level. The plan is as it was; nothing is reported, nobody woken.
                office.send("teamlead", "assignment-proposal", """{"role": "coder"}""") should refusedBy("assignment-proposal", "args: 'level' is required")
                reports.moved()
                reports.watched()
                office.reported(PROPOSABLE) shouldBe listOf("effort=KP 0", "effort=KP 1")
                office.wakes() shouldBe listOf("teamlead propose TL-1")
            }
        }
    }

    // S5.17 T12 (Bora's yes, m-dsk-031140): the two facts of part B the watch now reports, and the TeamLead's robots that hear them.
    "list.found_stuck: the night of S5.3 — a coder's STUCK: line is reported at the watch and TL-2 wakes the TeamLead in stuck, once" {
        PoolOffice(FixtureLog(stages = mapOf(S31 to "building")), reporting = true).use { office ->
            val reports = office.reports!!
            reports.watched()
            office.reportedLines(FOUND_STUCK) shouldBe emptyList()
            write(office.project, "tasks-p3-s3.1-facts.md", office.project.resolve("tasks-p3-s3.1-facts.md").readText().replace("## Found while doing\n-\n", "## Found while doing\n- STUCK: the push is refused; T3 is held unpushed\n"))
            reports.watched()
            office.reportedLines(FOUND_STUCK) shouldBe listOf("stage=$S31 [STUCK: the push is refused; T3 is held unpushed]")
            office.wakes() shouldBe listOf("teamlead stuck TL-2")
            reports.watched()
            office.wakes() shouldBe listOf("teamlead stuck TL-2")
        }
    }

    "plan.unproposed_for: the morning of 28 December — a wake to propose that nothing followed is given again at 10, 20 and 30 minutes, then Bora is told once" {
        val clock = SpecClock("2026-11-20T09:00:00Z")
        PoolOffice(reporting = true, now = { clock.now }).use { office ->
            val reports = office.reports!!
            reports.started()
            reports.seated()
            office.wakes() shouldBe listOf("teamlead propose TL-1")
            clock.now = Instant.parse("2026-11-20T09:05:00Z")
            reports.watched()
            office.reported(UNPROPOSED) shouldBe emptyList()
            listOf("09:10", "09:20", "09:30").forEach { at ->
                clock.now = Instant.parse("2026-11-20T$at:30Z")
                reports.watched()
            }
            office.reported(UNPROPOSED) shouldBe listOf("effort=KP 10m", "effort=KP 20m", "effort=KP 30m")
            office.wakes() shouldBe listOf("teamlead propose TL-1", "teamlead propose TL-3", "teamlead propose TL-3", "teamlead propose TL-3")
            office.records().filterIsInstance<Fact>().last { it.fact == UNPROPOSED }.evidence!! shouldContain "the wake to propose KP of TL-1 at 2026-11-20T09:00:00Z"
            office.statusReports() shouldBe emptyList()
            clock.now = Instant.parse("2026-11-20T09:40:30Z")
            reports.watched()
            clock.now = Instant.parse("2026-11-20T09:50:30Z")
            reports.watched()
            office.wakes().size shouldBe 4
            office.statusReports() shouldBe listOf("robot:TL-4 → bora")
        }
    }

    "stage.quiet_for: reported each ten minutes it enters; past stage_stall POOL-18 asks Bora once, and the open ticket ends the quiet" - {
        "a stage building with nothing in flight: the watch reports 20m, then 70m — one ruling-request to Bora — then 0s while it is open, and no second".config(enabledIf = { strayFree() }) {
            PoolOffice(FixtureLog(stages = mapOf(S31 to "building"))).use { office ->
                val clock = SpecClock("2026-11-20T08:20:00Z")
                val reports = office.quietReports(clock) { null }
                reports.watched()
                clock.now = Instant.parse("2026-11-20T08:25:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 20m")
                office.rulingRequests() shouldBe emptyList()

                clock.now = Instant.parse("2026-11-20T09:10:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 20m", "stage=$S31 70m")
                office.rulingRequests() shouldBe listOf("robot:POOL-18 → bora about $S31: default wait, citation POOL-18")

                // The request is a ticket open for Bora about the stage: the quiet is zero, and stays so while it is open.
                clock.now = Instant.parse("2026-11-20T09:40:00Z")
                reports.watched()
                clock.now = Instant.parse("2026-11-20T11:40:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 20m", "stage=$S31 70m", "stage=$S31 0s")
                office.rulingRequests().size shouldBe 1
            }
        }
        // S4.16 (Amendment 79): the later of the stage's last record and the last line any of its seats' agents wrote, in a turn
        // or out of one; a wait that is no ticket for Bora does not make it zero.
        "a coder's turn has ended and its agent writes a line every ten minutes: the quiet stays under ten minutes; the agent falls silent: it grows".config(enabledIf = { strayFree() }) {
            PoolOffice(FixtureLog(stages = mapOf(S31 to "building"))).use { office ->
                val clock = SpecClock("2026-11-20T08:00:00Z")
                var heard = Instant.parse("2026-11-20T08:00:00Z")
                val reports = office.quietReports(clock) { stage -> heard.takeIf { stage == S31 } }
                (1..9).forEach { n ->
                    heard = Instant.parse("2026-11-20T08:00:00Z").plusSeconds(600L * n)
                    clock.now = heard.plusSeconds(540)
                    reports.watched()
                    office.quiet(clock, heard, S31) shouldBe "9m"
                }
                office.reported(QUIET_FOR) shouldBe emptyList()

                clock.now = Instant.parse("2026-11-20T10:00:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 30m")
                office.rulingRequests() shouldBe emptyList()
            }
        }
        "a stage in re_review with repair-done's wait open and every agent silent for 70 minutes: POOL-18 asks Bora; with his ticket open the quiet is zero" {
            val waiting = FixtureLog.Waiting("repair-done", S31, "coder-1", "reviewer-1", "2026-11-20T16:00:00Z")
            PoolOffice(FixtureLog(stages = mapOf(S31 to "re_review"), waits = listOf(waiting))).use { office ->
                office.office.state.deadlines.values.map { it.kind } shouldBe listOf("repair-done")
                val clock = SpecClock("2026-11-20T09:10:00Z")
                val reports = office.quietReports(clock) { stage -> Instant.parse("2026-11-20T08:00:00Z").takeIf { stage == S31 } }
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 70m")
                office.rulingRequests() shouldBe listOf("robot:POOL-18 → bora about $S31: default wait, citation POOL-18")

                clock.now = Instant.parse("2026-11-20T09:40:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 70m", "stage=$S31 0s")
                office.rulingRequests().size shouldBe 1
            }
        }
        // KP S6.7 T4 (Amendment 138): the alarm and the Admin's answer end no quiet. Red before it: the answer at 09:00 was the last
        // record about the stage, and at 10:10 the quiet was 70m again — a second alarm an hour after the first, each hour after.
        "an answered alarm stays quiet: after the Admin's wait, nothing new for eleven hours is silent; twelve hours quiet, it rings once more".config(enabledIf = { strayFree() }) {
            PoolOffice(FixtureLog(stages = mapOf(S31 to "building"))).use { office ->
                val clock = SpecClock("2026-11-20T09:10:00Z")
                val reports = office.quietReports(clock) { null }
                reports.watched()
                office.rulingRequests() shouldBe listOf("robot:POOL-18 → bora about $S31: default wait, citation POOL-18")
                val alarm = office.records().filterIsInstance<Message>().single { it.kind == "ruling-request" }.id.value
                val answered = office.office.submit(kp.mailroom.Sender.Bora(signed = true), kp.daemon.json(
                    """{"kind": "ruling", "stage": "$S31", "re": "$alarm", "subject": "wait", "args": {"outcome": "wait"}}"""))
                ((answered as kp.mailroom.Offer.Answered).answer.status) shouldBe kp.mailroom.Status.DELIVERED

                // The quiet counts from the stage's last record before the alarm: past the first window, and silent for eleven hours.
                for (at in listOf("2026-11-20T10:10:00Z", "2026-11-20T14:10:00Z", "2026-11-20T19:50:00Z")) {
                    clock.now = Instant.parse(at)
                    reports.watched()
                }
                office.reported(QUIET_FOR).last() shouldBe "stage=$S31 710m"
                office.rulingRequests().size shouldBe 1
                // `kp status` shows the stage as quiet, with what it waits for where the log knows it: here, no reply is owed.
                val status = ArrayList<String>()
                kp.daemon.KpCommands(office.office, office.world.view).run(kp.daemon.Request("status", emptyList(), tty = false), kp.daemon.Peer("bora")) { status += it }
                status.single { it.startsWith("   quiet ") }.let { line ->
                    line.startsWith("   quiet 710m at ") shouldBe true
                    line.endsWith(" · waits for: no reply is owed") shouldBe true
                }

                // Twelve hours and five minutes quiet: the second window — it rings once more.
                clock.now = Instant.parse("2026-11-20T20:05:00Z")
                reports.watched()
                office.rulingRequests().size shouldBe 2
            }
        }
        "a stage in no active state is not watched" {
            PoolOffice(FixtureLog(stages = mapOf(S31 to "merged"), then = mapOf(S31 to "exited"))).use { office ->
                val clock = SpecClock("2026-11-20T11:00:00Z")
                office.quietReports(clock) { null }.watched()
                office.reported(QUIET_FOR) shouldBe emptyList()
            }
        }
    }
}) {
    private companion object {
        const val S31 = "KP/P3/S3.1"
        const val PROPOSABLE = "plan.proposable"
        const val QUIET_FOR = "stage.quiet_for"
        const val FOUND_STUCK = "list.found_stuck"
        const val UNPROPOSED = "plan.unproposed_for"
    }
}

/** The daemon's clock as a spec moves it. */
private class SpecClock(at: String) {
    @Volatile var now: Instant = Instant.parse(at)
}

/**
 * The office's [Reports] as the service makes them, `stage.quiet_for` read by the seats' reading on [clock] — [heard] stands for
 * the seats: when the driver last heard any agent of a stage's seats, in a turn or out of one (S4.16).
 */
private fun PoolOffice.quietReports(clock: SpecClock, heard: (String) -> Instant?): Reports {
    val quiet = StageQuiet({ office }, { clock.now }, heard)
    // The robot's `if` asks the fact again: the seats answer it, as in the service (Seats.facts).
    seats = FactSource { fact, stage -> if (fact.name == StageQuiet.QUIET_FOR) quiet.of((fact.params["stage"] as? Datum.Text)?.value ?: stage!!)?.let { Datum.Text(StageQuiet.written(it.first)) } else null }
    return Reports(office, world, pool, quiet = quiet::of).also { office.reports = it }
}

private fun PoolOffice.records(): List<Envelope> = office.counted()

/** [stage]'s quiet as the seats read it now, the agent last heard at [heard]: what an ask of `stage.quiet_for` answers. */
private fun PoolOffice.quiet(clock: SpecClock, heard: Instant, stage: String): String =
    StageQuiet.written(StageQuiet({ office }, { clock.now }) { heard }.of(stage)!!.first)

/** Each report of [name] on the log, in order: `<param>=<value>… <value>`. */
private fun PoolOffice.reported(name: String): List<String> = records().filterIsInstance<Fact>().filter { it.fact == name }.map { fact ->
    (fact.params.orEmpty().entries.joinToString(" ") { "${it.key}=${(it.value as? JsonPrimitive)?.contentOrNull}" } + " " + (fact.value as JsonPrimitive).content).trim()
}

/** Each report of [name] whose value is a list, on the log, in order: `<param>=<value>… [<item>, …]` (S5.17). */
private fun PoolOffice.reportedLines(name: String): List<String> = records().filterIsInstance<Fact>().filter { it.fact == name }.map { fact ->
    fact.params.orEmpty().entries.joinToString(" ") { "${it.key}=${(it.value as? JsonPrimitive)?.contentOrNull}" } + " " +
        (fact.value as kotlinx.serialization.json.JsonArray).joinToString(", ", "[", "]") { (it as JsonPrimitive).content }
}

/** Each `status-report` on the log (S5.17): its sender and addressee. */
private fun PoolOffice.statusReports(): List<String> = records().filterIsInstance<Message>().filter { it.kind == "status-report" }.map { "${it.by} → ${it.to.value}" }

/** Each robot's wake requested on the log: `<role> <mode> <rule>`. */
private fun PoolOffice.wakes(): List<String> = records().filterIsInstance<Op>().filter { it.op == "seat.wake" && it.phase == "requested" && it.with?.get("role") != null }
    .map { op -> listOf("role", "mode", "rule").joinToString(" ") { (op.with!![it] as? JsonPrimitive)?.contentOrNull ?: "-" } }

/** Each `ruling-request` on the log: its sender, addressee, stage and the default and citation it names. */
private fun PoolOffice.rulingRequests(): List<String> = records().filterIsInstance<Message>().filter { it.kind == "ruling-request" }.map { message ->
    fun arg(name: String) = (message.args?.get(name) as? JsonPrimitive)?.contentOrNull
    "${message.by} → ${message.to.value} about ${message.stage?.value}: default ${arg("default")}, citation ${arg("citation")}"
}

/**
 * D-312, #182 (triage m-dsk-025015, KP S5.3): the fixture office's `repos` are master's pool's, so its watch reads
 * `git.stray_changes` of the machine's main checkout of keporkak, and a changed path there is a record about the stage at the
 * office's clock, ahead of the spec's — the quiet reads 0s. Skipped only while that checkout holds a changed path; where it
 * is not (CI), the cases run.
 */
private fun strayFree(): Boolean {
    val main = java.io.File(System.getProperty("user.home"), "Dev/keporkak/keporkak")
    if (!main.resolve(".git").exists()) return true
    val status = ProcessBuilder("git", "-C", main.path, "status", "--porcelain").redirectErrorStream(true).start()
    val changed = status.inputStream.bufferedReader().readText()
    return status.waitFor() == 0 && changed.isBlank()
}
