package kp.driver

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.yamlMap
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.serialization.json.JsonPrimitive
import kp.model.SeatId
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.seconds

/**
 * S2.1 T6 — the facts the driver observes: one spec named after each `seat.*` fact whose source is O in
 * `rules/vocabulary.yaml`, and the checks that hold the driver to the vocabulary and to reporting, never concluding.
 * Each fact is shown as its `fact` record's content.
 */
class SeatFactsSpec : StringSpec({
    val seat = SeatId("coder-1")
    fun Driver.fact(name: String, window: UsageWindow? = null) = observe(seat, name, window).ok().content().toString()

    "seat.process_gone is false while the agent runs, and true at once when its process ends, with the exit code" {
        Office().use { office ->
            val agent = office.agent("{}")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()
            val pid = agent.pids().single()
            driver.fact("seat.process_gone") shouldBe """{"fact":"seat.process_gone","subject":"coder-1","value":false,"evidence":"the agent's process $pid is running"}"""

            ProcessHandle.of(pid).get().destroyForcibly()

            eventually(10.seconds) {
                office.facts.map { it.content().toString() } shouldContain
                    """{"fact":"seat.process_gone","subject":"coder-1","value":true,"evidence":"the agent's process ended with exit code 137 at 2026-11-15T10:00:00Z"}"""
            }
            driver.fact("seat.process_gone") shouldBe """{"fact":"seat.process_gone","subject":"coder-1","value":true,"evidence":"the agent's process ended with exit code 137 at 2026-11-15T10:00:00Z"}"""
        }
    }

    "seat.protocol_closed is reported when the agent closes the protocol, though its process still runs" {
        Office().use { office ->
            val agent = office.agent("""{"turns": [[{"do": "hangup"}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()
            driver.fact("seat.protocol_closed") shouldBe """{"fact":"seat.protocol_closed","subject":"coder-1","value":false,"evidence":"the protocol is open"}"""

            driver.prompt(seat, "hang up") shouldBe Outcome.Failed("the protocol closed during the turn")

            office.facts.map { it.content().toString() } shouldContain
                """{"fact":"seat.protocol_closed","subject":"coder-1","value":true,"evidence":"the protocol closed at 2026-11-15T10:00:00Z"}"""
            driver.observe(seat, "seat.process_gone").ok().value shouldBe JsonPrimitive(false)
        }
    }

    "seat.silent_for is the time since the agent last sent anything while a turn is in flight, and zero with none" {
        Office().use { office ->
            val agent = office.agent("""{"turns": [[{"do": "tool", "id": "t1", "title": "sleep 300"}, {"do": "run", "seconds": 300}, {"do": "end"}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()
            driver.fact("seat.silent_for") shouldBe """{"fact":"seat.silent_for","subject":"coder-1","value":"0s","evidence":"no turn is in flight"}"""
            val turn = async { driver.prompt(seat, "run it") }
            eventually(10.seconds) { agent.received("child") shouldHaveSize 1 }

            office.clock.advance(Duration.ofMillis(42_500))

            driver.fact("seat.silent_for") shouldBe """{"fact":"seat.silent_for","subject":"coder-1","value":"42.5s","evidence":"a turn is in flight since 2026-11-15T10:00:00Z; the agent last sent something at 2026-11-15T10:00:00Z"}"""
            driver.cancel(seat).ok()
            turn.await().ok()
            driver.observe(seat, "seat.silent_for").ok().value shouldBe JsonPrimitive("0s")
        }
    }

    "seat.tool_call_open_for is the time since the oldest open tool call was opened, and zero with none" {
        Office().use { office ->
            val agent = office.agent("""{"turns": [[{"do": "tool", "id": "t1", "title": "sleep 300"}, {"do": "tool_update", "id": "t1", "status": "in_progress"}, {"do": "run", "seconds": 300}, {"do": "end"}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()
            driver.fact("seat.tool_call_open_for") shouldBe """{"fact":"seat.tool_call_open_for","subject":"coder-1","value":"0s","evidence":"no tool call is open"}"""
            val turn = async { driver.prompt(seat, "run it") }
            eventually(10.seconds) { agent.received("child") shouldHaveSize 1 }

            office.clock.advance(Duration.ofSeconds(7))

            eventually(10.seconds) {
                driver.fact("seat.tool_call_open_for") shouldBe """{"fact":"seat.tool_call_open_for","subject":"coder-1","value":"7s","evidence":"tool call t1 is open since 2026-11-15T10:00:00Z (1 open)"}"""
            }
            driver.cancel(seat).ok()
            turn.await().ok().stopReason shouldBe "cancelled"
            driver.observe(seat, "seat.tool_call_open_for").ok().value shouldBe JsonPrimitive("0s")
        }
    }

    "seat.context_used is the fraction of the context window the agent last reported in use" {
        Office().use { office ->
            val agent = office.agent("""{"turns": [[{"do": "usage", "used": 50000, "size": 200000}, {"do": "end"}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()
            driver.observe(seat, "seat.context_used") shouldBe Outcome.Failed("the agent has reported no context usage yet")

            driver.prompt(seat, "read").ok()

            driver.fact("seat.context_used") shouldBe """{"fact":"seat.context_used","subject":"coder-1","value":0.25,"evidence":"50000 of 200000 at 2026-11-15T10:00:00Z"}"""
        }
    }

    "seat.usage is the tokens of the last turn that ended, and their sum over the session" {
        Office().use { office ->
            val agent = office.agent("""{"turns": [
                [{"do": "end", "usage": {"input": 100, "output": 20, "total": 120}}],
                [{"do": "end", "usage": {"input": 50, "output": 5, "total": 55}}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()

            driver.prompt(seat, "one").ok()
            driver.prompt(seat, "two").ok()

            // Each turn counted by its parts weighted (S3.13, Amendment 44): 100 + 5 × 20 = 200, then 50 + 5 × 5 = 75.
            driver.fact("seat.usage", UsageWindow.TURN) shouldBe """{"fact":"seat.usage","subject":"coder-1","value":75,"evidence":"the last turn ended at 2026-11-15T10:00:00Z: """ +
                """input 50, output 5, cache write not reported (0), cache read not reported (0); weighted 75 by input 1, output 5, cache write 1.25, cache read 0.1"}"""
            driver.fact("seat.usage", UsageWindow.SESSION) shouldBe
                """{"fact":"seat.usage","subject":"coder-1","value":275,"evidence":"2 turns ended in this session, 2 with usage reported, each counted by its parts weighted"}"""
            driver.observe(seat, "seat.usage") shouldBe Outcome.Failed("seat.usage needs a window: turn or session")
        }
    }

    "seat.usage after a turn's report — a model turn Claude Code starts with no prompt, to answer a task's notification — holds what the pinned adapter reports of it: no token, only the session's cost and the turn's origin; so it counts each reported turn once and guesses nothing (S4.11 T5)" {
        // What the pinned adapter (0.106.0, `dist/v1/acp-agent.js`, its `result` case) sends for such a turn: its result is
        // `isAutonomousResult`, its tokens kept out of the next prompt's usage, and "reported separately via the usage_update" —
        // which holds the context used, its size, `cost` (the session's `total_cost_usd`) and `_meta["_claude/origin"]`.
        Office().use { office ->
            val agent = office.agent("""{"turns": [
                [{"do": "end", "usage": {"input": 100, "output": 20, "total": 120}},
                 {"do": "tool", "id": "t9", "title": "tail -c 300 check.log"}, {"do": "tool_update", "id": "t9", "status": "completed"},
                 {"do": "usage", "used": 120000, "size": 200000, "cost": 4.25, "origin": "task-notification"}],
                [{"do": "end", "usage": {"input": 50, "output": 5, "total": 55}}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()

            driver.prompt(seat, "one").ok()
            eventually(10.seconds) { driver.observe(seat, "seat.context_used").ok().value shouldBe JsonPrimitive(0.6) }
            val between = driver.fact("seat.usage", UsageWindow.SESSION)
            driver.prompt(seat, "two").ok()

            // 100 + 5 × 20 = 200 after the first report, and nothing more for what came after it; then 50 + 5 × 5 = 75.
            between shouldBe """{"fact":"seat.usage","subject":"coder-1","value":200,"evidence":"1 turns ended in this session, 1 with usage reported, each counted by its parts weighted"}"""
            driver.fact("seat.usage", UsageWindow.SESSION) shouldBe
                """{"fact":"seat.usage","subject":"coder-1","value":275,"evidence":"2 turns ended in this session, 2 with usage reported, each counted by its parts weighted"}"""
            driver.observe(seat, "seat.usage", UsageWindow.TURN).ok().value shouldBe JsonPrimitive(75)
        }
    }

    "seat.usage counts a turn's four parts by the weights in force when it ended — a cache read a tenth of an input token — and nothing without weights" {
        Office().use { office ->
            val agent = office.agent("""{"turns": [[{"do": "end", "usage": {"input": 100, "output": 10, "cache_write": 1000, "cache_read": 10000, "total": 11110}}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()

            driver.prompt(seat, "one").ok()

            driver.observe(seat, "seat.usage", UsageWindow.TURN).ok().value shouldBe JsonPrimitive(2400)
            Office().use { other ->
                val unweighted = other.driver()
                unweighted.start(other.session("coder-1", other.agent("""{"turns": [[{"do": "end", "usage": {"input": 100, "output": 10, "total": 110}}]]}"""), weights = null)).ok()
                unweighted.prompt(seat, "one").ok()
                unweighted.observe(seat, "seat.usage", UsageWindow.TURN) shouldBe Outcome.Failed("the last turn, ended at 2026-11-15T10:00:00Z, is not counted: no weights were in force")
            }
        }
    }

    "seat.cost is the session's cost in USD as its agent last reported it with a usage_update — 0.40, then 1.20, then 1.30 — each told to the listener, and the last once more when the session ends; a usage_update with no cost tells nothing (S4.12 T5)" {
        Office().use { office ->
            val agent = office.agent("""{"turns": [[
                {"do": "usage", "used": 1000, "size": 200000, "cost": 0.40},
                {"do": "usage", "used": 2000, "size": 200000, "cost": 1.20},
                {"do": "usage", "used": 3000, "size": 200000, "cost": 1.30},
                {"do": "usage", "used": 4000, "size": 200000},
                {"do": "end", "usage": {"input": 10, "output": 1, "total": 11}}]]}""")
            val driver = office.driver()
            driver.start(office.session("coder-1", agent)).ok()
            driver.observe(seat, "seat.cost") shouldBe Outcome.Failed("the agent has reported no cost in this session yet")

            driver.prompt(seat, "one").ok()

            eventually(10.seconds) { office.costs.map { (fact, ended) -> fact.value to ended } shouldBe
                listOf(JsonPrimitive(0.4) to false, JsonPrimitive(1.2) to false, JsonPrimitive(1.3) to false) }
            driver.fact("seat.cost") shouldBe """{"fact":"seat.cost","subject":"coder-1","value":1.3,"evidence":"the agent's own reckoning at list prices of this session's cost, """ +
                """last reported at 2026-11-15T10:00:00Z; the session's whole life, which does not start again at a load"}"""
            ProcessHandle.of(agent.pids().single()).get().destroyForcibly()
            eventually(10.seconds) { office.costs.size shouldBe 4 }
            office.costs.last().let { (fact, ended) -> listOf(fact.value, ended, fact.evidence.endsWith("; the session ended")) } shouldBe listOf(JsonPrimitive(1.3), true, true)
            Thread.sleep(500)
            office.costs shouldHaveSize 4
        }
    }

    "the driver observes exactly the vocabulary's seat facts whose source is O, and each has a spec named after it" {
        val vocabulary = Yaml.default.parseToYamlNode(root("rules/vocabulary.yaml").readText()).yamlMap.get<com.charleskorn.kaml.YamlMap>("facts")!!
        // `seat.ended_with_daemon` is the daemon's start's to say, not the driver's: whether a seat's process ended with the
        // daemon before it (contracts.md §2.2, §4.4, Amendment 57) — kp-daemon's Seats answers it.
        val observed = vocabulary.entries.filter { (name, fields) -> name.content.startsWith("seat.") && fields.yamlMap.getScalar("source")?.content == "O" }.keys.map { it.content }.toSet() -
            "seat.ended_with_daemon"

        SeatFacts.names shouldBe observed
        val specs = Regex("^\\s*\"(seat\\.[a-z_]+) ", RegexOption.MULTILINE).findAll(root("kp-driver/src/test/kotlin/kp/driver/SeatFactsSpec.kt").readText()).map { it.groupValues[1] }.toSet()
        specs shouldBe observed
    }

    "a fact the vocabulary does not hold cannot be made or asked for" {
        shouldThrow<IllegalArgumentException> { ObservedFact("seat.stalled", SeatId("coder-1"), JsonPrimitive(true), "") }
        Office().use { office ->
            office.driver().observe(seat, "seat.idle") shouldBe Outcome.Failed("the driver observes no fact named seat.idle")
        }
    }

    "the transcript is <roots.seats>/_transcripts/<seat>.log, appended across the seat's sessions" {
        Office().use { office ->
            office.driver().use { it.start(office.session("coder-1", office.agent("{}"))).ok() }
            val first = office.transcript("coder-1")

            office.driver().start(office.session("coder-1", office.agent("{}"))).ok()

            Files.exists(office.seats.resolve("_transcripts/coder-1.log")) shouldBe true
            office.transcript("coder-1").take(first.size) shouldBe first
            office.transcript("coder-1").count { it.contains(" coder-1 started: session ") } shouldBe 2
        }
    }
})

private fun root(path: String): Path = Path.of(System.getProperty("kp.root")).resolve(path)
