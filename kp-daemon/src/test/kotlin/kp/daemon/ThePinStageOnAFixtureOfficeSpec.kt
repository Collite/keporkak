package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.engine.Datum
import kp.facts.RecordedGitHub.Companion.jsonList
import kp.facts.RecordedGitHub.Companion.recorded
import kp.facts.RecordedGitHub.Companion.recordedItem
import kp.facts.TOY_HEAD
import kp.facts.TOY_STAGE
import kp.facts.byTheReviewer
import kp.facts.pull
import kp.facts.toyCheckRuns
import kp.facts.toyPullRequests
import kp.facts.toyReviews
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.mailroom.Status
import kp.model.Message
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kp.facts.Answer as Recorded

/**
 * KP/P4/S4.5 T7 — the whole way of a pin stage on a fixture office (contracts.md §7 "For S4.5", Amendment 118), each case its
 * own stage: master's rules with the worked edit; the list's head line read by the project's own reader; the pull request's
 * files read from GitHub — the recorded toy's #1, its files as each case gives them — against a fixture profile of the toy's
 * whose pin files hold the roster and the adapter's two files; the review and the checks on its head; `git.merge` the
 * service's own on that GitHub. The adapter is a fake one: `office.conformance` is answered as the case says, its record
 * naming a report — the performer itself is `kp-ops`' `OfficeConformanceSpec`'s.
 */
class ThePinStageOnAFixtureOfficeSpec : FreeSpec({
    "a stage whose list moves the adapter, its pull request holding the roster: merge asks the conformance, the handshake passes, the stage is merged" {
        Pinned(ADAPTER_MOVES, conformance = ok("passed")).use { pinned ->
            pinned.files("pool/roster.yaml", "office/adapter/package.json", "office/adapter/package-lock.json")

            pinned.merge() shouldBe Status.DELIVERED
            pinned.office.awaitResult("git.merge")

            pinned.asked shouldBe listOf("office.conformance $TOY_STAGE")
            pinned.office.ops("office.conformance") shouldBe listOf("requested null", """ok {"report":"$REPORT","probes":"passed"}""")
            pinned.office.state() shouldBe "merged"
            pinned.nudges() shouldBe listOf("T-36")
        }
    }

    "the handshake fails: T-115, nothing merged, the TeamLead told" {
        Pinned(ADAPTER_MOVES, conformance = OperationResult.Failed("handshake: the handshake failed on the adapter at $TOY_HEAD — report: $REPORT")).use { pinned ->
            pinned.files("pool/roster.yaml", "office/adapter/package-lock.json")

            pinned.merge() shouldBe Status.DELIVERED
            pinned.office.awaitResult("office.conformance")

            pinned.office.ops("git.merge").shouldBeEmpty()
            pinned.office.state() shouldBe "passed"
            pinned.nudges() shouldBe listOf("T-115")
        }
    }

    "a probe fails: merged, and T-114's nudge tells the TeamLead to tell Bora" {
        Pinned(ADAPTER_MOVES, conformance = ok("failed")).use { pinned ->
            pinned.files("pool/roster.yaml")

            pinned.merge() shouldBe Status.DELIVERED
            pinned.office.awaitResult("git.merge")

            pinned.office.state() shouldBe "merged"
            pinned.nudges() shouldBe listOf("T-114", "T-36")
        }
    }

    "a stage that moves another pin: merged by T-35, no conformance" {
        Pinned("gradle/libs.versions.toml kotlin 2.3.0 → 2.3.10").use { pinned ->
            pinned.files("gradle/libs.versions.toml", "README.md")

            pinned.merge() shouldBe Status.DELIVERED
            pinned.office.awaitResult("git.merge")

            pinned.asked.shouldBeEmpty()
            pinned.office.state() shouldBe "merged"
            pinned.rules() shouldBe listOf("T-35", "T-36")
        }
    }

    "a stage that says none moved and whose pull request holds the roster: its merge refused, the refusal naming its requirement and the journal the file" {
        Pinned("none moved").use { pinned ->
            pinned.files("pool/roster.yaml", "README.md")

            val answer = pinned.office.send("teamlead", MERGE_THE_TOY)

            answer.status shouldBe Status.REFUSED
            answer.rule shouldBe "T-35"
            answer.requirement!! shouldContain "T-35 lacks {not: {fact: stage.pin_unannounced}}"
            answer.failed.toString() shouldContain "stage.pin_unannounced"
            pinned.office.journal.filter { it.startsWith("facts: stage.pin_unannounced") }.single().substringAfter("touched: ") shouldBe "pool/roster.yaml"
            pinned.office.ops("git.merge").shouldBeEmpty()
            pinned.asked.shouldBeEmpty()
            pinned.office.state() shouldBe "passed"
        }
    }

    "a stage whose list's Pins: cannot be read — two of them — and whose pull request touches a pin: its merge refused by T-35, no conformance, nothing merged" {
        Pinned("none moved · Pins: none moved").use { pinned ->
            pinned.files("gradle/libs.versions.toml", "README.md")

            val answer = pinned.office.send("teamlead", MERGE_THE_TOY)

            answer.status shouldBe Status.REFUSED
            answer.rule shouldBe "T-35"
            answer.failed.toString() shouldContain "stage.pin_unannounced"
            // The judgement ends at the guard that failed: stage.moves_the_adapter is not read here (ThePinFactsSpec holds it true).
            pinned.office.observedOf("merge").filterKeys { it.startsWith("stage.") && !it.startsWith("stage.office_gate") && !it.startsWith("stage.builds_the_office") } shouldBe mapOf("stage.pin_unannounced" to "true")
            pinned.office.ops("git.merge").shouldBeEmpty()
            pinned.asked.shouldBeEmpty()
            pinned.office.state() shouldBe "passed"
        }
    }

    "a stage with no pull request file among the pins: merged as every stage before" {
        Pinned(null).use { pinned ->
            pinned.files("README.md", "lib/build.gradle.kts")

            pinned.merge() shouldBe Status.DELIVERED
            pinned.office.awaitResult("git.merge")

            pinned.asked.shouldBeEmpty()
            pinned.office.state() shouldBe "merged"
            pinned.rules() shouldBe listOf("T-35", "T-36")
            pinned.office.observedOf("merge").filterKeys { it.startsWith("stage.") && !it.startsWith("stage.office_gate") && !it.startsWith("stage.builds_the_office") } shouldBe
                mapOf("stage.pin_unannounced" to "false", "stage.moves_the_adapter" to "false")
        }
    }
})

