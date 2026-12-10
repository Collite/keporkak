package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kp.daemon.answered
import kp.mailroom.Sender
import kp.model.Delivered
import kp.model.Message
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.13 T1 — a restart costs no turn, and the TeamLead is woken to propose (D-167, D-168; contracts.md §2.2, §4.4,
 * Amendments 70 and 71). The seam: S3.5's fixture office started as the service starts ([Serviced]) — the real mailroom,
 * seat API, driver, facts and operations — with S2.1's fake agent as each standing seat; `just stop` and `just run` are
 * [Serviced.stop] and [Serviced.start]. A seat's turn is seen at the driver: each `session/prompt` its fake agent received.
 * The toy's stage `TOY/P0/S0.2` is planned after `—`: with its list in the project checkout it can be proposed, without it
 * not ([withoutTheList]).
 */
class ARestartCostsNoTurnSpec : StringSpec({
    // [Seats.reseat: a prompt only for a seat in a turn or with mail that wakes · seat-gone and re-seated to the board, the TeamLead's copy quiet]
    "stopped and started with three standing seats that have nothing to read: each is gone and re-seated in the log, and no seat takes a turn; the TeamLead's copies wait unread".config(timeout = 10.minutes) {
        restarting(withoutTheList = true).use { s ->
            s.start()
            s.standingIdle()
            val before = s.prompts()
            val seq = s.lines().size
            s.stop()
            s.start()
            s.until("the three standing seats re-seated") { STANDING.all { (seat, _) -> s.after(seq).any { it.kind == "re-seated" && it.arg("seat") == seat } } }
            s.standingIdle()
            Thread.sleep(SETTLE)
            // Each gone and re-seated, on the log; neither kind wakes anybody: addressed to the board, the TeamLead's copy quiet.
            STANDING.forEach { (seat, _) -> s.after(seq).count { it.kind == "seat-gone" && it.arg("seat") == seat } shouldBe 1 }
            s.after(seq).filter { it.kind in setOf("seat-gone", "re-seated") }.map { it.to.value }.distinct() shouldBe listOf("board")
            s.woke(seq).shouldBeEmpty()
            s.prompts() shouldBe before
            s.running!!.office.unread("teamlead-1").map { it.kind }.toSet() shouldBe setOf("seat-gone", "re-seated")
        }
    }

    // [Seats.reseat: Office.waking — mail that is not a quiet copy]
    "with one unread message that is not a quiet copy, that seat alone is prompted, its mail replayed".config(timeout = 10.minutes) {
        restarting(withoutTheList = true).use { s ->
            s.start()
            s.standingIdle()
            val before = s.prompts()
            s.stop()
            val sent = s.byHand(Sender.Seat("principal-1"), PARALLELISM)
            s.start()
            s.until("teamlead-1 prompted once more") { s.prompts().getValue("teamlead-1") > before.getValue("teamlead-1") }
            s.standingIdle()
            Thread.sleep(SETTLE)
            s.prompts() shouldBe before + ("teamlead-1" to before.getValue("teamlead-1") + 1)
            s.lastPrompt("teamlead-1").let { prompt -> (FakeScripts.RE_SEATED in prompt && "Mail $sent: parallelism from principal" in prompt) shouldBe true }
        }
    }

    // [S4.16 T7 · Seats.reseat: a seat it prompts is busy from the moment its session is up — no delivery's wake meets the replay]
    "with one unread message that is not a quiet copy, the mailroom told the seat is idle while its re-seat's session is up and its prompt not yet sent wakes nobody: the replay is its one prompt".config(timeout = 10.minutes) {
        val restarted = java.util.concurrent.atomic.AtomicBoolean(false)
        // What a delivery to the TeamLead does at that moment — a quiet copy of another seat's seat-gone or re-seated, say:
        // the mailroom is told, and wakes the seat with its oldest unread mail that is not a quiet copy if the seat is idle.
        val hold = object : kp.daemon.seats.Seated.Hold {
            override fun opened(seat: String, office: kp.daemon.Office) {
                if (seat == "teamlead-1" && restarted.get()) office.idle(seat)
            }
        }
        restarting(withoutTheList = true, hold = hold).use { s ->
            s.start()
            s.standingIdle()
            val before = s.prompts()
            s.stop()
            val sent = s.byHand(Sender.Seat("principal-1"), PARALLELISM)
            val seq = s.lines().size
            restarted.set(true)
            s.start()
            s.until("teamlead-1 prompted once more") { s.prompts().getValue("teamlead-1") > before.getValue("teamlead-1") }
            s.standingIdle()
            Thread.sleep(SETTLE)
            s.lines().drop(seq).filterIsInstance<kp.model.Op>().filter { it.op == "seat.wake" && it.cause == sent }.map { "${it.op} ${it.phase}" } shouldBe emptyList()
            s.prompts() shouldBe before + ("teamlead-1" to before.getValue("teamlead-1") + 1)
            (FakeScripts.RE_SEATED in s.lastPrompt("teamlead-1")) shouldBe true
        }
    }

    // [Seats: a turn marked in flight, kept across the stop; Seats.reseat prompts it]
    "a seat whose process ended in a turn is prompted at the start".config(timeout = 10.minutes) {
        val release = Path.of(System.getProperty("java.io.tmpdir")).resolve("kp-s4.13-never-${System.nanoTime()}")
        restarting(withoutTheList = true, holdOn = "parallelism from principal" to release).use { s ->
            s.start()
            s.standingIdle()
            s.send(Sender.Seat("principal-1"), PARALLELISM)
            s.until("teamlead-1 in its turn on the parallelism") { s.running!!.seated.seats.busy("teamlead-1") }
            val before = s.prompts()
            s.stop()
            s.start()
            s.until("teamlead-1 prompted at its re-seat") { s.prompts().getValue("teamlead-1") > before.getValue("teamlead-1") }
            Thread.sleep(SETTLE)
            s.prompts() shouldBe before + ("teamlead-1" to before.getValue("teamlead-1") + 1)
            (FakeScripts.RE_SEATED in s.lastPrompt("teamlead-1")) shouldBe true
        }
    }

    // [Seats.reseat: mail that is not a quiet copy, arriving while the session loads — review-048 B1]
    "a message that is not a quiet copy, arriving while an idle seat's re-seat loads its session, prompts the seat once the re-seat ends".config(timeout = 10.minutes) {
        val loaded = Path.of(System.getProperty("java.io.tmpdir")).resolve("kp-s4.13-loaded-${System.nanoTime()}")
        restarting(withoutTheList = true, loadHold = loaded).use { s ->
            try {
                s.start()
                s.standingIdle()
                val before = s.prompts()
                s.stop()
                s.start()
                // The TeamLead had nothing to read: its re-seat sends no prompt, and its session is still loading when the mail comes.
                s.until("teamlead-1's session held in its load") { s.agents.received("teamlead-1").any { it.text("event") == "load_hold" } }
                val sent = s.send(Sender.Seat("principal-1"), PARALLELISM)
                loaded.writeText("")
                s.until("teamlead-1 prompted with the parallelism") { s.prompts().getValue("teamlead-1") > before.getValue("teamlead-1") }
                s.standingIdle()
                Thread.sleep(SETTLE)
                s.prompts() shouldBe before + ("teamlead-1" to before.getValue("teamlead-1") + 1)
                ("Mail $sent: parallelism from principal" in s.lastPrompt("teamlead-1")) shouldBe true
                s.running!!.office.unread("teamlead-1").map { it.id.value }.contains(sent) shouldBe false
            } finally {
                loaded.writeText("")
            }
        }
    }

    // [Reports.seated → plan.proposable · TL-1 · Seats.robotWake kept while the re-seat is in flight (Amendment 71)]
    "at a start that finds a stage to propose, TL-1 wakes the TeamLead's seat in propose once, after its re-seat".config(timeout = 10.minutes) {
        restarting(withoutTheList = false).use { s ->
            s.start()
            // The first start finds the stage to propose too: its own TL-1 wake is counted once it has ended, else a prompt that
            // lands after the count and before the stop is taken for a second wake (the module's whole run, `just many` 18 of 20).
            s.until("the first start's TL-1 wake ended") { s.wakeResults(0).isNotEmpty() }
            s.standingIdle()
            val seq = s.lines().size
            val before = s.prompts()
            s.stop()
            s.start()
            s.until("the TeamLead woken to propose") { s.prompts().getValue("teamlead-1") > before.getValue("teamlead-1") }
            s.standingIdle()
            Thread.sleep(SETTLE)
            s.prompts() shouldBe before + ("teamlead-1" to before.getValue("teamlead-1") + 1)
            s.lastPrompt("teamlead-1").lines().first() shouldBe "Wake TL-1: your mode propose."
            s.wakeResults(seq) shouldBe listOf("ok")
        }
    }

    // [S4.17 T6, #98 item 1 · Seats.opening: a wake kept after a no-prompt re-seat's last look is performed once the re-seat ends]
    "a robot's wake that comes as a no-prompt re-seat ends — after its look for kept wakes, before the seat leaves opening — reaches the seat once the re-seat has ended".config(timeout = 10.minutes) {
        val armed = java.util.concurrent.atomic.AtomicReference<(kp.daemon.Office) -> Unit>()
        val hold = object : kp.daemon.seats.Seated.Hold {
            override fun reseated(seat: String, office: kp.daemon.Office) {
                if (seat != "teamlead-1") return
                // The re-seat's own look for a kept wake runs on the seats' worker: it is given time to run first.
                Thread.sleep(SETTLE)
                armed.getAndSet(null)?.invoke(office)
                // The robot's wake is taken on the seats' worker too: the re-seat is held while it is, so that it finds the
                // seat still opening and keeps the wake.
                Thread.sleep(SETTLE)
            }
        }
        restarting(withoutTheList = true, hold = hold).use { s ->
            s.start()
            s.standingIdle()
            val before = s.prompts()
            s.stop()
            // At the TeamLead's re-seat's end the plan gains a stage to propose: TL-1 asks its wake while the seat is opening.
            // The list is taken away again once TL-1 has fired: the watch then reads no change and fires it no second time,
            // so nothing but the re-seat's end can perform the wake kept.
            armed.set { office ->
                s.office.list.writeText(s.list)
                office.changed(kp.engine.FactRef("plan.proposable", mapOf("effort" to kp.engine.Datum.Text("TOY"))), kp.engine.Datum.of(1))
                s.office.list.deleteExisting()
            }
            val seq = s.lines().size
            s.start()
            s.until("the TeamLead woken to propose") { s.prompts().getValue("teamlead-1") > before.getValue("teamlead-1") }
            // The wake kept at the re-seat's end is performed, not left waiting: every robot's wake asked has its result —
            // a later firing of TL-1, the watch's, may wake the seat as well, so the prompt alone does not show it.
            s.until("every robot's wake asked since the stop has its result") { s.wakesAsked(seq) > 0 && s.wakeResults(seq).size == s.wakesAsked(seq) }

            s.wakeResults(seq).distinct() shouldBe listOf("ok")
            s.agents.received("teamlead-1").filter { it.text("event") == "session/prompt" }.map { it.text("text")!!.lines().first() } shouldContain "Wake TL-1: your mode propose."
        }
    }

    // [Reports.watched → plan.proposable 0 → 1 · TL-1 · Seats.robotWake kept while the seat is in a turn (Amendment 71)]
    "the count rises while the TeamLead is in a turn: TL-1's wake reaches it once, when that turn ends".config(timeout = 10.minutes) {
        val release = Path.of(System.getProperty("java.io.tmpdir")).resolve("kp-s4.13-release-${System.nanoTime()}")
        restarting(withoutTheList = true, holdOn = "parallelism from principal" to release).use { s ->
            s.start()
            s.standingIdle()
            val seq = s.lines().size
            s.send(Sender.Seat("principal-1"), PARALLELISM)
            s.until("teamlead-1 in its turn on the parallelism") { s.running!!.seated.seats.busy("teamlead-1") }
            val before = s.prompts()
            s.office.list.writeText(s.list)
            s.until("plan.proposable reported 1 and TL-1's wake asked", seconds = 60) {
                s.clock.pass(Duration.ofSeconds(30))
                s.wakesAsked(seq) == 1
            }
            Thread.sleep(SETTLE)
            s.prompts() shouldBe before
            release.writeText("go\n")
            s.until("the TeamLead woken to propose") { s.prompts().getValue("teamlead-1") > before.getValue("teamlead-1") }
            s.standingIdle()
            Thread.sleep(SETTLE)
            s.prompts() shouldBe before + ("teamlead-1" to before.getValue("teamlead-1") + 1)
            s.lastPrompt("teamlead-1").lines().first() shouldBe "Wake TL-1: your mode propose."
            s.wakeResults(seq) shouldBe listOf("ok")
        }
    }
}) {
    private companion object {
        /** What the daemon is given to do what follows a start before a spec says nothing more happened. */
        const val SETTLE = 3000L
        const val PARALLELISM = """{"kind": "parallelism", "to": "teamlead-1", "subject": "the wave", "args": {"stages": ["TOY/P0/S0.2"], "wave": "1"}}"""
    }
}

