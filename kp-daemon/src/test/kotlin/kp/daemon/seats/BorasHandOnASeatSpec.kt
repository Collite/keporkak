package kp.daemon.seats

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.JsonPrimitive
import kp.daemon.undated
import kp.daemon.ControlSocket
import kp.daemon.KpCommands
import kp.daemon.Peer
import kp.daemon.Request
import kp.daemon.git
import kp.daemon.ticketOf
import kp.mailroom.Status
import kp.model.Message
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.30 T2, T3, T4, T7 — Bora's hand on a seat (contracts.md §6 "For S4.30", Amendment 111; D-294, D-295, D-296): his
 * four commands that name a seat and need nothing else — `tell`, `break`, `reseat`, `remove` — each signed, through the mail,
 * on the log, answering no ticket. The seam is S4.19's: S3.14's daemon composed as the service composes it ([ServiceOffice]),
 * S2.1's fake agent as every seat, and `kp`'s commands on its state, as Bora runs them — `sudo kp …` a root peer. A re-seat,
 * a death past the cap and the evening of D-294 are `carried`'s (`BorasHandOnTheOfficeSpec`); no state refusing one, T6's
 * (`NoStateRefusesBorasHandSpec`).
 */
class BorasHandOnASeatSpec : StringSpec({
    "the four commands: unsigned, refused as seen is and nothing sent; an unknown seat, nothing sent and kp status named; tell without a text, the usage line; signed, Bora's message to the seat about its stage — or about none for a standing seat — with no ticket; kp help names them" {
        ServiceOffice(mapOf(S1 to "building"), budgets = ROOM).use { office ->
            office.started("coder-1", "coder", S1, level = "junior")
            office.until("coder-1 idle") { office.seats.idle("coder-1") }
            val journal = CopyOnWriteArrayList<String>()
            val commands = KpCommands(office.office, office.world.view, say = { journal += it })
            val before = office.messages("tell")

            commands.ran("tell", "coder-1", "hello", root = false) shouldBe (1 to listOf("kp: tell is Bora's hand on a seat and counts only under sudo — sudo kp tell …"))
            listOf("break", "reseat", "remove").forEach { command -> commands.ran(command, "coder-1", root = false).first shouldBe 1 }
            journal.first() shouldBe "kp tell \"coder-1\" \"hello\": refused, unsigned — peer user bora; nothing is sent"
            commands.ran("tell", "coder-1") shouldBe (ControlSocket.USAGE to listOf("kp: sudo kp tell [--wait] <seat> <text…>"))
            commands.ran("break") shouldBe (ControlSocket.USAGE to listOf("kp: sudo kp break <seat> [text…]"))
            commands.ran("tell", "coder-9", "hello") shouldBe (1 to listOf("kp: the office holds no seat coder-9; nothing is sent — kp status lists its seats"))
            office.messages("tell") shouldBe before
            listOf("break", "reseat", "remove").forEach { office.messages(it) shouldBe emptyList() }
            commands.ran("help").second.map { it.substringBefore("  ").trim() } shouldContainAll listOf(
                "sudo kp tell [--wait] <seat> <text…>", "sudo kp break <seat> [text…]", "sudo kp reseat <seat> [text…]", "sudo kp remove <seat> [text…]")

            val (code, said) = commands.ran("tell", "coder-1", "CI", "is", "mended:", "go", "on")
            code shouldBe 0
            said.first() shouldStartWith "delivered "
            val told = office.message(office.messages("tell").single())
            listOf(told.kind, told.from.value, told.to.value, told.signed, told.stage?.value, told.re, told.body, (told.args?.get("seat") as? JsonPrimitive)?.content) shouldBe
                listOf("tell", "bora", "coder-1", true, S1, null, "CI is mended: go on", "coder-1")
            office.office.state.tickets.values.none { it.item == told.id.value } shouldBe true
            // A standing seat's, about no stage: T6's sweep (NoStateRefusesBorasHandSpec).
        }
    }

    "a tell to a seat in a turn is kept: read when the turn ends, before any other mail kept for it, two in the order sent".config(timeout = 5.minutes) {
        ServiceOffice(mapOf(S1 to "assigned"), budgets = ROOM).use { office ->
            val release = office.folder.resolve("release")
            office.scripted("coder-1", release)
            office.started("coder-1", "coder", S1, level = "junior")
            office.until("coder-1 idle") { office.seats.idle("coder-1") }
            val commands = KpCommands(office.office, office.world.view)

            commands.ran("tell", "coder-1", HOLD).second shouldContainAll listOf("   seat.wake: ok")
            office.until("coder-1 in its turn") { office.texts("coder-1").size == 1 && office.seats.busy("coder-1") }
            val assign = office.send("teamlead", "assign", """{"seat": "coder-1"}""", S1)
            withClue("$assign") { assign.status shouldBe kp.mailroom.Status.DELIVERED }
            val first = commands.ran("tell", "coder-1", "the first word")
            val second = commands.ran("tell", "coder-1", "the second word")
            first.second.last() shouldBe "   seat.wake: kept — seat coder-1 is in a turn: Bora's tell is kept, and read when the turn ends, before other mail"
            second.first shouldBe 0
            release.writeText("released\n")

            office.until("coder-1 read the two tells and the assign") { office.texts("coder-1").size == 4 && office.seats.idle("coder-1") }
            office.texts("coder-1").map { text -> listOf(HOLD, "the first word", "the second word", "\"kind\":\"assign\"").single { it in text } } shouldBe
                listOf(HOLD, "the first word", "the second word", "\"kind\":\"assign\"")
            office.texts("coder-1").take(3).forEach { it.lines().first() shouldStartWith "Bora's word to you" }
            office.texts("coder-1")[3].lines().first() shouldStartWith "Mail "
            office.office.state.unread("coder-1") shouldBe emptyList()
        }
    }

    // Taken out on Bora's word (D-312): it fails by chance in CI. Collite/keporkak#182 names it and what puts it back.
    "break: the turn in flight cancelled now — sent — the seat idle and handed nothing it held; a tell after it read at once; with none in flight, nothing in flight and no prompt".config(enabled = false, timeout = 5.minutes) {
        ServiceOffice(mapOf(S1 to "building"), budgets = ROOM).use { office ->
            office.scripted("coder-1", office.folder.resolve("never"))
            office.started("coder-1", "coder", S1, level = "junior")
            office.until("coder-1 idle") { office.seats.idle("coder-1") }
            val commands = KpCommands(office.office, office.world.view)
            commands.ran("tell", "coder-1", HOLD)
            office.until("coder-1 in its turn") { office.texts("coder-1").size == 1 && office.seats.busy("coder-1") }
            commands.ran("tell", "coder-1", "kept through the break")

            val broken = commands.ran("break", "coder-1", "stop there")
            broken.second.drop(1) shouldBe listOf("   seat.cancel: sent")
            office.until("coder-1 idle after the break") { office.seats.idle("coder-1") }
            commands.ran("tell", "coder-1", "after the break").second.last() shouldBe "   seat.wake: ok"

            office.until("coder-1 read the tell after the break, then the one kept") { office.texts("coder-1").size == 3 && office.seats.idle("coder-1") }
            office.texts("coder-1").drop(1).map { it.lines()[2] } .let { texts ->
                texts[0] shouldContain "after the break"
                texts[1] shouldContain "kept through the break"
            }
            // With none in flight: nothing to cancel, and the break prompts no one.
            commands.ran("break", "coder-1").second.drop(1) shouldBe listOf("   seat.cancel: nothing in flight")
            office.until("the second break's wake judged") { office.ops("seat.wake").count { it.phase == "failed" && it.cause == office.messages("break").last() } == 1 }
            office.texts("coder-1").size shouldBe 3
            office.texts("coder-1").none { "break from bora" in it } shouldBe true
            office.office.state.unread("coder-1") shouldBe emptyList()
        }
    }

    "under every seat kp inbox, kp show <ticket> and kp status <seat> print: sudo kp tell and sudo kp break, under a ticket of any kind; kp show prints a tell as any message" {
        ServiceOffice(mapOf(S1 to "building", S2 to "planned"), budgets = ROOM, seats = listOf(SeatAt("coder-2", "coder", S2, "junior", "idle"))).use { office ->
            office.started("coder-1", "coder", S1, level = "junior")
            office.until("coder-1 idle") { office.seats.idle("coder-1") }
            val commands = KpCommands(office.office, office.world.view)
            val stall = office.send("teamlead", "ruling-request", """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait for the coder", "citation": "D-294"}""", S1)
            val ticket = ticketOf(office.lines(), stall.id)
            val hands = listOf("sudo kp tell coder-1 <text>", "sudo kp break coder-1")

            commands.ran("show", "$ticket").second.dropWhile { !it.startsWith("   coder-1 · ") }.map { it.trim() }.filter { it.startsWith("sudo kp t") || it.startsWith("sudo kp b") } shouldBe hands
            undated(commands.ran("inbox").second).dropWhile { !it.startsWith("#$ticket ·") }.takeWhile { it != "   kp show $ticket" }.map { it.trim() }
                .filter { it.startsWith("sudo kp t") || it.startsWith("sudo kp b") } shouldBe hands

            // A ticket of another kind — one an `approval` answers, a proposal's (review-068 B1): the seat's two lines under it
            // too, and no line that wakes it. A proposal asks a list of at least `stage_tasks_min` tasks: the fixture's has four.
            val list = office.project.resolve("tasks-p3-s3.2-a-stage.md")
            list.writeText(list.readText().replace("- [ ] T4 — The rest\n", "- [ ] T4 — The rest\n- [ ] T5 — Then this\n- [ ] T6 — And that\n"))
            git(office.project, "commit", "--quiet", "-am", "S3.2's list, six tasks")
            val proposal = office.send("teamlead", "assignment-proposal", """{"role": "reviewer", "level": "junior", "seat": "reviewer-2"}""", S2)
            withClue("$proposal") { proposal.status shouldBe Status.DELIVERED }
            ("approval" in office.office.rules.ruleSet.kinds.getValue("assignment-proposal").replies) shouldBe true
            val proposed = ticketOf(office.lines(), proposal.id)
            val handsOf2 = listOf("sudo kp tell coder-2 <text>", "sudo kp break coder-2")
            commands.ran("show", "$proposed").second.let { shown ->
                shown.dropWhile { !it.startsWith("   coder-2 · ") }.map { it.trim() }.filter { it.startsWith("sudo kp t") || it.startsWith("sudo kp b") } shouldBe handsOf2
                shown.none { "sudo kp rule" in it } shouldBe true
            }
            undated(commands.ran("inbox").second).dropWhile { !it.startsWith("#$proposed ·") }.takeWhile { it != "   kp show $proposed" }.map { it.trim() }
                .filter { it.startsWith("sudo kp t") || it.startsWith("sudo kp b") } shouldBe handsOf2
            commands.ran("status", "coder-1").second.dropWhile { !it.startsWith("seat coder-1:") }.drop(1).take(2).map { it.trim() } shouldBe hands
            office.office.state.openTickets().keys shouldContainAll listOf(ticket)

            commands.ran("tell", "coder-1", "a word")
            val id = office.messages("tell").single()
            commands.ran("show", id).second.let { shown ->
                shown.first() shouldStartWith "$id · tell · $S1 · from bora · to coder-1 · "
                shown shouldContainAll listOf("subject: tell coder-1", "   | a word")
            }
        }
    }
})

