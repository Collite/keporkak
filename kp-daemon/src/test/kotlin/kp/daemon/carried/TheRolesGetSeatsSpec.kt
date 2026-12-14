package kp.daemon.carried

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain as shouldHave
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kp.daemon.TestOffice
import kp.daemon.checkRules
import kp.daemon.daemonLoad
import kp.daemon.rewrite
import kp.mailroom.Sender
import kp.model.Delivered
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import kp.model.Refused
import kp.model.Transition
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.0 T1 — the roles get seats (D-139, D-140; contracts.md §9 "Standing seats", §4.4 `pool.standing` and
 * `pool.standing_missing`, §12 "For S4.0", Amendment 56). Bora reads these. The seams: S3.5's fixture office started as the
 * service starts ([Serviced]) — the real mailroom, seat API, driver, facts and operations, the fixture's remotes and local
 * GitHub, S2.1's fake agent as every seat: the standing seats', following [FakeScripts.standing], and the stage's; the two
 * validators, `scripts/check-rules.py --pool` and the daemon's load, on pool files a spec writes. A log as dsk's is made by
 * S3.5's rehearsal on the same office ([Carried]), as dsk's was. Each case names, above it, what it reaches.
 *
 * T4, after the stop (D-143, Amendment 58): a standing seat that dies is re-seated by its own arrow, `pool.standing_missing`
 * reads a failed start and not a retired seat, the TeamLead acts on the mailroom's nudges, and the variant with a triaged
 * Found line waits for S4.8.
 */
