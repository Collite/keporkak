package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Message
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.30 T3, T5 and the DONE's evening — Bora's hand on a seat on the office (contracts.md §6 "For S4.30", Amendment 111;
 * D-294, D-295). The seam: S3.5's fixture office started as the service starts ([Serviced]) — the real mailroom, seat API,
 * driver, facts and operations, S2.1's fake agent as every seat — and `scripts/kp` on its socket, `sudo` simulated. The
 * coder of the toy's stage works and ends its turn with nothing more sent: the evening of D-294 (`step = null`).
 */
class BorasHandOnTheOfficeSpec : StringSpec({
    // [KpCommands.hand · SEAT-47 to SEAT-65 · Seats.prompt, mail · seat.kill → POOL-1 → seat.reseat's replay · seat.retire]
    "the evening of D-294: a coder whose turn ended with nothing sent, its stage building and no ticket of it open, is told by sudo kp tell and takes a turn on it; broken with nothing in flight; re-seated, counted, and told once; removed, its home kept and its stage where it was; a tell to it then says it is retired — each Bora's, signed, on the log".config(timeout = 15.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), step = null))).use { s ->
            s.start()
            s.until("the coder started, worked and ended its turn with nothing more sent") {
                s.fold().stage(CARRIED) == "building" && s.messages().any { it.kind == "started" && it.by == "seat:coder-1" } && s.idle("coder-1")
            }
            s.fold().openTickets().values.filter { s.fold().delivered[it.item]?.stage == CARRIED }.shouldBeEmpty()
            val turns = s.prompts("coder-1").size

            val told = s.kp("tell", "coder-1", "CI is mended: go on", root = true)
            told.code shouldBe 0
            told.text.lines().filter { it.isNotBlank() }.drop(1) shouldBe listOf("   seat.wake: ok")
            s.until("coder-1 read Bora's word and its turn ended") { s.prompts("coder-1").size == turns + 1 && s.idle("coder-1") }
            s.prompts("coder-1")[turns].lines().let { read ->
                read[0] shouldStartWith "Bora's word to you (sudo kp tell): it outranks what you were doing"
                read[1] shouldStartWith "Mail m-"
                read[2] shouldContain "CI is mended: go on"
            }

            s.kp("break", "coder-1", root = true).text shouldContain "   seat.cancel: nothing in flight"

            val deaths = s.deaths()
            s.kp("reseat", "coder-1", "start again", root = true).text shouldContain "   seat.kill: ok"
            s.until("coder-1 re-seated at Bora's word") { s.reseated("coder-1") == 1 && s.idle("coder-1") }
            s.deaths() shouldBe deaths + 1
            s.prompts("coder-1").drop(turns + 1).sumOf { it.split("Bora re-seated you (sudo kp reseat)").size - 1 } shouldBe 1

            s.kp("remove", "coder-1", root = true).text shouldContain "   seat.retire: ok"
            s.until("coder-1 retired") { s.fold().machine("seat", "coder-1")?.state == "retired" }
            s.fold().stage(CARRIED) shouldBe "building"
            office.seats.resolve("coder-1").exists() shouldBe true
            s.kp("status").text.lines().let { status ->
                status.single { it.startsWith("stage $CARRIED:") } shouldStartWith "stage $CARRIED: building"
                status.filter { it.startsWith("seat coder-1:") }.shouldBeEmpty()
            }
            s.kp("tell", "coder-1", "are you there", root = true).text.let { said ->
                said shouldContain "   seat.wake: failed — seat coder-1 has no session: it is retired, and cannot read Bora's tell"
                said shouldContain "   coder-1 is retired: it cannot read this"
            }
            // Bora's ruling B on SEAT-65 (m-dsk-012543): removed again, the seat already retired — one line, naming it.
            s.kp("remove", "coder-1", root = true).let { again ->
                again.code shouldBe 1
                again.text.lines().filter { it.isNotBlank() }.single() shouldStartWith "kp: coder-1 is already retired; nothing changes — m-"
                again.text shouldContain "refused by SEAT-65"
            }
            s.fold().machine("seat", "coder-1")?.state shouldBe "retired"

            s.messages().filter { it.kind in FOUR }.map { "${it.kind} ${it.from.value}→${it.to.value} signed=${it.signed} ${it.stage?.value} re=${it.re?.value}" } shouldBe listOf(
                "tell bora→coder-1 signed=true $CARRIED re=null", "break bora→coder-1 signed=true $CARRIED re=null", "reseat bora→coder-1 signed=true $CARRIED re=null",
                "remove bora→coder-1 signed=true $CARRIED re=null", "tell bora→coder-1 signed=true $CARRIED re=null",
                // the second remove: on the log too, as Bora's, signed — refused by SEAT-65, the seat already retired
                "remove bora→coder-1 signed=true $CARRIED re=null",
            )
        }
    }

    // [Seats.prompt of a seat with no session · Seats.replay: Bora's tells first]
    "a tell to a seat that is gone, its re-seat in flight, is read when it is back: the first mail of its re-seat's prompt, Bora's word first".config(timeout = 15.minutes) {
        val office = FixtureOffice(standing = true)
        val hold = Holding(operations = { Holding.of(it, "seat.reseat", "coder-1") })
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), step = null)), hold = hold).use { s ->
            s.start()
            s.until("the coder started, worked and ended its turn") { s.messages().any { it.kind == "started" && it.by == "seat:coder-1" } && s.idle("coder-1") }
            s.agents.die("coder-1") shouldBe true
            hold.awaitCome()

            // An older unread message first — Bora's break, which a seat with no session is not woken with — so that the replay's
            // order shows: Bora's word first, then the rest oldest first.
            s.kp("break", "coder-1", root = true).code shouldBe 0
            s.kp("tell", "coder-1", "while you were gone", root = true).text shouldContain "   seat.wake: kept — seat coder-1 has no session: Bora's tell is kept, and read when it is back"
            hold.release()

            s.until("coder-1 re-seated") { s.reseated("coder-1") == 1 && s.prompts("coder-1").any { FakeScripts.RE_SEATED in it } }
            val replay = s.prompts("coder-1").single { FakeScripts.RE_SEATED in it }
            // The replay's first line ends with its mail's head: what follows "Your unread mail" is the mail, line by line.
            val mail = replay.substring(replay.indexOf("Your unread mail")).lines()
            mail.first() shouldBe "Your unread mail, Bora's word first, then oldest first:"
            mail[1] shouldStartWith "Bora's word to you (sudo kp tell)"
            mail[2] shouldStartWith "Mail m-"
            mail[2] shouldContain ": tell from bora"
            mail[3] shouldContain "while you were gone"
            // The break, older, comes after Bora's word.
            mail.indexOfFirst { it.startsWith("Bora broke your turn (sudo kp break)") } shouldBeGreaterThan 3
        }
    }

    // [seat.kill → seat.process_gone → POOL-11 past seat_gone_events_per_stage · Bora's ruling `reseat`]
    "a reseat counts as a seat's death: past the stage's cap the Pool Manager asks Bora, and his ruling reseat brings the seat back".config(timeout = 20.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), step = null))).use { s ->
            s.start()
            s.until("the coder started, worked and ended its turn") { s.messages().any { it.kind == "started" && it.by == "seat:coder-1" } && s.idle("coder-1") }
            (1..3).forEach { n ->
                s.agents.die("coder-1") shouldBe true
                s.until("coder-1 re-seated after its crash $n") { s.reseated("coder-1") == n && s.idle("coder-1") }
            }
            s.deaths() shouldBe 3

            s.kp("reseat", "coder-1", root = true).text shouldContain "   seat.kill: ok"
            s.until("the Pool Manager asks Bora") { s.messages().any { it.kind == "ruling-request" && it.arg("seat") == "coder-1" } }
            val asked = s.messages().single { it.kind == "ruling-request" && it.arg("seat") == "coder-1" }
            listOf(asked.from.value, asked.to.value, asked.arg("default"), asked.arg("citation")) shouldBe listOf("pool", "bora", "reseat", "T-81")
            s.reseated("coder-1") shouldBe 3

            val ticket = s.fold().tickets.entries.single { it.value.item == asked.id.value }.key
            s.kp("rule", "$ticket", "reseat", "seat=coder-1", root = true).code shouldBe 0
            s.until("coder-1 re-seated at Bora's ruling") { s.reseated("coder-1") == 4 }
        }
    }
})

/** Bora's four kinds of his hand on a seat (Amendment 111). */
private val FOUR = setOf("tell", "break", "reseat", "remove")

/** Whether [seat] is idle: a live session and no turn in flight. */
private fun Serviced.idle(seat: String): Boolean = running?.seated?.seats?.idle(seat) == true

/** The texts [seat]'s fake agents were prompted with, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { it.text("event") == "session/prompt" }.mapNotNull { it.text("text") }

/** How many times [seat] has been re-seated: the `re-seated` messages that name it. */
private fun Serviced.reseated(seat: String): Int = messages().count { it.kind == "re-seated" && it.arg("seat") == seat }

/** The deaths the toy's stage has counted against its three. */
private fun Serviced.deaths(): Long = fold().counter(CARRIED, "seat_gone_events")

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
