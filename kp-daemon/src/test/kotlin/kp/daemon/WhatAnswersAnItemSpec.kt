package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.9 T1 — what answers an item (contracts.md §6, §2.2 "For S4.9" — Amendment 66; D-159; the retro's candidate 1,
 * D-141). Bora reads these. Under each open item `kp inbox` prints the commands that answer it, written out with the
 * item's own ticket or id: for a ticket, one for each kind among its kind's `replies` that a command of §6 sends; for a
 * message told to Bora, `sudo kp rule` and `sudo kp seen`. The seam: `scripts/kp` as Bora runs it, over the control
 * socket of a daemon on a log the spec writes ([Socketed]) — `sudo` simulated by [SimulatedPeers]. Every line printed is
 * sent back, signed, as printed: what Bora pastes under `sudo` must be taken.
 */
class WhatAnswersAnItemSpec : StringSpec({
    "kp inbox prints under each open item the commands that answer it — a proposal approve and decline, a ruling-request kp rule with seat= when its args name one, a told message kp rule and kp seen — and writes nothing" {
        Socketed().use { s ->
            s.send("teamlead", proposal("KP/P2/S2.1"))
            s.send("principal", RULING_ON_A_SEAT)
            s.send("principal", RULING)
            s.send("teamlead", REPORT)
            val proposal = s.ticket(s.id("assignment-proposal"))
            val onASeat = s.ticket(s.id("ruling-request", 0))
            val ruling = s.ticket(s.id("ruling-request", 1))
            val told = s.id("status-report")

            s.settled()
            val before = s.lines()
            val inbox = undated(s.kp("inbox").text)
            s.lines() shouldBe before

            inbox shouldBe """
                #$proposal · B · assignment-proposal · KP/P2/S2.1 · from teamlead
                   rolls: none · live: none · touches: unknown
                   role: coder
                   level: senior
                   seat: coder-1
                   sudo kp approve $proposal
                   sudo kp decline $proposal [reason]
                   kp show $proposal
                #$onASeat · B · ruling-request · KP/P2/S2.1 · from principal
                   rolls: none · live: none · touches: unknown
                   what happened: the question the spec asks
                   the work: fine
                   type, in this order:
                      the line the spec types   (not the office's: it does not see what this does)
                   default: reseat
                   citation: T-81
                   sudo kp rule $onASeat <outcome> seat=coder-1 [text]
                   kp show $onASeat
                #$ruling · B · ruling-request · KP/P2/S2.1 · from principal
                   rolls: none · live: none · touches: unknown
                   what happened: the question the spec asks
                   the work: fine
                   type, in this order:
                      the line the spec types   (not the office's: it does not see what this does)
                   default: cut the owning stage
                   citation: contracts.md §4.5
                   sudo kp rule $ruling <outcome> [text]
                   kp show $ruling
                $told · status-report · KP/P2/S2.1 · from teamlead
                   rolls: none · live: none · touches: unknown
                   going on: the STATUS entry
                   next: stage-exit
                   sudo kp rule $told <outcome> [text]
                   sudo kp seen $told
                   kp show $told

            """.trimIndent()
        }
    }

    "each line kp inbox prints, sent signed as printed, is taken — approve, decline, kp rule with and without seat=, kp rule and kp seen of a told message — and the items answered print none" {
        Socketed().use { s ->
            s.send("teamlead", proposal("KP/P2/S2.1"))
            s.send("teamlead", proposal("KP/P2/S2.2"))
            s.send("principal", RULING_ON_A_SEAT)
            s.send("principal", RULING)
            s.send("teamlead", REPORT)
            s.send("teamlead", REPORT.replace("the STATUS entry", "the next stage"))
            val (first, second) = listOf(0, 1).map { s.ticket(s.id("assignment-proposal", it)) }
            val (rulingOne, rulingTwo) = listOf(0, 1).map { s.ticket(s.id("ruling-request", it)) }
            val (toldOne, toldTwo) = listOf(0, 1).map { s.id("status-report", it) }
            val printed = s.answering(undated(s.kp("inbox").text))
            // One answer to each item: a proposal is answered once — approved or declined — and a told message once.
            val chosen = listOf("approve $first", "decline $second [reason]", "rule $rulingOne <outcome> seat=coder-1 [text]", "rule $rulingTwo <outcome> [text]",
                "rule $toldOne <outcome> [text]", "seen $toldTwo")
            chosen.forEach { printed shouldContain it }

            val answers = chosen.map { line -> line to s.kp(*line.split(" ").toTypedArray(), root = true) }

            answers.filter { (_, ran) -> ran.code != 0 || !(ran.text.startsWith("delivered ") || ran.text.startsWith("seen: ")) }.shouldBeEmpty()
            s.messages().single { it.kind == "ruling" && it.re?.value == s.id("ruling-request", 0) }.args?.get("seat").toString() shouldBe "\"coder-1\""
            undated(s.kp("inbox").text) shouldBe "nothing waits for Bora\n"
            s.answering(undated(s.kp("inbox", "--all").text)).shouldBeEmpty()
        }
    }

    "every line kp inbox prints, each sent signed as printed on an office of its own, is taken — every line, not one of each form (#93 item 2)" {
        fun withTheItems(): Socketed = Socketed().also { s ->
            s.send("teamlead", proposal("KP/P2/S2.1"))
            s.send("principal", RULING_ON_A_SEAT)
            s.send("principal", RULING)
            s.send("teamlead", REPORT)
            s.settled()
        }
        val printed = withTheItems().closing { s -> s.answering(undated(s.kp("inbox").text)) }
        printed.size shouldBe 6

        val taken = printed.indices.map { at ->
            withTheItems().closing { s ->
                val line = s.answering(undated(s.kp("inbox").text))[at]
                val ran = s.kp(*line.split(" ").toTypedArray(), root = true)
                line to (ran.code == 0 && (ran.text.startsWith("delivered ") || ran.text.startsWith("seen: ")))
            }
        }

        taken.filterNot { it.second }.map { it.first } shouldBe emptyList()
        taken.map { it.first.substringBefore(' ') } shouldBe listOf("approve", "decline", "rule", "rule", "rule", "seen")
    }

    "a closed item — its stage has ended — is shown by kp inbox --all as closed, with no command that answers it, and kp inbox no more (#93 item 1)" {
        val project = java.nio.file.Files.createTempDirectory(checkout.resolve("build"), "closed-")
        val ticket = TestOffice(project = project).use { office ->
            office.send("teamlead", proposal("KP/P2/S2.1"))
            office.ticket(office.id("assignment-proposal"))
        }
        kp.log.LogWriter.open(project, kp.model.OfficeId("panda")).use { log ->
            val judgement = log.judgement()
            judgement.add(kotlinx.serialization.json.Json.parseToJsonElement("""{"v":1,"at":"2026-11-17T09:30:00Z","event":"transition","machine":"stage","subject":"KP/P2/S2.1","from":"proposed","to":"exited","cause":"fixture"}""").jsonObject,
                kp.model.StageId("KP/P2/S2.1"))
            judgement.close("2026-11-17T09:30:00Z")
        }
        Socketed(TestOffice(project = project)).closing { s ->
            undated(s.kp("inbox").text) shouldBe "nothing waits for Bora\n"
            undated(s.kp("inbox", "--all").text) shouldBe """
                #$ticket · B · assignment-proposal · KP/P2/S2.1 · from teamlead — closed: its stage has ended
                   rolls: none · live: none · touches: unknown
                   role: coder
                   level: senior
                   seat: coder-1
                   kp show $ticket

            """.trimIndent()
        }
    }

    "which commands is read from the rules: with decline taken out of the proposal's replies in a copy of the rules, its line is gone" {
        val root = TestOffice.copyOfTheRules()
        root.resolve("rules/message-kinds.yaml").let { file ->
            val text = file.readText()
            check(text.indexOf(REPLIES) == text.indexOf("\n  assignment-proposal:\n").let { at -> text.indexOf(REPLIES, at) }) { "the proposal's replies are not the first such" }
            file.writeText(text.replaceFirst(REPLIES, "    replies:\n    - approval\n    - queued-approval\n"))
        }
        Socketed(TestOffice(root)).use { s ->
            s.send("teamlead", proposal("KP/P2/S2.1"))
            val ticket = s.ticket(s.id("assignment-proposal"))

            val printed = s.answering(undated(s.kp("inbox").text))

            printed shouldBe listOf("approve $ticket")
        }
    }

    "kp inbox --follow prints the commands that answer an item with it, as it comes; kp help says kp inbox prints them" {
        Socketed().use { s ->
            val printed = LinkedBlockingQueue<String>()
            val follower = Thread.ofVirtual().start {
                s.office.commands.run(Request("inbox", listOf("--follow"), tty = false), Peer("bora")) { line ->
                    if (line == "gone") throw java.io.IOException("kp went away")
                    printed += line
                }
            }
            printed.poll(10, TimeUnit.SECONDS) shouldBe "nothing waits for Bora"
            s.send("principal", RULING_ON_A_SEAT)
            // S5.17 T7: the item's line, its three lines, the request's form in its order (six lines), then the command.
            val item = List(9) { printed.poll(10, TimeUnit.SECONDS) }
            val ticket = s.ticket(s.id("ruling-request"))

            undated(item.first()) shouldStartWith "#$ticket · B · ruling-request"
            item.last() shouldBe "   sudo kp rule $ticket <outcome> seat=coder-1 [text]"
            s.kp("help").text.lines() shouldContain "kp inbox [--all] [--follow]        what waits for Bora, by ticket, and the commands that answer it"
            s.close()
            follower.join(5_000)
        }
    }

})

