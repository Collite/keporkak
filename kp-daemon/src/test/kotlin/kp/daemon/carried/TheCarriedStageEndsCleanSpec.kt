package kp.daemon.carried

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kp.daemon.NoSeats
import kp.daemon.Office
import kp.daemon.OnTheOffice
import kp.daemon.Reports
import kp.daemon.seats.PoolOffice
import kp.engine.Datum
import kp.engine.FactRef
import kp.mailroom.Clock
import kp.mailroom.FactSource
import kp.mailroom.Offer
import kp.mailroom.Operations
import kp.mailroom.Sender
import kp.model.Delivered
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import kp.ops.git
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P3/S3.16 T1 — the carried stage ends clean (contracts.md §12, Amendment 50's corrections and Amendment 51; §4.4,
 * Amendments 44 and 45; §7). Bora reads these. The seam: S3.5's fixture office ([FixtureOffice]) with fake seats, behind
 * the real mailroom, facts and operations — `just rehearse first-carried-stage --seats fake --world office` as [Carried]
 * plays it, the fixture's remotes and its local GitHub the world; and the daemon's [Reports] on S3.13's fixture office
 * ([PoolOffice]) with a writer the spec makes fail. Each case names, above it, the class it holds to and the edges its spec
 * reaches. That a delivery wakes no seat its own judgement ends is the mailroom's, and is held there
 * (`kp-mailroom`, `ADeliveryWakesNoSeatItEndsSpec`); that the walk's bound leaves the stage in one state is held by
 * `TheWalksBoundsSpec`.
 */
