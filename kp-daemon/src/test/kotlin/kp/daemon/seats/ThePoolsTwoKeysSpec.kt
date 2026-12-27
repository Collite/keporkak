package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.daemon.InForceRules
import kp.daemon.RuleFiles
import kp.daemon.TestOffice
import kp.daemon.checkRules
import kp.daemon.daemonLoad
import kp.daemon.rewrite
import kp.rules.Scheduled
import kp.rules.SeatJob
import kp.rules.Standing
import java.nio.file.Path

/**
 * KP/P4/S4.6 T2 — the pool's two keys (contracts.md §9 "For S4.6", Amendment 119): an office's `scheduled: {linger, seats}` and
 * `schedule: {<name>: "HH:MM"}`, as both validators read them — `scripts/check-rules.py --pool` and the daemon's load
 * (`ReadPool.readOffices`) — on a copy of the checkout's pool a case writes. Each refusal names the office and the key, in the
 * same words from both. An office with neither key loads as before.
 */
class ThePoolsTwoKeysSpec : StringSpec({
    "the checkout's dsk names its three scheduled seats, its linger and the Reaper's scan; panda, with neither key, names none; both validators pass it" {
        val copy = TestOffice.copyOfTheRules()
        bothSay(copy).shouldBeEmpty()
        val offices = InForceRules.of(RuleFiles(copy).read()).first!!.ruleSet.pool.offices
        // Each with its job since the worked rule edit of S5.3 (T12; Amendment 124, D-434, D-435).
        offices.getValue("dsk").scheduled shouldBe Scheduled("10m", listOf(
            Standing("retro-1", "retro", SeatJob(listOf("retro-report"), "60m", "notes/retro-1.md")),
            Standing("reaper-1", "reaper", SeatJob(listOf("attack-plan"), "30m", "notes/reaper-1.md")),
            Standing("deputy-1", "deputy", SeatJob(listOf("shadow-ruling", "digest"), "30m", "notes/deputy-1.md"))))
        offices.getValue("dsk").schedule shouldBe mapOf("reaper-scan" to "06:30")
        offices.getValue("panda").scheduled shouldBe null
        offices.getValue("panda").schedule shouldBe emptyMap()
    }

    "an office with neither key loads as today: dsk without them reads as the checkout's dsk but for the two" {
        val without = TestOffice.copyOfTheRules().also { rules -> rules.resolve(OFFICES).rewrite { it.replace(BLOCK, "") } }
        bothSay(without).shouldBeEmpty()
        val read = InForceRules.of(RuleFiles(without).read()).first!!.ruleSet.pool.offices.getValue("dsk")
        val checkout = InForceRules.of(RuleFiles(TestOffice.copyOfTheRules()).read()).first!!.ruleSet.pool.offices.getValue("dsk")
        read shouldBe checkout.copy(scheduled = null, schedule = emptyMap())
    }

    // [check-rules.py scheduled_problems · ReadPool.scheduled]
    "a scheduled seat whose role no persona declares is refused by both, naming the seat and the role" {
        bothSay(scheduled(seats = "[{seat: retro-1, role: retro}, {seat: tester-1, role: tester}]")) shouldBe
            twice("pool/offices.yaml: dsk: scheduled seat 'tester-1' names role 'tester', which no persona declares")
    }

    "a seat named twice under scheduled is refused by both" {
        bothSay(scheduled(seats = "[{seat: retro-1, role: retro}, {seat: retro-1, role: reaper}]")) shouldBe
            twice("pool/offices.yaml: dsk: scheduled names seat 'retro-1' twice")
    }

    "a seat both standing and scheduled is refused by both" {
        bothSay(scheduled(seats = "[{seat: retro-1, role: retro}, {seat: qa-1, role: qa}]")) shouldBe
            twice("pool/offices.yaml: dsk: seat 'qa-1' is both standing and scheduled")
    }

    "a linger that is no duration is refused by both; zero is none" {
        bothSay(scheduled(linger = "soon")) shouldBe twice("pool/offices.yaml: dsk: scheduled.linger must be a duration such as 10m")
        bothSay(scheduled(linger = "0m")) shouldBe twice("pool/offices.yaml: dsk: scheduled.linger must be a duration such as 10m")
    }

    "a time that is no time of day is refused by both; midnight and 23:59 are times" {
        bothSay(schedule("\"24:00\"")) shouldBe twice("pool/offices.yaml: dsk: schedule.reaper-scan must be a time of day, \"HH:MM\"")
        bothSay(schedule("\"6:30\"")) shouldBe twice("pool/offices.yaml: dsk: schedule.reaper-scan must be a time of day, \"HH:MM\"")
        bothSay(schedule("\"06:30 CET\"")) shouldBe twice("pool/offices.yaml: dsk: schedule.reaper-scan must be a time of day, \"HH:MM\"")
        bothSay(schedule("\"00:00\"")).shouldBeEmpty()
        bothSay(schedule("\"23:59\"")).shouldBeEmpty()
    }
})

private const val OFFICES = "pool/offices.yaml"

/** dsk's two keys as the pool's hunk writes them, from `scheduled:` to the schedule's last time. */
private val BLOCK = Regex("(?m)^    scheduled:\n(?:      .*\n|        .*\n)*    # .*\n(?:    # .*\n)*    schedule:\n(?:      .*\n)*")

/** A copy of the checkout's rules whose dsk names [seats] under `scheduled`, with [linger]; its schedule as the checkout's. */
private fun scheduled(seats: String = "[{seat: retro-1, role: retro}]", linger: String = "10m"): Path = TestOffice.copyOfTheRules().also { rules ->
    rules.resolve(OFFICES).rewrite { text ->
        check(BLOCK.containsMatchIn(text)) { "the checkout's dsk names no scheduled seats" }
        text.replace(BLOCK, "    scheduled:\n      linger: $linger\n      seats: $seats\n    schedule:\n      reaper-scan: \"06:30\"\n")
    }
}

/** A copy of the checkout's rules whose dsk's `reaper-scan` is at [time], as the file writes it. */
private fun schedule(time: String): Path = TestOffice.copyOfTheRules().also { rules ->
    rules.resolve(OFFICES).rewrite { text ->
        check(BLOCK.containsMatchIn(text)) { "the checkout's dsk names no schedule" }
        text.replace(BLOCK, "    scheduled:\n      linger: 10m\n      seats: [{seat: retro-1, role: retro}]\n    schedule:\n      reaper-scan: $time\n")
    }
}

/** What check-rules.py says of [rules], then what the daemon's load says. */
private fun bothSay(rules: Path): List<String> = checkRules(rules) + daemonLoad(rules)

private fun twice(problem: String) = listOf(problem, problem)
