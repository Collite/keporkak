package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * S4.0 T1 — `pool/offices.yaml`'s `standing` (contracts.md §9, Amendment 56): the seats an office keeps for as long as it
 * works, as the daemon's load reads them, for the next developer. The cases both validators share are
 * `TheRolesGetSeatsSpec`'s.
 */
class StandingSpec : StringSpec({
    // S4.1 (D-207): dsk's fourth standing seat is its QA seat.
    "master's dsk names its four standing seats, each a seat and its role, in the file's order; panda, which leaves the key out, names none" {
        val offices = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.pool.offices
        offices.getValue("dsk").standing shouldBe listOf(Standing("pool-1", "pool"), Standing("teamlead-1", "teamlead"), Standing("principal-1", "principal"), Standing("qa-1", "qa"))
        offices.getValue("panda").standing shouldBe emptyList()
    }

    "an empty list passes; a standing that is no list, an entry that is not a seat and a role, and an entry with another key are problems" {
        val written = "    standing:\n      - {seat: pool-1, role: pool}\n      - {seat: teamlead-1, role: teamlead}\n      - {seat: principal-1, role: principal}\n      - {seat: qa-1, role: qa}\n"
        problemsAfter("pool/offices.yaml", written, "    standing: []\n") shouldBe emptyList()
        problemsAfter("pool/offices.yaml", written, "    standing: pool-1\n") shouldBe listOf("pool/offices.yaml: dsk: standing must be a list of {seat, role}")
        problemsAfter("pool/offices.yaml", written, "    standing: [{seat: pool-1, role: 5}]\n") shouldBe listOf("pool/offices.yaml: dsk: standing entry 1 must be {seat, role}")
        problemsAfter("pool/offices.yaml", written, "    standing: [pool-1]\n") shouldBe listOf("pool/offices.yaml: dsk: standing entry 1 must be {seat, role}")
    }
})
