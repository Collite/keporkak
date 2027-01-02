package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.engine.Datum
import kp.model.Message
import kp.model.Op

private val ROOT = Peer("root")

/**
 * KP/P5/S5.9 T3 (contracts.md §4, §6 "For S5.9", Amendment 136; D-353, D-383; architecture.md §10.12): `kp handover <file> --dry`
 * prints what the hand-over would do and sends nothing; `sudo kp handover <file>` sends the Admin's own `hand-over`, naming the file
 * and the phase its folder and name say — unsigned it is refused; signed, its file passing its check and the phase before exited, the
 * phase goes `open → handed_over`, the project is committed and pushed, the Principal is its addressee; a second is refused. The seam:
 * `kp` on a test office whose facts are a table the spec sets (the walks hold the same through the engine and the walker).
 */
class TheHandOverSpec : FreeSpec({
    // A map a fact answers stands in the table keyed by the phase it is asked of, as a walk's does.
    fun byPhase(vararg pairs: Pair<String, String>) = Datum.Fields(mapOf("TOY/P0" to Datum.Fields(pairs.associate { (key, value) -> key to Datum.Text(value) })))
    fun handedOver(office: TestOffice) = office.facts.set(mapOf(
        "handover.passes" to Datum.Bool(true),
        "handover.budget" to byPhase("stages" to "4", "reserve" to "1", "tokens" to "20000000", "days" to "6"),
        "handover.positions" to byPhase("stops" to "careful"),
        "handover.done" to byPhase("D1" to "S0.1 exited"),
    ))

    "kp handover --dry: the check, the phase and the one before, the budgets and the positions — nothing is sent" {
        TestOffice().use { office ->
            handedOver(office)
            val before = office.messages().size
            val dry = office.kp("handover", "toy/phase-p0.md", "--dry").text.trimEnd().lines()

            dry shouldBe listOf(
                "hand-over of TOY/P0 from toy/phase-p0.md",
                "   check: passes",
                "   the phase: open — never handed over",
                "   the phase before: none — the effort's first",
                "   budgets: stages 4 · reserve 1 · tokens 20000000 · days 6",
                "   positions: stops careful",
                "   done: D1 S0.1 exited",
                "nothing was sent: a dry hand-over",
            )
            office.messages().size shouldBe before
        }
    }

    "a file that is no hand-over of the project — another name, a folder no effort names, outside the checkout — is named, and nothing is sent" {
        TestOffice().use { office ->
            val before = office.messages().size
            office.kp("handover", "toy/plan.md", peer = ROOT).text shouldContain "toy/plan.md is no hand-over of the project: <an effort's folder>/phase-p<n>.md"
            office.kp("handover", "elsewhere/phase-p2.md", peer = ROOT).code shouldBe 1
            office.kp("handover", "../phase-p2.md", peer = ROOT).code shouldBe 1
            office.kp("handover", peer = ROOT).text shouldStartWith "kp: kp handover <file> [--dry]"
            office.messages().size shouldBe before
        }
    }

    "sudo kp handover: unsigned refused; signed, the phase handed over, the project pushed and the Principal its addressee; a second refused" {
        TestOffice().use { office ->
            handedOver(office)
            val unsigned = office.kp("handover", "toy/phase-p0.md").text
            val signed = office.kp("handover", "toy/phase-p0.md", peer = ROOT).text
            val again = office.kp("handover", "toy/phase-p0.md", peer = ROOT).text

            unsigned shouldStartWith "refused "
            unsigned shouldContain "(unsigned: Bora's answers count only under sudo — sudo kp …)"
            signed shouldStartWith "delivered "
            signed shouldContain "PHASE-06"
            again shouldStartWith "refused "
            office.office.state.machine("phase", "TOY/P0")?.state shouldBe "handed_over"
            val handOver = office.messages().filter { it.kind == "hand-over" }.map { it.id.value to it }.toMap()
            val delivered = handOver.getValue(signed.removePrefix("delivered ").substringBefore(" "))
            delivered.to.value shouldBe "principal"
            delivered.args?.get("file").toString() shouldBe "\"toy/phase-p0.md\""
            delivered.args?.get("phase").toString() shouldBe "\"TOY/P0\""
            office.office.lines().map { it.entry }.filterIsInstance<Op>().map { it.op to it.cause } shouldContain ("project.commit_push" to delivered.id.value)
            // KP S5.9 T5: the phase's budgets are open from the hand-over, each at its number, though nothing is spent from them yet.
            val budgets = office.kp("budgets").text.lines()
            budgets shouldContain "phase_stages · TOY/P0 · principal · 4 of 4 left · light off · ends with the phase"
            budgets shouldContain "phase_tokens · TOY/P0 · principal · 20000000 of 20000000 left · light off · ends with the phase"
            budgets shouldContain "phase_days · TOY/P0 · principal · 6 of 6 left · light off · ends with the phase"
            // KP S5.9 T14: kp status and kp plan show the phase handed over, with what is left of its budgets.
            val phase = "TOY/P0 handed_over · stages 4 of 4 · reserve 1 of 1 · tokens 20000000 of 20000000 · days 6 of 6"
            office.kp("status").text.lines() shouldContain "phases: $phase"
            java.nio.file.Files.createDirectories(office.office.project.resolve("toy"))
            java.nio.file.Files.writeString(office.office.project.resolve("toy/plan.md"), "# TOY — plan\n| stage | after | goal |\n|---|---|---|\n| **S0.1 Skeleton** | — | builds |\n")
            office.kp("plan").text.lines() shouldContain "TOY/P0 · 0 of 1 exited · $phase"
        }
    }

    "a phase never handed over shows as before: no phase line but none handed over" {
        TestOffice().use { office ->
            office.kp("status").text.lines() shouldContain "phases: none handed over"
        }
    }

    "a phase whose phase before has not exited is not handed over: it stays open" {
        TestOffice().use { office ->
            handedOver(office)
            office.kp("handover", "toy/phase-p2.md", peer = ROOT).text shouldStartWith "refused "
            office.office.state.machine("phase", "TOY/P2") shouldBe null
        }
    }
})

