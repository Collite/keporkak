package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.rules.COMPANY_SETTINGS
import kp.rules.PROJECT_SETTINGS

/**
 * KP/P5/S5.9 T4 (contracts.md §4 "For S5.9", Amendment 136; D-449, D-455; architecture.md §10.4, §10.12): a position the hand-over
 * sets is the phase's own, in force from the hand-over; the later of the hand-over and a move said `--now` is in force; a move said
 * without `--now` — the company's, the project's, or a phase's own — waits for the next hand-over: in force for a phase handed over
 * at or after it, passed over for one handed over before it or never. The seam: the engine's [positionOf], given the hand-over the
 * state holds ([handedOverOf]); the walks `a-position-the-hand-over-sets-is-the-phases-own` and the two of a move said without --now
 * hold the same through a judgement.
 */
class TheHandOverPositionsSpec : StringSpec({
    fun rules(company: String? = null, project: String? = null) = ruleSet(listOfNotNull(
        company?.let { COMPANY_SETTINGS to "version: 1\n$it" }, project?.let { PROJECT_SETTINGS to "version: 1\n$it" }).toMap())
    fun company(position: String, at: String, now: Boolean) = "gauges:\n  stops: {position: $position, by: bora, at: '$at'${if (now) ", now: true" else ""}}\n"
    val nine = HandedOver("2027-01-02T09:00:00Z", mapOf("stops" to "careful"))

    "a position the hand-over sets is the phase's own, from the hand-over" {
        positionOf(master, "stops", "KP/P7", nine) shouldBe Seen("stops", "careful", "$PHASE_SCOPE KP/P7")
        positionOf(master, "stops", "KP/P7") shouldBe Seen("stops", "bora", PRESET_SCOPE)
        // Another gauge the hand-over does not set reads the scopes below.
        positionOf(master, "fix_rounds", "KP/P7", nine) shouldBe Seen("fix_rounds", "bora", PRESET_SCOPE)
    }

    "the later of the hand-over and a move said --now: the company's at ten reaches the phase; at eight, the hand-over's stands" {
        positionOf(rules(company("bora", "2027-01-02T10:00:00Z", now = true)), "stops", "KP/P7", nine) shouldBe Seen("stops", "bora", COMPANY_SCOPE)
        positionOf(rules(company("bora", "2027-01-02T08:00:00Z", now = true)), "stops", "KP/P7", nine) shouldBe Seen("stops", "careful", "$PHASE_SCOPE KP/P7")
        // The phase's own said --now at ten takes the hand-over's place.
        val own = "phases:\n  KP/P7:\n    stops: {position: bora, now: true, by: bora, at: '2027-01-02T10:00:00Z'}\n"
        positionOf(rules(project = own), "stops", "KP/P7", nine) shouldBe Seen("stops", "bora", "$PHASE_SCOPE KP/P7")
    }

    "a company's move said without --now waits for the next hand-over: in force for a phase handed over after it, passed over before it or never" {
        val eight = rules(company("careful", "2027-01-02T08:00:00Z", now = false))
        val none = HandedOver("2027-01-02T09:00:00Z", emptyMap())
        positionOf(eight, "stops", "KP/P7", none) shouldBe Seen("stops", "careful", COMPANY_SCOPE)
        positionOf(eight, "stops", "KP/P7", HandedOver("2027-01-02T07:00:00Z", emptyMap())) shouldBe Seen("stops", "bora", PRESET_SCOPE)
        positionOf(eight, "stops", "KP/P5") shouldBe Seen("stops", "bora", PRESET_SCOPE)
        // A project's the same: a running phase handed over before it reads the company's said --now below it.
        val both = rules(company("careful", "2027-01-02T06:00:00Z", now = true), "gauges:\n  stops: {position: bora, by: bora, at: '2027-01-02T08:00:00Z'}\n")
        positionOf(both, "stops", "KP/P7", HandedOver("2027-01-02T07:00:00Z", emptyMap())) shouldBe Seen("stops", "careful", COMPANY_SCOPE)
        positionOf(both, "stops", "KP/P7", none) shouldBe Seen("stops", "bora", PROJECT_SCOPE)
    }

    "a phase's own move said without --now waits for its hand-over and is in force from it; one made after the hand-over waits for the next" {
        val waiting = { at: String -> rules(project = "waiting:\n  KP/P7:\n    stops: {position: careful, by: bora, at: '$at'}\n") }
        val none = HandedOver("2027-01-02T09:00:00Z", emptyMap())
        positionOf(waiting("2027-01-02T08:00:00Z"), "stops", "KP/P7", none) shouldBe Seen("stops", "careful", "$PHASE_SCOPE KP/P7")
        positionOf(waiting("2027-01-02T10:00:00Z"), "stops", "KP/P7", none) shouldBe Seen("stops", "bora", PRESET_SCOPE)
        positionOf(waiting("2027-01-02T08:00:00Z"), "stops", "KP/P7") shouldBe Seen("stops", "bora", PRESET_SCOPE)
    }
})
