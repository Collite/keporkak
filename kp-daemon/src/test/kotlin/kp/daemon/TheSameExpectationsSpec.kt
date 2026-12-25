package kp.daemon

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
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
})
