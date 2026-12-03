package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kp.daemon.TestOffice
import kp.daemon.checkout
import kp.daemon.daemonLoad
import kp.daemon.rewrite
import kp.daemon.walkerOn
import kp.driver.Answer
import kp.driver.PermissionRequest
import kp.driver.home.CompiledAnswerer
import kp.mailroom.Sender
import kp.model.Delivered
import kp.model.Expired
import kp.model.Message
import kp.model.SeatId
import kp.model.Transition
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.8 T1 — the rules and the words (D-141, D-142, D-145, D-148, D-150, D-151; contracts.md §2.2 "A stage that has
 * ended has no waits" and "A death the daemon's own stop caused" — Amendment 57 — and "For S4.8" — Amendment 61; §4.4
 * `seat.ended_with_daemon`). Bora reads these. The seams: S3.5's fixture office started as the service starts
 * ([Serviced]) — the real mailroom, seat API, driver, facts and operations, S2.1's fake agent as every seat, S4.0's fake
 * standing seats; the seats' homes as the service builds them, their writes asked of the packaging's two matchers
 * directly — the `deny` hook and the driver's answerer; both validators on rule files a spec writes. Each case names, above
 * it, what it reaches.
 */
class TheRulesAndTheWordsSpec : StringSpec({
    // [Seats.start's report · seat.ended_with_daemon · POOL-1, POOL-11 · T-59, T-80, T-81, T-82 · the count's if]
    "a start on a log with a stage's seat live re-seats it and counts nothing; a death while the daemon lives counts; at the cap, two seats ending with the daemon leave nothing paused and ask Bora nothing".config(timeout = 15.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), step = null))).use { s ->
            s.start()
            s.until("the stage building, the coder started and the reviewer's seat ready") {
                s.fold().stage(CARRIED) == "building" && s.messages().any { it.kind == "started" } && s.fold().machine("seat", "reviewer-1")?.state == "ready"
            }
            // The daemon stops and starts: both seats ended with it.
            s.stop()
            s.start()
            s.until("both seats re-seated") { s.reseated("coder-1") == 1 && s.reseated("reviewer-1") == 1 && s.fold().stage(CARRIED) == "building" }
            s.deaths() shouldBe 0
            // A death while the daemon lives: the agent's crash.
            s.agents.die("coder-1") shouldBe true
            s.until("coder-1 re-seated after its crash") { s.reseated("coder-1") == 2 && s.fold().stage(CARRIED) == "building" }
            s.deaths() shouldBe 1
            s.agents.die("coder-1") shouldBe true
            s.until("coder-1 re-seated after its second crash") { s.reseated("coder-1") == 3 && s.fold().stage(CARRIED) == "building" }
            s.agents.die("coder-1") shouldBe true
            s.until("coder-1 re-seated after its third crash") { s.reseated("coder-1") == 4 && s.fold().stage(CARRIED) == "building" }
            s.deaths() shouldBe 3
            // At the cap, the daemon stops and starts again: both seats are re-seated, nothing is counted, Bora is asked nothing.
            s.stop()
            s.start()
            s.until("both seats re-seated at the cap") { s.reseated("coder-1") == 5 && s.reseated("reviewer-1") == 2 && s.fold().stage(CARRIED) == "building" }
            s.deaths() shouldBe 3
            s.messages().filter { it.kind == "ruling-request" }.shouldBeEmpty()
            s.lines().filterIsInstance<Transition>().filter { it.rule in setOf("T-81", "T-82") }.shouldBeEmpty()
        }
    }

    // [the log as dsk's: replies that closed nothing, then the service stopped · Mailroom.tick and nextDeadline · Views.inbox]
    "a start on a log as dsk's now is — three standing seats live, the stage exited, three waits past their time — re-seats the three, counts no death, writes no nudge and leaves no ticket of the stage open".config(timeout = 15.minutes) {
        val office = FixtureOffice(standing = true)
        // dsk's log was written under master's rules before S4.8 — session-request listed no retire among its replies — by a
        // mailroom that closed no wait with a reply sent without `re`, as the reviewer's verdict was: the run is made so.
        office.rulesEdited { root -> beforeS4_8(root); root.resolve("rules/message-kinds.yaml").rewrite { text ->
            val bind = text.indexOf("\n  review-bind:\n")
            text.substring(0, bind) + text.substring(bind).replaceFirst("    replies:\n    - verdict\n", "    replies: []\n")
        } }
        Serviced(office).use { s ->
            s.start()
            // A class-B item of the stage, which Bora leaves unanswered: the TeamLead asks him early.
            s.asTheTeamLead("""{"kind": "ruling-request", "stage": "$CARRIED", "subject": "a question", "args": {"default": "proceed", "citation": "S4.8"}}""")
            s.inbox() shouldContain "ruling-request · $CARRIED"
            s.until("the toy's stage exited, its seats retired", seconds = 300) {
                s.fold().stage(CARRIED) == "exited" && listOf("coder-1", "reviewer-1").all { s.fold().machine("seat", it)?.state == "retired" }
            }
            s.until("both requests to remove waiting") { s.fold().deadlines.values.count { it.kind == "session-request" && it.stage == CARRIED } == 2 }
            s.stop()
            val log = s.fold()
            log.deadlines.values.filter { it.stage == CARRIED }.map { it.kind }.sorted().filter { it != "ruling-request" && it != "assign" } shouldBe
                listOf("review-bind", "session-request", "session-request")

            // Nine hours later, the rules as they are: the service starts on it.
            office.rulesAsTheyAre()
            s.clock.pass(Duration.ofHours(9))
            s.start()
            s.until("the three standing seats re-seated") { STANDING.all { (seat, _) -> s.messages().any { it.seq.toLong() > log.seq && it.kind == "re-seated" && it.arg("seat") == seat } } }
            s.until("no deadline left to fire") { s.running!!.office.nextDeadline()?.isAfter(s.clock.now()) ?: true }
            s.messages().filter { it.seq.toLong() > log.seq && it.kind == "nudge" }.map { s.told(it) }.shouldBeEmpty()
            s.lines().filterIsInstance<Expired>().filter { it.seq.toLong() > log.seq }.map { it.id }.shouldBeEmpty()
            s.fold().tickets.keys shouldBe log.tickets.keys
            s.fold().counters[CARRIED] shouldBe log.counters[CARRIED]
            s.inbox() shouldNotContain CARRIED
        }
    }

    // [the fake TeamLead and reviewer write through the deny hook · Engine.answers without re · quiet.diff's copies · rules.diff's retire]
    "the toy's stage exits with its STATUS entry and the reviewer's record written through the matcher, every wait closed by its reply, no hand in it, and no seat woken by a quiet copy".config(timeout = 10.minutes) {
        Serviced().use { s ->
            s.start()
            s.until("the toy's stage exited, its seats retired", seconds = 300) {
                s.fold().stage(CARRIED) == "exited" && listOf("coder-1", "reviewer-1").all { s.fold().machine("seat", it)?.state == "retired" }
            }
            s.office.projectRemote.show("toy/STATUS.md") shouldContain "S0.2 exited"
            s.office.projectRemote.show("toy/review-001.md") shouldContain "PASS"
            s.messages().filter { it.by.startsWith("script:") || it.by.startsWith("hand:") }.shouldBeEmpty()
            // Every wait the stage opened was closed by the delivery that answered it: none is open, none ran out.
            s.fold().deadlines.filterValues { it.stage == CARRIED }.keys.shouldBeEmpty()
            s.lines().filterIsInstance<Expired>().shouldBeEmpty()
            // Each working seat was woken by what is addressed to it, and by no copy that is quiet.
            mapOf("coder-1" to s.woke("coder-1"), "reviewer-1" to s.woke("reviewer-1"), "principal-1" to s.woke("principal-1")) shouldBe
                mapOf("coder-1" to listOf("assign", "verdict"), "reviewer-1" to listOf("review-bind"), "principal-1" to listOf("stage-exit"))
        }
    }

    // [Seats' own files by role · ConfigHomes · Packaging · permissions.json · hooks/deny · CompiledAnswerer]
    "writes: the reviewer's record and the TeamLead's three kinds of file are allowed; a task line of another effort's list, plan.md, anything of the Principal's or the Pool Manager's seat is refused".config(timeout = 5.minutes) {
        quietly().use { s ->
            s.start()
            s.until("the three standing seats ready") { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            // A coder's seat and a reviewer's for the toy's stage, as the TeamLead asks for them: their homes are built for the stage,
            // in its worktree — made here by hand, where the approval's worktree.create would have made it.
            s.office.worktrees.resolve("toy-p0-s0.2").createDirectories()
            s.asTheTeamLead("""{"kind": "session-request", "stage": "$CARRIED", "subject": "a coder", "args": {"action": "add", "role": "coder", "level": "senior S", "seat": "coder-1"}}""")
            s.until("coder-1 ready") { s.fold().machine("seat", "coder-1")?.state == "ready" }
            s.asTheTeamLead("""{"kind": "session-request", "stage": "$CARRIED", "subject": "a reviewer", "args": {"action": "add", "role": "reviewer", "level": "senior S", "seat": "reviewer-1"}}""")
            s.until("reviewer-1 ready") { s.fold().machine("seat", "reviewer-1")?.state == "ready" }

            listOf(
                "teamlead-1" to "toy/STATUS.md", "teamlead-1" to "toy/tasks-overview.md", "teamlead-1" to "toy/tasks-p0-s0.2-smoke.md", "teamlead-1" to "STATUS.md",
                "teamlead-1" to "plan.md", "teamlead-1" to "toy/plan.md", "teamlead-1" to "elsewhere/tasks-p1-s1.0-another-effort.md",
                "coder-1" to "toy/tasks-p0-s0.2-smoke.md", "coder-1" to "toy/tasks-p0-s0.1-skeleton.md", "coder-1" to "toy/STATUS.md",
                "reviewer-1" to "toy/review-001.md", "reviewer-1" to "toy/review-002.md", "reviewer-1" to "toy/STATUS.md",
                "principal-1" to "toy/STATUS.md", "principal-1" to "plan.md",
                "pool-1" to "toy/STATUS.md",
            ).map { (seat, file) -> "$seat writes $file: ${s.asks(seat, file)}" } shouldBe listOf(
                "teamlead-1 writes toy/STATUS.md: allowed",
                "teamlead-1 writes toy/tasks-overview.md: allowed",
                "teamlead-1 writes toy/tasks-p0-s0.2-smoke.md: allowed",
                "teamlead-1 writes STATUS.md: allowed",
                "teamlead-1 writes plan.md: refused by write-project-beyond-own-list",
                "teamlead-1 writes toy/plan.md: refused by write-project-beyond-own-list",
                "teamlead-1 writes elsewhere/tasks-p1-s1.0-another-effort.md: refused by write-project-beyond-own-list",
                "coder-1 writes toy/tasks-p0-s0.2-smoke.md: allowed",
                "coder-1 writes toy/tasks-p0-s0.1-skeleton.md: refused by outside-worktree",
                "coder-1 writes toy/STATUS.md: refused by outside-worktree",
                "reviewer-1 writes toy/review-001.md: allowed",
                "reviewer-1 writes toy/review-002.md: refused by write-project-beyond-own-report",
                "reviewer-1 writes toy/STATUS.md: refused by write-project-beyond-own-report",
                "principal-1 writes toy/STATUS.md: refused by write-project",
                "principal-1 writes plan.md: refused by write-project",
                "pool-1 writes toy/STATUS.md: refused by write-project",
            )
        }
    }

    // [Seats' record of a stage's review, kept under the seats' root · Seats.start's report · the re-seat's open · hooks/deny · CompiledAnswerer]
    // B2 of review-044: the record a reviewer has written stays its own across the daemon's restart.
    "writes: the stage's reviewer, re-seated by the daemon's restart after writing its record, may still write that record and not the next".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), step = null))).use { s ->
            s.start()
            s.until("the stage building, the coder started and the reviewer's seat ready") {
                s.fold().stage(CARRIED) == "building" && s.messages().any { it.kind == "started" } && s.fold().machine("seat", "reviewer-1")?.state == "ready"
            }
            listOf("toy/review-001.md", "toy/review-002.md").map { "before: ${s.asks("reviewer-1", it)}" } shouldBe
                listOf("before: allowed", "before: refused by write-project-beyond-own-report")
            // The reviewer writes its record; the daemon stops and starts, and the rules re-seat the stage's seats.
            office.project.resolve("toy/review-001.md").toFile().writeText("# review-001 — toy#1 · $CARRIED · smoke\n")
            s.stop()
            s.start()
            s.until("both seats re-seated") { s.reseated("coder-1") == 1 && s.reseated("reviewer-1") == 1 && s.fold().machine("seat", "reviewer-1")?.state == "ready" }

            listOf("toy/review-001.md", "toy/review-002.md").map { "after: ${s.asks("reviewer-1", it)}" } shouldBe
                listOf("after: allowed", "after: refused by write-project-beyond-own-report")
        }
    }

    // [kp rule <message id> <outcome> [text] · the ruling's {re: from} · FLAG_THREAD-01 · rules.diff: ruling's max_fires]
    "Bora's ruling on a seat's status-report is delivered to the seat with his words, and a fourth in the stage too".config(timeout = 5.minutes) {
        quietly().use { s ->
            s.start()
            s.until("the TeamLead's seat ready") { s.fold().machine("seat", "teamlead-1")?.state == "ready" }
            val said = (1..4).map { n ->
                s.asTheTeamLead("""{"kind": "status-report", "stage": "$CARRIED", "subject": "report $n", "args": {"doing_now": "waiting", "bora_now": "say how", "after_approval": "go on"}}""")
                s.messages().last { it.kind == "status-report" }.id.value.also { id -> s.kp("rule", id, "proceed", "write", "it", "yourself", root = true) }
            }
            val rulings = s.messages().filter { it.kind == "ruling" }
            rulings.map { "${it.re?.value} → ${it.to.value}: ${it.body}" } shouldBe said.map { "$it → teamlead-1: write it yourself" }
            rulings.map { ruling -> s.lines().any { it is Delivered && it.id == ruling.id.value } } shouldBe listOf(true, true, true, true)
            rulings.map { ruling -> s.lines().filterIsInstance<Transition>().single { it.cause == ruling.id.value }.rule } shouldBe List(4) { "FLAG_THREAD-01" }
        }
    }

    // [check-rules.py and the daemon's load: a kind's quiet]
    "a quiet role outside its kind's cc is refused by both validators; one inside it is not" {
        // `stop`'s copy to the TeamLead — quiet since quiet.diff — names the role [quiet] instead.
        fun said(quiet: String): Pair<List<String>, List<String>> = TestOffice.copyOfTheRules().also { rules ->
            rules.resolve("rules/message-kinds.yaml").rewrite { text -> text.replace(Regex("(?m)^(  stop:\n(    .*\n)*?    cc:\n    - teamlead\n)(    quiet:\n(    - .*\n)+)?"), "$1    quiet:\n    - $quiet\n") }
        }.let { walkerOn(it) to daemonLoad(it) }

        said("teamlead") shouldBe (emptyList<String>() to emptyList())
        said("coder") shouldBe (listOf("stop: quiet names 'coder', which is not in its cc") to listOf("rules/message-kinds.yaml: stop: quiet names 'coder', which is not in its cc"))
    }
})

