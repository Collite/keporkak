package kp.daemon

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kp.daemon.hero.Hero
import kp.engine.Datum
import kp.engine.Expectations
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** master's H-1′ with the first step's `expect: {state: proposed}` given one key more, [key]: [value], in a file of its own. */
private fun h1PrimeExpecting(key: String, value: String): Path {
    val text = checkout.resolve("rules/walks/h1-prime.yaml").readText()
    val first = "  expect:\n    state: proposed\n"
    check(first in text) { "h1-prime.yaml's first step no longer expects state proposed" }
    return Files.createTempDirectory(checkout.resolve("build").createDirectories(), "expectations-").resolve("h1-prime.yaml")
        .also { it.writeText(text.replaceFirst(first, "$first    $key: $value\n")) }
}

/** master's walk [name] with the text [old] of its file made [new], in a file of its own. */
private fun walkWith(name: String, old: String, new: String): Path {
    val text = checkout.resolve("rules/walks/$name.yaml").readText()
    check(old in text) { "$name.yaml no longer holds '$old'" }
    return Files.createTempDirectory(checkout.resolve("build").createDirectories(), "expectations-").resolve("$name.yaml")
        .also { it.writeText(text.replaceFirst(old, new)) }
}

/**
 * For each key a step may expect, a wrong value on a first step of master's (review-081 B1): H-1′'s proposal, delivered, for
 * the keys of a delivered step; body-lines-cap's first `started`, refused for its body, for the keys of a refusal.
 */
private val H1_FIRST = "  expect:\n    state: proposed\n"
private val REFUSED_FIRST = "    refusal_contains: body line cap exhausted\n    refused_by: started\n"
private val WRONG: Map<String, Pair<String, Pair<String, String>>> = mapOf(
    "state" to ("h1-prime" to (H1_FIRST to "  expect:\n    state: assigned\n")),
    "states" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    states: {seat: busy}\n")),
    "seats" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    seats: {coder-1: busy}\n")),
    "transitions" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    transitions: [T-99]\n")),
    "sends" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    sends: [no-such-kind]\n")),
    "wakes" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    wakes: [nobody]\n")),
    "rules" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    rules: [NO-SUCH-RULE]\n")),
    "held" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    held: true\n")),
    "class" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    class: A\n")),
    "result" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    result: failed\n")),
    "refused" to ("h1-prime" to (H1_FIRST to "${H1_FIRST}    refused: true\n")),
    "refusal_contains" to ("body-lines-cap" to (REFUSED_FIRST to "    refusal_contains: no arrow\n    refused_by: started\n")),
    "refused_by" to ("body-lines-cap" to (REFUSED_FIRST to "    refusal_contains: body line cap exhausted\n    refused_by: T-99\n")),
)

/** The Python walker on [walk], as the specs run it beside a player (`check-rules.py --trace`): its output. */
private fun walker(vararg arguments: String): String {
    val process = ProcessBuilder(checkout.resolve("build/python/bin/python").toString(), "scripts/check-rules.py", *arguments)
        .directory(checkout.toFile()).redirectErrorStream(true).start()
    return process.inputStream.bufferedReader().readText().also { process.waitFor() }
}

/**
 * KP/P5/S5.2 T6 — both players of a walk read the same expectations (spike 2 §5: `expect: class` was judged by the walker and
 * left out by the daemon's harness). A step's `expect:` is read by one reader, kp-engine's [Expectations]; a key no player
 * judges fails the walk's loading on both, and every key on the list is judged by both.
 */
class TheSameExpectationsSpec : StringSpec({
    "the walker's list of what a step may expect is the daemon's harness's, key for key" {
        walker("--expects").lines().filter { it.isNotBlank() } shouldBe Expectations.KEYS
    }

    "a key no player judges fails the walk's loading on the daemon's harness and on the walker, naming the step and the key" {
        val walk = h1PrimeExpecting("colour", "blue")

        shouldThrow<IllegalArgumentException> { Walk.read(walk) }.message shouldBe
            "$walk: step 1 expects 'colour', which no player of a walk judges (it judges ${Expectations.KEYS.joinToString(", ")})"
        walker("--trace", walk.toString()) shouldContain "FAIL H-1-prime: step 1 expects 'colour', which no player of a walk judges"
    }

    "expect: class is judged by the daemon's harness as by the walker: the class the step's message went under" {
        Hero("h1-prime", amend = { walk -> walk.withSteps(walk.steps.mapIndexed { at, step -> if (at == 0) step.with("expect", Datum.Fields(step.expect + ("class" to Datum.Text("B")))) else step }) }).use { hero ->
            hero.through(1).first() shouldContain "class B"
        }
        Hero("h1-prime", amend = { walk -> walk.withSteps(walk.steps.mapIndexed { at, step -> if (at == 0) step.with("expect", Datum.Fields(step.expect + ("class" to Datum.Text("A")))) else step }) }).use { hero ->
            shouldThrow<WalkFailure> { hero.through(1) }.message shouldContain "expected class A, found B"
        }
        walker("--trace", h1PrimeExpecting("class", "B").toString()) shouldContain "END "
        walker("--trace", h1PrimeExpecting("class", "A").toString()) shouldContain "expected class 'A', observed 'B'"
    }

    "every key a step may expect has a wrong value below, and each of master's two first steps passes on both players as it is" {
        WRONG.keys.toList() shouldBe Expectations.KEYS
        for (name in listOf("h1-prime", "body-lines-cap")) {
            Hero(name).use { hero -> hero.through(1) }
            walker("--trace", checkout.resolve("rules/walks/$name.yaml").toString()) shouldNotContain "FAIL"
        }
    }

    // Each key judged by both players (review-081 B1): its wrong value fails the step on the daemon's harness and on the walker.
    WRONG.forEach { (key, change) ->
        val (name, edit) = change
        "expect: $key with a wrong value fails $name's first step on the daemon's harness and on the walker" {
            val walk = walkWith(name, edit.first, edit.second)
            Hero(name, amend = { Walk.read(walk) }).use { hero -> shouldThrow<WalkFailure> { hero.through(1) }.message shouldContain ": expected $key " }
            walker("--trace", walk.toString()) shouldContain "FAIL"
        }
    }
})
