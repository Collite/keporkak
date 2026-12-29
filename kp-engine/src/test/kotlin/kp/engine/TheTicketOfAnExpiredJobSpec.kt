package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.parseLine

/**
 * KP/P5/S5.4 T10 (D-483; contracts.md §2.2 "For S5.4", Amendment 129) — the ticket an expiry of a job raised is answered when its
 * job closes. The seam: the fold, on the lines of dsk's log of 28 and 29 December as they were written: retro-1's jobs
 * j-dsk-030921 and j-dsk-031395 expired and raised tickets 31048 and 31613, and both stayed in Bora's inbox after their jobs
 * closed — `sudo kp rule 31048 done` could not end it.
 */
class TheTicketOfAnExpiredJobSpec : StringSpec({
    val december = listOf(
        """{"v":1,"seq":30921,"at":"2026-12-28T18:37:58Z","event":"job","job":"j-dsk-030921","phase":"asked","seat":"retro-1","cause":"m-dsk-030894","deadline":"2026-12-28T19:37:58Z","notes":"notes/retro-1.md"}""",
        """{"v":1,"seq":31048,"at":"2026-12-28T19:37:58Z","event":"expired","id":"j-dsk-030921","report":"bora","class":"C","ticket":31048,"deadline":null}""",
        """{"v":1,"seq":31395,"at":"2026-12-29T15:17:38Z","event":"job","job":"j-dsk-031395","phase":"asked","seat":"retro-1","cause":"m-dsk-031367","deadline":"2026-12-29T16:17:38Z","notes":"notes/retro-1.md"}""",
        """{"v":1,"seq":31485,"at":"2026-12-29T15:22:12Z","event":"job","job":"j-dsk-030921","phase":"asked_again","seat":"retro-1","cause":"start","deadline":"2026-12-29T16:22:12Z","notes":"notes/retro-1.md"}""",
        """{"v":1,"seq":31486,"at":"2026-12-29T15:22:12Z","event":"job","job":"j-dsk-031395","phase":"asked_again","seat":"retro-1","cause":"start","deadline":"2026-12-29T16:22:12Z","notes":"notes/retro-1.md"}""",
        """{"v":1,"seq":31594,"at":"2026-12-29T15:22:56Z","event":"job","job":"j-dsk-030921","phase":"closed","seat":"retro-1","cause":"m-dsk-031591","deadline":null,"notes":"notes/retro-1.md"}""",
        """{"v":1,"seq":31613,"at":"2026-12-29T16:22:12Z","event":"expired","id":"j-dsk-031395","report":"bora","class":"C","ticket":31613,"deadline":null}""",
        """{"v":1,"seq":31668,"at":"2026-12-29T16:53:42Z","event":"job","job":"j-dsk-031395","phase":"closed","seat":"retro-1","cause":"m-dsk-031664","deadline":null,"notes":"notes/retro-1.md"}""",
    ).map(::parseLine)

    "ticket 31048 is answered when j-dsk-030921 closes, by the report that closed it" {
        val upTo = folded(december.take(6))
        upTo.tickets.getValue(31048).answeredBy shouldBe "m-dsk-031591"
        upTo.openTickets().keys shouldBe emptySet()
    }

    "ticket 31613, raised by j-dsk-031395's expiry, stays open while the job is, and is answered when it closes" {
        folded(december.take(7)).openTickets().keys shouldBe setOf(31613L)
        val all = folded(december)
        all.tickets.getValue(31613).answeredBy shouldBe "m-dsk-031664"
        all.openTickets() shouldBe emptyMap()
    }

    "a job that closes with no expiry answers no ticket of another item" {
        val other = parseLine("""{"v":1,"seq":31700,"at":"2026-12-29T17:00:00Z","event":"expired","id":"j-dsk-031699","report":"bora","class":"C","ticket":31700,"deadline":null}""")
        folded(december + other).openTickets().keys shouldBe setOf(31700L)
    }
})
