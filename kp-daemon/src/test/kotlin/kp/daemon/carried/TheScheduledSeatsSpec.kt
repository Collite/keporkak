package kp.daemon.carried

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.mailroom.Sender
import kp.model.Delivered
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import kp.model.Transition
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.6 T4, T5, T7 — the scheduled seats on a fixture office (contracts.md §2.2, §4.4, §9 "For S4.6", Amendment 119; D-325
 * to D-327). The seam: S3.5's fixture office started as the service ([Serviced]), its pool naming dsk's three standing seats
 * and dsk's three scheduled ones — `retro-1`, `reaper-1`, `deputy-1` — each seat S2.1's fake agent following its script
 * ([FakeScripts.scheduled]); Bora at the command line by the case. Its clock moves only when the case moves it. What a real
 * Retro, Reaper or Deputy does from its persona is not shown here: the fakes answer as told.
 */
class TheScheduledSeatsSpec : StringSpec({
    // [Seats.prompt of a seat with no session · pool.scheduled_owed · POOL-23 · SEAT-01, SEAT-15, SEAT-02 · seat.job_done · POOL-24 · SEAT-44 · SEAT-66 · Seats.start's home built new]
    "Bora's tell to reaper-1, which was never started: it is started, reads the tell, sends its attack-plan, and is retired after the linger; told again, a new session under the same name, its home built new".config(timeout = 15.minutes) {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.fold().machine("seat", "reaper-1")?.state shouldBe null
            // T8: kp status says each scheduled seat — here not live, and why it is not started.
            s.kp("status").text.lines() shouldContain "scheduled seat reaper-1 (reaper): not live, never started — waits: nothing; not started: nothing waits for it"
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            s.kp("status").text.lines().single { it.startsWith("scheduled seat reaper-1 ") } shouldContain "(reaper): live, ready since"
            s.startedBy("reaper-1") shouldBe listOf("robot:POOL-23")
            s.moves("reaper-1") shouldContainInOrder listOf("SEAT-01", "SEAT-15", "SEAT-02")
            s.prompts("reaper-1").single() shouldContain "Bora's word to you (sudo kp tell)"
            s.fold().unread("reaper-1").shouldBeEmpty()
            // The attack-plan went to Bora, about no stage.
            s.plans().single().to.value shouldBe "bora"

            // Its job is done once it has been ready, in no turn, with nothing unread for the linger: the robot retires it.
            s.retiredAfterTheLinger("reaper-1")
            s.moves("reaper-1").last() shouldBe "SEAT-44"
            val first = s.sessions("reaper-1").single()
            val home = s.office.seats.resolve("reaper-1").also { it.exists() shouldBe true }
            home.resolve("left-by-the-first-job").writeText("this job's\n")

            s.kp("tell", "reaper-1", "scan again", root = true).code shouldBe 0
            s.until("reaper-1's second attack-plan") { s.plans().size == 2 }
            s.moves("reaper-1") shouldContain "SEAT-66"
            s.startedBy("reaper-1") shouldBe listOf("robot:POOL-23", "robot:POOL-23")
            val second = s.sessions("reaper-1").last()
            s.sessions("reaper-1").size shouldBe 2
            second shouldNotBe first
            home.resolve("left-by-the-first-job").exists() shouldBe false
            s.binding("reaper-1")?.let { "${it.role} stage=${it.stage}" } shouldBe "reaper stage=null"
        }
    }

    // [Seats.ownGlobs: the Reaper's reaper-*.md of each effort's folder (Bora's ruling A, m-dsk-016128) · ConfigHomes with no stage · hooks/deny and the answerer]
    "reaper-1's home is built with no stage: it may write a reaper-*.md of each effort's folder and its own notes, and a stage's list is refused" {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1 ready") { s.fold().machine("seat", "reaper-1")?.state == "ready" }
            s.binding("reaper-1")?.stage shouldBe null
            s.asks("reaper-1", "reaper-2026-12-20.md") shouldBe "allowed"
            s.asks("reaper-1", "toy/reaper-2026-12-20.md") shouldBe "allowed"
            s.asks("reaper-1", "toy/tasks-p0-s0.2-smoke.md") shouldBe "refused by write-project-beyond-own-report"
            s.asks("reaper-1", "toy/retro-p0.md") shouldBe "refused by write-project-beyond-own-report"
            // S5.3 T9 (D-435): its own notes, the one file its pool entry's job names — and no other seat's.
            s.asks("reaper-1", "notes/reaper-1.md") shouldBe "allowed"
            s.asks("reaper-1", "notes/retro-1.md") shouldBe "refused by write-project-beyond-own-report"
        }
    }

    // [Seats.ownGlobs: the Retro's retro-*.md of each effort's folder (Bora's ruling A, m-dsk-016128) · ConfigHomes with no stage · hooks/deny and the answerer]
    "retro-1's home is built with no stage: it may write a retro-*.md of each effort's folder, and a stage's list is refused" {
        val office = FixtureOffice(standing = true, scheduled = LINGER)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("retro-1" to FakeScripts.scheduled(office, markers, "retro-1"), "teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false))).use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "retro-1", "a look", root = true).code shouldBe 0
            s.until("retro-1 ready") { s.fold().machine("seat", "retro-1")?.state == "ready" }
            s.binding("retro-1")?.stage shouldBe null
            s.asks("retro-1", "retro-s4.6.md") shouldBe "allowed"
            s.asks("retro-1", "toy/retro-p0.md") shouldBe "allowed"
            s.asks("retro-1", "toy/tasks-p0-s0.2-smoke.md") shouldBe "refused by write-project-beyond-own-report"
            s.asks("retro-1", "reaper-2026-12-20.md") shouldBe "refused by write-project-beyond-own-report"
        }
    }

    // [clock.due at a start · REAP-1 · Seats.scheduledWake kept · Reports.kept → pool.scheduled_owed · given at the seat's first ready]
    "the clock: at a start after the time, clock.due is reported once, REAP-1 wakes scan, the wake is kept, reaper-1 is started for it and sends its attack-plan" {
        scheduled(schedule = "00:00").use { s ->
            s.start()
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            s.lines().filterIsInstance<Fact>().count { it.fact == "clock.due" } shouldBe 1
            s.plans().single().body shouldContain "woken by clock.due(name=reaper-scan)"
            s.prompts("reaper-1").single() shouldContain "Wake REAP-1: your mode scan."
            s.wakeResult("reaper") shouldBe "ok"
        }
    }

    // [DEP-10 · hold · wake shadow kept for deputy-1 · POOL-23 · shadow-ruling to the ledger]
    "Bora away, a class-B request held: deputy-1 is started and writes one shadow-ruling to the ledger; the request stays held and its asker hears nothing of it".config(timeout = 15.minutes) {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.kp("away", root = true).code shouldBe 0
            val asked = s.byTheTeamLead("""{"kind": "ruling-request", "to": "bora", "subject": "a ruling", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": "the fixture"}}""")
            s.until("deputy-1's shadow-ruling") { s.messages().any { it.kind == "shadow-ruling" } }
            val ruling = s.messages().single { it.kind == "shadow-ruling" }
            ruling.by shouldBe "seat:deputy-1"
            ruling.to.value shouldBe "ledger"
            ruling.thread.value shouldBe s.messages().single { it.id.value == asked }.thread.value
            // Held, and never delivered to Bora; the asker got the Deputy's hold and nothing of the ruling.
            s.lines().filterIsInstance<Delivered>().none { it.id == asked } shouldBe true
            s.messages().filter { it.to.value in setOf("teamlead", "teamlead-1") && it.kind == "shadow-ruling" }.shouldBeEmpty()
            s.wokenBy("teamlead-1").filter { it == "shadow-ruling" }.shouldBeEmpty()
        }
    }

    // [RET-1 on the exit's push · wake stage-retro kept for retro-1 · retro-report · seat.job_done · POOL-24 · SEAT-66 on the next job]
    "an exit after a fix round: RET-1 wakes stage-retro, retro-1 is started and prompted with the wake, sends its retro-report, and is retired after the linger; its next job is a new session under the same name".config(timeout = 20.minutes) {
        val office = FixtureOffice(standing = true, scheduled = LINGER)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, repairs = true), "reviewer-1" to FakeScripts.reviewer(office, markers, fixFirst = true),
            "retro-1" to FakeScripts.scheduled(office, markers, "retro-1"))).use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 600) { s.fold().stage(CARRIED) == "exited" }
            s.until("retro-1's retro-report") { s.messages().any { it.kind == "retro-report" && it.by == "seat:retro-1" } }
            s.prompts("retro-1").first() shouldContain "Wake RET-1: your mode stage-retro."
            s.wakeResult("retro") shouldBe "ok"
            s.retiredAfterTheLinger("retro-1")
            // Its next job — here Bora's word, as a second exit would wake it — is a fresh session under the same name.
            s.kp("tell", "retro-1", "a second look", root = true).code shouldBe 0
            s.until("retro-1 started again") { s.sessions("retro-1").size == 2 && s.fold().machine("seat", "retro-1")?.state == "ready" }
            s.moves("retro-1") shouldContain "SEAT-66"
            s.sessions("retro-1").distinct().size shouldBe 2
        }
    }

    // S4.33 T2 (D-330, D-331): [clock.due · REAP-1 · POOL-23 · SEAT-01 · seat.job_done · POOL-24 · SEAT-44 · pool.scheduled_owed reads no retire · three watches]
    "one job is one start: the night of 21 December — the clock, the scan, the linger, the retire, then three watches — and reaper-1 was started once".config(timeout = 15.minutes) {
        scheduled(schedule = "00:00").use { s ->
            s.start()
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            s.retiredAfterTheLinger("reaper-1")
            val retire = s.messages().last { it.kind == "retire" && it.arg("seat") == "reaper-1" }.id.value
            // The retire's operation ended: on 21 December the watch after it read the retire as mail that waits.
            s.until("the retire of reaper-1 ended") { s.lines().filterIsInstance<Op>().any { it.op == "seat.retire" && it.cause == retire && it.phase == "ok" } }
            // S5.1 T2: the retire is read by being carried out; it waits for nothing, as pool.scheduled_owed reads no retire.
            s.fold().unread("reaper-1") shouldNotContain retire
            // Three watches, each judged before the next: the retire that ended its job asks no start of it.
            val seats = s.running!!.seated!!.seats
            repeat(3) { n ->
                s.clock.pass(Duration.ofSeconds(31))
                seats.watch()
                s.until("watch ${n + 1} judged") { s.running!!.office.settle() }
            }
            s.startedBy("reaper-1") shouldBe listOf("robot:POOL-23")
            s.fold().machine("seat", "reaper-1")?.state shouldBe "retired"
            s.kp("status").text.lines().single { it.startsWith("scheduled seat reaper-1 ") } shouldContain "— waits: nothing; not started: nothing waits for it"
        }
    }

    // S4.33 T5 (#201, review-076 F1): [Seats.scheduledWake of a retired seat · kept · Reports.kept → pool.scheduled_owed · POOL-23 · SEAT-66 · the wake given to the new session]
    "a robot's wake of a retired scheduled seat: retro-1's first job done and retired, the exit's RET-1 wake finds it retired — POOL-23, SEAT-66, a new session, the wake given, its retro-report".config(timeout = 20.minutes) {
        val office = FixtureOffice(standing = true, scheduled = LINGER)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, repairs = true), "reviewer-1" to FakeScripts.reviewer(office, markers, fixFirst = true),
            "teamlead-1" to FakeScripts.teamlead(office, markers, exitsWhenTold = true), "retro-1" to FakeScripts.scheduled(office, markers, "retro-1"))).use { s ->
            s.start()
            // The stage merged after its fix round; its TeamLead holds the exit until told.
            s.until("the toy's stage merged", seconds = 600) { s.fold().stage(CARRIED) == "merged" }
            // retro-1's first job, by Bora's word: started, then retired after the linger.
            s.kp("tell", "retro-1", "a first look", root = true).code shouldBe 0
            s.until("retro-1 ready") { s.fold().machine("seat", "retro-1")?.state == "ready" }
            s.retiredAfterTheLinger("retro-1")
            val first = s.sessions("retro-1").single()
            s.retroReports().shouldBeEmpty()

            // The exit: RET-1 wakes stage-retro for a seat the log holds retired.
            markers.resolve("teamlead-1").createDirectories().resolve(FakeScripts.EXIT_FIRST).writeText("")
            s.until("the toy's stage exited") { s.fold().stage(CARRIED) == "exited" }
            s.until("retro-1's retro-report from a new session") { s.retroReports().size == 1 }
            s.moves("retro-1") shouldContainInOrder listOf("SEAT-01", "SEAT-02", "SEAT-44", "SEAT-66", "SEAT-02")
            s.startedBy("retro-1") shouldBe listOf("robot:POOL-23", "robot:POOL-23")
            s.sessions("retro-1").let { sessions -> sessions.size shouldBe 2; sessions.last() shouldNotBe first }
            s.prompts("retro-1").count { "Wake RET-1: your mode stage-retro." in it } shouldBe 1
            s.wakeResult("retro") shouldBe "ok"
            s.lines().filterIsInstance<Op>().count { it.op == "seat.wake" && it.phase == "requested" && it.text("role") == "retro" } shouldBe 1
        }
    }

    // [Seats.refound: a wake kept on the log, failed interrupted by the start, kept again · pool.scheduled_owed at the start]
    "a kept wake outlives a restart of the daemon: stopped while reaper-1's start is held, started again, the wake is found on the log and given" {
        val hold = Holding(operations = { Holding.of(it, "seat.start", "reaper-1") })
        val office = FixtureOffice(standing = true, scheduled = LINGER, schedule = "00:00")
        Serviced(office, mapOf("reaper-1" to FakeScripts.scheduled(office, office.folder.resolve("markers").createDirectories(), "reaper-1")), hold = hold).use { s ->
            s.start()
            hold.awaitCome()
            hold.armed = false
            s.stop()
            hold.release()
            s.start()
            s.until("reaper-1's attack-plan after the restart") { s.plans().size == 1 }
            // One report of the clock that day, and the one wake: the restart found it on the log.
            s.lines().filterIsInstance<Fact>().count { it.fact == "clock.due" } shouldBe 1
            s.lines().filterIsInstance<Op>().count { it.op == "seat.wake" && it.phase == "requested" && it.text("role") == "reaper" } shouldBe 1
            s.said.any { "a wake of reaper by REAP-1 (scan)" in it && "waits for reaper-1 again" in it } shouldBe true
        }
    }

    // [SEAT-01's budget.slot_open · the session-report refused · pool.scheduled_owed at each watch · the start when a slot frees]
    "no slot open: the session-report is refused, the work waits, and the seat is started when a slot frees" {
        val office = FixtureOffice(standing = true, scheduled = LINGER)
        office.root.resolve("pool/budgets.yaml").let { budgets ->
            budgets.toFile().writeText(budgets.toFile().readText().replace(Regex("$FIXTURE_OFFICE: [0-9]+"), "$FIXTURE_OFFICE: 3"))
        }
        Serviced(office, mapOf("reaper-1" to FakeScripts.scheduled(office, office.folder.resolve("markers").createDirectories(), "reaper-1"))).use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("a session-report for reaper-1 refused") { s.refused("session-report", "reaper-1").isNotEmpty() }
            s.plans().shouldBeEmpty()
            // T8: kp status says what waits for it and why it is not started.
            s.kp("status").text.lines().single { it.startsWith("scheduled seat reaper-1 ") }.let { line ->
                line shouldContain "not live"
                line shouldContain "tell "
                line shouldContain "not started: no slot open — budget.slot_open(dimension=office) is false"
                // S4.33 T7: the robot's values as its file writes them, beside the seat's own count — its reports were refused.
                line shouldContain "; POOL-23's session-reports for it in 24h: 0 of scheduled_starts 12"
            }
            s.clock.pass(Duration.ofSeconds(31))
            s.until("refused again at the next watch") { s.refused("session-report", "reaper-1").size >= 2 }
            s.refused("session-report", "reaper-1").distinct() shouldBe listOf("""SEAT-01 {"fact":"budget.slot_open","dimension":"office"}""")
            s.byTheTeamLead("""{"kind": "session-request", "subject": "remove principal-1", "args": {"action": "remove", "seat": "principal-1"}}""")
            s.until("principal-1 retired") { s.fold().machine("seat", "principal-1")?.state == "retired" }
            s.clock.pass(Duration.ofSeconds(31))
            s.until("reaper-1's attack-plan once a slot freed") { s.plans().size == 1 }
        }
    }

    // review-076 B2: [REAP-1's wake given · the session dies in its turn · Seats.died keeps the wake again · SEAT-06 · POOL-24 · SEAT-46 · POOL-23 · SEAT-66 · the wake given again]
    // Taken out on Bora's standing word (D-312; KP S6.7 T9): it fails by chance in CI — run 53162240085 on 57f1c7e saw three sessions
    // of reaper-1 where two are asserted (#214 saw the same), while the same main code passed on 449355f (run 53193203546) and alone
    // on a seat. Collite/keporkak#182 names it and what puts it back; the office's nightly runs it apart (specs.taken_out, D-384).
    "a scheduled seat that dies in a robot's wake is gone, retired and started fresh, and the same wake is given to its new session; its attack-plan is sent once".config(enabled = false, timeout = 15.minutes) {
        val office = FixtureOffice(standing = true, scheduled = LINGER, schedule = "00:00")
        val markers = office.folder.resolve("markers").createDirectories()
        val hangs = office.folder.resolve("reaper-1-hangs")
        Serviced(office, mapOf("reaper-1" to FakeScripts.scheduled(office, markers, "reaper-1", hangsOnce = hangs),
            "teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false))).use { s ->
            s.start()
            s.until("reaper-1 in the turn of REAP-1's wake") { hangs.exists() }
            s.plans().shouldBeEmpty()
            val first = s.sessions("reaper-1").single()
            s.agents.die("reaper-1") shouldBe true
            s.until("reaper-1's attack-plan, from a fresh session") { s.plans().isNotEmpty() }
            s.moves("reaper-1") shouldContainInOrder listOf("SEAT-01", "SEAT-02", "SEAT-06", "SEAT-46", "SEAT-66", "SEAT-02")
            s.sessions("reaper-1").let { sessions -> sessions.size shouldBe 2; sessions.last() shouldNotBe first }
            // S6.2 T2 (#214, CI 50919805036 saw three): one wake per start the log holds, counted under each start — not a number
            // that holds only in one order of the wake's callers ([AKeptWakeIsGivenOnceSpec] drives those orders).
            withClue("the prompts of reaper-1, by start: ${s.promptsByStart("reaper-1")}") {
                s.promptsByStart("reaper-1").map { prompts -> prompts.count { "Wake REAP-1: your mode scan." in it } } shouldBe s.sessions("reaper-1").map { 1 }
            }
            s.lines().filterIsInstance<Op>().count { it.op == "seat.wake" && it.phase == "requested" && it.text("role") == "reaper" } shouldBe 1
            s.until("reaper-1 idle after the wake given again") { s.running?.seated?.seats?.idle("reaper-1") == true }
            s.plans().size shouldBe 1
        }
    }

    // [seat.process_gone · POOL-1 · SEAT-06 with no re-seat · seat.job_done on gone · POOL-24 · SEAT-46]
    "a scheduled seat that dies is gone, not re-seated, and retired; no work waits, and it is not started again until work does" {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            s.until("reaper-1 idle") { s.running?.seated?.seats?.idle("reaper-1") == true }
            s.agents.die("reaper-1") shouldBe true
            s.until("reaper-1 retired after it died") { s.fold().machine("seat", "reaper-1")?.state == "retired" }
            s.moves("reaper-1").takeLast(2) shouldBe listOf("SEAT-06", "SEAT-46")
            s.messages().none { it.kind == "re-seated" && it.arg("seat") == "reaper-1" } shouldBe true
            s.clock.pass(Duration.ofSeconds(31))
            s.sessions("reaper-1").size shouldBe 1
        }
    }
})

