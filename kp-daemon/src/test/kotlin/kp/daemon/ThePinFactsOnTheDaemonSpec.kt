package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kp.engine.Datum
import kp.facts.Pins
import kp.facts.RecordedGitHub.Companion.jsonList
import kp.facts.RecordedGitHub.Companion.recordedItem
import kp.facts.pull
import kp.facts.toyPullRequests
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kp.facts.Answer as Recorded

/**
 * KP/P4/S4.5 T2, the daemon's half — what the pin facts are handed (contracts.md §4.4, §7 "For S4.5", Amendment 118):
 * each profile's `pin_files` as the packaging reads it, the roster's adapters; and the GitHub world's answer of
 * `stage.pin_unannounced`, the files it names in the journal beside the refusal.
 */
class ThePinFactsOnTheDaemonSpec : FreeSpec({
    "the profiles' pin files by effort and the roster's adapters, from the office's own checkout; a profile that cannot be read hands nothing over" {
        val rules = (kp.rules.Rules.load(RuleFiles(checkout).read()) as kp.rules.Loaded.Valid).ruleSet

        PinsOfTheOffice.read(checkout, rules) shouldBe Pins(
            mapOf(
                "KP" to listOf("gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties", "requirements.txt", ".github/workflows/*.yml", "pool/roster.yaml",
                    "office/adapter/package.json", "office/adapter/package-lock.json"),
                "TOY" to listOf("gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties"),
                // S4.34 (D-339): KT's profile names the repository's whole pin list, as KP's does.
                "KT" to listOf("gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties", "requirements.txt", ".github/workflows/*.yml", "pool/roster.yaml",
                    "office/adapter/package.json", "office/adapter/package-lock.json"),
                "KB" to listOf("gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties", "requirements.txt", ".github/workflows/*.yml", "pool/roster.yaml",
                    "office/adapter/package.json", "office/adapter/package-lock.json"),
            ),
            setOf("@agentclientprotocol/claude-agent-acp"),
        )
        val broken = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "profiles-")
        try {
            broken.resolve("docs/profiles").createDirectories().resolve("x.md").writeText("---\neffort: X\npin_files: {not: a list}\n---\n")
            PinsOfTheOffice.read(broken, rules) shouldBe null
        } finally {
            broken.toFile().deleteRecursively()
        }
    }

    "`stage.pin_unannounced` on the service's world: true for a pull request that touches the toy's pin file, the file named in the journal; false for one that touches none" {
        GitHubOffice().use { office ->
            office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null))
            office.github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Recorded(200, jsonList(file("gradle/wrapper/gradle-wrapper.properties"), file("README.md"))))

            office.observe("stage.pin_unannounced") shouldBe Datum.Bool(true)
            office.journal.filter { it.startsWith("facts: stage.pin_unannounced") }.map { it.substringAfter(" — ") } shouldContain
                "toy/tasks-p0-s0.1-skeleton.md moves no pin; Collite/kp-toy#1: 2 changed files; pin files gradle/libs.versions.toml, gradle/wrapper/gradle-wrapper.properties; touched: gradle/wrapper/gradle-wrapper.properties"

            office.github.on("/repos/Collite/kp-toy/pulls/1/files", answer = Recorded(200, jsonList(file("README.md"))))
            office.observe("stage.pin_unannounced") shouldBe Datum.Bool(false)
        }
    }
})

/** A file of a pull request as GitHub lists it — the recorded comparison's first, named [name]. */
private fun file(name: String) = recordedItem("compare.json", "files.0", "filename" to name)
