package kp.daemon.carried

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.mailroom.Sender
import kp.model.Delivered
import kp.model.Message
import kp.model.Op
import kp.model.Refused
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.10 T1 — the Principal triages (D-143, D-148, D-150, D-152, D-154, D-155, D-157; contracts.md §2.2 "For
 * S4.10" — Amendment 62 — and "S4.8 as built, and what S4.10 takes from it" — Amendment 63; §4.4 `list.sections`,
 * `list.sections_changed`; §6 `kp inbox`, `kp seen`, "Signed" — Amendment 64). Bora reads these. The seam: S3.5's
 * fixture office started as the service starts ([Serviced]) — the real mailroom, seat API, driver, facts and
 * operations, S2.1's fake agent as every seat, S4.0's fake standing seats, the fake Principal writing through its
 * seat's border; `kp` asked as Bora asks it, on the daemon's socket. The fact itself is kp-facts' suite's
 * (`kp.facts.ThePrincipalTriagesSpec`); the QA queue's is kp-mailroom's (`kp.mailroom.ThePrincipalTriagesSpec`). Each
 * case names, above it, what it reaches.
 */
class ThePrincipalTriagesSpec : StringSpec({
    // [Mailroom.settle: list.sections recorded with a found-batch · the fake Principal: _closed/, triage · FOUND_ITEM-01 · T-35, T-44]
    "a stage with a Found line: at the found-batch the Principal moves the line to _closed/ and sends triage — delivered, list.found_untriaged 0, and the stage goes on to exited".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.markers(), found = "- the version could be read from the jar name too"))).use { s ->
            s.start()
            s.until("the Principal's triage judged", seconds = 300) { s.messages().any { it.kind == "triage" && s.judged(it) } }

            val batch = s.messages().single { it.kind == "found-batch" }
            val triage = s.messages().single { it.kind == "triage" }
            listOf(triage.from.value, triage.re?.value, triage.arg("outcome"), triage.arg("found"), triage.arg("since")) shouldBe
                listOf("principal-1", batch.id.value, "drop", "1", batch.id.value)
            s.lines().filterIsInstance<Delivered>().singleOrNull { it.id == triage.id.value }?.rule shouldBe "FOUND_ITEM-01"
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.recordedWith() shouldBe listOf("found-batch")
            office.list.readText() shouldNotContain "the jar name"
            office.project.resolve("toy/_closed").listDirectoryEntries().single().readText() shouldContain "- the version could be read from the jar name too"
            s.fact("list.found_untriaged(stage=$CARRIED)") shouldStartWith "list.found_untriaged(stage=$CARRIED) = 0 —"
            s.messages().filter { it.by.startsWith("script:") || it.by.startsWith("hand:") }.shouldBeEmpty()
        }
    }

    // [Mailroom.settle: list.sections recorded with a stop · the fake Principal's triage alone · T-13 · review-045, #91 item 1]
    "a stopped stage is triaged by the fake Principal alone and reaches exited: the triage resume is delivered, the coder goes on, and no message of the run is sent by the spec in a seat's name".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val coder = FakeScripts.coder(office, office.markers(), found = "- SC-9 the fixture CI was down for an hour", step = "stop", resumed = true)
        Serviced(office, mapOf("coder-1" to coder)).use { s ->
            s.start()
            // The Principal's turn on the stop has ended: its triage is on the log now, or it never will be — red here, not at a timeout's end.
            s.until("the Principal woken by the stop and its turn ended", seconds = 300) { s.prompts("principal-1").any { STOPPED in it } && s.idle("principal-1") }
            val stop = s.messages().single { it.kind == "stop" }
            val triage = s.messages().filter { it.kind == "triage" && it.from.value == "principal-1" }
            withClue("the Principal's turn on ${stop.id.value} ended and it sent no triage") { triage.size shouldBe 1 }
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }

            val resumed = triage.single()
            listOf(resumed.arg("outcome"), resumed.arg("since"), resumed.re?.value, s.lines().filterIsInstance<Delivered>().single { it.id == resumed.id.value }.rule) shouldBe
                listOf("resume", stop.id.value, stop.id.value, "T-13")
            s.messages().filter { it.from.value == "coder-1" }.map { it.kind } shouldBe listOf("started", "stop", "review-request")
            (s.messages().single { it.kind == "review-request" }.seq.toLong() > resumed.seq.toLong()) shouldBe true
            s.recordedWith() shouldBe listOf("stop")
            s.notSentByTheirSeatsOnceTheirTurnsEnded().shouldBeEmpty()
        }
    }

    // [Mailroom.settle: list.sections recorded with a stop · list.sections_changed since its id · triage's own requirement]
    "a stopped stage whose task line is changed before the Principal triages it: the triage is refused, naming the section".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val principal = Holding(wakes = { seat, message -> seat == "principal-1" && message.kind == "stop" })
        val coder = FakeScripts.coder(office, office.markers(), found = "- SC-9 the fixture CI was down for an hour", step = "stop", resumed = true)
        Serviced(office, mapOf("coder-1" to coder), hold = principal).use { s ->
            s.start()
            principal.awaitCome()
            val task = "- [x] T2 — `gradle.properties` says `version=0.1.0`"
            office.list.writeText(office.list.readText().replace(task, "$task, and in the README"))
            principal.release()
            s.until("the Principal's triage refused") { s.lines().any { it is Refused && it.id == s.messages().lastOrNull { m -> m.kind == "triage" }?.id?.value } }

            val refused = s.messages().single { it.kind == "triage" }
            s.lines().filterIsInstance<Refused>().single { it.id == refused.id.value }.told() shouldBe
                """triage · failed {"fact":"list.sections_changed","since":{"arg":"since"},"in":["Found while doing","Retro notes"]} · observed ["Tasks","Found while doing"]"""
            s.recordedWith() shouldBe listOf("stop")
            s.notSentByTheirSeatsOnceTheirTurnsEnded().shouldBeEmpty()
        }
    }

    // [the rules decide which deliveries record list.sections: a kind whose replies a rule reads list.sections_changed for]
    "list.sections is recorded with no found-batch when triage is taken out of its replies in a copy of the rules".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        office.rulesEdited { root -> root.resolve("rules/message-kinds.yaml").let { file ->
            val text = file.readText()
            val at = text.indexOf("\n  found-batch:\n")
            file.writeText(text.substring(0, at) + text.substring(at).replaceFirst("    reply: triage\n    replies:\n    - triage\n", "    reply: '-'\n    replies: []\n"))
        } }
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.markers(), found = "- a line nobody records"))).use { s ->
            s.start()
            s.until("the found-batch delivered", seconds = 300) { s.messages().any { it.kind == "found-batch" && s.delivered(it) } }

            s.recordedWith().shouldBeEmpty()
        }
    }

    // [Seats: seat.wake {role, mode, rule} performed for the office's standing seat · the prompt · the fake Pool Manager's report · POOL-7]
    "a robot's wake reaches its role's standing seat with its rule, mode and trigger in one prompt; a role no seat holds fails, named; POOL-7's wake ends in a budget-warning the fake Pool Manager's seat sends".config(timeout = 10.minutes) {
        // The TeamLead's turns report the vendor's window at 81 %: the daemon reports budget.consumption, and POOL-7 fires.
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.markers(), proposes = false, rateLimit = "0.81"))).use { s ->
            s.start()
            s.until("POOL-7's wake ended") { s.wakeOf("POOL-7") != null }
            s.wakeOf("POOL-7") shouldBe "ok"
            s.until("the budget-warning delivered") { s.messages().any { it.kind == "budget-warning" && s.delivered(it) } }

            val woken = s.prompts("pool-1").filter { "POOL-7" in it }
            woken.size shouldBe 1
            woken.single() shouldContain "Wake POOL-7: your mode report."
            woken.single() shouldContain "When: a budget threshold in pool/budgets.yaml is crossed."
            woken.single() shouldContain "Triggered by: budget.consumption(subscription=claude, window=subscription) = 0.81"
            s.messages().single { it.kind == "budget-warning" }.from.value shouldBe "pool-1"
        }
        // An office whose pool names no standing seat of the Pool Manager's role: the same wake fails, naming the role.
        val bare = FixtureOffice(standing = true, standingSeats = STANDING.filter { it.second != "pool" })
        // S4.13: with no stage to propose — the toy's list taken out — TL-1 does not wake the TeamLead at the start, and
        // nothing but the failed wake's own lines is on the log after it.
        java.nio.file.Files.delete(bare.list)
        Serviced(bare, mapOf("teamlead-1" to FakeScripts.teamlead(bare, bare.markers(), proposes = false, rateLimit = "0.81"))).use { s ->
            s.start()
            s.until("POOL-7's wake ended") { s.wakeOf("POOL-7") != null }

            s.wakeOf("POOL-7") shouldBe "failed: no standing seat of office panda holds the role pool"
            // Nothing follows from it (Amendment 62; review-045, #91 item 2): no message, no ticket, no operation after it.
            val failed = s.lines().filterIsInstance<Op>().single { it.op == "seat.wake" && it.phase == "failed" && it.with?.get("seat") == null }
            s.running!!.office.settle()
            Thread.sleep(QUIET_MILLIS)
            s.running!!.office.settle()
            val lines = s.lines()
            // An operation already in flight when the wake failed — the start's last token.mint, say (just many, the module's whole
            // run: seq 47 token.mint ok) — has its result after it: that result answers its own request, not the wake.
            val inFlight = lines.filterIsInstance<Op>().filter { it.seq.toLong() < failed.seq.toLong() && it.phase == "requested" }.map { it.op to it.cause }.toSet()
            val after = lines.filter { it.seq.toLong() > failed.seq.toLong() }
            after.filter { it is Message || (it is Op && !(it.phase != "requested" && (it.op to it.cause) in inFlight)) }.map { s.told(it) }.shouldBeEmpty()
            s.fold().tickets.keys.filter { it > failed.seq.toLong() }.shouldBeEmpty()
        }
    }

    // [Mailroom.settle: notify.bora for a message to Bora that is no ticket · Views: what is told to Bora · kp rule · kp seen · --follow]
    "a status-report to Bora is in kp inbox each time Bora looks and asks notify.bora; sudo kp seen <its id> and kp rule <its id> … each take that one out; kp inbox --follow prints it once, as it comes".config(timeout = 5.minutes) {
        quietly().use { s ->
            s.start()
            s.until("the standing seats ready and idle") { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" && s.idle(seat) } }
            val follow = s.follow()
            s.until("kp inbox --follow's first look printed") { follow.printed() == "nothing waits for Bora\n" }
            val first = s.asTheTeamLead("""{"kind": "status-report", "stage": "$CARRIED", "subject": "the entry", "args": {"doing_now": "the STATUS entry", "bora_now": "say how", "after_approval": "stage-exit"}}""")
            s.until("the first printed by kp inbox --follow") { first in follow.printed() }
            val second = s.asTheTeamLead("""{"kind": "status-report", "subject": "the day", "args": {"doing_now": "nothing", "bora_now": "nothing", "after_approval": "nothing"}}""")
            s.until("the second printed by kp inbox --follow") { second in follow.printed() }

            val before = s.lines().size
            val looks = listOf(s.kp("inbox").text, s.kp("inbox").text)
            s.lines().size shouldBe before
            looks.forEach { inbox ->
                inbox shouldContain "$first · status-report · $CARRIED · from teamlead-1\n   rolls: none · live: none · touches: none"
                inbox shouldContain "$second · status-report · no stage · from teamlead-1"
            }
            s.lines().filterIsInstance<Op>().filter { it.op == "notify.bora" && it.phase == "requested" }.map { it.with?.get("item")?.let { item -> (item as JsonPrimitive).content } } shouldBe listOf(first, second)
            s.kp("seen", first, root = true)
            s.kp("inbox").text.let { inbox ->
                inbox shouldNotContain first
                inbox shouldContain "$second · status-report · no stage · from teamlead-1"
            }
            s.kp("rule", second, "proceed", "write", "it", "yourself", root = true)
            s.kp("inbox").text shouldBe "nothing waits for Bora\n"
            follow.stop().lines().count { "status-report" in it } shouldBe 2
        }
    }

    // [KpCommands.seen unsigned: refused to its caller, nothing written to the log, the daemon's journal one line (Amendment 64), each word a JSON string]
    "an unsigned kp seen is refused to its caller, the message stays in kp inbox, the office's log gets no record and the daemon's journal one line naming the command, its words and the peer's user id — one line even when a word holds a newline".config(timeout = 5.minutes) {
        quietly().use { s ->
            s.start()
            s.until("the standing seats ready and idle") { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" && s.idle(seat) } }
            val told = s.asTheTeamLead("""{"kind": "status-report", "subject": "the day", "args": {"doing_now": "nothing", "bora_now": "nothing", "after_approval": "nothing"}}""")
            s.running!!.office.settle()
            // S4.16 T7: settle() waits for the operations being performed, not for one queued on its lane behind an operation whose
            // answer comes later; the told message's notify.bora could end after it (S4.11: 57 lines, then 59). The log is counted
            // once each operation the told message requested has its result.
            s.until("each operation the told message requested has its result") { s.unanswered(told).isEmpty() }

            val before = s.lines().size
            val unsigned = s.kp("seen", told)
            unsigned.code shouldBe 1
            unsigned.text shouldBe "kp: seen is Bora's answer and counts only under sudo — sudo kp seen …\n"
            s.kp("inbox").text shouldContain "$told · status-report · no stage · from teamlead-1"
            s.lines().size shouldBe before
            s.said.filter { "kp seen" in it } shouldBe listOf("kp seen \"$told\": refused, unsigned — peer user bora; nothing is marked seen")

            // A word may hold a newline: the journal still gets one line, with the word in it as a JSON string.
            s.kp("seen", "m-x\n2026-12-03T00:00:00Z kp-daemon: started: office forged").code shouldBe 1
            s.said.filter { "forged" in it }.flatMap { it.lines() } shouldBe
                listOf("""kp seen "m-x\n2026-12-03T00:00:00Z kp-daemon: started: office forged": refused, unsigned — peer user bora; nothing is marked seen""")
        }
    }

    // [Seats' own files by role · rules-2.diff: each persona names its word · ConfigHomes · hooks/deny · CompiledAnswerer]
    "writes: the reviewer, the TeamLead and the Principal each write a file their role keeps and are refused the one beside it, the refusal naming the role's word; a persona with no word about the project is refused both".config(timeout = 10.minutes) {
        val asked = listOf(
            "reviewer-1" to "toy/review-001.md", "reviewer-1" to "toy/review-002.md",
            "teamlead-1" to "toy/STATUS.md", "teamlead-1" to "toy/plan.md",
            "principal-1" to "toy/tasks-p0-s0.2-smoke.md", "principal-1" to "toy/_closed/tasks-p0-s0.2-smoke-found.md", "principal-1" to "toy/STATUS.md",
        )
        withAReviewer(quietly()).use { s ->
            asked.map { (seat, file) -> "$seat writes $file: ${s.asks(seat, file)}" } shouldBe listOf(
                "reviewer-1 writes toy/review-001.md: allowed",
                "reviewer-1 writes toy/review-002.md: refused by outside-worktree",
                "teamlead-1 writes toy/STATUS.md: allowed",
                "teamlead-1 writes toy/plan.md: refused by write-project-beyond-own-files",
                "principal-1 writes toy/tasks-p0-s0.2-smoke.md: allowed",
                "principal-1 writes toy/_closed/tasks-p0-s0.2-smoke-found.md: allowed",
                "principal-1 writes toy/STATUS.md: refused by write-project-beyond-own-files",
            )
            // A seat with no stage works in the project checkout: what it may write is its scratch and its own files, not the checkout.
            listOf("teamlead-1" to "toy/plan.md", "principal-1" to "toy/plan.md", "principal-1" to "toy/_closed/tasks-p0-s0.2-smoke-found.md", "pool-1" to "toy/plan.md")
                .map { (seat, file) -> "$seat may write $file: ${s.mayWrite(seat, file)}" } shouldBe listOf(
                    "teamlead-1 may write toy/plan.md: false",
                    "principal-1 may write toy/plan.md: false",
                    "principal-1 may write toy/_closed/tasks-p0-s0.2-smoke-found.md: true",
                    "pool-1 may write toy/plan.md: false",
                )
        }
        // The three personas with their word about the project taken out: each seat is given write-project, and refused every write there.
        withAReviewer(quietly { office -> office.personasEdited { root -> listOf("reviewer", "teamlead", "principal").forEach { role -> unworded(root, role) } } }).use { s ->
            // S4.19 (D-228): the reviewer carries outside-worktree before it, which a write outside what it may write meets first.
            asked.map { (seat, file) -> "$seat writes $file: ${s.asks(seat, file)}" } shouldBe
                asked.map { (seat, file) -> "$seat writes $file: refused by " + (if (seat.startsWith("reviewer")) "outside-worktree" else "write-project") }
        }
    }

    // [Seats' record of a stage's review: the next over the effort's folder and the numbers kept for its stages (Amendment 63)]
    "two stages of one effort, both reviewers opened before either writes: two record numbers".config(timeout = 5.minutes) {
        quietly().use { s ->
            // S5.17 (D-480): both stages approved — a seat is asked for a stage only once Bora approved it.
            s.office.assigned("TOY/P0/S0.2", "TOY/P0/S0.1")
            s.start()
            s.until("the three standing seats ready") { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            // A coder's seat for each stage first, as the TeamLead asks for one: a reviewer's level is set at or above its coder's.
            listOf("toy-p0-s0.1", "toy-p0-s0.2").forEach { s.office.worktrees.resolve(it).createDirectories() }
            s.seated("TOY/P0/S0.2", "coder", "coder-1")
            s.seated("TOY/P0/S0.1", "coder", "coder-2")
            s.asTheTeamLead("""{"kind": "session-request", "stage": "TOY/P0/S0.2", "subject": "a reviewer", "args": {"action": "add", "role": "reviewer", "level": "senior S", "seat": "reviewer-1"}}""")
            s.asTheTeamLead("""{"kind": "session-request", "stage": "TOY/P0/S0.1", "subject": "a reviewer", "args": {"action": "add", "role": "reviewer", "level": "senior S", "seat": "reviewer-2"}}""")
            s.until("both reviewers ready") { listOf("reviewer-1", "reviewer-2").all { s.fold().machine("seat", it)?.state == "ready" } }

            listOf("reviewer-1" to "toy/review-001.md", "reviewer-1" to "toy/review-002.md", "reviewer-2" to "toy/review-001.md", "reviewer-2" to "toy/review-002.md")
                .map { (seat, file) -> "$seat writes $file: ${s.asks(seat, file)}" } shouldBe listOf(
                    "reviewer-1 writes toy/review-001.md: allowed",
                    "reviewer-1 writes toy/review-002.md: refused by outside-worktree",
                    "reviewer-2 writes toy/review-001.md: refused by outside-worktree",
                    "reviewer-2 writes toy/review-002.md: allowed",
                )
        }
    }
})

/** The fixture office started as the service starts, its TeamLead proposing nothing: the standing seats alone. [edit] is made to the office first. */
private fun quietly(edit: (FixtureOffice) -> Unit = {}): Serviced {
    val office = FixtureOffice(standing = true).also(edit)
    return Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.markers(), proposes = false)))
}

