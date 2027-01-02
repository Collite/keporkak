package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kp.engine.Datum
import kp.engine.FactRef
import kp.mailroom.FactSource
import kp.mailroom.Sender
import kp.mailroom.Status

/**
 * KP/P6/S6.7 T8 — a red whole check (Bora's ruling m-dsk-038489, D-496). Through the real judgement on a fixture office ([PoolOffice],
 * master's rules) on the repository that builds the office, the daemon reporting `whole.run` as its watch does: red or cancelled, the
 * run's failed jobs are asked again once (T-128); red again, the stage goes back to its coder with the red cases and no fix round
 * (T-130) — the reviewer told when it was reviewing — and the second time in a stage it stops for the Principal (T-131). A start
 * GitHub did not make is asked once more (T-129). Cancelled or not started after that, the Admin gets a ticket whose one line passes
 * over the whole check (TL-7); a merge after his `pass-over` goes, and its record keeps the count it read. The walks
 * `a-red-whole-check-is-run-again` and `a-second-red-whole-check` say the same from the rules alone.
 */
class ARedWholeCheckSpec : StringSpec({
    class Red(state: String, whole: String = "red", again: Int = 0, sent: List<FixtureLog.Sent> = emptyList()) : AutoCloseable {
        val table = HashMap<String, Datum>(mapOf(
            "bora.present" to Datum.Bool(true), "pr.head" to Datum.Text(HEAD), "pr.review_on" to Datum.Text("approved"), "ci.state" to Datum.Text("green"),
            "pr.evidence_present" to Datum.Bool(true), "list.tasks_open" to Datum.of(0), "project.proof_files" to Datum.of(0), "list.found_untriaged" to Datum.of(0),
            "git.stray_changes" to Datum.of(0), "stage.pin_unannounced" to Datum.Bool(false), "stage.moves_the_adapter" to Datum.Bool(false),
            "stage.office_gate" to Datum.Bool(false), "stage.builds_the_office" to Datum.Bool(true), "pr.whole_check" to Datum.Text(whole),
            "whole.run" to Datum.Text(whole), "whole.again" to Datum.of(again), "whole.red_cases" to Datum.Text(CASES),
        ))
        val office = PoolOffice(FixtureLog(stages = mapOf(S31 to state), sent = sent)).also { it.seats = FactSource { fact, _ -> table[fact.name] } }

        /** The daemon's report of the run's end, as its watch writes it: run [run] ('' for a start GitHub did not make). */
        fun ended(value: String, run: String = RUN) {
            table["whole.run"] = Datum.Text(value)
            office.office.recorded(FactRef("whole.run", mapOf("stage" to Datum.Text(S31), "repo" to Datum.Text("keporkak"), "run" to Datum.Text(run))), Datum.Text(value), S31, "run $run")
        }

        fun state(): String? = office.office.state.machine("stage", S31)?.state
        fun ops(op: String) = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Op>().filter { it.op == op && it.phase == "requested" }
        fun sent(kind: String) = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Message>().filter { it.kind == kind }

        override fun close() = office.close()
    }

    "red on the head under review: the run's failed jobs are asked again once, and the stage stays where it is" {
        Red("passed").use { red ->
            red.ended("red")
            red.ops("workflow.rerun").map { it.with.toString() } shouldBe listOf("""{"stage":"$S31","repo":"keporkak","run":"$RUN","purpose":"whole"}""")
            red.state() shouldBe "passed"
            red.sent("nudge").shouldBeEmpty()
        }
        // Cancelled by GitHub, the same: its jobs are asked again.
        Red("in_review", whole = "cancelled").use { red ->
            red.ended("cancelled")
            red.ops("workflow.rerun").size shouldBe 1
        }
        // review-098 B1: a head that went to re_review — a repair, or master taken in — starts the whole check there too; its end is
        // acted on there, red and cancelled.
        for (whole in listOf("red", "cancelled")) Red("re_review", whole = whole).use { red ->
            red.ended(whole)
            red.ops("workflow.rerun").size shouldBe 1
            red.state() shouldBe "re_review"
        }
        // A run of a head the stage no longer has — its newest run on the head is another — is not asked again.
        Red("passed").use { red ->
            red.table["pr.whole_check"] = Datum.Text("pending")
            red.ended("red")
            red.ops("workflow.rerun").shouldBeEmpty()
        }
    }

    "red a second time: the stage goes back to its coder with the red cases and no fix round; from in_review the reviewer is told" {
        for (from in listOf("ready_for_review", "in_review", "re_review", "passed")) Red(from, again = 1).use { red ->
            red.ended("red")
            red.state() shouldBe "building"
            red.ops("workflow.rerun").shouldBeEmpty()
            val nudges = red.sent("nudge")
            val coder = nudges.single { it.to.value == "coder" }
            arg(coder, "rule") shouldBe "T-130"
            arg(coder, "reason") shouldBe CASES
            arg(coder, "failed_guard") shouldContain "no fix round is spent"
            nudges.count { it.to.value == "reviewer" } shouldBe (if (from in setOf("in_review", "re_review")) 1 else 0)
            red.office.office.lines().map { it.entry }.filterIsInstance<kp.model.Transition>().last { it.machine == "stage" }.counted?.get("fix_rounds") shouldBe null
        }
    }

    "the second time in a stage, the Principal is asked: the stage stops, and the Principal and the coder are told with the red cases" {
        Red("passed", again = 1).use { red ->
            red.ended("red")
            red.state() shouldBe "building"
            // Its coder mends and asks review again; the new head's whole check is red twice again.
            red.table["pr.ready"] = Datum.Bool(true)
            red.office.send("coder", "review-request", """{"attest": ["done_lines_hold"]}""").status shouldBe Status.DELIVERED
            red.state() shouldBe "ready_for_review"
            red.ended("red")
            red.state() shouldBe "stopped"
            val principal = red.sent("nudge").single { it.to.value == "principal" }
            arg(principal, "rule") shouldBe "T-131"
            arg(principal, "reason") shouldBe CASES
            red.sent("nudge").count { it.to.value == "coder" && arg(it, "rule") == "T-131" } shouldBe 1
        }
        // review-098 B1: from re_review too — the stage went back to its coder once before (its T-130 nudge on the log).
        Red("re_review", again = 1, sent = listOf(FixtureLog.Sent("nudge", S31, "mailroom", "coder", mapOf("rule" to "T-130", "failed_guard" to "red twice")))).use { red ->
            red.ended("red")
            red.state() shouldBe "stopped"
            arg(red.sent("nudge").single { it.to.value == "principal" }, "rule") shouldBe "T-131"
        }
    }

    "a start GitHub did not make is asked once more; not started or cancelled after that, the Admin gets a ticket that passes over it in one line" {
        // review-098 B1: from re_review as from ready_for_review.
        for (from in listOf("ready_for_review", "re_review")) Red(from, whole = "none").use { red ->
            red.ended("not_started", run = "")
            red.ops("workflow.dispatch").map { it.with.toString() } shouldBe
                listOf("""{"stage":"$S31","workflow":"check-full.yml","purpose":"whole","again":"not_started"}""")
            red.sent("ruling-request").shouldBeEmpty()
        }
        for ((whole, run) in listOf("not_started" to "", "cancelled" to RUN)) Red("passed", whole = whole, again = 1).use { red ->
            red.ended(whole, run = run)
            red.ops("workflow.dispatch").shouldBeEmpty()
            red.ops("workflow.rerun").shouldBeEmpty()
            val ticket = red.sent("ruling-request").single()
            arg(ticket, "citation") shouldBe "TL-7"
            (ticket.args?.get("type") as JsonArray).map { (it as JsonPrimitive).content } shouldBe
                listOf("kp status $S31", "kp rule <the number of this ticket> pass-over")
            red.state() shouldBe "passed"
        }
    }

    "the Admin's pass-over lets the merge go, and the merge's record says so" {
        Red("passed", whole = "cancelled", again = 1).use { red ->
            red.ended("cancelled")
            red.office.send("teamlead", "merge", "{}") should kp.daemon.refusedBy("merge",
                """{"any":[{"not":{"fact":"stage.builds_the_office"}},{"fact":"pr.whole_check","sha":{"fact":"pr.head"},"in":["green","not_asked"]},{"fact":"log.count","kind":"ruling","scope":"stage","where":{"outcome":"pass-over"},"gt":0}]}""")
            val ticket = red.sent("ruling-request").single().id.value
            red.office.office.submit(Sender.Bora(signed = true), kp.daemon.json("""{"kind": "ruling", "re": "$ticket", "args": {"outcome": "pass-over"}}"""))
            red.office.send("teamlead", "merge", "{}").status shouldBe Status.DELIVERED
            red.office.observedOf("merge").filterKeys { it.startsWith("log.count(kind=ruling") } shouldBe
                mapOf("log.count(kind=ruling, scope=stage, where={\"outcome\":\"pass-over\"})" to "1")
        }
    }
}) {
    private companion object {
        fun arg(message: kp.model.Message, key: String): String? = (message.args?.get(key) as? JsonPrimitive)?.content
        const val S31 = "KP/P3/S3.1"
        const val HEAD = "4fa12ab0c0ffee00000000000000000000000002"
        const val RUN = "19930"
        const val CASES = "job full: failure at Run just check\n  kp-daemon:TheLoopSpec: 1 failed\nthe log: https://github.com/Collite/keporkak/actions/runs/19930"
    }
}
