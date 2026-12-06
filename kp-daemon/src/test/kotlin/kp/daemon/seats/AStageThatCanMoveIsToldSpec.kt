package kp.daemon.seats

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.daemon.Reports
import kp.daemon.write
import kp.daemon.refusedBy
import io.kotest.matchers.should
import kp.engine.Datum
import kp.mailroom.FactSource
import kp.model.Envelope
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import java.time.Instant
import kotlin.io.path.deleteExisting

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

    "stage.quiet_for: reported each ten minutes it enters; past stage_stall POOL-18 asks Bora once, and the open request ends the quiet" - {
        "a stage building with nothing in flight: the watch reports 20m, then 70m — one ruling-request to Bora — then 0s while it is open, and no second" {
            PoolOffice(FixtureLog(stages = mapOf(S31 to "building"))).use { office ->
                val clock = SpecClock("2026-11-20T08:20:00Z")
                val reports = office.quietReports(clock) { false }
                reports.watched()
                clock.now = Instant.parse("2026-11-20T08:25:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 20m")
                office.rulingRequests() shouldBe emptyList()

                clock.now = Instant.parse("2026-11-20T09:10:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 20m", "stage=$S31 70m")
                office.rulingRequests() shouldBe listOf("robot:POOL-18 → bora about $S31: default wait, citation POOL-18")

                // The request is a wait open for the stage: the quiet is zero, and stays so while it is open.
                clock.now = Instant.parse("2026-11-20T09:40:00Z")
                reports.watched()
                clock.now = Instant.parse("2026-11-20T11:40:00Z")
                reports.watched()
                office.reported(QUIET_FOR) shouldBe listOf("stage=$S31 20m", "stage=$S31 70m", "stage=$S31 0s")
                office.rulingRequests().size shouldBe 1
            }
        }
        "with a seat bound to the stage in a turn the quiet is zero: nothing is reported, nobody asked" {
            PoolOffice(FixtureLog(stages = mapOf(S31 to "building"))).use { office ->
                val clock = SpecClock("2026-11-20T11:00:00Z")
                val reports = office.quietReports(clock) { stage -> stage == S31 }
                reports.watched()
                office.reported(QUIET_FOR) shouldBe emptyList()
                office.rulingRequests() shouldBe emptyList()
            }
        }
        "a stage in no active state is not watched" {
            PoolOffice(FixtureLog(stages = mapOf(S31 to "merged"), then = mapOf(S31 to "exited"))).use { office ->
                val clock = SpecClock("2026-11-20T11:00:00Z")
                office.quietReports(clock) { false }.watched()
                office.reported(QUIET_FOR) shouldBe emptyList()
            }
        }
    }
}) {
    private companion object {
        const val S31 = "KP/P3/S3.1"
        const val PROPOSABLE = "plan.proposable"
        const val QUIET_FOR = "stage.quiet_for"
    }
}

/** The daemon's clock as a spec moves it. */
private class SpecClock(at: String) {
    @Volatile var now: Instant = Instant.parse(at)
}

/** The office's [Reports] as the service makes them, `stage.quiet_for` read by the seats' reading on [clock] — [inTurn] stands for the seats. */
private fun PoolOffice.quietReports(clock: SpecClock, inTurn: (String) -> Boolean): Reports {
    val quiet = StageQuiet({ office }, { clock.now }, inTurn)
    // The robot's `if` asks the fact again: the seats answer it, as in the service (Seats.facts).
    seats = FactSource { fact, stage -> if (fact.name == StageQuiet.QUIET_FOR) quiet.of((fact.params["stage"] as? Datum.Text)?.value ?: stage!!)?.let { Datum.Text(StageQuiet.written(it.first)) } else null }
    return Reports(office, world, pool, quiet = quiet::of).also { office.reports = it }
}

private fun PoolOffice.records(): List<Envelope> = office.counted()

/** Each report of [name] on the log, in order: `<param>=<value>… <value>`. */
private fun PoolOffice.reported(name: String): List<String> = records().filterIsInstance<Fact>().filter { it.fact == name }.map { fact ->
    (fact.params.orEmpty().entries.joinToString(" ") { "${it.key}=${(it.value as? JsonPrimitive)?.contentOrNull}" } + " " + (fact.value as JsonPrimitive).content).trim()
}

/** Each robot's wake requested on the log: `<role> <mode> <rule>`. */
private fun PoolOffice.wakes(): List<String> = records().filterIsInstance<Op>().filter { it.op == "seat.wake" && it.phase == "requested" && it.with?.get("role") != null }
    .map { op -> listOf("role", "mode", "rule").joinToString(" ") { (op.with!![it] as? JsonPrimitive)?.contentOrNull ?: "-" } }

/** Each `ruling-request` on the log: its sender, addressee, stage and the default and citation it names. */
private fun PoolOffice.rulingRequests(): List<String> = records().filterIsInstance<Message>().filter { it.kind == "ruling-request" }.map { message ->
    fun arg(name: String) = (message.args?.get(name) as? JsonPrimitive)?.contentOrNull
    "${message.by} → ${message.to.value} about ${message.stage?.value}: default ${arg("default")}, citation ${arg("citation")}"
}