/**
 * [s] started, its standing seats ready, and a coder's seat and a reviewer's for the toy's stage as the TeamLead asks for
 * them — the reviewer's level is set at or above the coder's — in a worktree made by hand.
 */
private fun withAReviewer(s: Serviced): Serviced = s.apply {
    // S5.17 (D-480): the stage is approved — a seat is asked for a stage only once Bora approved it.
    office.assigned()
    start()
    until("the three standing seats ready") { STANDING.all { (seat, _) -> fold().machine("seat", seat)?.state == "ready" } }
    office.worktrees.resolve("toy-p0-s0.2").createDirectories()
    seated(CARRIED, "coder", "coder-1")
    seated(CARRIED, "reviewer", "reviewer-1")
}

/**
 * A seat of [role] for [stage], named [seat], as the TeamLead asks for one, and ready — or busy already: on an approved stage
 * (S5.17) the TeamLead's script assigns the coder as soon as the mailroom says it is ready.
 */
private fun Serviced.seated(stage: String, role: String, seat: String) {
    asTheTeamLead("""{"kind": "session-request", "stage": "$stage", "subject": "a $role", "args": {"action": "add", "role": "$role", "level": "senior S", "seat": "$seat"}}""")
    until("$seat ready") { fold().machine("seat", seat)?.state in setOf("ready", "busy") }
}

