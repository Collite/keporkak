package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kp.daemon.undated
import kp.daemon.KpCommands
import kp.daemon.Peer
import kp.daemon.Request
import kp.daemon.ticketOf
import kp.mailroom.Status
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.readLines

/**
 * KP/P4/S4.19 T1, T4 — the stall's ticket says who is silent (S4.17's run, findings 3 and 4). A ticket about a quiet stage
 * said only "quiet": not which seat, not its last words, nor the one command that reaches a seat which has sent nothing —
 * `sudo kp rule <ticket> cleared seat=<seat>`. `kp show <ticket>`, and `kp inbox` under an open ticket, now print each seat
 * of the stage in use: its state, how long its agent has written nothing, the last line it wrote, and the line that wakes
 * it. The seam: S3.14's daemon composed as the service composes it ([ServiceOffice]) — S2.1's fake agent as every seat, its
 * seats started as the rules start them, their transcripts the driver's — and `kp`'s commands on its state.
 */
class AStallsTicketSaysWhoIsSilentSpec : StringSpec({
    "kp show <ticket> of a ticket about a stage prints, under the message, each seat of the stage in use — its state, how long its agent has written nothing, the last line it wrote — and the line that wakes it; kp inbox prints them under the open ticket" {
        ServiceOffice(mapOf(S1 to "building", S2 to "building"), budgets = ROOM).use { office ->
            office.started("coder-1", "coder", S1, level = "junior")
            office.started("reviewer-1", "reviewer", S1, level = "junior")
            office.started("coder-2", "coder", S2, level = "junior")
            val transcripts = office.roots.seats.resolve("_transcripts")
            office.until("each seat's transcript written and its turn ended") {
                listOf("coder-1", "reviewer-1", "coder-2").all { transcripts.resolve("$it.log").exists() && office.seats.idle(it) }
            }
            office.clock.now = office.clock.now.plus(Duration.ofMinutes(25))
            val asked = office.send("teamlead", "ruling-request", """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait for the coder", "citation": "D-228"}""", S1)
            asked.status shouldBe Status.DELIVERED
            val ticket = ticketOf(office.lines(), asked.id)
            val commands = KpCommands(office.office, office.world.view, transcripts = transcripts)

            val shown = commands.lines("show", "$ticket")
            val seats = shown.dropWhile { it != "seats of $S1 in use:" }
            // S4.18 T3: `kp show` gives each seat's last whole text too — none here: the fake agents' turns write no `agent:` line.
            seats shouldBe listOf("seats of $S1 in use:") + listOf("coder-1", "reviewer-1").flatMap { seat ->
                listOf("   $seat · ${office.office.state.machine("seat", seat)!!.state} · its agent has written nothing for 25m · last: ${last(transcripts, seat)}",
                    "      its last text: none on its transcript", "      sudo kp rule $ticket cleared seat=$seat",
                    // S4.30 T7: Bora's hand on the seat, under it (Amendment 111).
                    "      sudo kp tell $seat <text>", "      sudo kp break $seat")
            }
            shown.joinToString("\n") shouldNotContain "coder-2"

            val inbox = undated(commands.lines("inbox"))
            inbox.shouldContainInOrder(listOf("#$ticket · B · ruling-request · $S1 · from teamlead") + seats.filter { "its last text" !in it }.map { "   $it" } + "   kp show $ticket")
        }
    }
})

private const val S1 = "KP/P3/S3.1"
private const val S2 = "KP/P3/S3.2"

/** Master's budgets with room for the three seats. */
private val ROOM = { budgets: String ->
    budgets.replace(Regex("stages_in_flight_per_effort: \\d+"), "stages_in_flight_per_effort: 4")
        .replace("per_subscription: {claude: 4}", "per_subscription: {claude: 8}").replace("per_office: {panda: 4,", "per_office: {panda: 8,")
}

/** The last line of [seat]'s transcript, without its time and its seat's name: what the agent last wrote. */
private fun last(transcripts: Path, seat: String): String = transcripts.resolve("$seat.log").readLines().last().split(" ", limit = 3)[2]

/** What `kp` prints for [args], line by line, as Bora runs it. */
private fun KpCommands.lines(vararg args: String): List<String> {
    val out = ArrayList<String>()
    run(Request(args.first(), args.drop(1), tty = false), Peer("bora")) { out += it }
    return out
}