class TheRolesGetSeatsSpec : StringSpec({
    // [Service.start → the standing seats reported · POOL-17 · SEAT-01, SEAT-15, SEAT-02 · Seats.start/layout · GitHubIdentity.minted · Levels.line]
    "with standing in the pool, a start reports each standing seat the log holds neither live nor being started, once; POOL-17 provisions each, and it is ready with no stage — in the project checkout, with its role's token, on its persona's line or role_models'" {
        quiet().use { s ->
            s.start()
            s.standingReady()
            // Reported once each, with its seat and its role, about no stage: the pool's word against the log.
            s.missing() shouldBe listOf("pool-1 pool", "teamlead-1 teamlead", "principal-1 principal")
            s.lines().filterIsInstance<Fact>().filter { it.fact == MISSING }.map { it.stage } shouldBe listOf(null, null, null)
            // Each answered by the Pool Manager's robot with a session-report that answers no request, about no stage; each
            // delivered, and the seat machine starts the seat as it starts any: SEAT-01, SEAT-15, SEAT-02.
            val reports = s.messages().filter { it.kind == "session-report" }
            reports.map { "${it.by} ${it.arg("seat")} ${it.arg("role")} re=${it.re?.value} stage=${it.stage?.value}" } shouldBe
                STANDING.map { (seat, role) -> "robot:POOL-17 $seat $role re=null stage=null" }
            reports.all { report -> s.lines().any { it is Delivered && it.id == report.id.value } } shouldBe true
            STANDING.forEach { (seat, _) ->
                s.lines().filterIsInstance<Transition>().filter { it.machine == "seat" && it.subject == seat }.mapNotNull { it.rule } shouldContainInOrder listOf("SEAT-01", "SEAT-15", "SEAT-02")
            }
            // No stage; the line its persona gives it — the Principal's, role_models' (D-140).
            STANDING.associate { (seat, _) -> seat to s.binding(seat)?.let { "${it.role} stage=${it.stage} ${it.model} ${it.effort}" } } shouldBe mapOf(
                "pool-1" to "pool stage=null claude-haiku-5-5 low",
                "teamlead-1" to "teamlead stage=null claude-opus-5-5 medium",
                "principal-1" to "principal stage=null claude-opus-5-5 xhigh",
            )
            // It works in the office's project checkout.
            STANDING.forEach { (seat, _) -> s.agents.received(seat).first { it.text("event") == "start" }.text("cwd") shouldBe s.office.project.toString() }
            // Its role's token, for every repository the office names: the TeamLead's and the Principal's as kp-reviewer; the
            // Pool Manager's role has no App, and nothing is minted for it.
            STANDING.associate { (seat, _) -> seat to s.minted(seat) } shouldBe mapOf(
                "pool-1" to "none",
                "teamlead-1" to "kp-reviewer for Collite/keporkak, Collite/kp-toy",
                "principal-1" to "kp-reviewer for Collite/keporkak, Collite/kp-toy",
            )
            // SEAT-02 tells the TeamLead a seat it asked for is ready (Amendment 58) — not a standing seat's own start.
            s.nudges().shouldBeEmpty()
        }
    }

    // [Service.start again · Seats.start's gone seats · POOL-1, SEAT-06's re-seat, POOL-14, SEAT-07 · the standing seats reported at a start and at a reload]
    "started again, the three standing seats are re-seated and none is provisioned twice; a retired one is not reported, at a start or when the pool is read again" {
        quiet().use { s ->
            s.start()
            s.standingReady()
            s.stop()
            s.start()
            // The live ones died with the daemon: each is reported gone and re-seated by its own arrow — none reported missing,
            // none provisioned again (Amendment 58).
            s.until("the three standing seats re-seated") { STANDING.all { (seat, _) -> s.messages().any { it.kind == "re-seated" && it.arg("seat") == seat } } }
            s.standingReady()
            s.missing() shouldBe listOf("pool-1 pool", "teamlead-1 teamlead", "principal-1 principal")
            s.messages().count { it.kind == "session-report" } shouldBe 3
            STANDING.forEach { (seat, _) ->
                s.lines().filterIsInstance<Transition>().filter { it.machine == "seat" && it.subject == seat }.mapNotNull { it.rule }.takeLast(2) shouldBe listOf("SEAT-06", "SEAT-07")
            }

            // The Principal's seat retired — the TeamLead asked the Pool Manager to remove it — then the pool read again: no
            // arrow leaves `retired`, and a retired standing seat is not reported (Amendment 58).
            s.byTheTeamLead("""{"kind": "session-request", "subject": "remove principal-1", "args": {"action": "remove", "seat": "principal-1"}}""")
            s.until("principal-1 retired") { s.fold().machine("seat", "principal-1")?.state == "retired" }
            s.office.root.resolve("pool/budgets.yaml").let { it.writeText(it.readText() + "# read again\n") }
            s.until("the pool read again", seconds = 60) { s.running!!.office.rules.texts["pool/budgets.yaml"]?.endsWith("# read again\n") == true }
            Thread.sleep(2000) // what the reload reported is judged
            s.stop()
            s.start()
            s.until("the two live standing seats re-seated again") { s.messages().count { it.kind == "re-seated" } >= 5 }
            s.missing().size shouldBe 3
            s.messages().count { it.kind == "session-report" } shouldBe 3
            s.fold().machine("seat", "principal-1")?.state shouldBe "retired"
        }
    }

    // [PoolFacts' pool.standing_missing on the service's office · a start held or failed by the spec's hand · the report at a reload]
    "pool.standing_missing is true with no record of the seat and for one provisioned with no start in flight — a start that failed is asked again — and false for one live, gone or retired" {
        val hand = StandingHand()
        quiet(hold = hand.holding).use { s ->
            s.start()
            s.until("pool-1 and teamlead-1 ready, principal-1's first start failed") {
                s.fold().let { log -> listOf("pool-1", "teamlead-1").all { log.machine("seat", it)?.state == "ready" } } &&
                    s.lines().filterIsInstance<Op>().any { it.op == "seat.start" && it.phase == "failed" }
            }
            s.evidence().map { it.substringAfter("; ") } shouldBe listOf("the log holds no record of it", "the log holds no record of it", "the log holds no record of it")
            s.standingMissing("principal-1", "principal") shouldBe true
            s.standingMissing("teamlead-1", "teamlead") shouldBe false
            s.standingMissing("qa-1", "qa") shouldBe false

            // The pool read again: the failed start is asked again — and held on its way, it is in flight, not missing.
            hand.holdTheSecondStart = true
            s.office.root.resolve("pool/budgets.yaml").let { it.writeText(it.readText() + "# read again\n") }
            s.until("principal-1 reported again", seconds = 60) { s.missing().size == 4 }
            s.missing().last() shouldBe "principal-1 principal"
            s.evidence().last() shouldContain "the log holds it provisioned, no start of it in flight"
            hand.awaitSecondStart()
            s.standingMissing("principal-1", "principal") shouldBe false
            hand.releaseSecondStart()
            s.until("principal-1 ready") { s.fold().machine("seat", "principal-1")?.state == "ready" }
            s.standingMissing("principal-1", "principal") shouldBe false

            // Gone, its re-seat held on its way: not missing — a death is a re-seat.
            hand.holdTheReseat = true
            s.agents.die("teamlead-1") shouldBe true
            s.until("teamlead-1 gone") { s.fold().machine("seat", "teamlead-1")?.state == "gone" }
            s.standingMissing("teamlead-1", "teamlead") shouldBe false
            hand.releaseTheReseat()
            s.until("teamlead-1 ready again") { s.fold().machine("seat", "teamlead-1")?.state == "ready" }

            // Retired: not missing.
            s.byTheTeamLead("""{"kind": "session-request", "subject": "remove pool-1", "args": {"action": "remove", "seat": "pool-1"}}""")
            s.until("pool-1 retired") { s.fold().machine("seat", "pool-1")?.state == "retired" }
            s.standingMissing("pool-1", "pool") shouldBe false
        }
    }

    // [check-rules.py check_offices · the daemon's load, ReadPool.readOffices · a copy of the checkout's pool]
    "both validators refuse a standing that is no list, an entry with another key, a role no persona declares and a seat named twice, naming the office and the key" {
        bothSay(standing("[{seat: pool-1, role: pool}, {seat: teamlead-1, role: teamlead}, {seat: principal-1, role: principal}]")).shouldBeEmpty()
        bothSay(standing("{seat: pool-1, role: pool}")) shouldBe twice("pool/offices.yaml: dsk: standing must be a list of {seat, role}")
        bothSay(standing("[{seat: pool-1, role: pool, level: junior}]")) shouldBe twice("pool/offices.yaml: dsk: standing entry 1 must be {seat, role}")
        bothSay(standing("[{seat: pool-1}]")) shouldBe twice("pool/offices.yaml: dsk: standing entry 1 must be {seat, role}")
        bothSay(standing("[{seat: qa-9, role: tester}]")) shouldBe twice("pool/offices.yaml: dsk: standing seat 'qa-9' names role 'tester', which no persona declares")
        bothSay(standing("[{seat: pool-1, role: pool}, {seat: pool-1, role: teamlead}]")) shouldBe twice("pool/offices.yaml: dsk: standing names seat 'pool-1' twice")
    }

    // [the fake TeamLead, Principal and Pool Manager's seat behind the real mailroom, facts and operations; the fake coder and reviewer]
    "the toy's stage goes from planned to exited with fake standing seats and no line sent by a script".config(timeout = 10.minutes) {
        Serviced().use { s ->
            s.start()
            s.carriedToExited()
            s.byScriptOrHand().shouldBeEmpty()
            // The roles' messages are their seats' and their robots': none is the walk's. S4.16: the pool's robot compacts the
            // TeamLead's and the Principal's seats at the exit (POOL-20, POOL-21).
            s.messages().filter { it.stage?.value == CARRIED && it.from.value in setOf("teamlead-1", "pool-1", "principal-1", "pool") }.map { it.by }.distinct().sorted() shouldBe
                listOf("robot:POOL-20", "robot:POOL-21", "robot:POOL-8", "seat:pool-1", "seat:teamlead-1")
            s.sent("teamlead-1") shouldContainInOrder listOf("assignment-proposal", "session-request", "session-request", "assign", "review-bind", "merge", "stage-exit",
                "session-request", "session-request")
            s.sent("pool-1") shouldBe listOf("session-report", "session-report")
            // The TeamLead is told what an operation ended (Amendment 58), and each nudge woke it: two seats ready, merged, exited.
            s.nudges() shouldBe listOf("SEAT-02", "SEAT-02", "T-36", "T-45")
            s.wokenBy("teamlead-1").filter { it.startsWith("nudge") } shouldBe listOf("nudge SEAT-02", "nudge SEAT-02", "nudge T-36", "nudge T-45")
            // And it acts on each nudge, never before: assign after the coder's seat is ready, review-bind after the reviewer's,
            // stage-exit after the merge, the requests to remove after the exit.
            s.after("assign", "SEAT-02") shouldBe true
            s.after("review-bind", "SEAT-02", 2) shouldBe true
            s.after("stage-exit", "T-36") shouldBe true
            s.after("session-request", "T-45", last = true) shouldBe true
        }
    }

    // [the fixture's GitHub refuses the first merge · git.merge failed · T-37's nudge · the TeamLead's second merge]
    "so it does with a merge that fails once: the TeamLead, told by T-37's nudge, sends merge once more".config(timeout = 10.minutes) {
        Serviced().use { s ->
            s.office.github.mergesToRefuse = 1
            s.start()
            s.carriedToExited()
            s.byScriptOrHand().shouldBeEmpty()
            s.lines().filterIsInstance<Op>().filter { it.op == "git.merge" && it.phase != "requested" }.map { it.phase } shouldBe listOf("failed", "ok")
            s.nudges() shouldContainInOrder listOf("T-37", "T-36")
            s.sent("teamlead-1").count { it == "merge" } shouldBe 2
            s.after("merge", "T-37", last = true) shouldBe true
        }
    }

    // [a fake TeamLead that does not wait for SEAT-02's nudge · the coder's seat.start held on its way · SEAT-03]
    "a fake TeamLead that sends assign on the session-report alone is refused: the coder's seat is being started, not ready" {
        val office = FixtureOffice(standing = true)
        val hand = Holding(operations = { Holding.of(it, "seat.start", "coder-1") })
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.folder.resolve("markers").createDirectories(), waits = false)), hold = hand).use { s ->
            s.start()
            hand.awaitCome()
            s.until("the TeamLead's assign judged") { s.refusalOf("assign") != null }
            // No arrow from provisioned: the kind's own rule refuses it, naming the seat's arrow it needs.
            s.refusalOf("assign") shouldBe "assign: seat ready→busy"
            s.fold().machine("seat", "coder-1")?.state shouldBe "provisioned"
            hand.release()
        }
    }

    // [the fake coder sends review-request without what it attests, then with it; T-17's attest; the TeamLead binds the second]
    "so it does with a review-request refused once for what it attests and sent again".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), refusedOnce = true))).use { s ->
            s.start()
            s.carriedToExited()
            s.byScriptOrHand().shouldBeEmpty()
            val requests = s.messages().filter { it.kind == "review-request" }.map { it.id.value }
            requests.size shouldBe 2
            s.refusalOf("review-request") shouldBe "review-request: PR ready · CI green on head · every task done <sha> · DONE lines ticked · Found lines carried " +
                """(fan-out found-batch) — failed {"attest":"done_lines_hold"}"""
            s.lines().any { it is Delivered && it.id == requests[1] } shouldBe true
            s.messages().single { it.kind == "review-bind" }.re?.value shouldBe requests[1]
        }
    }

    // [the fake reviewer's FIX FIRST, the fake coder's repair-done, the re-verdict PASS; T-21, T-23 and the merge on the new head]
    "so it does with a verdict that asks a fix and a re-verdict that passes".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, repairs = true), "reviewer-1" to FakeScripts.reviewer(office, markers, fixFirst = true))).use { s ->
            s.start()
            s.carriedToExited()
            s.byScriptOrHand().shouldBeEmpty()
            s.messages().filter { it.stage?.value == CARRIED && it.kind in setOf("verdict", "repair-done", "re-verdict") }.map { "${it.kind} ${it.arg("verdict") ?: ""}".trim() } shouldBe
                listOf("verdict FIX FIRST", "repair-done ${s.messages().single { it.kind == "verdict" }.id.value}", "re-verdict PASS")
            s.stageWent() shouldContainInOrder listOf("in_review", "fix_round", "re_review", "passed", "merged", "exited")
        }
    }

    // [Seats' report of a process gone · POOL-1, POOL-14 · seat-gone and re-seated of a seat with no stage]
    "a standing seat's process ends and it is re-seated with its session, its copy of seat-gone unread, no stage paused and no death counted" {
        quiet().use { s ->
            s.start()
            s.standingReady()
            // S4.13 (Amendment 70): its process ends between turns — a turn a wake at the start began has ended first. S4.25 T8: and
            // with nothing on its way to it — idle alone holds between two wakes, and a re-seat then rightly prompts (the case below).
            s.until("teamlead-1 quiet") { s.quietNow("teamlead-1") }
            val session = s.running!!.seated.seats.session("teamlead-1")
            s.agents.die("teamlead-1") shouldBe true
            s.until("teamlead-1 re-seated") { s.messages().any { it.kind == "re-seated" && it.arg("seat") == "teamlead-1" } && s.fold().machine("seat", "teamlead-1")?.state == "ready" }
            val gone = s.messages().single { it.kind == "seat-gone" }
            gone.stage shouldBe null
            // SEAT-06 asked for the re-seat (Amendment 58). S4.13 (Amendment 70): the seat-gone is the board's, the TeamLead's copy
            // quiet — it ended in no turn and holds no mail to wake it, so its re-seat sends no prompt, and the copy waits unread.
            s.lines().filterIsInstance<Op>().single { it.op == "seat.reseat" && it.phase == "requested" }.cause shouldBe gone.id.value
            s.agents.received("teamlead-1").filter { it.text("event") == "session/prompt" }.mapNotNull { it.text("text") }
                .filter { FakeScripts.RE_SEATED in it }.shouldBeEmpty()
            s.running!!.office.unread("teamlead-1").map { it.id.value } shouldHave gone.id.value
            s.fold().counters.values.flatMap { it.keys }.filter { it == "seat_gone_events" }.shouldBeEmpty()
            s.lines().filterIsInstance<Op>().single { it.op == "seat.reseat" && it.phase == "ok" }.result?.get("session")?.jsonPrimitive?.content shouldBe session
            s.lines().filterIsInstance<Transition>().filter { it.machine == "stage" && it.to == "paused" }.shouldBeEmpty()
        }
    }

    // [S4.25 T8: Seats.reseat prompts a seat that holds mail to wake it (Amendment 70) · the spec's wait: idle is not quiet]
    // What let the re-seat above prompt the TeamLead under load (S4.22's stop, line 5; S4.23's Found line 3): the spec waited for
    // the seat idle, which it is between two wakes — a wake taken by the mailroom and not yet prompted — and ended its process
    // there. Forced here: the TeamLead's first wake held while its process ends. The daemon is right; the spec waits for quiet.
    "a standing seat idle between two wakes — a wake of it held on its way — is prompted by its re-seat with its mail: idle is not quiet" {
        val holding = java.util.concurrent.CountDownLatch(1)
        val released = java.util.concurrent.CountDownLatch(1)
        val first = java.util.concurrent.atomic.AtomicBoolean()
        val hold = object : kp.daemon.seats.Seated.Hold {
            override fun wake(seat: String, message: Message): String? {
                if (seat != "teamlead-1" || !first.compareAndSet(false, true)) return null
                holding.countDown()
                released.await(5, java.util.concurrent.TimeUnit.MINUTES)
                return "held by the spec while the TeamLead's process ended"
            }
        }
        quiet(hold).use { s ->
            try {
                s.start()
                s.standingReady()
                holding.await(2, java.util.concurrent.TimeUnit.MINUTES) shouldBe true
                s.until("teamlead-1 idle") { s.running!!.seated.seats.idle("teamlead-1") }
                // What the spec waited for before: idle — and mail waits to wake it, its wake on its way.
                s.running!!.office.waking("teamlead-1") shouldBe true
                s.quietNow("teamlead-1") shouldBe false
                s.agents.die("teamlead-1") shouldBe true
                // The held wake ends failed — its mail unread. S4.27 T4: the re-seat no longer waits behind it on the seat's lane — a
                // re-seat has a lane of its own (AReseatIsPromptedOnceJudgedSpec); it replays the mail either way.
                released.countDown()
                s.until("teamlead-1 re-seated") { s.messages().any { it.kind == "re-seated" && it.arg("seat") == "teamlead-1" } && s.fold().machine("seat", "teamlead-1")?.state == "ready" }
                s.until("teamlead-1's re-seat prompted it") {
                    s.agents.received("teamlead-1").filter { it.text("event") == "session/prompt" }.mapNotNull { it.text("text") }.any { FakeScripts.RE_SEATED in it }
                }
            } finally {
                released.countDown()
            }
        }
    }

    // [a log as dsk's: S3.5's rehearsal twice, under master's rules before S4.8 · Service.start → both seats reported gone at the cap, each ended with the daemon]
    // S4.8 (Amendment 57): a death the daemon's own stop caused is re-seated and not counted — where S4.0 paused the stage and asked Bora twice.
    "a start on a log that holds the stage building, both seats live, three deaths counted — as dsk's — re-seats both, asks Bora nothing, and goes on to exited".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        // As dsk's was made, under the rules of its day: the walk to the coder's re-seat (one death), its coder sending nothing
        // more — then going on, both seats reported gone at the start (two more) and re-seated, to the coder's review-request,
        // refused for what it attests. Each play closes its rehearsal; the office — its remotes and its GitHub — stays open for
        // the service below, which starts under the rules as they are.
        office.rulesEdited(::beforeS4_8)
        Carried(office, coder = FakeScripts.coder(office, markers, step = null)).play(cutAfter = 17) shouldBe null
        // S4.13 (Amendment 70): a re-seat prompts only a seat whose process ended in a turn, or with mail to wake it. dsk's
        // coder ended in its turn; its play here ends with its turn ended — the mark the daemon keeps of a turn in flight
        // (`seats/_turns/<seat>`) stands for it, so the next start's re-seat prompts it as dsk's did.
        office.seats.resolve("_turns").createDirectories().resolve("coder-1").writeText("")
        Carried(office, coder = FakeScripts.coder(office, markers, attests = false)).let { carried ->
            carried.play() shouldBe false
            carried.stopped() shouldContain "refused"
        }
        office.rulesAsTheyAre()
        // So does the coder's turn, refused, end: dsk's coder ended in it, and the service's re-seat below prompts it to send again.
        office.seats.resolve("_turns").createDirectories().resolve("coder-1").writeText("")
        val log = kp.engine.fold(kp.daemon.OnTheOffice.lines(office.project, FIXTURE_OFFICE))
        withClue("the log as dsk's") {
            "${log.stage(CARRIED)}; coder-1 ${log.machine("seat", "coder-1")?.state}, reviewer-1 ${log.machine("seat", "reviewer-1")?.state}; deaths ${log.counter(CARRIED, "seat_gone_events")}" shouldBe
                "building; coder-1 ready, reviewer-1 ready; deaths 3"
        }
        // The TeamLead finds the stage building: it proposes nothing, and binds the reviewer's seat it did not ask for.
        val before = log.seq
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false))).use { s ->
            s.start()
            s.carriedToExited()
            // Both seats ended with the daemon before: each re-seated, no death counted, nothing asked of Bora.
            s.messages().filter { it.seq.toLong() > before && it.kind == "re-seated" }.mapNotNull { it.arg("seat") }.take(2).sorted() shouldBe listOf("coder-1", "reviewer-1")
            s.fold().counter(CARRIED, "seat_gone_events") shouldBe 3
            s.messages().filter { it.seq.toLong() > before && it.kind == "ruling-request" }.shouldBeEmpty()
            // The log as dsk's holds the walk's lines; the service, started on it, sent none.
            s.messages().filter { it.seq.toLong() > before }.filter { it.by.startsWith("script:") || it.by.startsWith("hand:") }.shouldBeEmpty()
        }
    }
})

