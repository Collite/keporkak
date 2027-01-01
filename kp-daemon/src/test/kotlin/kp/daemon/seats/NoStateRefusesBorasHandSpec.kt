package kp.daemon.seats

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.daemon.InForceRules
import kp.daemon.KpCommands
import kp.daemon.NoSeats
import kp.daemon.Office
import kp.daemon.Peer
import kp.daemon.Request
import kp.daemon.RuleFiles
import kp.daemon.checkout
import kp.mailroom.Clock
import kp.mailroom.FactSource
import kp.mailroom.Offer
import kp.mailroom.Operations
import kp.mailroom.Sender
import io.kotest.matchers.should
import kp.daemon.refusedBy
import java.nio.file.Files
import java.time.Instant
import kotlin.io.path.createDirectories

/**
 * KP/P4/S4.30 T6 — no state refuses Bora's hand on a seat (contracts.md §6 "For S4.30", Amendment 111; D-295). A sweep
 * generated from the rules in force, not typed: every state of the stage's machine the lifecycle names, crossed with every
 * state of the seat's machine — one stage of the effort per pair, its seat started for it and moved to that state by a
 * fixture log — and a standing seat, about no stage, in each state of the seat's; with Bora present, and again away. Each of
 * the four, signed, is sent through `kp` as Bora sends it, in the state of the pair: `tell`, `break` and `reseat` keep it,
 * `remove` last. The operations are never answered, so that each judgement reads the state the fixture left; a standing
 * seat in each state is on an office of its own, as a kind about no stage counts the sender's day (Amendment 58). It prints
 * how many pairs it tried, and what refused.
 *
 * Then a fifth `tell` in a row, to a seat past its own caps of stops and refusals, under the amended edit's `max_fires`
 * (D-301, Amendment 112).
 */
class NoStateRefusesBorasHandSpec : StringSpec({
    "every state of the stage's machine and of the seat's, a standing seat with no stage, Bora present and away: each of the four, signed, is delivered" {
        val rules = InForceRules.of(RuleFiles(ROOT).read()).first!!.ruleSet
        val stageStates = rules.lifecycle.stage.states.keys.toList()
        val seatStates = rules.lifecycle.companions.getValue(SEAT).states.keys.toList()
        val standing = rules.pool.offices.getValue(OFFICE).standing.first().seat
        val pairs = stageStates.flatMap { stage -> seatStates.map { seat -> stage to seat } }
        var tried = 0
        val refused = ArrayList<String>()

        for (away in listOf(false, true)) {
            val presence = if (away) "away" else "present"
            val stages = pairs.indices.associate { n -> stageOf(n) to pairs[n].first }
            val seats = pairs.indices.map { n -> SeatAt("coder-${n + 1}", "coder", stageOf(n), "junior", pairs[n].second) }
            onAnOffice(FixtureLog(seats = seats, stages = stages), away) { office, kp ->
                pairs.forEachIndexed { n, (stageState, seatState) ->
                    val seat = "coder-${n + 1}"
                    withClue("$seat's fixture") { listOf(office.state.stage(stageOf(n)), office.state.machine(SEAT, seat)?.state) shouldBe listOf(stageState, seatState) }
                    FOUR.forEach { kind ->
                        val (code, said) = kp.ran(kind, seat, "Bora's word")
                        tried++
                        if (code != 0) refused += "$presence · stage $stageState · seat $seatState · $kind: ${said.joinToString(" / ")}"
                    }
                }
            }
            // A standing seat, about no stage, in each state of the seat's: an office of its own for each — a kind about no stage
            // counts the sender's day (Amendment 58).
            seatStates.forEach { seatState ->
                onAnOffice(FixtureLog(seats = listOf(SeatAt(standing, rules.pool.offices.getValue(OFFICE).standing.first().role, null, null, seatState))), away) { office, kp ->
                    withClue("$standing's fixture") { office.state.machine(SEAT, standing)?.state shouldBe seatState }
                    FOUR.forEach { kind ->
                        val (code, said) = kp.ran(kind, standing, "Bora's word")
                        tried++
                        if (code != 0) refused += "$presence · standing $standing · seat $seatState · $kind: ${said.joinToString(" / ")}"
                        else withClue("$kind to $standing") { office.state.delivered.values.last { it.kind == kind }.stage shouldBe null }
                    }
                }
            }
        }

        // Bora's ruling B on SEAT-65 (m-dsk-012543): a `remove` to a seat already retired stays refused by the rule's own guard,
        // answered "already retired" in one line naming the seat. Those pairs — each, and only those — are listed apart; any
        // other refusal fails.
        val (retired, others) = refused.partition { " · seat retired · remove: " in it && "is already retired; nothing changes" in it && "SEAT-65" in it }
        println("S4.30 T6: tried ${pairs.size} pairs of states (stage × seat) and ${seatStates.size} states of a standing seat, Bora present and away — " +
            "$tried messages; none refused except remove of an already retired seat: ${others.size} others refused; ${retired.size} remove of an already retired seat, answered 'already retired' by SEAT-65")
        others.forEach { println("   refused: $it") }
        withClue(others.joinToString("\n")) { others.shouldBeEmpty() }
        retired.size shouldBe (stageStates.size + 1) * 2
    }

    "a fifth tell in a row, to a seat past its own caps of stops and of refusals, is delivered — and so is each of the other three after it" {
        // The coder's two stops of the stage — its `max_fires` — on the log, delivered.
        val log = FixtureLog(seats = listOf(SeatAt("coder-1", "coder", STAGE, "junior", "busy")), stages = mapOf(STAGE to "building"),
            waits = List(2) { FixtureLog.Waiting("stop", STAGE, "coder-1", "principal", "2026-12-17T09:00:00Z") })
        onAnOffice(log, away = false) { office, commands ->
            val stopped = office.submit(Sender.Seat("coder-1"), seatMessage("stop", """{"sc": "SC-1"}"""))
            // KP S6.7 T9: the cap as S5.8's gauges word it — its gauge, its value, whose it is; the spec kept the words before them.
            (stopped as Offer.Answered).answer should refusedBy("stop", "max_fires: {gauge: stops} = 2, bora (preset), window: stage — the budget stops of $STAGE is spent; it is teamlead's")
            repeat(2) { office.submit(Sender.Seat("coder-1"), seatMessage("verdict", "{}")) }
            withClue("the coder's refusals today") { office.state.refusalsOn("coder-1", NOW.toString().take(10)) shouldBe 3 }

            val sent = (1..5).map { n -> commands.ran("tell", "coder-1", "word $n") } + listOf("break", "reseat", "remove").map { kind -> commands.ran(kind, "coder-1") }
            sent.map { (code, said) -> code to said.first().substringBefore(" m-") } shouldBe List(8) { 0 to "delivered" }
            office.state.delivered.values.filter { it.kind == "tell" }.size shouldBe 5
            println("S4.30 T6: five tells in a row and the other three, to a seat past its caps of stops (2 of 2) and refusals (3 today), all delivered")
        }
    }
})