private const val ADAPTER_MOVES = "@agentclientprotocol/claude-agent-acp 0.106.0 → 0.107.0"
private const val REPORT = "/scratch/handshakes/conformance-0.107.0-2026-12-20T100000Z.md"

private fun ok(probes: String) = OperationResult.Ok(Datum.Fields(mapOf("report" to Datum.Text(REPORT), "probes" to Datum.Text(probes))))

/**
 * The toy's stage, passed, on an acting office: its list's head line `Pins: <pins>` — none when null — the pin facts read
 * from the project and from GitHub, the fixture profile's pin files, and `office.conformance` answered [conformance].
 */
private class Pinned(pins: String?, conformance: OperationResult = OperationResult.Failed("error: not asked for in this case")) : AutoCloseable {
    val asked = CopyOnWriteArrayList<String>()
    private val profiles: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "profiles-").also { root ->
        root.resolve("docs/profiles").createDirectories().resolve("toy.md").writeText(
            "---\neffort: TOY\npin_files: [gradle/libs.versions.toml, gradle/wrapper/gradle-wrapper.properties, pool/roster.yaml, " +
                "office/adapter/package.json, office/adapter/package-lock.json]\n---\n# A fixture profile of the toy's (S4.5)\n")
    }
    val office = ActingOffice(
        mapOf(TOY_STAGE to "passed"),
        fromGitHub = setOf("pr.head", "pr.review_on", "ci.state", "git.pin_files_touched", "stage.pin_unannounced"),
        pins = pins,
        fromProject = setOf("list.moves_pin", "stage.moves_the_adapter"),
        profiles = profiles,
        beside = Operations { request: OperationRequest, done ->
            if (request.operation == "office.conformance") {
                asked += "${request.operation} ${(request.with.fields["stage"] as? Datum.Text)?.value}"
                done(conformance)
            } else done(OperationResult.Ok())
        },
    )

    init {
        office.github.toyPullRequests(pull("state" to "open", "closed_at" to null, "merged_at" to null))
        office.github.toyCheckRuns(TOY_HEAD, recorded("check-runs.json"))
        office.github.toyReviews(byTheReviewer(TOY_HEAD, "APPROVED", "2026-11-22T08:30:00Z"))
        office.github.onRequests("PUT", "/repos/Collite/kp-toy/pulls/1/merge", Recorded(200, recorded("merge-200.json")))
    }

    /** The pull request's changed files, as GitHub lists them: the recorded comparison's first, by each of [names]. */
    fun files(vararg names: String) = office.github.on("/repos/Collite/kp-toy/pulls/1/files",
        answer = Recorded(200, jsonList(*names.map { recordedItem("compare.json", "files.0", "filename" to it) }.toTypedArray())))

    fun merge(): Status = office.send("teamlead", MERGE_THE_TOY).status

    /** The rules the mailroom's nudges name, in order. */
    fun nudges(): List<String> = office.office.counted().filterIsInstance<Message>().filter { it.kind == "nudge" }
        .mapNotNull { (it.args?.get("rule") as? kotlinx.serialization.json.JsonPrimitive)?.content }

    /** The rules the stage's transitions fired, in order. */
    fun rules(): List<String> = office.office.counted().filterIsInstance<kp.model.Transition>().filter { it.machine == "stage" && it.subject == TOY_STAGE }.mapNotNull { it.rule }

    override fun close() {
        office.close()
        profiles.toFile().deleteRecursively()
    }
}