/**
 * The fixture office started as the service starts, its TeamLead proposing nothing: the standing seats alone, with no stage
 * carried beside them — what the cases about the standing seats watch.
 */
private fun quiet(hold: kp.daemon.seats.Seated.Hold? = null): Serviced {
    val office = FixtureOffice(standing = true)
    return Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.folder.resolve("markers").createDirectories(), proposes = false)), hold = hold)
}

/** The fact the daemon reports of a standing seat the log does not hold live (contracts.md §4.4, Amendment 56). */
private const val MISSING = "pool.standing_missing"

/**
 * S4.25 T8: [seat] quiet — idle, no unread mail that wakes it, and no wake of a seat in flight: not between two turns, where a
 * seat is idle while a wake of it is on its way.
 */
private fun Serviced.quietNow(seat: String): Boolean =
    running!!.seated.seats.idle(seat) && !running!!.office.waking(seat) && fold().operations.none { it.op == "seat.wake" }

/**
 * Waits until the office's three standing seats are ready. S4.27 T7: the wait is given to what it waits for — the starts and
 * re-seats of the standing seats, each bounded by the daemon's own wait on its agent. While one of them is in flight the spec
 * waits as the daemon does; the 120 s it waited in all before count only while none is — a start that never came, or a seat
 * left not ready after its operation ended. Under a whole check's load three agents' starts took longer than 120 s together.
 */