/** The fixture office started as the service starts, its TeamLead proposing nothing: the standing seats alone. */
private fun quietly(): Serviced {
    val office = FixtureOffice(standing = true)
    return Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.folder.resolve("markers").createDirectories(), proposes = false)))
}

/** [json] sent by the TeamLead's seat, as its `send` sends it. */
private fun Serviced.asTheTeamLead(json: String) {
    running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(json) as JsonObject)
}

/** How many times [seat] has been re-seated: the `re-seated` messages that name it. */
private fun Serviced.reseated(seat: String): Int = messages().count { it.kind == "re-seated" && it.arg("seat") == seat }

/** The deaths the toy's stage has counted against its three. */
private fun Serviced.deaths(): Long = fold().counter(CARRIED, "seat_gone_events")

/** `kp inbox`, as Bora reads it. */
private fun Serviced.inbox(): String = kp("inbox").text

/** The mail [seat]'s fake agent was prompted with, in order, by kind: what woke it — a re-seat's replay left out. */
private fun Serviced.woke(seat: String): List<String> {
    val byId = messages().associateBy { it.id.value }
    return agents.received(seat).filter { it.text("event") == "session/prompt" }.mapNotNull { it.text("text") }.filterNot { FakeScripts.RE_SEATED in it }.flatMap { prompt ->
        Regex("Mail (m-[a-z0-9]+-[0-9]+): ").findAll(prompt).mapNotNull { byId[it.groupValues[1]]?.kind }.toList()
    }
}

