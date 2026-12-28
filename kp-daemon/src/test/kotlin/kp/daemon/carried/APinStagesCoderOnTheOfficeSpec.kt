package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.daemon.rewrite
import kp.mailroom.Sender
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.5 T3, the daemon's half — who is a pin stage's coder (contracts.md §10, §7 "For S4.5", Amendment 118): a seat
 * of the role coder started or re-seated for a stage whose list's head line moves a pin is built without `pin-files`, read
 * from the list as the project has it at each start; the reviewer of that stage keeps the border, and so does a coder
 * started for it once the list moves none. Each write is asked of the `deny` hook and the answerer of the seat's home.
 */
class APinStagesCoderOnTheOfficeSpec : StringSpec({
    // [Seats.open · Seats.pinStage · ProjectWorld list.moves_pin · ConfigHomes pinStage · hooks/deny · CompiledAnswerer]
    "the pin file of the toy's profile: written by the pin stage's coder, refused to its reviewer, and refused to a coder started once the list moves none".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.folder.resolve("markers").createDirectories(), proposes = false))).use { s ->
            // S5.17 (D-480): the stages are approved — a seat is asked for a stage only once Bora approved it.
            office.assigned()
            s.start()
            s.until("the three standing seats ready") { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            val worktree = office.worktrees.resolve("toy-p0-s0.2").createDirectories()
            val pin = worktree.resolve("gradle/libs.versions.toml").toString()
            fun borders(seat: String): List<String> = Json.parseToJsonElement(office.seats.resolve("$seat/permissions.json").readText()).jsonObject.getValue("rules").jsonArray
                .map { it.jsonObject.getValue("border").jsonPrimitive.content }.distinct()
            // The toy's head line says `Pins: JVM 21 (master's at branch time)` — a pin named with no arrow; it becomes a move.
            office.list.rewrite { it.replace(TOYS_PINS, "Pins: gradle/libs.versions.toml kotlin 2.3.0 → 2.3.10").also { text -> check(text != it) } }

            s.asTheTeamLead("""{"kind": "session-request", "stage": "$CARRIED", "subject": "a coder", "args": {"action": "add", "role": "coder", "level": "senior S", "seat": "coder-1"}}""")
            s.until("coder-1 ready") { s.fold().machine("seat", "coder-1")?.state in setOf("ready", "busy") }
            s.asTheTeamLead("""{"kind": "session-request", "stage": "$CARRIED", "subject": "a reviewer", "args": {"action": "add", "role": "reviewer", "level": "senior S", "seat": "reviewer-1"}}""")
            s.until("reviewer-1 ready") { s.fold().machine("seat", "reviewer-1")?.state == "ready" }

            s.asks("coder-1", pin) shouldBe "allowed"
            s.asks("reviewer-1", pin) shouldStartWith "refused by "
            // The reviewer's write-code stands first in its words: that its home still carries pin-files is read from what was compiled.
            borders("reviewer-1") shouldContain "pin-files"
            borders("coder-1") shouldNotContain "pin-files"

            office.list.rewrite { it.replace("Pins: gradle/libs.versions.toml kotlin 2.3.0 → 2.3.10", "Pins: none moved") }
            s.asTheTeamLead("""{"kind": "session-request", "stage": "$CARRIED", "subject": "a second coder", "args": {"action": "add", "role": "coder", "level": "senior S", "seat": "coder-2"}}""")
            s.until("coder-2 ready") { s.fold().machine("seat", "coder-2")?.state in setOf("ready", "busy") }

            s.asks("coder-2", pin) shouldBe "refused by pin-files"
            borders("coder-2") shouldContain "pin-files"
        }
    }
})

private const val TOYS_PINS = "Pins: JVM 21 (master's at branch time)"

/** [json] sent by the TeamLead's seat, as its `send` sends it. */
private fun Serviced.asTheTeamLead(json: String) {
    running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(json) as JsonObject)
}