private const val S1 = "KP/P3/S3.1"
private const val S2 = "KP/P3/S3.2"

/** What a seat's prompt holds that keeps its fake agent in that turn until released ([scripted]). */
private const val HOLD = "HOLD-HERE"

/** Master's budgets with room for the seats. */
private val ROOM = { budgets: String ->
    budgets.replace(Regex("stages_in_flight_per_effort: \\d+"), "stages_in_flight_per_effort: 4")
        .replace("per_subscription: {claude: 4}", "per_subscription: {claude: 8}").replace("per_office: {panda: 4,", "per_office: {panda: 8,")
}

/** [seat]'s fake agent: a turn whose prompt holds [HOLD] waits until [release] exists, or is cancelled; every other ends at once. */
private fun ServiceOffice.scripted(seat: String, release: Path) {
    val turn = """[{"do": "hold", "until": "$release", "if_prompt": "$HOLD"}, {"do": "say", "text": "read"}]"""
    agents.folder.toFile().mkdirs()
    agents.folder.resolve("$seat.json").writeText(
        """{"record": "${agents.record(seat)}", "probe": true, "efforts": ["low", "medium", "high", "xhigh", "max"], "turns": [${List(12) { turn }.joinToString(", ")}]}""",
    )
}

/** The texts [seat]'s fake agents were prompted with, in order. */
private fun ServiceOffice.texts(seat: String): List<String> = prompts(seat).map { it.second }

/** The message [id] on the log. */
private fun ServiceOffice.message(id: String): Message = lines().filterIsInstance<Message>().single { it.id.value == id }

/** What `kp` answers [args] with — its code and its lines — as Bora runs it: with [root], `sudo kp …`. */
private fun KpCommands.ran(vararg args: String, root: Boolean = true): Pair<Int, List<String>> {
    val out = ArrayList<String>()
    val code = run(Request(args.first(), args.drop(1), tty = false), Peer(if (root) Peer.ROOT else "bora")) { out += it }
    return code to out
}