class TheCarriedStageEndsCleanSpec : StringSpec({
    // [Player, POOL-8, SEAT-11 · the office's log, `just facts`' pool facts, the operations' results]
    "the walk ends exited with each of its seats retired, no slot of the office in use and no operation failed" {
        Carried().use { carried ->
            carried.play() shouldBe true

            carried.end() shouldBe "exited; coder-1 retired, reviewer-1 retired; in use 0; each of the walk's messages once"
            carried.lines().filterIsInstance<Op>().filter { it.phase == "failed" }.map { "${it.op} for ${it.cause}: ${it.reason}" }.shouldBeEmpty()
        }
    }

    // [Player's step that asks to remove a seat · the fake coder's turn the stage-exit woke, the evidence's turns]
    "a seat's turn the stage-exit woke, made slow, ends before the TeamLead asks to remove the seat, and its usage is in the evidence" {
        val office = FixtureOffice()
        // The coder's turn on the stage-exit takes 5 seconds and uses 4321 tokens: 3929 in, 392 out.
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), onTheExit = 5 to 4321L)).use { carried ->
            carried.play() shouldBe true

            val lines = carried.lines()
            val turn = lines.filterIsInstance<Fact>().single { it.fact == "seat.usage" && it.subject.startsWith("coder-1") && "input 3929, output 392" in it.evidence.orEmpty() }
            val remove = lines.filterIsInstance<Message>().single { it.kind == "session-request" && it.arg("action") == "remove" && it.arg("seat") == "coder-1" }
            (turn.seq.toLong() < remove.seq.toLong()) shouldBe true
            carried.evidenceText() shouldContain Regex("\\| coder-1 \\| [0-9]+ \\| 3929 \\| 392 \\| [^|]+ \\| [^|]+ \\| [^|]+ \\| 4321 \\|")
        }
    }

    // [Rehearsal.onTheOffice, OnTheOffice.course, Player.resume · the office's log, a second run of the command]
    "cut after each of the new steps and started again, it ends as the uncut run".config(timeout = 10.minutes) {
        val runs = Executors.newFixedThreadPool(3)
        val ends = listOf(27, 28, 29, 30, 31).map { cut ->
            runs.submit<String> {
                Carried().use { carried ->
                    carried.play(cutAfter = cut) shouldBe null
                    "after step $cut: " + if (carried.play() == true) carried.end() else carried.stopped()
                }
            }
        }.map { it.get() }
        runs.shutdown()

        ends shouldBe listOf(27, 28, 29, 30, 31).map { "after step $it: exited; coder-1 retired, reviewer-1 retired; in use 0; each of the walk's messages once" }
    }

    // [POOL-8 (robots/pool.yaml) · the mailroom's judgement on the office's log]
    "asked to remove a seat already retired, the Pool Manager's robot sends nothing" {
        Carried().use { carried ->
            carried.play() shouldBe true

            val request = carried.submitted(Sender.Script("teamlead", "first-carried-stage"),
                """{"kind": "session-request", "stage": "$CARRIED", "subject": "remove coder-1", "args": {"action": "remove", "seat": "coder-1"}}""")
            carried.lines().filterIsInstance<Delivered>().any { it.id == request } shouldBe true
            carried.lines().filterIsInstance<Message>().filter { it.re?.value == request }.shouldBeEmpty()
        }
    }

    // [the engine's waits: session-request's `expiry`, POOL-10 on assign's · a daemon started on the office's log, its clock]
    "30 minutes after the play, a daemon started on the office's log: what the waits the walk left open do — said, not changed" {
        Carried().use { carried ->
            carried.play() shouldBe true
            val before = carried.lines().size
            val kinds = carried.lines().filterIsInstance<Message>().associate { it.id.value to it.kind }

            carried.clock.pass(Duration.ofMinutes(30).plusSeconds(1))
            val rehearsal = carried.start()
            carried.until { carried.lines().drop(before).count { it is kp.model.Expired } == 3 }
            rehearsal.awaitPlayed(60_000) shouldBe true
            rehearsal.close()

            val after = carried.lines().drop(before)
            println("what a daemon started 30 minutes after the play writes (S3.16 T1, for the hand-off):\n" + after.joinToString("\n") { "- ${carried.told(it)}" })
            // The two remove requests' 30m waits, which no message answers (Amendment 51): each ends in its kind's nudge to the pool.
            // The assign's 15m wait, which the fake coder's `started` — sent, not a reply — never answered: POOL-10 finds coder-1
            // gone, for it has no process, and SEAT-06 takes the retired seat to gone (a Found line of S3.16).
            after.filterIsInstance<kp.model.Expired>().map { "${kinds[it.id]} ${it.rule}" } shouldBe listOf("assign null", "session-request session-request", "session-request session-request")
            after.filterIsInstance<Message>().map { "${it.kind} ${it.from.value}→${it.to.value} (${it.by}) re ${it.re?.value?.let(kinds::get)}" } shouldBe
                listOf("seat-gone pool→teamlead (robot:POOL-10) re assign", "nudge mailroom→pool (expiry:session-request) re session-request", "nudge mailroom→pool (expiry:session-request) re session-request")
            after.filterIsInstance<kp.model.Transition>().map { "${it.machine} ${it.subject} ${it.from}→${it.to} (${it.rule})" } shouldBe listOf("seat coder-1 retired→gone (SEAT-06)")
        }
    }

    // [Player · the office's performers: scripts/build-register.py on the project checkout]
    "a register.rebuild that ends failed on the office ends the run as failed, naming it and its step" {
        Carried().use { carried ->
            // KP's STATUS.md without its frontmatter: scripts/build-register.py fails on it (contracts.md §7).
            carried.office.project.resolve("STATUS.md").writeText("# KP — Keporkak\n")
            git(carried.office.project, "commit", "--quiet", "-am", "KP's STATUS without its frontmatter")

            carried.play() shouldBe false
            carried.stopped() shouldContain Regex("^the walk stops here: walk first-carried-stage step 25 \\(registered · register\\.rebuild\\): " +
                "register\\.rebuild for m-panda-[0-9]+ ended failed — ")
        }
    }

    // [Player · the office's performers: the stage's worktree in kp-toy's main checkout]
    "a worktree.remove that ends failed on the office ends the run as failed, naming it and its step" {
        val office = FixtureOffice()
        // The coder leaves a file of no commit in the stage's worktree: worktree.remove does not remove it (contracts.md §7).
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), leaves = "notes.md")).use { carried ->
            carried.play() shouldBe false
            carried.stopped() shouldContain Regex("^the walk stops here: walk first-carried-stage step 24 \\(removed · worktree\\.remove\\): " +
                "worktree\\.remove for m-panda-[0-9]+ ended failed — .*notes\\.md")
        }
    }

    // [Player · T-19's issue.file, the fixture's GitHub, which files no issue]
    "an operation a seat's own message set going that ends failed ends the run as failed, naming it and that step" {
        val office = FixtureOffice()
        // The reviewer's PASS carries a follow-up: T-19 asks for issue.file, and the fixture's GitHub answers 404.
        Carried(office, reviewer = FakeScripts.reviewer(office, office.folder.resolve("markers").createDirectories(), followUps = listOf("a follow-up"))).use { carried ->
            carried.play() shouldBe false
            carried.stopped() shouldContain Regex("^the walk stops here: walk first-carried-stage step 20 \\(verdict · reviewer-1 · verdict\\): " +
                "issue\\.file for m-panda-[0-9]+ ended failed — ")
        }
    }

    // [Player · `expect: {result: failed}` on the operation's step]
    "an operation its step expects to fail does not end the run" {
        val office = FixtureOffice()
        // The walk as it is, and one step more after the verdict: T-19's issue.file, expected to fail — the reviewer's PASS
        // carries a follow-up, and the fixture's GitHub files no issue.
        val expecting = office.folder.resolve("first-carried-stage.yaml").apply {
            writeText(FIRST_CARRIED_STAGE.readText().replace("- id: merge\n", "- id: filed\n  operation: issue.file\n  request: verdict\n  expect:\n    result: failed\n- id: merge\n"))
        }
        Carried(office, reviewer = FakeScripts.reviewer(office, office.folder.resolve("markers").createDirectories(), followUps = listOf("a follow-up")), walk = expecting).use { carried ->
            carried.play() shouldBe true
            carried.lines().filterIsInstance<Op>().filter { it.op == "issue.file" && it.phase != "requested" }.map { it.phase } shouldBe listOf("failed")
            carried.end() shouldBe "exited; coder-1 retired, reviewer-1 retired; in use 0; each of the walk's messages once"
        }
    }

    // [OnTheOffice.missing · the project checkout's `git status`; `project.commit_push` to the project's remote]
    "the start refuses an uncommitted line under mail/<effort>/_hand/, naming the file, and passes with the office's own log changed" {
        Carried().use { carried ->
            val project = carried.office.project
            // Bora's hand log of the stage, committed; then one more line recorded and not committed.
            val hand = project.resolve("mail/TOY/_hand/p0-s0.2.jsonl").apply { parent.createDirectories(); writeText(HAND_LINE) }
            git(project, "add", "mail/TOY/_hand/p0-s0.2.jsonl")
            git(project, "commit", "--quiet", "-m", "the hand log of TOY/P0/S0.2")
            hand.appendText(HAND_LINE)

            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe
                "nothing is started: the project checkout $project is not clean: M mail/TOY/_hand/p0-s0.2.jsonl"

            git(project, "commit", "--quiet", "-am", "the hand log's second line")
            carried.play(cutAfter = 1) shouldBe null
            carried.office.status(project) shouldContain "mail/"
            carried.play() shouldBe true
            // What kp-merger pushed holds no line the daemon did not write: no path of a hand log.
            git(carried.office.projectRemote.dir, "log", "--author=kp-merger", "--name-only", "--format=", "master").lines().filter { "/_hand/" in it }.shouldBeEmpty()
        }
    }

    // [OnTheOffice.missing, started again · the project checkout's `git status`]
    "started again, a change that is none of the stage's list, the file a step writes: and REGISTER.md is refused, naming it" {
        Carried().use { carried ->
            val project = carried.office.project
            carried.play(cutAfter = 1) shouldBe null

            project.resolve("notes.md").writeText("a note\n")
            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe "nothing is started: the project checkout $project is not clean: ?? notes.md"
            project.resolve("notes.md").deleteExisting()
            // A list of KP's own S0.2 at the project's root is not the list of TOY/P0/S0.2.
            project.resolve("tasks-p0-s0.2-skeleton.md").writeText("# KP-keporkak-P0 · S0.2 — The skeleton\n")
            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe "nothing is started: the project checkout $project is not clean: ?? tasks-p0-s0.2-skeleton.md"
        }
    }

    // [OnTheOffice.missing, a first start · the project checkout's `git status`: a hand log of KP, the walk's stage TOY's]
    "at a first start, a line not committed in the hand log of another effort than the stage's is refused, naming the file" {
        Carried().use { carried ->
            val project = carried.office.project
            // As on dsk: KP's hand log of its own stage committed, and one more line recorded and not committed.
            val hand = project.resolve("mail/KP/_hand/p3-s3.16.jsonl").apply { parent.createDirectories(); writeText(KP_HAND_LINE) }
            git(project, "add", "mail/KP/_hand/p3-s3.16.jsonl")
            git(project, "commit", "--quiet", "-m", "KP's hand log of S3.16")
            hand.appendText(KP_HAND_LINE)
            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe
                "nothing is started: the project checkout $project is not clean: M mail/KP/_hand/p3-s3.16.jsonl"

            // That line committed; a hand log of KP's next stage, its first line recorded and the file never committed.
            git(project, "commit", "--quiet", "-am", "the hand log's second line")
            project.resolve("mail/KP/_hand/p3-s3.17.jsonl").writeText(KP_HAND_LINE)
            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe
                "nothing is started: the project checkout $project is not clean: ?? mail/KP/_hand/p3-s3.17.jsonl"
        }
    }

    // [OnTheOffice.missing, started again · the project checkout's `git status` with the run's own changes; Player.resume]
    "started again after a stop, a line not committed under mail/<effort>/_hand/ is refused, naming the file; committed, the walk goes on to its end" {
        Carried().use { carried ->
            val project = carried.office.project
            val hand = project.resolve("mail/KP/_hand/p3-s3.16.jsonl").apply { parent.createDirectories(); writeText(KP_HAND_LINE) }
            git(project, "add", "mail/KP/_hand/p3-s3.16.jsonl")
            git(project, "commit", "--quiet", "-m", "KP's hand log of S3.16")
            // Stopped after the merge: the list the coder ticked and the office's log changed, neither committed.
            carried.play(cutAfter = 22) shouldBe null

            // Bora records a line between the stop and the start again, and does not commit it.
            hand.appendText(KP_HAND_LINE)
            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe
                "nothing is started: the project checkout $project is not clean: M mail/KP/_hand/p3-s3.16.jsonl"

            git(project, "commit", "--quiet", "-m", "Bora's line", "--", "mail/KP/_hand/p3-s3.16.jsonl")
            carried.play() shouldBe true
            carried.end() shouldBe "exited; coder-1 retired, reviewer-1 retired; in use 0; each of the walk's messages once"
        }
    }

    // [OnTheOffice.missing, started again · the project checkout's `git status`: the list's own folder, toy/]
    "started again, a change in the list's own folder that is not the list is refused, naming it" {
        Carried().use { carried ->
            val project = carried.office.project
            // Stopped after the merge: the list the coder ticked, in toy/, is the run's own change, not yet committed.
            carried.play(cutAfter = 22) shouldBe null
            carried.office.status(project).lines().map { it.trim().substringAfter(' ').trim() }.filterNot { it.startsWith("mail/") } shouldBe listOf("toy/tasks-p0-s0.2-smoke.md")

            project.resolve("toy/plan.md").appendText("\nA line of no commit.\n")
            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe "nothing is started: the project checkout $project is not clean: M toy/plan.md"
            git(project, "checkout", "--quiet", "--", "toy/plan.md")
            project.resolve("toy/notes.md").writeText("a note\n")
            shouldThrow<OnTheOffice.Refusal> { carried.start() }.message shouldBe "nothing is started: the project checkout $project is not clean: ?? toy/notes.md"
        }
    }

    // [Player's writes: · the project checkout's toy/STATUS.md]
    "a writes: step started again on another day, its line already in the file but for the date, appends nothing" {
        Carried().use { carried ->
            carried.play(cutAfter = 22) shouldBe null
            // The play stopped between the stage-exit's STATUS line and its message, on the day before.
            val yesterday = carried.clock.now().atOffset(ZoneOffset.UTC).toLocalDate().minusDays(1)
            val status = carried.office.project.resolve("toy/STATUS.md")
            status.appendText("- **$yesterday — S0.2 exited.** Carried by the daemon on the office (KP S3.5): its log holds every line of it, none recorded by hand.\n")

            carried.play() shouldBe true
            status.readText().lines().filter { "S0.2 exited." in it } shouldBe
                listOf("- **$yesterday — S0.2 exited.** Carried by the daemon on the office (KP S3.5): its log holds every line of it, none recorded by hand.")
        }
    }

    // [Reports · Office.recorded through a writer that throws once, the journal]
    "a report whose write fails is said in the journal and does not hold the reports decided after it" {
        PoolOffice().use { office ->
            val said = CopyOnWriteArrayList<String>()
            // The office's slots_over is the first report written, and its write throws — as a log that cannot be written would.
            val write = { fact: FactRef, value: Datum, stage: String?, evidence: String? ->
                if (fact == FactRef("budget.slots_over", mapOf("dimension" to Datum.Text("office")))) error("the log cannot be written")
                office.office.recorded(fact, value, stage, evidence)
            }
            val reports = Reports(office.office, office.world, office.pool, write, journal = { said += it })

            reports.started()

            office.office.counted().filterIsInstance<Fact>().filter { it.fact == "budget.slots_over" }.map { it.params?.get("dimension").toString() } shouldBe
                listOf("\"subscription\"", "\"effort\"")
            said.single() shouldBe "a report: budget.slots_over(dimension=office) = 0 was not written: java.lang.IllegalStateException: the log cannot be written"
        }
    }
})