/**
 * The fixture office's service, its TeamLead proposing nothing; [withoutTheList], the toy's list taken out of the project checkout;
 * [loadHold], the TeamLead's session load held until that file exists.
 */
private fun restarting(withoutTheList: Boolean, holdOn: Pair<String, Path>? = null, loadHold: Path? = null, hold: kp.daemon.seats.Seated.Hold? = null): Serviced {
    val office = FixtureOffice(standing = true)
    val markers = office.folder.resolve("markers").createDirectories()
    val teamlead = FakeScripts.teamlead(office, markers, proposes = false).let { script -> holdOn?.let { (prompt, until) -> holding(script, prompt, until) } ?: script }
        .let { script -> loadHold?.let { JsonObject(Json.parseToJsonElement(script).jsonObject + ("load_hold" to JsonPrimitive(it.toString()))).toString() } ?: script }
    listText[office] = office.list.readText()
    if (withoutTheList) office.list.deleteExisting()
    return Serviced(office, mapOf("teamlead-1" to teamlead), hold = hold)
}

/** The toy's list as the fixture cut it: what a spec writes back. */
private val listText = java.util.concurrent.ConcurrentHashMap<FixtureOffice, String>()

private val Serviced.list: String get() = listText.getValue(office)

/** [script] whose every turn first holds, when its prompt holds [prompt], until [until] exists. */
private fun holding(script: String, prompt: String, until: Path): String {
    val parsed = Json.parseToJsonElement(script).jsonObject
    val hold = buildJsonObject { put("do", "hold"); put("until", until.toString()); put("if_prompt", prompt) }
    fun turns(key: String) = JsonArray(parsed.getValue(key).jsonArray.map { turn -> JsonArray(listOf(hold) + turn.jsonArray) })
    return JsonObject(parsed + mapOf("turns" to turns("turns"), "loaded_turns" to turns("loaded_turns"))).toString()
}