private const val STAGE = "KP/P9/S9.1"

/** A seat's message of [kind] about [STAGE] with [args], as its tool hands it on. */
private fun seatMessage(kind: String, args: String): kotlinx.serialization.json.JsonObject =
    kotlinx.serialization.json.Json.parseToJsonElement("""{"kind": "$kind", "stage": "$STAGE", "subject": "$kind", "args": $args}""") as kotlinx.serialization.json.JsonObject

private const val OFFICE = "panda"
private const val SEAT = "seat"
private val FOUR = listOf("tell", "break", "reseat", "remove")

/** The sweep's n-th stage: one of the effort's, its own for one pair of states. */
private fun stageOf(n: Int): String = "KP/P9/S9.${n + 1}"

/**
 * An office of the specs' own on [log], its operations never answered and no seat driven, Bora `away` first when [away] —
 * [sweep] on it, with `kp` as Bora runs it.
 */
private fun onAnOffice(log: FixtureLog, away: Boolean, sweep: (Office, KpCommands) -> Unit) {
    val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "hand-")
    log.writeTo(project)
    val office = Office.start(OFFICE, project, ROOT, FactSource { _, _ -> null }, Operations { _, _ -> }, NoSeats, Clock { NOW })
    try {
        val kp = KpCommands(office, FactSource { _, _ -> null }, say = {}, handWait = java.time.Duration.ZERO)
        if (away) kp.ran("away").let { (code, said) -> withClue(said) { code shouldBe 0 } }
        // No presence on the log is the machine's first state, `present`, as `kp status` reads it.
        withClue("Bora's presence") { (office.state.presence("bora") ?: "present") shouldBe if (away) "absent" else "present" }
        sweep(office, kp)
    } finally {
        office.close()
    }
}

/**
 * The checkout's rules and pool, but that the specs' office, panda, names one standing seat as dsk does — the TeamLead's —
 * whose messages are about no stage.
 */
private val ROOT: java.nio.file.Path by lazy {
    fixtureRoot { it }.also { root ->
        val offices = root.resolve("pool/offices.yaml")
        val text = Files.readString(offices)
        val at = text.indexOf("\n  dsk:\n")
        check(at > 0) { "pool/offices.yaml names no dsk after panda" }
        Files.writeString(offices, text.substring(0, at) + "\n    standing:\n      - {seat: teamlead-1, role: teamlead}" + text.substring(at))
    }
}

private val NOW: Instant = Instant.parse("2026-12-16T09:00:00Z")

/** What `kp` answers [args] with, as `sudo kp …`. */
private fun KpCommands.ran(vararg args: String): Pair<Int, List<String>> {
    val out = ArrayList<String>()
    val code = run(Request(args.first(), args.drop(1), tty = false), Peer(Peer.ROOT)) { out += it }
    return code to out
}
