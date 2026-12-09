package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.daemon.checkout
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines

/**
 * KP/P4/S4.16 T5 — the walker and the player on every walk (D-141, D-197; contracts.md §2.2 "For S4.16", Amendment 79). The
 * seam: each walk under `rules/walks/` played once on the daemon as a hero — the real loader, log, engine, mailroom and robots,
 * the player's own steps — and `scripts/check-rules.py --trace` beside it, compared step by step: the transitions each step
 * fired, the kinds the robots sent on it and the modes they woke. A walk whose steps mark events unordered is compared in the
 * order it is written, the walker's first order, each such step's events taken together. A walk the player cannot play is
 * named, with its reason, in [UNPLAYED] beside this spec: never bent to play.
 */
class TheWalkerAndThePlayerSpec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    "every walk under rules/walks/ is played on the player and compared with the walker step by step, or named with its reason" - {
        "the walks the player cannot play are walks of rules/walks/, each with a reason" {
            unplayed().keys.filter { it !in walks() } shouldBe emptyList()
            unplayed().filterValues { it.isBlank() }.keys shouldBe emptyList()
        }
        "each other walk: transitions, sends and wakes, step by step, as the walker's" {
            val played = walks().filter { it !in unplayed() }
            val differ = played.flatMap { walk -> runCatching { compared(walk) }.getOrElse { listOf("$walk: the player stopped — ${it.message?.lines()?.first()}") } }
            HeroReport.walkers(played.size, unplayed().size)
            differ shouldBe emptyList()
        }
    }
})

/** Where the walks the player cannot play are named: one line each, `<walk> — <reason>`; `#` begins a comment. */
private const val UNPLAYED = "TheWalkerAndThePlayerSpec.unplayed.txt"

private fun walks(): List<String> = checkout.resolve("rules/walks").listDirectoryEntries("*.yaml").map { it.name.removeSuffix(".yaml") }.sorted()

private fun unplayed(): Map<String, String> = checkout.resolve("kp-daemon/src/test/kotlin/kp/daemon/hero/$UNPLAYED").readLines()
    .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    .associate { line -> line.substringBefore(" — ").trim() to line.substringAfter(" — ", "").trim() }

/** What one step did: its transitions, the kinds the robots sent and the modes they woke. */
private data class Did(val transitions: List<String>, val sends: List<String>, val wakes: List<String>) {
    operator fun plus(other: Did) = Did(transitions + other.transitions, sends + other.sends, wakes + other.wakes)
    fun sorted() = Did(transitions.sorted(), sends.sorted(), wakes.sorted())
}

/** Each step of [walk] where the player and the walker differ: `<walk> step <n>: player <did>, walker <did>`. */
private fun compared(walk: String): List<String> {
    val walker = walkerSteps(Hero.walkFile(walk))
    // The walk's first order, as TheOrdersSpec plays it: an unordered step is its events, one step each, in the order written.
    // Each played step is taken back to the number of the step it is in the walk as written.
    val written = kp.daemon.Walk.read(Hero.walkFile(walk))
    val numberAsWritten = written.steps.flatMapIndexed { at, step ->
        List((step.fields["unordered"] as? kp.engine.Datum.Items)?.items?.size ?: 1) { at + 1 }
    }
    val player = Hero(walk, amend = { it.orders().first().walk }).use { hero ->
        hero.rest()
        hero.player.played.groupBy { numberAsWritten.getOrElse(it.number - 1) { _ -> it.number } }.mapValues { (_, steps) ->
            steps.map { played -> hero.player.observed(played).let { (t, s, w) -> Did(t, s, w) } }.reduce(Did::plus)
        }
    }
    val unordered = walker.filterValues { it.second }.keys
    return (walker.keys + player.keys).sorted().distinct().mapNotNull { number ->
        val mine = player[number]?.let { if (number in unordered) it.sorted() else it }
        val theirs = walker[number]?.first?.let { if (number in unordered) it.sorted() else it }
        if (mine == theirs) null else "$walk step $number: player $mine, walker $theirs"
    }
}

/** The walker's steps in the walk's first order — each by its number, what it did, and whether its events are unordered. */
private fun walkerSteps(file: Path): Map<Int, Pair<Did, Boolean>> {
    val python = checkout.resolve("build/python/bin/python")
    val process = ProcessBuilder(python.toString(), checkout.resolve("scripts/check-rules.py").toString(), "--trace", file.toString())
        .directory(checkout.toFile()).redirectErrorStream(true).start()
    val lines = process.inputStream.bufferedReader().readLines()
    check(process.waitFor(10, TimeUnit.MINUTES)) { "the walker did not end" }
    lines.filter { it.startsWith("FAIL walk ") }.let { failures -> check(failures.isEmpty()) { failures.joinToString("\n") } }
    val steps = LinkedHashMap<Int, Pair<Did, Boolean>>()
    val ordered = HashSet<Int>()
    for (line in lines.filter { it.startsWith("TRACE ") || it.startsWith("ORDER ") }) {
        // The first order ends where an unordered step's second order begins: the walker plays it from the state before that step.
        if (line.startsWith("ORDER ")) {
            if (!ordered.add(Json.parseToJsonElement(line.removePrefix("ORDER ")).jsonObject.getValue("step").jsonPrimitive.int)) break
            continue
        }
        val trace = Json.parseToJsonElement(line.removePrefix("TRACE ")).jsonObject
        val number = trace.getValue("step").jsonPrimitive.int
        fun texts(key: String) = (trace[key]?.jsonArray ?: emptyList()).map { it.jsonPrimitive.content }
        val did = Did(texts("fired"), texts("sends"), texts("wakes"))
        val event = "event" in trace
        steps[number] = steps[number]?.let { (was, _) -> (was + did) to true } ?: (did to event)
    }
    return steps
}
