package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kp.daemon.TestOffice
import kp.daemon.checkout
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P5/S5.4 T9 — the proof that part I is inert (contracts.md §3 "For S5.4", Amendment 129). The seam: the daemon as a hero
 * plays each walk under `rules/walks/` — the real loader, log, engine, mailroom and robots — twice: under the rules as they
 * are, with each role's `reports_to`, and under the same rules with every form of the line taken out (`reports_to`,
 * `asks_first`, `outside`, `beside`), as before this stage. Every decision is the same: each step's outcome, transitions, robots'
 * sends and wakes, and every delivery, refusal and expiry by its rule. A walk the player cannot play is the one
 * TheWalkerAndThePlayerSpec names, for its reason.
 */
class TheLineIsInertSpec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    "every walk of master decides the same under the rules with the line and without it" {
        val before = withoutTheLine()
        try {
            val played = walks().filter { it !in unplayed() }
            val differ = played.flatMap { walk ->
                runCatching {
                    val after = written(walk, checkout)
                    val without = written(walk, before)
                    if (after == without) emptyList()
                    else listOf("$walk: " + (after.zip(without).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> "with the line $a, without it $b" }
                        ?: "with the line ${after.size} lines, without it ${without.size}"))
                }.getOrElse { listOf("$walk: the player stopped — ${it.message?.lines()?.first()}") }
            }
            differ shouldBe emptyList()
        } finally {
            before.toFile().deleteRecursively()
        }
    }
})

/** A copy of the rules, robots, pool and personas with every role's place on the line taken out of the engagement. */
private fun withoutTheLine(): Path {
    val copy = TestOffice.copyOfTheRules()
    val engagement = copy.resolve("rules/engagement.yaml")
    val line = Regex("^    (reports_to|asks_first|outside|beside): ")
    val text = engagement.readText()
    check(text.lines().any { line.containsMatchIn(it) }) { "the rules name no role's place on the line" }
    engagement.writeText(text.lines().filterNot { line.containsMatchIn(it) }.joinToString("\n"))
    return copy
}

/**
 * What the daemon decided in the walk's play, step by step: each step's outcome, the transitions it fired, the kinds the robots
 * sent on it and the modes they woke; then every refusal and delivery by its rule, requirement and class, in order. Not the lines
 * themselves: the order in which the results of operations come in, and the throwaway project's path, differ from play to play.
 */
private fun written(walk: String, root: Path): List<String> = Hero(walk, root = root, amend = { it.orders().first().walk }).use { hero ->
    hero.rest()
    val steps = hero.player.played.map { played -> "step ${played.number}: ${played.outcome} ${hero.player.observed(played)}" }
    // Each delivery, refusal and expiry by its event, its rule, its requirement, its class and whom it reports to, as written,
    // and the names of all its fields: a field the line adds (an `ask` on a refusal) is a record's bytes changed.
    val records = hero.log().lines.filterIsInstance<kp.model.Record>().filter { it.event in setOf("delivered", "refused", "expired") }
        .map { line -> listOf("event", "rule", "requirement", "class", "report").joinToString(" ") { "${line.json[it]}" }.replace(OWNER_WORDS, OWNER_NAMED) + " " + line.json.keys.sorted() }
    steps + records
}

private fun walks(): List<String> = checkout.resolve("rules/walks").listDirectoryEntries("*.yaml").map { it.name.removeSuffix(".yaml") }.sorted()

/** The walks the player cannot play, as TheWalkerAndThePlayerSpec names them. */
private fun unplayed(): Set<String> = checkout.resolve("kp-daemon/src/test/kotlin/kp/daemon/hero/TheWalkerAndThePlayerSpec.unplayed.txt").readLines()
    .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.substringBefore(" — ").trim() }.toSet()

/**
 * KP S5.5 T11: a refusal at a spent cap names the budget's owner, and an owner by `reports_to` is the line's — the one word the line
 * changes in what is decided, by design (D-460): the owner is read as the same here, every other word as written.
 */
private val OWNER_WORDS = Regex("; it is [a-z][a-z0-9-]*'s")
private const val OWNER_NAMED = "; it is its owner's"
