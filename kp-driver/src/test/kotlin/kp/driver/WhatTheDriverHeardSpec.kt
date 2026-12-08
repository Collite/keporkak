package kp.driver

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kp.model.SeatId
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.seconds

/**
 * KP/P4/S4.16 T1 — what the driver tells the daemon for a stage's quiet and a stage's share of a seat's cost (D-188, D-201;
 * contracts.md §2.2 "For S4.16", Amendment 79). The seam: the driver's observations with a clock — the scripted fake agent,
 * the office's [MutableClock], and what the driver tells its listener.
 */
class WhatTheDriverHeardSpec : StringSpec({
    val seat = SeatId("coder-1")

    "a coder's turn has ended and its agent writes a line every ten minutes: the driver tells each, at its time on the clock; seat.silent_for stays zero, no turn being in flight" {
        Office().use { office ->
            val marks = Files.createTempDirectory(office.root, "marks-")
            val first = marks.resolve("first")
            val second = marks.resolve("second")
            val agent = office.agent("""{"turns": [[{"do": "say", "text": "on it"}, {"do": "end"},
                {"do": "hold", "until": "$first"}, {"do": "say", "text": "the check runs"},
                {"do": "hold", "until": "$second"}, {"do": "say", "text": "the check still runs"}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()
            driver.prompt(seat, "build it").ok()

            office.clock.advance(Duration.ofMinutes(10))
            first.createFile()
            eventually(10.seconds) { office.heard.last() shouldBe (seat to Instant.parse("2026-11-15T10:10:00Z")) }
            office.clock.advance(Duration.ofMinutes(10))
            second.createFile()
            eventually(10.seconds) { office.heard.last() shouldBe (seat to Instant.parse("2026-11-15T10:20:00Z")) }

            driver.observe(seat, "seat.silent_for").ok().value shouldBe JsonPrimitive("0s")
        }
    }

    "an agent whose session is loaded reports 27.10 USD, then 27.60, then 28.30: the first is told as the first of its process, and the others not" {
        Office().use { office ->
            val before = office.agent("""{"turns": [[{"do": "usage", "used": 1000, "size": 200000, "cost": 26.80}, {"do": "end"}]]}""")
            val driver = office.driver()
            val started = driver.start(office.session("coder-1", before)).ok()
            driver.prompt(seat, "one").ok()
            driver.kill(seat, Duration.ofSeconds(2)).ok()
            eventually(10.seconds) { office.costs.size shouldBe 2 }

            val again = office.agent("""{"turns": [[
                {"do": "usage", "used": 1000, "size": 200000, "cost": 27.10},
                {"do": "usage", "used": 2000, "size": 200000, "cost": 27.60},
                {"do": "usage", "used": 3000, "size": 200000, "cost": 28.30},
                {"do": "end"}]]}""")
            driver.load(office.session("coder-1", again), started.sessionId).ok()
            driver.prompt(seat, "two").ok()

            eventually(10.seconds) { office.costs.size shouldBe 5 }
            office.costs.drop(2).map { (fact, ended) -> fact.value to ended } shouldBe
                listOf(JsonPrimitive(27.1) to false, JsonPrimitive(27.6) to false, JsonPrimitive(28.3) to false)
            office.firstCosts.map { it.value } shouldBe listOf(JsonPrimitive(26.8), JsonPrimitive(27.1))
        }
    }
})