/** A line of Bora's hand log, as `just record` writes one. */
private const val HAND_LINE = """{"v":1,"seq":1,"at":"2026-11-28T09:00:00Z","id":"m-hand-000001","kind":"started","from":"coder","to":"teamlead","by":"hand:bora","stage":"TOY/P0/S0.2","subject":"started","args":{}}""" + "\n"

/** A line of Bora's hand log of KP's own stage, as `just record` writes one: another effort than the walk's. */
private const val KP_HAND_LINE = """{"v":1,"seq":1,"at":"2026-11-28T09:00:00Z","id":"m-hand-000001","kind":"started","from":"coder","to":"teamlead","by":"hand:bora","stage":"KP/P3/S3.16","subject":"started","args":{}}""" + "\n"

/** The text of the message's arg [name], or null. */
private fun Message.arg(name: String): String? = (args?.get(name) as? kotlinx.serialization.json.JsonPrimitive)?.content

/** What the last run said when its walk stopped. */
private fun Carried.stopped(): String = said.lastOrNull { it.startsWith("the walk stops here") || it.startsWith("the rehearsal stopped") } ?: "it did not stop: ${said.lastOrNull()}"

/** The evidence the last run wrote, as the rehearsal named it. */
private fun Carried.evidenceText(): String =
    said.last { it.startsWith("the evidence: ") }.removePrefix("the evidence: ").let { java.nio.file.Path.of(it).readText() }

