package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.rules.COMPANY_SETTINGS
import kp.rules.PROJECT_SETTINGS

/**
 * KP/P5/S5.8 T6, T8 (D-420, D-455, D-461; architecture.md §10.4): the position in force is looked up at each judgement by scope — the
 * phase's own, else the project's, else the company's, else the first preset — and a phase's own is in force when it was said `--now`;
 * a later `--now` of a wider scope reaches the running phase. Every judgement's record names the position it saw. The seat: the
 * engine's [positionOf] and a judgement.
 */
class ThePositionByScopeSpec : StringSpec({
    fun rules(company: String? = null, project: String? = null) = ruleSet(listOfNotNull(
        company?.let { COMPANY_SETTINGS to "version: 1\n$it" }, project?.let { PROJECT_SETTINGS to "version: 1\n$it" }).toMap())

    "with no setting, the first preset — Bora's — at every scope" {
        positionOf(master, "stops", "KP/P5") shouldBe Seen("stops", "bora", PRESET_SCOPE)
    }

    "the company's, else: the project's over it, and a phase's own said --now over both" {
        val company = "gauges:\n  stops: {position: careful, by: bora, at: '2027-01-02T08:00:00Z', now: true}\n"
        positionOf(rules(company), "stops", "KP/P5") shouldBe Seen("stops", "careful", COMPANY_SCOPE)
        positionOf(rules(company, "gauges:\n  stops: {position: bora, now: true}\n"), "stops", "KP/P5") shouldBe Seen("stops", "bora", PROJECT_SCOPE)
        val phase = "phases:\n  KP/P5:\n    stops: {position: bora, now: true, by: bora, at: '2027-01-02T09:00:00Z'}\n"
        positionOf(rules(company, phase), "stops", "KP/P5") shouldBe Seen("stops", "bora", "$PHASE_SCOPE KP/P5")
        // Another phase reads the company's.
        positionOf(rules(company, phase), "stops", "KP/P6") shouldBe Seen("stops", "careful", COMPANY_SCOPE)
    }

    "T8: a phase's own said without --now waits for the phase's next hand-over; a later --now of the company reaches the running phase" {
        val waiting = "phases:\n  KP/P5:\n    stops: {position: careful, by: bora, at: '2027-01-02T09:00:00Z'}\n"
        positionOf(rules(project = waiting), "stops", "KP/P5") shouldBe Seen("stops", "bora", PRESET_SCOPE)
        val own = "phases:\n  KP/P5:\n    stops: {position: careful, now: true, by: bora, at: '2027-01-02T09:00:00Z'}\n"
        val later = "gauges:\n  stops: {position: bora, now: true, by: bora, at: '2027-01-02T10:00:00Z'}\n"
        val earlier = "gauges:\n  stops: {position: bora, now: true, by: bora, at: '2027-01-02T08:00:00Z'}\n"
        positionOf(rules(later, own), "stops", "KP/P5") shouldBe Seen("stops", "bora", COMPANY_SCOPE)
        positionOf(rules(earlier, own), "stops", "KP/P5") shouldBe Seen("stops", "careful", "$PHASE_SCOPE KP/P5")
        // Said without --now, the company's later move waits for the hand-over: the phase keeps its own.
        positionOf(rules(later.replace("now: true, ", ""), own), "stops", "KP/P5") shouldBe Seen("stops", "careful", "$PHASE_SCOPE KP/P5")
    }

    "a budget kept for a seat or the office is no phase's: its gauge reads the project's, else the company's" {
        val phase = "phases:\n  KP/P5:\n    status_reports: {position: careful, now: true}\n"
        phaseFor(master, "status_reports", "KP/P5/S5.8") shouldBe null
        phaseFor(master, "stops", "KP/P5/S5.8") shouldBe "KP/P5"
        positionOf(rules(project = phase), "status_reports", phaseFor(master, "status_reports", "KP/P5/S5.8")) shouldBe Seen("status_reports", "bora", PRESET_SCOPE)
    }

})
