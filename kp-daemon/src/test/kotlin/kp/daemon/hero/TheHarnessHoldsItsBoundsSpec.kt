package kp.daemon.hero

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.daemon.TestOffice
import kp.daemon.WalkFailure
import kp.mailroom.Offer
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.17 T6 — what the reviews of S4.16 left of the hero's harness (review-052, Collite/keporkak#108, #109). The seam:
 * the daemon as a hero ([Hero], [Orders]) on a walk of `rules/walks/`, with the rules or the player's way of sending
 * changed where the case says.
 */
class TheHarnessHoldsItsBoundsSpec : StringSpec({
    "a robot that fires past a walk's end — one rule more in a copy of the rules, on the delivery of the walk's last compact — makes the hero's end differ from the walker's (#108)" {
        val root = TestOffice.copyOfTheRules()
        root.resolve("robots/pool.yaml").let { it.writeText(it.readText().replace("\nthresholds:\n", "\n" + PAST_THE_END + "thresholds:\n")) }

        val orders = Orders.of(Hero.walkFile("a-standing-seat-is-compacted-at-a-stages-exit"), root = root)

        orders.played.filter { it.end != it.walkers }.map { it.end.delivered["compact"] to it.walkers?.delivered?.get("compact") } shouldBe listOf(3 to 2)
    }

    "the player's refusals in a seat's name are bounded: one that leaves the seat's count where it was fails the step, after two sent (#109)".config(timeout = 2.minutes) {
        var first: Long? = null
        var sent = 0
        // The office answers each refusal; this route gives every one after the first the first's count, as if it had not grown.
        val stuck = { office: kp.daemon.Office ->
            { sender: kp.mailroom.Sender, input: kotlinx.serialization.json.JsonObject ->
                sent++
                when (val offer = office.submit(sender, input)) {
                    is Offer.Answered -> Offer.Answered(offer.answer.copy(refusalsToday = first ?: offer.answer.refusalsToday.also { first = it }))
                    else -> offer
                }
            }
        }

        val failure = Hero("a-seat-paused-for-its-refusals-reaches-bora", refuse = stuck).use { hero -> runCatching { hero.rest() }.exceptionOrNull() }

        (failure is WalkFailure) shouldBe true
        failure!!.message!! shouldContain "a refusal in reviewer-1's name left its refusals.today at 1, not past 1 — the table's 3 cannot be reached"
        sent shouldBe 2
    }
})

/** A rule the walker's rules do not have: on the Principal's compact delivered, one more compact, to the TeamLead's seat. */
private const val PAST_THE_END = """- id: POOL-99
  when: a fixture's rule past the walk's end (S4.17 T6, #108)
  note: fires on the delivery of the Principal's compact, after the walk's last stepped message
  'on':
    delivered: compact
  if:
  - arg: seat
    eq: principal-1
  then:
  - send: compact
    to: teamlead
    args:
      seat: teamlead-1
      cause: stage exited
"""