/** The line `just facts` prints of [fact] for the carried stage, as the service reads the office now. */
private fun Carried.fact(fact: String): String {
    val rules = kp.daemon.InForceRules.of(kp.daemon.RuleFiles(office.root).read()).first!!
    return kp.daemon.StageFacts.lines(rules, FIXTURE_OFFICE, office.project, CARRIED, api = office.apps.api).single { it.startsWith("$fact ") }
}

/** How the walk ended on the office: the stage, its seats, the office's slots in use, and whether each scripted message is on the log once. */
private fun Carried.end(): String {
    val log = kp.engine.fold(lines())
    val seats = listOf("coder-1", "reviewer-1").joinToString(", ") { "$it ${log.machine("seat", it)?.state}" }
    val inUse = Regex("in use ([0-9]+)").find(fact("budget.slot_open(dimension=office)"))?.groupValues?.get(1)
    val played = kp.daemon.Walk.read(walk)
    val sent = played.steps.filter { it.who in setOf("teamlead", "pool") && it.text("by") == null }.map { "${it.who} ${it.kind}" }
    val onTheLog = lines().filterIsInstance<Message>().filter { it.by == "script:first-carried-stage" }.map { "${it.from.value} ${it.kind}" }
    return "${log.stage(CARRIED)}; $seats; in use $inUse; " + if (onTheLog == sent) "each of the walk's messages once" else "the walk's messages on the log: $onTheLog"
}

