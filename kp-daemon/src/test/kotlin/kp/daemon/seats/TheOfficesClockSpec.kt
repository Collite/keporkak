package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.daemon.Judgements
import kp.daemon.NoSeats
import kp.daemon.Office
import kp.daemon.Reports
import kp.daemon.TestOffice
import kp.daemon.checkout
import kp.daemon.git
import kp.daemon.repository
import kp.daemon.rewrite
import kp.daemon.write
import kp.mailroom.Clock
import kp.mailroom.FactSource
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Fact
import kp.model.Op
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import kotlin.io.path.createDirectories

/**
 * KP/P4/S4.6 T6 — the office's clock (contracts.md §4.4, §8, §9 "For S4.6", Amendment 119). The seam: the daemon's office on a
 * project of the case's own, its pool the checkout's with `schedule: {reaper-scan: "06:30"}` on the office, its reports
 * ([Reports]) told of a start — `started`, then `seated` once the seats are up, as the service tells them — and of each watch
 * by the case; its clock the case's, never the machine's, read in the zone the case gives as the office machine's. Each
 * report is a `fact` record of `clock.due`, true; `REAP-1` wakes the Reaper's `scan` on each.
 */
class TheOfficesClockSpec : StringSpec({
    "before the time, nothing; at it, one report, and REAP-1 wakes scan once; after it, at each watch, no second" {
        ClockOffice(at = "2026-12-20T05:29:59Z").use { o ->
            o.start()
            o.watch()
            o.reported() shouldBe emptyList()
            o.now = "2026-12-20T05:30:00Z"
            o.watch()
            o.reported() shouldBe listOf("2026-12-20T05:30:00Z")
            o.scans() shouldBe 1
            o.now = "2026-12-20T05:30:30Z"
            o.watch()
            o.now = "2026-12-20T17:00:00Z"
            o.watch()
            o.reported() shouldBe listOf("2026-12-20T05:30:00Z")
            o.scans() shouldBe 1
        }
    }

    "a start after the time with no report of today reports it at the start; a second start the same day reports nothing, nor its watches" {
        val project = ClockOffice(at = "2026-12-20T08:00:00Z").use { o ->
            o.start()
            o.reported() shouldBe listOf("2026-12-20T08:00:00Z")
            o.watch()
            o.project
        }
        ClockOffice(at = "2026-12-20T09:00:00Z", project = project).use { o ->
            o.start()
            o.watch()
            o.now = "2026-12-20T22:59:59Z"
            o.watch()
            o.reported() shouldBe listOf("2026-12-20T08:00:00Z")
            o.scans() shouldBe 1
        }
    }

    "midnight by the office's zone begins a day: nothing until its time passes, then one report of that day" {
        ClockOffice(at = "2026-12-20T05:30:00Z").use { o ->
            o.start()
            // Midnight in Berlin is 23:00 UTC: the 21st there, its 06:30 not yet passed.
            o.now = "2026-12-20T23:00:00Z"
            o.watch()
            o.now = "2026-12-21T05:29:59Z"
            o.watch()
            o.reported() shouldBe listOf("2026-12-20T05:30:00Z")
            o.now = "2026-12-21T05:30:00Z"
            o.watch()
            o.reported() shouldBe listOf("2026-12-20T05:30:00Z", "2026-12-21T05:30:00Z")
            o.scans() shouldBe 2
        }
    }

    "an office whose pool gives no schedule reports no clock, whatever the time" {
        ClockOffice(at = "2026-12-20T08:00:00Z", schedule = false).use { o ->
            o.start()
            o.watch()
            o.reported() shouldBe emptyList()
            o.scans() shouldBe 0
        }
    }
})

/**
 * The office of [TheOfficesClockSpec]: the checkout's rules with `schedule: {reaper-scan: "06:30"}` on panda when [schedule],
 * on [project] — a new one, or one a closed [ClockOffice] left, started again on its log — at [at], in Berlin's zone.
 * Operations end `ok`; no seat is driven.
 */
private class ClockOffice(at: String, schedule: Boolean = true, project: Path? = null) : AutoCloseable {
    @Volatile var now: String = at
    val project: Path = project ?: repository(Files.createTempDirectory(checkout.resolve("build").createDirectories(), "clock-").resolve("project")).also { dir ->
        write(dir, "README.md", "the clock's project\n")
        git(dir, "add", "-A")
        git(dir, "commit", "--quiet", "-m", "a project")
    }
    private val root: Path = TestOffice.copyOfTheRules().also { root ->
        if (schedule) root.resolve("pool/offices.yaml").rewrite { text ->
            val watch = "    watch: {every: 30s, origin_every: 2m}\n"
            check(watch in text) { "panda's watch is not as the spec reads it" }
            text.replaceFirst(watch, watch + "    schedule:\n      reaper-scan: \"06:30\"\n")
        }
    }
    private val pool = PoolFacts("panda") { }
    private val office: Office = Office.start("panda", this.project, root, FactSource { fact, stage -> if (fact.name in PoolFacts.ANSWERED) pool.observe(fact, stage) else null },
        Operations { _, done -> done(OperationResult.Ok()) }, NoSeats, Clock { Instant.parse(now) }, folded = { office ->
            pool.reading(PoolFacts.Reading({ office.rules }, { office.state }, { office.counted() }, { office.clock.now() }, zone = { ZoneId.of("Europe/Berlin") }))
        })
    private val reports = Reports(office, null, pool, journal = { }).also { office.reports = it }

    /** A start of the daemon: its reports as the service makes them, then the seats up — none here — then the reports once they are. */
    fun start() {
        reports.started()
        reports.seated()
    }

    fun watch() = reports.watched()

    /** When each report of `clock.due` for `reaper-scan`, true, was written. */
    fun reported(): List<String> = office.counted().filterIsInstance<Fact>()
        .filter { it.fact == "clock.due" && (it.params?.get("name") as? JsonPrimitive)?.contentOrNull == "reaper-scan" && it.value == JsonPrimitive(true) }
        .map { it.at.value }

    /** How many robots' wakes of the Reaper in its `scan` mode were asked. */
    fun scans(): Int = office.counted().filterIsInstance<Op>().count { op ->
        op.op == "seat.wake" && op.phase == "requested" && (op.with?.get("role") as? JsonPrimitive)?.contentOrNull == "reaper" &&
            (op.with?.get("mode") as? JsonPrimitive)?.contentOrNull == "scan"
    }

    override fun close() {
        office.close()
        Judgements.check(project)
    }
}