/** How the robot's wake for [rule] ended: `ok`, or `failed: <reason>`; null while it has not ended, or none was asked. */
private fun Serviced.wakeOf(rule: String): String? {
    val lines = lines().filterIsInstance<Op>().filter { it.op == "seat.wake" }
    val asked = lines.firstOrNull { it.phase == "requested" && (it.with?.get("rule") as? JsonPrimitive)?.contentOrNull == rule } ?: return null
    val ended = lines.firstOrNull { it.phase != "requested" && it.cause == asked.cause && it.with?.get("seat") == null } ?: return null
    return if (ended.phase == "ok") "ok" else "failed: ${ended.reason}"
}

/** [role]'s persona under [root] with its word about the project taken out of its `deny:`. */
private fun unworded(root: java.nio.file.Path, role: String) = root.resolve("agents/$role/AGENT.md").let { file ->
    file.writeText(file.readText().replace(Regex("(?m)^(deny: \\[.*?), write-project[a-z-]*\\]$"), "$1]"))
}

/** The kinds of the messages whose delivery recorded `list.sections` (contracts.md §2.2, Amendment 62), in order. */
private fun Serviced.recordedWith(): List<String> {
    val byId = messages().associateBy { it.id.value }
    return lines().filterIsInstance<kp.model.Fact>().filter { it.fact == "list.sections" }.map { record ->
        val cause = (record.json["cause"] as? JsonPrimitive)?.contentOrNull
        cause?.let { byId[it]?.kind } ?: "a record with no message: $cause"
    }
}