private const val LINGER = "2m"

/** The fixture office with dsk's standing and scheduled seats, the Reaper's script given; [schedule] the scan's time. */
private fun scheduled(schedule: String? = null): Serviced {
    val office = FixtureOffice(standing = true, scheduled = LINGER, schedule = schedule)
    val markers = office.folder.resolve("markers").createDirectories()
    return Serviced(office, mapOf("reaper-1" to FakeScripts.scheduled(office, markers, "reaper-1"), "deputy-1" to FakeScripts.scheduled(office, markers, "deputy-1"),
        "teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)))
}

/** Waits until the office's three standing seats are ready. */
private fun Serviced.standingReady() = until("the three standing seats ready", seconds = 600) {
    STANDING.all { (seat, _) -> fold().machine("seat", seat)?.state == "ready" }
}

/**
 * [seat], its job done, passes the linger by the case's clock: the next watch reports its job done, and the robot retires it.
 *
 * S6.2 T3 (#214, CI 50919805036): it waits first for all that `seat.job_done` reads but the time — the log holds the seat
 * `ready` and no job of it open, and the seats hold it in no turn with no robot's wake kept for it. Waiting for "idle" alone, it
 * could move the clock in the moment between the seat's `ready` and its first prompt (seq 277 and 279 of that run): the turn's
 * end then set the seat's quiet to the moved clock, the linger of [LINGER] was still to pass in real time, and the wait of 120 s
 * ended first. Then it waits for the `retire` POOL-24 sends for [seat] — the log read first, so one already written counts —
 * at most [RETIRE_SECONDS], the limit it names when it fails.
 */
private fun Serviced.retiredAfterTheLinger(seat: String) {
    val before = messages().count { it.kind == "retire" && it.arg("seat") == seat }
    until("$seat quiet: ready on the log, no job of it open, in no turn and no wake kept for it") {
        val log = fold()
        log.machine("seat", seat)?.state == "ready" && log.openJobs(seat).isEmpty() &&
            running?.seated?.seats?.now(seat)?.let { !it.busy && it.kept == 0 } == true
    }
    clock.pass(Duration.ofMinutes(3))
    until("POOL-24's retire of $seat after the linger, within RETIRE_SECONDS", seconds = RETIRE_SECONDS) {
        messages().count { it.kind == "retire" && it.arg("seat") == seat } > before
    }
    until("$seat retired after the linger") { fold().machine("seat", seat)?.state == "retired" }
    lines().filterIsInstance<Fact>().any { it.fact == "seat.job_done" && it.text("seat") == seat } shouldBe true
    messages().last { it.kind == "retire" && it.arg("seat") == seat }.by shouldBe "robot:POOL-24"
}

/** How long [retiredAfterTheLinger] waits for the retire once the clock has passed the linger (S6.2 T3): the watch's reading, the judgement and its record. */
private const val RETIRE_SECONDS = 180L

/** The Reaper's attack-plans on the log. */
private fun Serviced.plans(): List<Message> = messages().filter { it.kind == "attack-plan" && it.by == "seat:reaper-1" }

/** The Retro's retro-reports on the log. */
private fun Serviced.retroReports(): List<Message> = messages().filter { it.kind == "retro-report" && it.by == "seat:retro-1" }

/** Who sent each `session-report` that names [seat]. */
private fun Serviced.startedBy(seat: String): List<String> = messages().filter { it.kind == "session-report" && it.arg("seat") == seat }.map { it.by }

/** The rules that moved [seat], in order. */
private fun Serviced.moves(seat: String): List<String> = lines().filterIsInstance<Transition>().filter { it.machine == "seat" && it.subject == seat }.mapNotNull { it.rule }

/** The session of each start of [seat] that ended `ok`. */
private fun Serviced.sessions(seat: String): List<String> = lines().filterIsInstance<Op>()
    .filter { it.op == "seat.start" && it.phase == "ok" && (it.result?.get("seat") as? JsonPrimitive)?.contentOrNull == seat }
    .mapNotNull { (it.result?.get("session") as? JsonPrimitive)?.contentOrNull }

/** How the last robot's wake of [role] ended — its result's phase, the result naming the role. */
private fun Serviced.wakeResult(role: String): String? = lines().filterIsInstance<Op>()
    .lastOrNull { it.op == "seat.wake" && it.phase != "requested" && (it.result?.get("role") as? JsonPrimitive)?.contentOrNull == role }?.phase

/** How many messages of [kind] naming [seat] were refused. */
/** Each refusal of a message of [kind] naming [seat], as `<rule> <what failed>`: its caller asserts both. */
private fun Serviced.refused(kind: String, seat: String): List<String> {
    val ids = messages().filter { it.kind == kind && it.arg("seat") == seat }.map { it.id.value }.toSet()
    return lines().filterIsInstance<kp.model.Refused>().filter { it.id in ids }.map { "${it.rule} ${it.json["failed"]}" }
}

/** The prompts [seat]'s fake agent was given, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { it.text("event") == "session/prompt" }.mapNotNull { it.text("text") }

/** The prompts [seat]'s fake agents were given, under each start of a fake process, in order. */
private fun Serviced.promptsByStart(seat: String): List<List<String>> = agents.received(seat).fold(emptyList()) { starts, event ->
    when (event.text("event")) {
        "start" -> starts + listOf(emptyList())
        "session/prompt" -> starts.dropLast(1) + listOf(starts.last() + event.text("text").orEmpty())
        else -> starts
    }
}

/** The mail [seat]'s fake agent was prompted with, in order, by kind. */
private fun Serviced.wokenBy(seat: String): List<String> {
    val byId = messages().associateBy { it.id.value }
    return prompts(seat).flatMap { prompt -> Regex("Mail (m-[a-z0-9]+-[0-9]+): ").findAll(prompt).mapNotNull { byId[it.groupValues[1]]?.kind }.toList() }
}

/** [json] sent by the TeamLead's seat, as its `send` sends it: the message's id. */
private fun Serviced.byTheTeamLead(json: String): String {
    val before = messages().size
    running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(json) as JsonObject)
    return messages().drop(before).first { it.by == "seat:teamlead-1" }.id.value
}

private fun Fact.text(key: String): String? = (params?.get(key) as? JsonPrimitive)?.contentOrNull

private fun Op.text(key: String): String? = (with?.get(key) as? JsonPrimitive)?.contentOrNull

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