/**
 * Waits until the three standing seats are ready, each with a session and no turn in flight, none holding mail that wakes it,
 * and every `seat.wake` the log asked has its result: a start's own wakes — the TeamLead's with the last `session-report`,
 * TL-1's — are counted, not met after the count (`just many`: a first start's wake not yet asked when the seats looked idle).
 */
private fun Serviced.standingIdle() = until("the three standing seats ready and idle, every wake asked ended") {
    val wakes = lines().filterIsInstance<kp.model.Op>().filter { it.op == "seat.wake" }
    STANDING.all { (seat, _) ->
        fold().machine("seat", seat)?.state == "ready" && running!!.seated.seats.session(seat) != null && !running!!.seated.seats.busy(seat) && !running!!.office.waking(seat)
    } && wakes.count { it.phase == "requested" } == wakes.count { it.phase != "requested" }
}

/** How many prompts each standing seat's fake agent has received, every start's. */
private fun Serviced.prompts(): Map<String, Int> = STANDING.associate { (seat, _) -> seat to agents.received(seat).count { it.text("event") == "session/prompt" } }

/** The last prompt [seat]'s fake agent received. */
private fun Serviced.lastPrompt(seat: String): String = agents.received(seat).last { it.text("event") == "session/prompt" }.text("text")!!