/**
 * What the packaging's two matchers say of [seat] writing [file] of the project (contracts.md §10, §11): the `deny` hook
 * with the seat's `permissions.json`, as Claude Code runs it before a call, and the driver's answerer, as it answers a
 * permission request — `allowed` when the hook says nothing and the answerer allows, `refused by <border>` when both deny
 * naming it; otherwise what each said.
 */
private fun Serviced.asks(seat: String, file: String): String {
    val path = office.project.resolve(file).toString()
    val home = office.seats.resolve(seat)
    val call = buildJsonObject { put("tool_name", "Write"); put("tool_input", buildJsonObject { put("file_path", path); put("content", "x") }) }
    val hook = ProcessBuilder("/bin/sh", checkout.resolve("hooks/deny").toString(), home.resolve("permissions.json").toString()).redirectErrorStream(true).start().run {
        outputStream.use { it.write(call.toString().toByteArray()) }
        inputStream.bufferedReader().readText().also { check(waitFor(30, TimeUnit.SECONDS)) }
    }
    val answered = runBlocking {
        CompiledAnswerer(office.seats).explained(PermissionRequest(SeatId(seat), "write-1", "Write $file", "edit", call["tool_input"], emptyList(), name = "Write"))
    }
    val border = Regex("border ([a-z-]+)").find(hook)?.groupValues?.get(1)
    return when {
        hook.isBlank() && answered.answer == Answer.ALLOW -> "allowed"
        border != null && answered.answer == Answer.DENY && answered.because == "border $border" -> "refused by $border"
        else -> "the hook said '${hook.trim()}', the answerer ${answered.answer} (${answered.because})"
    }
}

/** An argument of a message, as text. */
private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

/** A field of a record of the fake agent, as text. */
private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