private fun Serviced.standingReady() {
    var idleSince = System.nanoTime()
    until("the three standing seats ready", seconds = STANDING_WAIT_SECONDS) {
        val log = fold()
        val ready = STANDING.all { (seat, _) -> log.machine("seat", seat)?.state == "ready" }
        val seating = log.operations.any { it.op in SEATING && (it.with.fields["seat"] as? kp.engine.Datum.Text)?.value in STANDING.map { (seat, _) -> seat } }
        if (seating) idleSince = System.nanoTime()
        check(ready || System.nanoTime() - idleSince < IDLE_WAIT_NANOS) {
            "the three standing seats ready did not happen: none of their starts or re-seats was in flight for 120 s — the log's seats: " +
                STANDING.joinToString { (seat, _) -> "$seat ${log.machine("seat", seat)?.state}" }
        }
        ready
    }
}

/** The operations that seat a standing seat: what [standingReady] waits for. */
private val SEATING = setOf("seat.start", "seat.reseat")
/** How long [standingReady] waits with none of them in flight, as it waited in all before S4.27. */
private const val IDLE_WAIT_NANOS = 120_000_000_000L
/** The whole wait's bound: the case's own timeout ends it before, saying where it was. */
private const val STANDING_WAIT_SECONDS = 900L

/** Each report of [MISSING] on the log, as `<seat> <role>`. */
private fun Serviced.missing(): List<String> = lines().filterIsInstance<Fact>().filter { it.fact == MISSING }.map { fact ->
    "${fact.params?.get("seat")?.jsonPrimitive?.contentOrNull} ${fact.params?.get("role")?.jsonPrimitive?.contentOrNull}"
}