/** The messages after the log's first [seq] lines. */
private fun Serviced.after(seq: Int): List<Message> = lines().drop(seq).filterIsInstance<Message>()

/** The seats a delivery after the log's first [seq] lines woke. */
private fun Serviced.woke(seq: Int): List<String> = lines().drop(seq).filterIsInstance<Delivered>().flatMap { it.woke.orEmpty() }

/** How many robot's wakes were asked after the log's first [seq] lines. */
private fun Serviced.wakesAsked(seq: Int): Int = lines().drop(seq).filterIsInstance<kp.model.Op>().count { it.op == "seat.wake" && it.phase == "requested" && it.with?.get("role") != null }

/** How each robot's wake asked after the log's first [seq] lines ended. */
private fun Serviced.wakeResults(seq: Int): List<String> {
    val asked = lines().drop(seq).filterIsInstance<kp.model.Op>().filter { it.op == "seat.wake" && it.phase == "requested" && it.with?.get("role") != null }.map { it.cause }.toSet()
    return lines().drop(seq).filterIsInstance<kp.model.Op>().filter { it.op == "seat.wake" && it.phase != "requested" && it.cause in asked }.map { it.phase }
}

/** [json] submitted as [sender] while the service runs. */
private fun Serviced.send(sender: Sender, json: String): String =
    running!!.office.submit(sender, Json.parseToJsonElement(json) as JsonObject).answered().id!!

/** [json] submitted as [sender] on the office while the service is stopped, as the service would have taken it. */
private fun Serviced.byHand(sender: Sender, json: String): String {
    val office = kp.daemon.Office.start(FIXTURE_OFFICE, office.project, office.root, kp.mailroom.FactSource { _, _ -> null }, kp.mailroom.Operations { _, _ -> }, kp.daemon.NoSeats,
        kp.mailroom.Clock { java.time.Instant.now() })
    return try { office.submit(sender, Json.parseToJsonElement(json) as JsonObject).answered().id!! } finally { office.close() }
}

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
