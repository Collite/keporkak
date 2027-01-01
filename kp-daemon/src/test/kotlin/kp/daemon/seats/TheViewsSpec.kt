package kp.daemon.seats

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kp.daemon.KpCommands
import kp.daemon.Out
import kp.daemon.Peer
import kp.daemon.Request
import kp.daemon.undated
import java.nio.file.Path
import java.time.Duration
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * KP/P5/S5.16 — the views (contracts.md §13 "For S5.16", Amendment 127; kb/contracts.md §2 to §5): the table's five kinds, each
 * printed as text by `kp` and written as a frame by `kp view` and the feed from one row function (T2, T11); the Admin's two wishes
 * (T4); `kp seats`, `kp plan` (T5), `kp messages` (T6), `kp transcript` (T7), `kp view` (T8) and `kp feed` (T9). The office is the
 * service's, as AfterTheFourthWaveSpec composes it: a stage building with a coder on it, a seat of no stage, a retired seat, a ticket
 * and a message told to Bora; its time zone the spec's own, never the machine's.
 */
class TheViewsSpec : StringSpec({
    "T4: an inbox line begins with its message's date and time in the office's zone — the same in kp inbox, kp inbox --follow and the view" {
        Views().use { v ->
            val (ticket, told) = v.items()
            v.kp("inbox").lines.filter { "#$ticket ·" in it || it.contains("$told ·") }.map { it.take(14) } shouldBe listOf("11-25 09:00 · ", "11-25 09:00 · ")
            v.kp("inbox", zone = ZoneId.of("Asia/Tokyo")).lines.first() shouldStartWith "11-25 18:00 · #$ticket · B · ruling-request · $S1 · from teamlead"
            val followed = v.follow("inbox", "--follow").also { v.until("the inbox followed") { it.lines.size >= 2 } }
            followed.gone = true
            followed.lines.first() shouldStartWith "11-25 09:00 · #$ticket · "
            val view = v.kp("view", "inbox").frames.single().view()
            view.rows().map { it.line() } shouldBe v.kp("inbox").lines.filter { !it.startsWith("   ") }
        }
    }

    "T4: a seat's line in kp status and in the view seats names its stage; a seat of no stage names none" {
        Views().use { v ->
            val status = v.kp("status").lines
            val coder = v.office.office.state.machine("seat", "coder-1")!!.state
            status shouldContain "seat coder-1: $coder · $S1"
            status shouldContain "seat principal-1: ${v.office.office.state.machine("seat", "principal-1")!!.state}"
            v.kp("seats").lines.drop(1) shouldBe status.filter { it.startsWith("seat ") }
        }
    }

    "S5.17 T3 (P5 retro item 15): a seat whose start failed says so on its line in kp status and in the view seats, with the reason, and the TeamLead's nudge names the seat and the reason — the case of 28 December, no worktree" {
        Views(stages = mapOf(S1 to "assigned")).use { v ->
            // The stage's worktree is not there — on 28 December the seat was asked for before the approval that makes it.
            v.office.roots.worktrees.resolve(Seats.worktree(S1)!!).toFile().deleteRecursively() shouldBe true
            val report = v.office.report("coder-5", "coder", S1, v.office.request("coder-5", "coder", S1, "junior"))
            report.status shouldBe kp.mailroom.Status.DELIVERED
            v.until("coder-5's start failed") { v.office.ops("seat.start").any { it.phase == "failed" } }
            val reason = v.office.ops("seat.start").single { it.phase == "failed" }.reason!!
            reason shouldContain "does not exist: creating it is worktree.create's"

            val line = v.kp("status").lines.single { it.startsWith("seat coder-5: ") }
            line shouldBe "seat coder-5: provisioned · $S1 · start failed: $reason"
            v.kp("seats").lines shouldContain line
            v.kp("view", "seats").frames.single().view().rows().map { it.line() } shouldContain line

            val nudge = v.office.lines().filterIsInstance<kp.model.Message>().single { it.kind == "nudge" && it.plainArgs["rule"] == "SEAT-67" }
            listOf(nudge.to.value, nudge.plainArgs["seat"], nudge.plainArgs["reason"]) shouldBe listOf("teamlead", "coder-5", reason)
        }
    }

    "S5.17 T7 (P5 retro items 5, 8): a ruling-request reads, in kp inbox and in kp show, in its form's order — what happened, the work, the lines to type, what he will see, what not to do — then its default and citation" {
        Views().use { v ->
            val asked = v.office.send("teamlead", "ruling-request", """{"happened": "S3.1 passed, then master moved; I asked its coder to take master in twice", "work": "fine: it passed twice",
                "type": ["kp rule <ticket> wait", "kp status KP/P3/S3.1"], "after": "I send take-master once more", "not": "do not merge by hand", "default": "wait", "citation": "T-116"}""", S1)
            asked.status shouldBe kp.mailroom.Status.DELIVERED
            val ticket = kp.daemon.ticketOf(v.office.lines(), asked.id)
            val form = listOf("   what happened: S3.1 passed, then master moved; I asked its coder to take master in twice", "   the work: fine: it passed twice",
                "   type, in this order:", "      kp rule <ticket> wait", "      kp status KP/P3/S3.1", "   you will see: I send take-master once more",
                "   do not: do not merge by hand", "   default: wait", "   citation: T-116")
            val inbox = v.kp("inbox").lines
            val at = inbox.indexOfFirst { "#$ticket ·" in it }
            inbox.subList(at + 2, at + 2 + form.size) shouldBe form
            val shown = v.kp("show", "$ticket").lines
            shown.subList(1, 2 + form.size) shouldBe listOf("the request:") + form
        }
    }

    "T5, T11: kp seats and kp plan print their view by §4's rule — the title, then each row's line, or empty — as the fed view has it" {
        Views().use { v ->
            for (kind in listOf("seats", "plan", "messages")) {
                val fed = v.kp("view", kind).frames.single().view()
                v.kp(kind).lines shouldBe listOf(fed.text("title")) + fed.rows().map { it.line() }.ifEmpty { listOf(fed.text("empty")) }
            }
            val seats = v.kp("view", "seats").frames.single().view().rows()
            seats.map { it.text("transcript") } shouldBe seats.map { it.text("key") }
            seats.first().words("enter") shouldBe listOf("transcript", "coder-1")
            val plan = v.kp("view", "plan").frames.single().view().rows()
            plan.single { it.text("key") == S1 }.let { row ->
                row.line() shouldBe "   $S1 · A stage · ${v.office.office.state.machine("stage", S1)!!.state}"
                row.words("enter") shouldBe listOf("run", "status", S1)
            }
            plan.single { it.text("key") == S2 }.line() shouldBe "   $S2 · A stage · planned"
            plan.filter { it.text("key") == null }.map { it.line() } shouldContainAll listOf("KP · 3 stages", "KP/P3 · 1 of 3 exited")
        }
        Views(empty = true).use { v ->
            v.kp("seats").lines shouldBe listOf("seats · 0", "no seat is in use")
            v.kp("messages").lines shouldBe listOf("messages · 0", "the log holds no message")
            v.kp("inbox").lines shouldBe listOf("nothing waits for Bora")
            v.kp("view", "stages").frames.single().view().let { it.text("title") to it.text("empty") } shouldBe ("stages · 0" to "no stage is live")
        }
    }

    "T11: inbox and stages are the rows kp inbox and kp status print, from the same row function: each row's line in order, or empty" {
        Views().use { v ->
            v.items()
            val inbox = v.kp("view", "inbox").frames.single().view()
            v.kp("inbox").lines.filter { !it.startsWith("   ") } shouldBe inbox.rows().map { it.line() }
            val stages = v.kp("view", "stages").frames.single().view()
            v.kp("status").lines.filter { it.startsWith("stage ") } shouldBe stages.rows().map { it.line() }
            stages.rows().map { it.text("key") } shouldBe listOf(S1, S2)
            inbox.text("title") shouldBe "inbox · 2"
        }
    }

    "T6: kp messages — the newest 200, newest first (S5.5 T13), one line each; --before gives those before a key; --match those whose seat, kind or stage holds the text" {
        Views().use { v ->
            repeat(205) { n -> v.office.send("teamlead", "status-report", """{"doing_now": "report $n", "after_approval": "nothing"}""", null) }
            val all = v.office.messages("status-report")
            val text = v.kp("messages").lines
            text shouldHaveSize 201
            text[1] shouldStartWith "11-25 09:00 · ${all.last()} · status-report · teamlead → bora · no stage · status-report"
            val view = v.kp("view", "messages").frames.single().view()
            view["shown"]!!.jsonArray.map { it.jsonPrimitive.long } shouldBe listOf(200L, view.text("title")!!.substringAfter("· ").toLong())
            view.rows().first().words("enter") shouldBe listOf("view", "message", all.last())
            view.rows().first().words("prints") shouldBe listOf("show", all.last())
            val before = v.kp("view", "messages", "--before", all[10]).frames.single().view()
            before.rows().first().text("key") shouldBe all[9]
            // The log's order, not the ids': the fixture's own messages are older than their numbers say.
            val logOrder = v.office.lines().filterIsInstance<kp.model.Message>().map { it.id.value }
            before.rows().map { it.text("key")!! }.let { keys -> keys shouldBe keys.sortedByDescending(logOrder::indexOf) }
            v.kp("messages", "--match", "no-such-word").lines shouldBe listOf("messages · 0", "no message matches no-such-word")
            v.kp("messages", "--match", "principal").lines.drop(1).forEach { it.contains("principal") shouldBe true }
            v.kp("messages", "--before", "m-panda-999999").let { it.code to it.lines } shouldBe (1 to listOf("kp: the log holds no message m-panda-999999"))
        }
    }

    "T7: kp transcript — escaped as kp show escapes, --tail the last n, --follow each whole line as it is written and never half of one; no such seat exit 1; none yet, or retired, one line" {
        Views().use { v ->
            val file = v.transcripts.createDirectories().resolve("coder-1.log")
            file.writeText((1..600).joinToString("") { "2026-11-25T09:00:00Z coder-1 line $it\n" } + "2026-11-25T09:00:01Z coder-1 a bell \u0007\n")
            v.kp("transcript", "coder-1").lines.let { it.size shouldBe 601; it.last() shouldBe "2026-11-25T09:00:01Z coder-1 a bell \\u0007" }
            v.kp("transcript", "coder-1", "--tail", "2").lines shouldBe listOf("2026-11-25T09:00:00Z coder-1 line 600", "2026-11-25T09:00:01Z coder-1 a bell \\u0007")
            val followed = v.follow("transcript", "coder-1", "--follow")
            v.until("the last 500 lines") { followed.lines.size == 500 }
            file.appendText("2026-11-25T09:00:02Z coder-1 half")
            Thread.sleep(700)
            followed.lines.size shouldBe 500
            file.appendText(" and the rest\n")
            v.until("the whole line") { followed.lines.size == 501 }
            followed.lines.last() shouldBe "2026-11-25T09:00:02Z coder-1 half and the rest"
            followed.gone = true
            v.until("the follower ended") { followed.code != null }
            v.kp("transcript", "nobody-9").let { it.code to it.lines } shouldBe (1 to listOf("kp: the office holds no seat nobody-9 — kp seats lists those in use"))
            v.kp("transcript", "principal-1").let { it.code to it.lines } shouldBe (0 to listOf("seat principal-1 has written no transcript yet"))
            v.kp("transcript", "coder-3").let { it.code to it.lines } shouldBe (0 to listOf("seat coder-3 is retired: its transcript is no longer written"))
        }
    }

    "T8: kp view — one view frame and the end: an item's lines, a message's lines; no such view or key, exit 1 with one text line" {
        Views().use { v ->
            val (ticket, told) = v.items()
            v.kp("view", "item", "#$ticket").let { ran ->
                ran.code shouldBe 0
                val lines = ran.frames.single().view()["lines"]!!.jsonArray.map { it.jsonPrimitive.content }
                undated(lines.first()) shouldStartWith "#$ticket · B · ruling-request"
                lines shouldContain "   kp show $ticket"
                lines shouldContain "subject: ruling-request"
                ran.frames.single().view()["rows"] shouldBe null
            }
            v.kp("view", "item", told).frames.single().view()["lines"]!!.jsonArray.size shouldBeGreaterThanOrEqual 5
            v.kp("view", "message", told).frames.single().view()["lines"]!!.jsonArray.first().jsonPrimitive.content shouldStartWith "$told · status-report"
            // S5.6 T8: `holds` is a view since, and S5.5 T10's `budgets`; a view no office has is still refused so.
            v.kp("view", "gauges").let { it.code to it.lines.single() } shouldBe
                (1 to "kp: no view gauges — the views are inbox, stages, seats, messages, plan, holds, budgets, settings, item <key>, message <id>, hold <key>, budget <name> [<subject>]")
            v.kp("view", "item", "#999").let { it.code to it.frames.size } shouldBe (1 to 0)
            v.kp("view", "message", "m-panda-999999").code shouldBe 1
        }
    }

    "T9, T11: kp feed — hello, a head, each view whole; a head at every beat and with every change; a view again only when it changed, never with a seq above the last head's; presence is read, never moved" {
        Views(beat = Duration.ofMillis(400), pace = Duration.ofMillis(100)).use { v ->
            // Bora away first: a read that counted as his acting, under sudo, would bring him back (S5.16: none of the six does).
            v.office.office.submit(kp.mailroom.Sender.Bora(signed = true), kp.daemon.json("""{"kind": "away"}"""))
            v.until("Bora away") { v.office.office.state.presence("bora") == "absent" }
            val presence = v.presence()
            val feed = v.follow("feed", peer = Peer(Peer.ROOT))
            v.until("hello, a head and the eight views") { feed.frames.size >= 10 }
            val hello = feed.frames.first()["hello"]!!.jsonObject
            hello["kinds"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("inbox", "stages", "seats", "messages", "plan", "holds", "budgets", "settings")
            hello["first"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("inbox", "stages")
            hello["goes"]!!.jsonObject shouldBe JsonObject(mapOf("inbox" to JsonPrimitive("first"), "stages" to JsonPrimitive("first")))
            hello["beat"]!!.jsonPrimitive.content shouldBe "0s"
            val head = feed.frames[1]["head"]!!.jsonObject
            head["sitting"] shouldBe JsonObject(mapOf("gives" to JsonPrimitive(false), "reason" to JsonPrimitive("this office gives no sitting yet")))
            head["line"]!!.jsonPrimitive.content shouldBe v.kp("status").lines[0]
            head["presence"]!!.jsonPrimitive.content shouldBe v.kp("status").lines[1]
            head["counts"]!!.jsonPrimitive.content shouldBe "0 tickets · 0 told · 2 stages · 2 seats"
            feed.frames.drop(2).take(8).map { it["view"]!!.jsonObject["name"]!!.jsonPrimitive.content } shouldBe listOf("inbox", "stages", "seats", "messages", "plan", "holds", "budgets", "settings")

            // Beats with no change: heads of one seq in a row. (The office is live — its seats' facts move it on their own — so
            // the quiet beats are found where they come, not assumed at a moment; a view the pace held back may follow its head.)
            v.until("two heads of one seq in a row") { quietBeats(feed.frames.drop(9)).isNotEmpty() }

            // A run of changes: each view again whose content changed, none above the last head's seq.
            v.items()
            // KP S5.5: the TeamLead's fifth report of the day turns its light on — its budget-light is one more line of the inbox.
            repeat(5) { n -> v.office.send("teamlead", "status-report", """{"doing_now": "$n", "after_approval": "nothing"}""", null) }
            v.until("the inbox with both items fed") { feed.frames.any { it.viewOrNull().text("title") == "inbox · 8" } }
            var last = 0L
            feed.frames.forEach { frame ->
                frame["head"]?.let { last = it.jsonObject["seq"]!!.jsonPrimitive.long }
                frame["view"]?.let { (it.jsonObject["seq"]!!.jsonPrimitive.long <= last) shouldBe true }
            }
            // A view is written again only when its content is not what this connection last wrote of it.
            feed.frames.mapNotNull { it.viewOrNull() }.groupBy { it.text("name") }.forEach { (kind, written) ->
                written.map { JsonObject(it - "seq") }.zipWithNext().forEach { (before, after) -> withClue("$kind written again unchanged") { (before != after) shouldBe true } }
            }
            feed.gone = true
            v.until("the feed ended") { feed.code != null }
            v.presence() shouldBe presence
        }
    }

    "T10: at most eight feeds and followed transcripts at once — a ninth is refused in one text line, exit 1; when one ends, the next is served" {
        Views().use { v ->
            v.transcripts.createDirectories().resolve("coder-1.log").writeText("2026-11-25T09:00:00Z coder-1 one\n")
            val open = List(4) { v.follow("feed") } + List(4) { v.follow("transcript", "coder-1", "--follow") }
            v.until("eight served") { open.all { it.frames.isNotEmpty() || it.lines.isNotEmpty() } }
            v.kp("feed").let { it.code to it.lines } shouldBe (1 to listOf("kp: the office serves 8 feeds and followed transcripts at once, and they are all open; try again when one ends"))
            v.kp("transcript", "coder-1", "--follow").code shouldBe 1
            open.first().gone = true
            v.until("the first ended") { open.first().code != null }
            val next = v.follow("feed")
            v.until("the next served") { next.frames.isNotEmpty() }
            (open.drop(1) + next).forEach { it.gone = true }
            v.until("all ended") { (open + next).all { it.code != null } }
        }
    }
})

private const val S1 = "KP/P3/S3.1"
private const val S2 = "KP/P3/S3.2"
/** A stage that has ended: in the plan, and in no view of the live stages. */
private const val S3 = "KP/P3/S3.3"

/** The office of the views' specs ([ServiceOffice]): [empty], none of its stages and seats. */
private class Views(empty: Boolean = false, private val beat: Duration = Duration.ofSeconds(5), private val pace: Duration = Duration.ofSeconds(1),
    /** S5.17 T3: an office of these stages alone, and no seat. */
    stages: Map<String, String>? = null) : AutoCloseable {
    val office = if (empty) ServiceOffice(emptyMap()) else if (stages != null) ServiceOffice(stages) else ServiceOffice(
        mapOf(S1 to "building", S2 to "planned", S3 to "exited"),
        seats = listOf(SeatAt("coder-1", "coder", S1, "junior", "idle"), SeatAt("principal-1", "principal", null, null, "idle"), SeatAt("coder-3", "coder", S1, "junior", "retired")),
    )
    val transcripts: Path = office.folder.resolve("transcripts")

    private fun commands(zone: ZoneId) = KpCommands(office.office, office.world.view, transcripts = transcripts, zone = zone, beat = beat, pace = pace)
    private val utc = commands(ZoneOffset.UTC)

    /** A ticket — a ruling-request about [S1] — and a message told to Bora, about no stage. */
    fun items(): Pair<Long, String> {
        val asked = office.send("teamlead", "ruling-request", """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": "D-1"}""", S1)
        val told = office.send("teamlead", "status-report", """{"doing_now": "the views", "after_approval": "nothing"}""", null)
        return kp.daemon.ticketOf(office.lines(), asked.id) to told.id
    }

    fun kp(vararg words: String, zone: ZoneId? = null, peer: Peer = Peer("bora")): Ran {
        val out = Ran()
        out.code = (if (zone == null) utc else commands(zone)).run(Request(words.first(), words.drop(1), tty = false), peer, out)
        return out
    }

    /** `kp <words>` on a thread of its own, its lines and frames read as they come; [Ran.gone] ends it as `kp`'s end does. */
    fun follow(vararg words: String, peer: Peer = Peer("bora")): Ran = Ran().also { out ->
        Thread.ofVirtual().start { out.code = utc.run(Request(words.first(), words.drop(1), tty = false), peer, out) }
    }

    /** The presence records of the log, and Bora's presence: what a read must leave as it was. */
    fun presence(): Pair<List<String>, String?> =
        office.lines().filterIsInstance<kp.model.Transition>().filter { it.machine == "presence" }.map { "${it.seq} ${it.to}" } to office.office.state.presence("bora")

    fun until(what: String, seconds: Long = 30, done: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000
        while (!done()) {
            check(System.nanoTime() < end) { "waited ${seconds}s for $what" }
            Thread.sleep(20)
        }
    }

    override fun close() = office.close()
}

/** What one command wrote: its text lines, its frames, its code once it ended. */
private class Ran : Out {
    val lines: MutableList<String> = CopyOnWriteArrayList()
    val frames: MutableList<JsonObject> = CopyOnWriteArrayList()
    @Volatile var code: Int? = null
    @Volatile var gone = false
    override fun line(text: String) {
        lines += text
    }
    override fun frame(frame: JsonObject) {
        frames += frame
    }
    override val open: Boolean get() = !gone
}

/** For each two heads in a row of one `seq` — a beat with no change — the frames written between them. */
private fun quietBeats(frames: List<JsonObject>): List<List<JsonObject>> {
    val heads = frames.withIndex().filter { it.value.containsKey("head") }
    return heads.zipWithNext().filter { (a, b) -> a.value["head"]!!.jsonObject["seq"] == b.value["head"]!!.jsonObject["seq"] }
        .map { (a, b) -> frames.subList(a.index + 1, b.index) }
}

private fun JsonObject.view(): JsonObject = this["view"]!!.jsonObject
private fun JsonObject.viewOrNull(): JsonObject? = this["view"]?.jsonObject
private fun JsonObject?.rows(): List<JsonObject> = this?.let { (it["rows"] as? JsonArray).orEmpty().map { row -> row.jsonObject } }.orEmpty()
private fun JsonObject.line(): String = this["line"]!!.jsonPrimitive.content
private fun JsonObject?.text(name: String): String? = this?.let { (it[name] as? JsonPrimitive)?.content }
private fun JsonObject.words(name: String): List<String>? = (this[name] as? JsonArray)?.map { it.jsonPrimitive.content }