/** What `token.mint` minted for [seat] at its start: the App and its repositories, or `none` — its result, found by the request's cause. */
private fun Serviced.minted(seat: String): String? {
    val ops = lines().filterIsInstance<Op>().filter { it.op == "token.mint" }
    val cause = ops.lastOrNull { it.phase == "requested" && it.with?.get("seat")?.jsonPrimitive?.content == seat }?.cause ?: return null
    return ops.lastOrNull { it.phase == "ok" && it.cause == cause }?.result?.let { result ->
        val app = result["app"]?.jsonPrimitive?.content
        result["repositories"]?.jsonArray?.joinToString(", ") { it.jsonPrimitive.content }?.let { "$app for $it" } ?: app
    }
}

/** [json] sent by the TeamLead's seat, as its `send` sends it. */
private fun Serviced.byTheTeamLead(json: String) {
    running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(json) as JsonObject)
}

/**
 * Waits until the toy's stage is exited and its two working seats are retired. The Pool Manager's standing seat stays ready;
 * S4.17: the TeamLead's and the Principal's are each sent a `compact` about the stage once its push has ended it (POOL-20,
 * POOL-21 on the exit's own nudge; SEAT-23), so no arrow of the exit moves them: they stand ready — as the walk
 * a-standing-seat-is-compacted-at-a-stages-exit does.
 */
