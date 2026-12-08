package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kp.model.Delivered
import kp.model.Message
import kp.model.Refused
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.12 T1 — what stops a stall (D-166, D-167, D-176, D-181, D-188, D-189; contracts.md §2.2 "For S4.12", Amendment
 * 75; §4.4 `seat.cost`). Two stages in a row stood for hours for one cause: a reviewer's pass refused for the form of its
 * arguments, the third refusal of its day paused the seat, and nobody who could lift the pause was told. The seam: S3.5's
 * fixture office started as the service starts ([Serviced]) — the real mailroom, seat API, driver, facts, operations and
 * robots, S2.1's fake agent as every seat; `kp` asked as Bora asks it, on the daemon's socket.
 */
class WhatStopsAStallSpec : StringSpec({
    // [POOL-4: pause and a ruling-request to Bora · Views: the ticket's command names the seat · POOL-19: resume · Seats: the wake]
    "a reviewer's third refusal of a day: pause, and a ticket for Bora that names the seat; his cleared with the seat: resume, the seat is woken, and POOL-6 does not fire beside POOL-19".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("reviewer-1" to FakeScripts.reviewer(office, markers, records = true, wrongForms = true))).use { s ->
            s.start()
            s.until("the reviewer paused", seconds = 300) { s.messages().any { it.kind == "pause" && it.arg("seat") == "reviewer-1" } }
            s.until("the pause's ruling-request delivered") { s.messages().any { it.kind == "ruling-request" && it.arg("seat") == "reviewer-1" && s.delivered(it) } }

            val refused = s.lines().filterIsInstance<Refused>().map { it.id }.toSet()
            s.messages().filter { it.from.value == "reviewer-1" && it.id.value in refused }.map { it.kind } shouldBe listOf("verdict", "verdict", "verdict")
            val pause = s.messages().single { it.kind == "pause" }
            val request = s.messages().single { it.kind == "ruling-request" && it.arg("seat") == "reviewer-1" }
            listOf(pause.by, request.by, request.to.value, request.arg("default"), request.arg("citation")) shouldBe
                listOf("robot:POOL-4", "robot:POOL-4", "bora", "cleared", "POOL-4")
            val ticket = s.fold().tickets.entries.single { it.value.item == request.id.value }.key
            s.kp("inbox").text shouldContain "sudo kp rule $ticket <outcome> seat=reviewer-1"
            val promptsBefore = s.prompts("reviewer-1").size

            s.kp("rule", ticket.toString(), "cleared", "seat=reviewer-1", root = true).text.let { said -> said shouldContain "delivered" }
            s.until("the reviewer resumed") { s.messages().any { it.kind == "resume" && it.to.value == "reviewer-1" && s.delivered(it) } }
            s.until("the reviewer woken by its resume") { s.prompts("reviewer-1").drop(promptsBefore).any { "resume from pool" in it } }

            val resumes = s.messages().filter { it.kind == "resume" }
            resumes.map { it.by to it.to.value } shouldBe listOf("robot:POOL-19" to "reviewer-1")
            s.messages().filter { it.by == "robot:POOL-6" }.shouldBeEmpty()
            s.fold().machine("seat", "reviewer-1")?.state shouldBe "ready"
        }
    }

    // [list.sections_changed since the stop · triage's requirement and T-13's: Found while doing and Retro notes]
    "a triage after a Retro note written since the record is delivered".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val principal = Holding(wakes = { seat, message -> seat == "principal-1" && message.kind == "stop" })
        val coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), found = "- SC-9 the fixture CI was down for an hour", step = "stop", resumed = true)
        Serviced(office, mapOf("coder-1" to coder), hold = principal).use { s ->
            s.start()
            principal.awaitCome()
            val retro = "## Retro notes (one line each: looked for and not found · a check that did not catch · an expensive tool call)\n"
            office.list.writeText(office.list.readText().replace(retro, "$retro- looked for the fixture's CI status page and found none\n"))
            principal.release()
            s.until("the Principal's triage judged") { s.messages().any { it.kind == "triage" && s.judged(it) } }

            val triage = s.messages().single { it.kind == "triage" }
            s.lines().filterIsInstance<Delivered>().singleOrNull { it.id == triage.id.value }?.rule shouldBe "T-13"
            s.lines().filterIsInstance<Refused>().filter { it.id == triage.id.value }.shouldBeEmpty()
        }
    }

    // [Driver: a usage_update's cost kept · Reports: seat.cost when it enters another whole dollar, and once at the session's end]
    // S4.16 (Amendment 79): the first figure of a session's process is written whatever it is — 0.40 here.
    "an agent reports 0.40, then 1.20, then 1.30 USD for a seat: the log holds seat.cost 0.40, the first, and 1.20, and not 1.30; when the seat's session ends it holds the last value once; a usage_update with no cost reports nothing".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        val costs = listOf("0.40", "1.20", "1.30", null).mapIndexed { index, cost ->
            buildJsonObject {
                put("do", "usage"); put("used", 1000 + index); put("size", 200000)
                cost?.let { put("cost", JsonPrimitive(it.toBigDecimal())) }
                put("once", markers.resolve("cost-$index").toString())
            }
        }
        val coder = FakeScripts.coder(office, markers).let { script -> kotlinx.serialization.json.Json.parseToJsonElement(script) as JsonObject }.let { script ->
            fun turns(name: String) = JsonArray((script[name] as JsonArray).map { turn -> JsonArray(costs + (turn as JsonArray)) })
            JsonObject(script + ("turns" to turns("turns")) + ("loaded_turns" to turns("loaded_turns"))).toString()
        }
        Serviced(office, mapOf("coder-1" to coder)).use { s ->
            s.start()
            s.until("the coder's seat.cost of 1.20 on the log", seconds = 300) { s.costs("coder-1").size >= 2 }
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.until("the coder's session ended", seconds = 300) { s.costs("coder-1").size == 3 }

            val written = s.costs("coder-1")
            written.map { it.first } shouldBe listOf("0.4", "1.2", "1.3")
            written.last().second shouldContain "the session ended"
            Thread.sleep(QUIET_MILLIS)
            s.costs("coder-1") shouldHaveSize 3
        }
    }
})

/** The `seat.cost` records of [seat] on the log, in order: each value as written, and its evidence. */
private fun Serviced.costs(seat: String): List<Pair<String, String>> = lines().filterIsInstance<kp.model.Fact>()
    .filter { it.fact == "seat.cost" && it.subject == seat }.map { it.value.toString() to it.evidence.orEmpty() }

/** Whether [message] was judged: delivered, or refused. */
private fun Serviced.judged(message: Message): Boolean = lines().any { (it is Delivered && it.id == message.id.value) || (it is Refused && it.id == message.id.value) }

/** Whether [message] was delivered. */
private fun Serviced.delivered(message: Message): Boolean = lines().any { it is Delivered && it.id == message.id.value }

/** Every prompt [seat]'s fake agent was given, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { (it["event"] as? JsonPrimitive)?.contentOrNull == "session/prompt" }.mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }

/** An argument of a message, as text. */
private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

/** How long a spec lets the office go on before it reads that nothing more was written. */
private const val QUIET_MILLIS = 5_000L