/** A line of the office's log, told as a reader of the hand-off would: what it is and what it is about. */
private fun Carried.told(entry: kp.model.Envelope): String = "seq ${entry.seq} " + when (entry) {
    is Message -> "${entry.kind} ${entry.id.value} ${entry.from.value}→${entry.to.value} (${entry.by})" + (entry.re?.let { " re ${it.value}" } ?: "")
    is kp.model.Expired -> "expired ${entry.id} by ${entry.rule}"
    is Op -> "${entry.op} ${entry.phase} for ${entry.cause}" + (entry.reason?.let { " — $it" } ?: "")
    is Delivered -> "delivered ${entry.id} to ${entry.to}" + (entry.woke?.let { " woke $it" } ?: "")
    is kp.model.Transition -> "transition ${entry.machine} ${entry.subject} ${entry.from}→${entry.to}" + (entry.rule?.let { " ($it)" } ?: "")
    is Fact -> "fact ${entry.fact} ${entry.subject}"
    else -> entry.json["event"]?.toString() ?: "record"
}

/** Waits on the office's log until [done] holds, at most a minute. */
private fun Carried.until(done: () -> Boolean) {
    val end = System.nanoTime() + 60_000_000_000
    while (!done()) {
        check(System.nanoTime() < end) { "it did not happen in 60s:\n" + said.joinToString("\n") }
        Thread.sleep(200)
    }
}

/** [json] submitted as [sender] on the fixture office's log, by hand, on the service as it ran before; the message's id. */
private fun Carried.submitted(sender: Sender, json: String): String {
    val office = Office.start(FIXTURE_OFFICE, office.project, office.root, FactSource { _, _ -> null }, Operations { _, _ -> }, NoSeats, Clock { Instant.now() })
    try {
        return when (val offer = office.submit(sender, Json.parseToJsonElement(json) as JsonObject)) {
            is Offer.Answered -> offer.answer.id
            is Offer.Malformed -> error("not a message: $offer")
        }
    } finally {
        office.close()
    }
}