private fun Serviced.carriedToExited() {
    until("the toy's stage exited, its seats retired", seconds = 300) {
        val log = fold()
        log.stage(CARRIED) == "exited" && listOf("coder-1", "reviewer-1").all { log.machine("seat", it)?.state == "retired" }
    }
    STANDING.associate { (seat, _) -> seat to fold().machine("seat", seat)?.state } shouldBe
        mapOf("pool-1" to "ready", "teamlead-1" to "ready", "principal-1" to "ready")
    val (merge, by) = checkNotNull(office.github.merged()) { "the pull request was not merged: ${office.github.pulls()}" }
    by shouldBe "kp-merger[bot]"
    kp.ops.git(office.toyRemote.dir, "log", "-1", "--format=%H", "master") shouldBe merge
    office.projectRemote.show("toy/STATUS.md") shouldContain "S0.2 exited"
    office.projectRemote.show("REGISTER.md") shouldContain "S0.2"
    office.worktrees.resolve("toy-p0-s0.2").exists() shouldBe false
}

/** The office's messages sent by a script or recorded by hand: none, on the service (Amendment 56). */
private fun Serviced.byScriptOrHand(): List<String> = messages().filter { it.by.startsWith("script:") || it.by.startsWith("hand:") }.map { "${it.kind} ${it.by}" }

