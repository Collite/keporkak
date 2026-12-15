package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.27 T3 — a start's journal (contracts.md §7 "For S4.27", Amendment 106). The seam: S3.5's fixture office started as
 * the service starts ([Serviced]), its standing seats provisioned, stopped and started again: the second start re-seats them.
 *
 * One line a phase of the start, with its seconds — the log read, the facts first read, each seat re-seated, the socket open —
 * and the whole start's; no line that a fact is unknown for want of a parameter its guard needs: a report that cannot give a
 * robot rule's guard such a parameter judges no rule and journals nothing.
 */
class AStartSaysWhereItsTimeGoesSpec : StringSpec({
    // [Service.StartPhases · Seats' re-seat line · Reports and the robots' guards: no "no parameter" line]
    "a start with the standing seats live on the log says each phase with its seconds, each seat re-seated, and no fact unknown for want of a parameter".config(timeout = 10.minutes) {
        Serviced(FixtureOffice(standing = true)).use { s ->
            s.start()
            s.until("the three standing seats ready") { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            s.stop()
            val from = s.said.size
            s.start()
            s.until("the three standing seats re-seated") { STANDING.all { (seat, _) -> s.said.drop(from).any { it.startsWith("seats: $seat re-seated in ") } } }

            val second = s.said.drop(from)
            val seconds = Regex(" in [0-9]+\\.[0-9] s")
            listOf("the log read", "the facts first read", "the socket open", "up").map { phase ->
                phase to second.count { it.startsWith("start: $phase") && seconds.containsMatchIn(it) }
            } shouldBe listOf("the log read" to 1, "the facts first read" to 1, "the socket open" to 1, "up" to 1)
            STANDING.map { (seat, _) -> second.count { it.startsWith("seats: $seat re-seated in ") && it.endsWith(" s — ok") } } shouldBe listOf(1, 1, 1)
            s.said.filter { "no parameter" in it }.distinct().shouldBeEmpty()
        }
    }

    // [S4.27 T7 · Service.Starting: the control socket while the daemon starts · `kp status`, `kp inbox` · then the daemon's own]
    "while the daemon starts, kp status and kp inbox say that the office is starting and since when; started, they answer as ever".config(timeout = 10.minutes) {
        val held = CountDownLatch(1)
        val going = CountDownLatch(1)
        // The start is held where it says it has read the facts first: the log read, the socket not yet the daemon's.
        val hold: (String) -> Unit = { line -> if (line.startsWith("start: the facts first read")) { held.countDown(); going.await(2, TimeUnit.MINUTES) } }
        Serviced(FixtureOffice(standing = true), heard = hold).use { s ->
            val starting = Thread { s.start() }.apply { start() }
            held.await(2, TimeUnit.MINUTES) shouldBe true
            val status = s.kp("status")
            val inbox = s.kp("inbox")
            going.countDown()
            starting.join(120_000)

            listOf(status, inbox).map { it.code } shouldBe listOf(4, 4)
            listOf(status, inbox).forEach { it.text shouldContain Regex("^kp: the office ${FIXTURE_OFFICE} is starting, since [0-9T:.-]+Z — ask again in a moment") }
            s.running shouldNotBe null
            s.kp("status").code shouldBe 0
        }
    }
})