/** Whether [message] was judged: delivered, or refused. */
private fun Serviced.judged(message: Message): Boolean =
    lines().any { it.json["id"] == JsonPrimitive(message.id.value) && it.json["event"] in listOf(JsonPrimitive("delivered"), JsonPrimitive("refused")) }

/** Whether [message] was delivered. */
private fun Serviced.delivered(message: Message): Boolean = lines().any { it is Delivered && it.id == message.id.value }

/** A refusal's record as a reader of the hand-off reads it: its rule, what failed in its file form, and the `list.sections_changed` it observed. */
private fun Refused.told(): String =
    "${json["rule"]?.let { (it as JsonPrimitive).content }} · failed ${json["failed"]} · observed " +
        (json["observed"] as? JsonObject)?.entries?.singleOrNull { it.key.startsWith("list.sections_changed") }?.value

/** [json] sent by the TeamLead's seat, as its `send` sends it; the message's id. */
private fun Serviced.asTheTeamLead(json: String): String =
    (running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(json) as JsonObject) as kp.mailroom.Offer.Answered).answer.id

/** Whether [file] of the project is in what [seat] may write, as its home's `permissions.json` says it (contracts.md §10: `writable`). */
private fun Serviced.mayWrite(seat: String, file: String): Boolean {
    val permissions = Json.parseToJsonElement(office.seats.resolve(seat).resolve("permissions.json").readText()) as JsonObject
    return Regex((permissions["writable"] as JsonPrimitive).content).matches(office.project.resolve(file).toString())
}