/** The mailroom's nudges to the TeamLead on the log, in order: each by the arrow it names (Amendment 58). */
private fun Serviced.nudges(): List<String> = messages().filter { it.kind == "nudge" && it.to.value in setOf("teamlead", "teamlead-1") }.mapNotNull { it.arg("rule") }

/** The mail [seat]'s fake agent was prompted with, in order: each by its kind and, for a nudge, the arrow it names. */
private fun Serviced.wokenBy(seat: String): List<String> {
    val byId = messages().associateBy { it.id.value }
    return agents.received(seat).filter { it.text("event") == "session/prompt" }.mapNotNull { it.text("text") }.flatMap { prompt ->
        Regex("Mail (m-[a-z0-9]+-[0-9]+): ").findAll(prompt).mapNotNull { byId[it.groupValues[1]] }.map { mail -> if (mail.kind == "nudge") "nudge ${mail.arg("rule")}" else mail.kind }.toList()
    }
}

/**
 * Whether the TeamLead's [kind] — its first, or with [last] its last — is sent after the [n]th nudge naming [rule]: what the
 * fake TeamLead waits for (Amendment 58).
 */
private fun Serviced.after(kind: String, rule: String, n: Int = 1, last: Boolean = false): Boolean {
    val sent = messages().filter { it.kind == kind && it.by == "seat:teamlead-1" }.let { if (last) it.lastOrNull() else it.firstOrNull() } ?: return false
    val nudge = messages().filter { it.kind == "nudge" && it.arg("rule") == rule }.getOrNull(n - 1) ?: return false
    return sent.seq.toLong() > nudge.seq.toLong()
}

