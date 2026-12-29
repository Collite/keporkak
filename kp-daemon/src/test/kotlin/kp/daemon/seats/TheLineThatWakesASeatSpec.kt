package kp.daemon.seats

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kp.daemon.undated
import kp.daemon.KpCommands
import kp.daemon.Peer
import kp.daemon.Request
import kp.daemon.git
import kp.daemon.ticketOf
import kp.mailroom.Status
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.18 T1, T3 — the line that wakes a seat, by the rules' `reply` (contracts.md §2.2 "For S4.18", Amendment 87;
 * Amendment 84's correction). S4.19 printed `sudo kp rule <n> cleared seat=<seat>` under every ticket about a stage; under
 * a ticket an `approval` answers — a proposal's — a copied line would answer it with a ruling and close it. Now `kp show`
 * and `kp inbox` print the stage's seats in use under every ticket about it, and the wake line only under one whose item's
 * kind the rules answer with a `ruling`; and `kp show` gives each seat's last whole text: the agent's last message as one
 * text, not the transcript's last fragment (S4.19's Found line 9). The seam is S4.19's: S3.14's daemon composed as the
 * service composes it ([ServiceOffice]), S2.1's fake agent as every seat, and `kp`'s commands on its state.
 */
class TheLineThatWakesASeatSpec : StringSpec({
    "under a ticket a ruling answers, the stage's seats and the line that wakes each; under a ticket an approval answers, the seats and no such line — which is read from the rules' reply" {
        ServiceOffice(mapOf(S1 to "building", S2 to "planned"), budgets = ROOM, seats = listOf(SeatAt("coder-2", "coder", S2, "junior", "idle"))).use { office ->
            office.started("coder-1", "coder", S1, level = "junior")
            val transcripts = office.roots.seats.resolve("_transcripts")
            office.until("coder-1's transcript written and its turn ended") { transcripts.resolve("coder-1.log").exists() && office.seats.idle("coder-1") }
            // A proposal asks a list of at least `stage_tasks_min` tasks: the fixture's has four.
            val list = office.project.resolve("tasks-p3-s3.2-a-stage.md")
            list.writeText(list.readText().replace("- [ ] T4 — The rest\n", "- [ ] T4 — The rest\n- [ ] T5 — Then this\n- [ ] T6 — And that\n"))
            git(office.project, "commit", "--quiet", "-am", "S3.2's list, six tasks")
            val stall = office.send("teamlead", "ruling-request", """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait for the coder", "citation": "D-230"}""", S1)
            val proposal = office.send("teamlead", "assignment-proposal", """{"role": "reviewer", "level": "junior", "seat": "reviewer-2"}""", S2)
            stall.status shouldBe Status.DELIVERED
            withClue("$proposal") { proposal.status shouldBe Status.DELIVERED }
            val rules = office.office.rules.ruleSet.kinds
            rules.getValue("ruling-request").replies shouldContainInOrder listOf("ruling")
            rules.getValue("assignment-proposal").replies.contains("ruling") shouldBe false
            val stallTicket = ticketOf(office.lines(), stall.id)
            val proposalTicket = ticketOf(office.lines(), proposal.id)
            val commands = KpCommands(office.office, office.world.view, transcripts = transcripts)

            val stalled = commands.lines("show", "$stallTicket").dropWhile { it != "seats of $S1 in use:" }
            stalled.filter { "sudo kp rule" in it } shouldBe listOf("      sudo kp rule $stallTicket cleared seat=coder-1")
            val proposed = commands.lines("show", "$proposalTicket")
            proposed.dropWhile { it != "seats of $S2 in use:" }.filter { it.startsWith("   coder-2 · ") }.size shouldBe 1
            proposed.joinToString("\n") shouldNotContain "sudo kp rule"

            val inbox = undated(commands.lines("inbox"))
            val underTheProposal = inbox.dropWhile { !it.startsWith("#$proposalTicket ·") }.takeWhile { it != "   kp show $proposalTicket" }
            underTheProposal.filter { it.startsWith("      coder-2 · ") || it.startsWith("   seats of $S2 in use:") }.size shouldBe 2
            underTheProposal.joinToString("\n") shouldNotContain "sudo kp rule $proposalTicket cleared"
            val underTheStall = inbox.dropWhile { !it.startsWith("#$stallTicket ·") }.takeWhile { it != "   kp show $stallTicket" }
            underTheStall.filter { "cleared" in it } shouldBe listOf("         sudo kp rule $stallTicket cleared seat=coder-1")
        }
    }

    // B2 (review-056): a rule over every kind, so every kind — a `ruling` among its replies, or an `approval` — as the rules
    // in force say, not two examples; `classify-request` and `phase-exit-request` among them.
    "the wake line stands under a ticket of every kind the rules answer with a ruling, and under none of every kind they answer with an approval" {
        val rules = kp.daemon.InForceRules.of(kp.daemon.RuleFiles(kp.daemon.checkout).read()).first!!.ruleSet.kinds
        val ruled = rules.filterValues { "ruling" in it.replies }.keys.sorted()
        val approved = rules.filterValues { "approval" in it.replies }.keys.sorted()
        (ruled intersect approved.toSet()) shouldBe emptySet()
        ruled.containsAll(listOf("classify-request", "ruling-request")) shouldBe true
        approved.containsAll(listOf("assignment-proposal", "phase-exit-request")) shouldBe true

        val project = java.nio.file.Files.createTempDirectory(kp.daemon.checkout.resolve("build").createDirectories(), "wake-")
        val kinds = ruled + approved
        FixtureLog(seats = listOf(SeatAt("coder-1", "coder", S1, "junior", "idle")), stages = mapOf(S1 to "building"),
            items = kinds.map { FixtureLog.Item(it, S1, "teamlead") }).writeTo(project)
        val office = kp.daemon.Office.start("panda", project, kp.daemon.checkout, kp.mailroom.FactSource { _, _ -> null },
            kp.mailroom.Operations { _, _ -> }, kp.daemon.NoSeats, kp.mailroom.Clock { java.time.Instant.parse("2026-11-20T09:00:00Z") })
        try {
            val commands = KpCommands(office, kp.mailroom.FactSource { _, _ -> null })
            val tickets = kinds.associateWith { kind -> office.state.tickets.entries.single { (_, t) -> office.state.delivered[t.item]?.kind == kind }.key }
            val inbox = undated(commands.lines("inbox"))
            kinds.forEach { kind ->
                val ticket = tickets.getValue(kind)
                val wakes = "sudo kp rule $ticket cleared seat=coder-1"
                val shown = commands.lines("show", "$ticket")
                val under = inbox.dropWhile { !it.startsWith("#$ticket ·") }.takeWhile { it != "   kp show $ticket" }
                withClue("$kind, ticket $ticket") {
                    shown.count { it.startsWith("   coder-1 · ") } shouldBe 1
                    under.count { it.startsWith("      coder-1 · ") } shouldBe 1
                    shown.count { it.trim() == wakes } shouldBe (if (kind in ruled) 1 else 0)
                    under.count { it.trim() == wakes } shouldBe (if (kind in ruled) 1 else 0)
                }
            }
        } finally {
            office.close()
        }
    }

    "kp show gives a seat's last whole text: the agent's last message as one text, its chunks joined and its lines apart — not the transcript's last fragment" {
        ServiceOffice(mapOf(S1 to "building"), budgets = ROOM).use { office ->
            office.started("coder-1", "coder", S1, level = "junior")
            val transcripts = office.roots.seats.resolve("_transcripts")
            // S6.2 T4 (#257): waits for both facts the seat line shows — the fold holds the seat `ready`, and its turn has ended
            // (a seat can be `ready` while its turn's last chunk is still written) — so that the line is rendered from a state
            // that no longer moves, and the expected line names that state, not a second reading of it.
            office.until("coder-1's transcript written, its turn ended and the fold holding it ready") {
                transcripts.resolve("coder-1.log").exists() && office.seats.idle("coder-1") && office.office.state.machine("seat", "coder-1")?.state == "ready"
            }
            val at = office.clock.now
            // What the driver writes of an agent's message (kp-driver Lines, Transcript): one line per chunk, a line break as `\n`,
            // a usage update between them; then a tool call — a message of its own — and the agent's last message after it.
            transcripts.resolve("coder-1.log").append(
                "$at coder-1 agent: an earlier message",
                "$at coder-1 tool t-9 completed: Read",
                "$at coder-1 agent: I wait for the review",
                "$at coder-1 context: 1200 of 200000",
                "$at coder-1 agent: er's verdict.\\nThen I repair.",
                "$at coder-1 context: 1300 of 200000",
            )
            office.clock.now = office.clock.now.plus(Duration.ofMinutes(25))
            val asked = office.send("teamlead", "ruling-request", """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait for the coder", "citation": "D-230"}""", S1)
            val ticket = ticketOf(office.lines(), asked.id)
            val commands = KpCommands(office.office, office.world.view, transcripts = transcripts)

            val seat = commands.lines("show", "$ticket").dropWhile { !it.startsWith("   coder-1 · ") }
            seat.take(5) shouldBe listOf(
                "   coder-1 · ready · its agent has written nothing for 25m · last: context: 1300 of 200000",
                "      its last text:",
                "      | I wait for the reviewer's verdict.",
                "      | Then I repair.",
                "      sudo kp rule $ticket cleared seat=coder-1",
            )
        }
    }
})

private const val S1 = "KP/P3/S3.1"
private const val S2 = "KP/P3/S3.2"

/** Master's budgets with room for the seats. */
private val ROOM = { budgets: String ->
    budgets.replace(Regex("stages_in_flight_per_effort: \\d+"), "stages_in_flight_per_effort: 4")
        .replace("per_subscription: {claude: 4}", "per_subscription: {claude: 8}").replace("per_office: {panda: 4,", "per_office: {panda: 8,")
}

private fun Path.append(vararg lines: String) {
    writeText(lines.joinToString("") { "$it\n" }, Charsets.UTF_8, APPEND)
}

/** What `kp` prints for [args], line by line, as Bora runs it. */
private fun KpCommands.lines(vararg args: String): List<String> {
    val out = ArrayList<String>()
    run(Request(args.first(), args.drop(1), tty = false), Peer("bora")) { out += it }
    return out
}
