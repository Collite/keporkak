package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * KP/P4/S4.16 T1, T3 — `stage.quiet_for` from what the driver heard, end to end (contracts.md §2.2 "For S4.16", Amendment 79;
 * review-052 B1): the time since the later of the stage's last record and the last line any agent of its seats wrote, in a
 * turn or out of one. The seam: the daemon on a throwaway project ([SeatsOffice], the `seats` walk) — the real [Seats] and the
 * driver, S2.1's fake agent as each seat, the injected clock — with `stage.quiet_for` read as the seats answer it. `coder-1` is
 * the seat of the walk's stage; `coder-2`, held by the same daemon, is bound to another stage.
 */
class AStagesQuietIsWhatItsSeatsWroteSpec : StringSpec({
    "a coder's turn has ended and its agent writes a line every ten minutes: stage.quiet_for stays under ten minutes; the agent falls silent: it grows, and a seat of another stage writing all the while does not hold it down" {
        // Each agent's one turn ends at once; after it, out of any turn, it writes a line each time the spec lets it.
        val coder1 = """{"turns": [[{"do": "say", "text": "on it"}, {"do": "end"},
            {"do": "hold", "until": "${SeatsOffice.holdPath("quiet-c1-a")}"}, {"do": "say", "text": "the check runs"},
            {"do": "hold", "until": "${SeatsOffice.holdPath("quiet-c1-b")}"}, {"do": "say", "text": "the check still runs"}]]}"""
        val coder2 = """{"turns": [[{"do": "say", "text": "on it"}, {"do": "end"},
            {"do": "hold", "until": "${SeatsOffice.holdPath("quiet-c2-a")}"}, {"do": "say", "text": "the other stage builds"},
            {"do": "hold", "until": "${SeatsOffice.holdPath("quiet-c2-b")}"}, {"do": "say", "text": "the other stage still builds"}]]}"""
        SeatsOffice(scripts = mapOf("coder-1" to coder1, "coder-2" to coder2)).use { office ->
            val stage = office.stage()
            office.send("principal", "triage", """{"outcome": "issue", "found": "1", "since": "m-panda-000001"}""")
            office.send("principal", "triage", """{"outcome": "issue", "found": "1", "since": "m-panda-000001"}""", stage = office.stage("S2.6"))
            office.until("both coders woken and their turns ended") {
                listOf("coder-1", "coder-2").all { seat -> office.prompts(seat).isNotEmpty() && office.seats.idle(seat) }
            }
            office.transcript("coder-1", "on it")
            office.transcript("coder-2", "on it")
            fun quiet(): Duration = office.seats.quiet(stage)!!.first

            // The agent writes a line ten minutes on, out of any turn: the quiet counts from it, not from the stage's last record.
            office.pass(Duration.ofMinutes(10))
            office.release("quiet-c1-a")
            office.transcript("coder-1", "the check runs")
            quiet() shouldBeLessThan Duration.ofMinutes(10)
            office.pass(Duration.ofMinutes(10))
            office.release("quiet-c1-b")
            office.transcript("coder-1", "the check still runs")
            quiet() shouldBeLessThan Duration.ofMinutes(10)

            // It falls silent; coder-2, of another stage, writes on: the stage's quiet grows all the same.
            office.pass(Duration.ofMinutes(10))
            office.release("quiet-c2-a")
            office.transcript("coder-2", "the other stage builds")
            quiet() shouldBe Duration.ofMinutes(10)
            office.pass(Duration.ofMinutes(10))
            office.release("quiet-c2-b")
            office.transcript("coder-2", "the other stage still builds")
            quiet() shouldBe Duration.ofMinutes(20)
            office.seats.quiet(office.stage("S2.6"))!!.first shouldBe Duration.ZERO
        }
    }
})

/** The office's clock moved on by [by]. */
private fun SeatsOffice.pass(by: Duration) {
    clock.now = clock.now.plus(by)
}

/**
 * Waits until [seat]'s transcript holds [line]: the driver has heard the agent write it — the transcript is written as each
 * line is heard, after the daemon was told — by that record, never a time.
 */
private fun SeatsOffice.transcript(seat: String, line: String) {
    val file: Path = project.resolve("office/seats/_transcripts/$seat.log")
    awaitWritten(file, "$seat's transcript with \"$line\"") { file.exists() && line in file.readText() }
}
