package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.facts.RecordedGitHub.Companion.jsonList
import kp.facts.RecordedGitHub.Companion.recordedItem

/**
 * KP/P4/S4.5 T2 — the pin stage's facts (contracts.md §4.4, §7 "For S4.5", Amendment 118). `list.moves_pin` and
 * `stage.moves_the_adapter` from the list's head line, the roster's name for the adapter handed over; `git.pin_files_touched`
 * and `stage.pin_unannounced` from the stage's pull request's files against its profile's `pin_files`, on the toy's
 * recorded pull request #1 ([Toy]). The two the arrows read under `not` are never unknown for a stage that has a list.
 */
class ThePinFactsSpec : FreeSpec({
    "`list.moves_pin`: the head line's Pins: holds a move — none moved, a pin named with no arrow, or no Pins: at all is false" {
        fun moves(head: String): Any? = Office(tempdir()).also { it.project.write("toy/tasks-p0-s0.1-skeleton.md", list(head)) }.observe("list.moves_pin", "stage" to TOY_STAGE).value

        moves("Pins: `$ADAPTER` 0.106.0 → 0.107.0") shouldBe true
        moves("Realizes: SE-10 · Pins: gradle/libs.versions.toml kotlin 2.3.0 → 2.3.10") shouldBe true
        moves("Pins: none moved") shouldBe false
        moves("Pins: `$ADAPTER` 0.106.0") shouldBe false
        moves("Realizes: SE-10") shouldBe false
        Office(tempdir()).also { it.project.write("toy/tasks-p0-s0.1-skeleton.md", "# S0.1\nPins: none moved\nPins: a 1 → 2\n") }
            .observe("list.moves_pin", "stage" to TOY_STAGE).missing!! shouldContain "two 'Pins:'"
    }

    "`stage.moves_the_adapter`: a move of the adapter by the roster's name; another pin's move, or none, is false; a move with no roster handed over is tried" {
        fun adapter(head: String, pins: Pins? = PINS): Observation =
            Office(tempdir(), pins = pins).also { it.project.write("toy/tasks-p0-s0.1-skeleton.md", list(head)) }.observe("stage.moves_the_adapter", "stage" to TOY_STAGE)

        adapter("Pins: `$ADAPTER` 0.106.0 → 0.107.0").value shouldBe true
        adapter("Pins: gradle/libs.versions.toml kotlin 2.3.0 → 2.3.10").value shouldBe false
        adapter("Pins: none moved", pins = null).value shouldBe false
        adapter("Pins: `$ADAPTER` 0.106.0 → 0.107.0", pins = null).let { it.value shouldBe true; it.evidence shouldContain "not handed" }
    }

    "`git.pin_files_touched`: the pull request's files among its profile's pin files, a glob as a glob, a rename by both names, every page; none is 0" {
        Toy(tempdir(), PINS).use { toy ->
            toy.pullRequests()
            toy.observe("git.pin_files_touched").value shouldBe 0

            toy.pullRequests(pull())
            toy.files(file("gradle/libs.versions.toml"), file(".github/workflows/check.yml"), file(".github/workflows/old/x.yml"), file("README.md"))
            toy.observe("git.pin_files_touched").let { it.value shouldBe 2; it.evidence shouldContain "touched: gradle/libs.versions.toml, .github/workflows/check.yml" }

            toy.files(file("build/libs.toml", "previous_filename" to "gradle/libs.versions.toml"))
            toy.observe("git.pin_files_touched").value shouldBe 1

            toy.github.onPages("/repos/Collite/kp-toy/pulls/1/files", jsonList(file("README.md")), jsonList(file("gradle/libs.versions.toml")))
            toy.observe("git.pin_files_touched").value shouldBe 1
        }
        Toy(tempdir(), Pins(mapOf("KP" to listOf("pool/roster.yaml")), setOf(ADAPTER))).use { toy ->
            toy.pullRequests(pull())
            toy.files(file("gradle/libs.versions.toml"))
            toy.observe("git.pin_files_touched").let { it.value shouldBe 0; it.evidence shouldContain "no pin file in the profile of TOY" }
        }
    }

    "a pin file touched by a stage whose list moves none, and never unknown for a stage that has a list" - {
        "`stage.pin_unannounced` touched, unannounced: true, naming the file" {
            Toy(tempdir(), PINS).use { toy ->
                toy.pullRequests(pull())
                toy.files(file("gradle/wrapper/gradle-wrapper.properties"), file("README.md"))
                toy.observe("stage.pin_unannounced").let { it.value shouldBe true; it.evidence shouldContain "touched: gradle/wrapper/gradle-wrapper.properties" }
            }
        }
        "no pin file touched: false" {
            Toy(tempdir(), PINS).use { toy ->
                toy.pullRequests(pull())
                toy.files(file("README.md"))
                toy.observe("stage.pin_unannounced").value shouldBe false
            }
        }
        "the list moves a pin: false, and GitHub is not asked" {
            Toy(tempdir(), PINS).use { toy ->
                toy.office.project.write("toy/tasks-p0-s0.1-skeleton.md", list("Pins: gradle/libs.versions.toml kotlin 2.3.0 → 2.3.10"))
                toy.observe("stage.pin_unannounced").value shouldBe false
                toy.github.requests shouldBe emptyList()
            }
        }
        "no pull request yet, or no worktree made: false" {
            Toy(tempdir(), PINS).use { toy ->
                toy.pullRequests()
                toy.observe("stage.pin_unannounced").value shouldBe false
            }
            Toy(tempdir(), PINS).use { toy ->
                toy.office.project.write("toy/tasks-p0-s0.2-more.md", list("Pins: none moved"))
                toy.observe("stage.pin_unannounced", "stage" to "TOY/P0/S0.2").let { it.value shouldBe false; it.evidence shouldContain "no pull request yet" }
                toy.github.requests shouldBe emptyList()
            }
        }
        "a list whose Pins: cannot be read — two of them, or two lists — is not known to announce anything: true for both arrows' facts, never unknown, a pin touched or none" {
            Toy(tempdir(), PINS).use { toy ->
                toy.office.project.write("toy/tasks-p0-s0.1-skeleton.md", list("Realizes: X · Pins: none moved · Pins: none moved"))
                toy.pullRequests(pull())
                toy.files(file("gradle/libs.versions.toml"))
                toy.observe("stage.pin_unannounced").let { it.value shouldBe true; it.evidence shouldContain "two 'Pins:'" }
                toy.office.observe("stage.moves_the_adapter", "stage" to TOY_STAGE).let { it.value shouldBe true; it.evidence shouldContain "two 'Pins:'" }
                toy.files(file("README.md"))
                toy.observe("stage.pin_unannounced").value shouldBe true
            }
            Toy(tempdir(), PINS).use { toy ->
                toy.office.project.write("toy/tasks-p0-s0.1-other.md", list("Pins: none moved"))
                toy.pullRequests(pull())
                toy.files(file("README.md"))
                toy.observe("stage.pin_unannounced").let { it.value shouldBe true; it.evidence shouldContain "list files" }
                toy.office.observe("stage.moves_the_adapter", "stage" to TOY_STAGE).let { it.value shouldBe true; it.evidence shouldContain "list files" }
            }
        }
        "the pull request's files cannot be read, or the profiles not handed over: true, saying so — a refusal, never a merge" {
            Toy(tempdir(), PINS).use { toy ->
                toy.pullRequests(pull())
                toy.observe("stage.pin_unannounced").let { it.value shouldBe true; it.evidence shouldContain "cannot be read" }
            }
            Toy(tempdir()).use { toy ->
                toy.pullRequests(pull())
                toy.files(file("README.md"))
                toy.observe("stage.pin_unannounced").let { it.value shouldBe true; it.evidence shouldContain "not handed" }
            }
        }
        "a stage with no list: unknown — for want of its worktree's record first, as GitHub's every fact" {
            Toy(tempdir(), PINS).use { toy ->
                toy.observe("stage.pin_unannounced", "stage" to "TOY/P0/S0.2").missing!! shouldContain "has no worktree.create"
                toy.log.placed("TOY/P0/S0.2", "kp-toy", "feat/s0.2")
                toy.observe("stage.pin_unannounced", "stage" to "TOY/P0/S0.2").missing!! shouldContain "no file"
            }
        }
    }
})

private const val ADAPTER = "@agentclientprotocol/claude-agent-acp"

/** The profiles as the daemon hands them over: the toy's two pin files and the keporkak profile's workflows glob, and the adapter. */
private val PINS = Pins(mapOf("TOY" to listOf("gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties", ".github/workflows/*.yml")), setOf(ADAPTER))

/** The toy's list with [head] as its head line. */
private fun list(head: String) = "# TOY-kp-toy-P0 · S0.1 — The skeleton            (PR: $TOY_BRANCH)\n$head\nrolls: none · live: none · touches: none\n\n## Scope fence\n"

/** A file of a pull request as GitHub lists it — the recorded comparison's first, its name [name] — with [changes]. */
private fun file(name: String, vararg changes: Pair<String, Any?>) = recordedItem("compare.json", "files.0", "filename" to name, *changes)

/** GitHub lists [files] as those of `Collite/kp-toy`'s pull request #1. */
private fun Toy.files(vararg files: kotlinx.serialization.json.JsonObject) = github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Answer(200, jsonList(*files)))