/** [act] on this daemon, then the daemon and its office closed. */
private fun <T> Socketed.closing(act: (Socketed) -> T): T = try { use(act) } finally { office.close() }

/** A ruling-request whose args name a seat — as the Pool Manager's about a seat past its deaths. */
private const val RULING_ON_A_SEAT = """{"kind": "ruling-request", "stage": "KP/P2/S2.1", "subject": "one more re-seat", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "reseat", "citation": "T-81", "seat": "coder-1"}}"""
/** A ruling-request whose args name no seat. */
private const val RULING = """{"kind": "ruling-request", "stage": "KP/P2/S2.1", "subject": "which stage owns it", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "cut the owning stage", "citation": "contracts.md §4.5"}}"""
/** A status-report to Bora: told to him, no ticket. */
private const val REPORT = """{"kind": "status-report", "stage": "KP/P2/S2.1", "subject": "the entry", "args": {"doing_now": "the STATUS entry", "after_approval": "stage-exit"}}"""
/** The proposal's replies on master. */
private const val REPLIES = "    replies:\n    - approval\n    - decline\n    - queued-approval\n"

/**
 * [office] behind a daemon's control socket, as the service puts it there: `scripts/kp` asks it as Bora asks, `sudo`
 * simulated ([kp]'s `root`). A spec writes its log through [send], as a seat's `send` does.
 */