/** `pool.standing_missing` of [seat] as [role], as the service's pool facts answer it now (Amendment 58). */
private fun Serviced.standingMissing(seat: String, role: String): Boolean? {
    val facts = kp.daemon.seats.PoolFacts(FIXTURE_OFFICE) {}.apply { reading(running!!.office, running!!.seated.seats) }
    val read = facts.observation(kp.engine.FactRef(MISSING, mapOf("seat" to kp.engine.Datum.Text(seat), "role" to kp.engine.Datum.Text(role))), null)?.second
    return ((read as? kp.facts.Observation.Value) ?: error("$MISSING($seat, $role) is unknown: $read")).value as? Boolean
}

/** The evidence of each report of [MISSING] on the log, in order. */
private fun Serviced.evidence(): List<String> = lines().filterIsInstance<Fact>().filter { it.fact == MISSING }.mapNotNull { it.evidence }

/**
 * The spec's hand on the standing seats' operations (S4.0 T4): principal-1's first `seat.start` fails, as an adapter that
 * would not start; with [holdTheSecondStart], its next is held on its lane until released; with [holdTheReseat], the next
 * `seat.reseat` of teamlead-1 is. Everything else begins at once.
 */
private class StandingHand {
    @Volatile var holdTheSecondStart = false
    @Volatile var holdTheReseat = false
    private val starts = java.util.concurrent.atomic.AtomicInteger()
    private val secondCame = java.util.concurrent.CountDownLatch(1)
    private val secondGo = java.util.concurrent.CountDownLatch(1)
    private val reseatGo = java.util.concurrent.CountDownLatch(1)

    val holding = object : kp.daemon.seats.Seated.Hold {
        override fun operation(request: kp.mailroom.OperationRequest): String? = when {
            Holding.of(request, "seat.start", "principal-1") -> when (starts.incrementAndGet()) {
                1 -> "the adapter did not start"
                2 -> null.also { if (holdTheSecondStart) { secondCame.countDown(); secondGo.await(5, java.util.concurrent.TimeUnit.MINUTES) } }
                else -> null
            }
            Holding.of(request, "seat.reseat", "teamlead-1") && holdTheReseat -> null.also { reseatGo.await(5, java.util.concurrent.TimeUnit.MINUTES) }
            else -> null
        }
    }

    fun awaitSecondStart() = check(secondCame.await(60, java.util.concurrent.TimeUnit.SECONDS)) { "principal-1's second start did not come" }
    fun releaseSecondStart() = secondGo.countDown()
    fun releaseTheReseat() = reseatGo.countDown()
}

/** The first message of [kind] on the log, refused: `<rule>: <requirement>`, and ` — failed <what>` when the record says it; null when it was not refused. */
private fun Serviced.refusalOf(kind: String): String? = messages().firstOrNull { it.kind == kind }?.let { message -> lines().filterIsInstance<Refused>().firstOrNull { it.id == message.id.value } }
    ?.let { "${it.rule}: ${it.requirement}" + (it.failed?.let { failed -> " — failed $failed" } ?: "") }

/** The kinds [seat] sent, in order, delivered or not. */
private fun Serviced.sent(seat: String): List<String> = messages().filter { it.by == "seat:$seat" }.map { it.kind }

/** The states the toy's stage went through, in order. */
private fun Serviced.stageWent(): List<String> = lines().filterIsInstance<Transition>().filter { it.machine == "stage" && it.subject == CARRIED }.map { it.to }

/** An argument of a message, as text. */
private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

/** A field of a record of the fake agent, as text. */
private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

/** A copy of the checkout's rules whose dsk names [value] as its standing seats. */
private fun standing(value: String): Path = TestOffice.copyOfTheRules().also { rules ->
    rules.resolve("pool/offices.yaml").rewrite { text ->
        val entry = Regex("(?m)^    standing:\n(      - .*\n)*")
        if (entry.containsMatchIn(text)) text.replace(entry, "    standing: $value\n")
        else text.replace(SEAT_PATH, "$SEAT_PATH\n    standing: $value")
    }
}

/** dsk's `seat_path` as master's pool writes it (D-135): where its standing seats follow when it names none yet. */
private const val SEAT_PATH = "    seat_path: [\"~/.local/share/mise/shims\"]"

/** What check-rules.py says of [rules], then what the daemon's load says. */
private fun bothSay(rules: Path): List<String> = checkRules(rules) + daemonLoad(rules)

private fun twice(problem: String) = listOf(problem, problem)