/** The operations message [id] requested whose result is not on the log yet, each by its name. */
private fun Serviced.unanswered(id: String): List<String> {
    val ops = lines().filterIsInstance<kp.model.Op>().filter { it.cause == id }
    val ended = ops.filter { it.phase != "requested" }.map { it.op }.toMutableList()
    return ops.filter { it.phase == "requested" }.map { it.op }.filterNot { ended.remove(it) }
}

/** Whether [seat] has a session and no turn in flight, as the service's seats say. */
private fun Serviced.idle(seat: String): Boolean = running?.seated?.seats?.idle(seat) == true

/** `kp inbox --follow` on the service's socket, read as it prints until [Following.stop]. */
private fun Serviced.follow(): Following = Following(
    ProcessBuilder(listOf(kp.daemon.checkout.resolve("scripts/kp").toString(), "inbox", "--follow")).redirectErrorStream(true)
        .apply { environment()["KP_SOCKET"] = office.socket.toString() }.start(),
)

/**
 * A command left running: what it printed is kept as it comes — [printed] is it so far; [stop] ends it, a moment after
 * its last line, and gives what it printed.
 */
private class Following(private val process: Process) {
    private val printed = StringBuffer()
    private val reader = Thread.ofPlatform().daemon(true).start { process.inputStream.bufferedReader().forEachLine { printed.append(it).append('\n') } }

    fun printed(): String = printed.toString()

    fun stop(): String {
        Thread.sleep(SETTLED_MILLIS)
        process.destroy()
        reader.join(SETTLED_MILLIS)
        return printed.toString()
    }

    private companion object {
        const val SETTLED_MILLIS = 3_000L
    }
}

/** Every prompt [seat]'s fake agent was given, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { (it["event"] as? JsonPrimitive)?.contentOrNull == "session/prompt" }.mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }

/** An argument of a message, as text. */
private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

/** What the prompt of a turn the coder's `stop` woke holds: the kind and its sender. */
private const val STOPPED = "stop from coder"

/** How long a spec lets the office go on after a failed wake before it reads what followed it. */
private const val QUIET_MILLIS = 10_000L

/** The fixture's markers folder. */
private fun FixtureOffice.markers(): java.nio.file.Path = folder.resolve("markers").createDirectories()
