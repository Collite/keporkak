package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContainAnyOf
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.28 T5 — a robot rule's needs are collected only when the rule hears the trigger (contracts.md §4.4, §8 "For S4.28",
 * Amendment 108): [Engine.hears] — what the mailroom asks the world before the robots react — names each active robot's
 * `active_when` and the guards and sends of the rules whose `on` is the trigger, and no other rule's. A report about no stage
 * asks no fact for a rule that does not hear it, so such a report judges no robot rule (Amendment 107's correction ends).
 * The seam is the engine on the rules of master.
 */
class RobotNeedsSpec : StringSpec({
    val engine = supervised()
    fun Engine.asked(trigger: Trigger): List<String> = hears(State(), trigger).map { it.name }.distinct()

    "a report about no stage that no rule hears asks none of the rules' facts — TL-1's plan.proposable, POOL-2's seat.silent_for" {
        val asked = engine.asked(Trigger.Changed("office.install_owed"))
        asked shouldNotContainAnyOf listOf("plan.proposable", "seat.silent_for", "seat.tool_call_open_for", "stage.cut_at", "plan.last_stage_exited")
    }

    "a report a rule hears asks that rule's guard: plan.proposable asks TL-1's plan.proposable and office.install_owed, and not POOL-2's" {
        val asked = engine.asked(Trigger.Changed("plan.proposable", mapOf("effort" to Datum.Text("KP"))))
        asked shouldContainAll listOf("plan.proposable", "office.install_owed")
        asked shouldNotContainAnyOf listOf("seat.silent_for", "seat.tool_call_open_for")
    }

    "what the robots read for a trigger is no more than what is asked: the reaction to a report nobody hears reads nothing it was not given" {
        val trigger = Trigger.Changed("office.install_owed")
        val needs = engine.hears(State(), trigger)
        val reaction = engine.react(State(), trigger, Facts.collect(needs) { fact -> if (fact.name == "now") Datum.Text(NOW) else null })
        reaction.fired shouldBe emptyList()
    }
})