class Socketed(val office: TestOffice = TestOffice()) : AutoCloseable {
    private val peers = SimulatedPeers()
    private val socket: Path = Files.createTempDirectory("kp-s4.9-").resolve("kp.sock")
    private val daemon = Daemon.start(office.office, office.facts, socket, peers)

    fun send(seat: String, input: String) = office.send(seat, input)

    fun id(kind: String, nth: Int = 0) = office.id(kind, nth)

    fun ticket(id: String) = office.ticket(id)

    fun messages() = office.messages()

    /**
     * Waits, at most ten seconds, until each `notify.bora` the log requests has its result: the office writes those on a
     * thread of its own, and a spec that counts the log's lines around `kp inbox` must not count them.
     */
    fun settled() {
        val end = System.nanoTime() + 10_000_000_000
        fun notified(phase: String) = office.office.lines().map { it.entry }.count { it is kp.model.Op && it.op == "notify.bora" && it.phase == phase }
        while (notified("requested") > notified("ok") + notified("failed")) {
            check(System.nanoTime() < end) { "the office's notify.bora results did not come in 10s" }
            Thread.sleep(100)
        }
    }

    /** The log's lines as written. */
    fun lines(): List<String> = office.office.lines().map { it.entry.json.toString() }

    /** `scripts/kp` with [args] on the daemon's socket; with [root], as `sudo kp …`, simulated. */
    fun kp(vararg args: String, root: Boolean = false): Ran = synchronized(peers) {
        peers.root = root
        try {
            val process = ProcessBuilder(listOf(checkout.resolve("scripts/kp").toString()) + args).redirectErrorStream(true)
                .apply { environment()["KP_SOCKET"] = socket.toString() }.start()
            val text = process.inputStream.bufferedReader().readText()
            check(process.waitFor(60, TimeUnit.SECONDS)) { "kp ${args.joinToString(" ")} did not end" }
            Ran(process.exitValue(), text)
        } finally {
            peers.root = false
        }
    }

    /** The commands [inbox] prints under its items, each without its `sudo kp `: what Bora pastes. */
    fun answering(inbox: String): List<String> = inbox.lines().filter { it.startsWith(SUDO) }.map { it.removePrefix(SUDO) }

    override fun close() = daemon.close()

    private companion object {
        const val SUDO = "   sudo kp "
    }
}
