package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * S2.4 — `pool/offices.yaml`'s `watch` (contracts.md §9, Amendment 22): how often the daemon reports its seats' facts. S4.14
 * (contracts.md §7, §10, Amendment 73): `origin_every`, how often it follows the project's origin.
 */
class WatchPeriodSpec : StringSpec({
    val watch = "watch: {every: 30s, origin_every: 2m}"

    "an office says how often its seats are watched, as a duration; master's watches Panda's every 30s and follows origin every 2m" {
        val panda = filesOnMaster().let { Rules.load(it) as Loaded.Valid }.ruleSet.pool.offices.getValue("panda")
        panda.watchEvery shouldBe "30s"
        panda.originEvery shouldBe "2m"
    }

    "a watch period that is missing, no duration, zero, or beside an unknown field is a problem" {
        problemsAfter("pool/offices.yaml", "    $watch\n", "") shouldBe listOf("pool/offices.yaml: panda: watch.every must be a duration such as 30s")
        problemsAfter("pool/offices.yaml", watch, "watch: {every: 30}") shouldBe listOf("pool/offices.yaml: panda: watch.every must be a duration such as 30s")
        problemsAfter("pool/offices.yaml", watch, "watch: {every: 0s}") shouldBe listOf("pool/offices.yaml: panda: watch.every must be a duration such as 30s")
        problemsAfter("pool/offices.yaml", watch, "watch: {every: 30s, limit: 5m}") shouldBe listOf("pool/offices.yaml: panda: unknown field 'watch.limit'")
    }

    "origin_every may be left out; one that is no duration or zero is a problem" {
        problemsAfter("pool/offices.yaml", watch, "watch: {every: 30s}") shouldBe emptyList()
        problemsAfter("pool/offices.yaml", watch, "watch: {every: 30s, origin_every: 2}") shouldBe listOf("pool/offices.yaml: panda: watch.origin_every must be a duration such as 2m")
        problemsAfter("pool/offices.yaml", watch, "watch: {every: 30s, origin_every: 0s}") shouldBe listOf("pool/offices.yaml: panda: watch.origin_every must be a duration such as 2m")
    }
})
