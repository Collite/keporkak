package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.26 T2 — `pool/offices.yaml`'s `keep_runs` (contracts.md §9, Amendment 104; D-272): whether an office writes a
 * stage's run at its exit, as the daemon's load reads it — optional, true or false, anything else a problem in the words
 * `scripts/check-rules.py` and the office check use too.
 */
class KeepRunsSpec : StringSpec({
    val seatPath = "seat_path: [\"~/.local/share/mise/shims\"]"

    "an office that leaves the key out keeps no runs; true and false load as written" {
        val offices = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.pool.offices
        offices.getValue("panda").keepRuns shouldBe false
        problemsAfter("pool/offices.yaml", seatPath, "$seatPath\n    keep_runs: true") shouldBe emptyList()
        problemsAfter("pool/offices.yaml", seatPath, "$seatPath\n    keep_runs: false") shouldBe emptyList()
    }

    "a value that is not true or false is a problem of the office, in one sentence" {
        // A quoted "true" is refused already, as every quoted scalar that would read as a boolean is.
        listOf("yes", "1", "[true]", "").forEach { value ->
            problemsAfter("pool/offices.yaml", seatPath, "$seatPath\n    keep_runs: $value") shouldBe listOf("pool/offices.yaml: dsk: keep_runs must be true or false")
        }
    }
})
