package kp.engine

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import kp.model.Envelope
import kp.model.parseLine
import kp.model.utc
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kp.model.Delivered
import kp.model.Expired
import kp.model.Held
import kp.model.Message
import kp.model.Record
import kotlin.random.Random

/**
 * Valid logs, generated from a seed: messages between seats of two stages, each followed (or not yet) by its delivery,
 * refusal or hold; transitions with counters; expiries that re-arm or end a wait, some reported to Bora with a ticket;
 * reads; operations; rule sets; facts — in judgements, closed by `judged` lines, some voided, the last perhaps
 * unfinished. `seq` runs from 1; `at` moves forward and crosses UTC days.
 */
private class LogGenerator(seed: Int) {
    private val random = Random(seed)
    private val seats = listOf("coder-1", "coder-2", "teamlead", "principal", "reviewer-1", "bora", "daemon", "mailroom")
    private val stages = listOf("KP/P1/S1.1", "TOY/P0/S0.1")
    private val lines = mutableListOf<String>()
    private val messages = mutableListOf<String>()
    private val delivered = mutableMapOf<String, String>()
    private val waiting = mutableListOf<String>()
    private var clock = LocalDateTime.of(2026, 11, 14, 20, 0)
    private var ticket = 0
    /** The first line of the judgement no `judged` line has closed yet. */
    private var first: Int? = null

    private fun time(minutes: Long = 0) = clock.plusMinutes(minutes).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'"))
    private fun pick(list: List<String>) = list[random.nextInt(list.size)]
    private fun line(body: String) {
        clock = clock.plusMinutes(random.nextLong(1, 90))
        lines += """{"v":1,"seq":${lines.size + 1},"at":"${time()}",$body}"""
        if (first == null) first = lines.size
    }
    private fun maybe(chance: Int) = random.nextInt(100) < chance
    private fun counted() = """"counted":{"${pick(listOf("stops", "fix_rounds", "review_requests"))}":${random.nextInt(1, 5)}}"""
    private fun ticketField() = if (maybe(40)) ""","ticket":${++ticket}""" else ""

    fun generate(size: Int): List<Envelope> {
        while (lines.size < size) when (random.nextInt(13)) {
            0, 1, 2 -> message()
            3 -> line(""""event":"transition","machine":"${pick(listOf("stage", "found", "flag", "seat", "phase", "presence"))}","subject":"${pick(stages + seats)}","from":"${pick(listOf("a", "b", "c"))}","to":"${pick(listOf("a", "b", "c"))}","cause":"${messages.lastOrNull() ?: "fact"}"${if (maybe(50)) "," + counted() else ""}""")
            4 -> waiting.randomOrNull(random)?.let { id ->
                val again = maybe(50)
                line(""""event":"expired","id":"$id"${if (again) ""","deadline":"${time(200)}"""" else if (maybe(50)) ""","report":"bora","class":"C"${ticketField()}""" else ""}""")
                if (!again) waiting -= id
            }
            5 -> delivered.keys.randomOrNull(random)?.let { id -> line(""""event":"read","seat":"${delivered.getValue(id)}","ids":["$id"]""") }
            6 -> messages.randomOrNull(random)?.let { id ->
                val op = pick(listOf("git.merge", "seat.start"))
                val result = if (op == "seat.start") ""","result":{"seat":"${pick(seats)}"}""" else ""
                line(""""event":"op","op":"$op","phase":"${pick(listOf("requested", "ok", "failed"))}","cause":"$id","with":{"seat":"${pick(seats)}"}$result""")
            }
            7 -> line(""""event":"rules","hash":"${random.nextInt().toString(16)}","files":{"rules/engagement.yaml":"x"}""")
            // S5.3: a seat's job — asked, asked again, closed, or its promised time passed (an `expired` naming it).
            12 -> job()
            9, 10 -> first?.let { opened -> line(""""event":"judged","first":$opened""").also { first = null } }
            11 -> first?.let { opened -> lines.size.let { last -> first = null; line(""""event":"voided","first":$opened,"last":$last""") } }
            else -> line(""""event":"fact","fact":"bora.present","subject":"bora","value":${random.nextBoolean()}""")
        }
        return lines.take(size).map(::parseLine)
    }

    private val jobs = mutableListOf<String>()

    private fun job() {
        val open = jobs.randomOrNull(random)
        when {
            open == null || maybe(40) -> "j-panda-%06d".format(lines.size + 1).let { id ->
                jobs += id
                line(""""event":"job","job":"$id","phase":"asked","seat":"${pick(seats)}","cause":"${messages.lastOrNull() ?: "fact"}","deadline":"${time(30)}","notes":"notes/x.md"""")
            }
            maybe(40) -> line(""""event":"job","job":"$open","phase":"asked_again","seat":"${pick(seats)}","cause":"start","deadline":"${time(30)}"""")
            maybe(30) -> line(""""event":"expired","id":"$open","report":"bora","class":"C"${ticketField()},"deadline":null""")
            else -> line(""""event":"job","job":"$open","phase":"closed","cause":"${messages.lastOrNull() ?: "turn"}"""").also { jobs -= open }
        }
    }

    private fun message() {
        val id = "m-panda-%06d".format(messages.size + 1)
        val from = pick(seats)
        val to = pick(seats - from)
        val re = if (maybe(40)) messages.randomOrNull(random) else null
        val deadline = if (maybe(50)) ""","deadline":"${time(120)}"""" else ""
        line(""""id":"$id","thread":"${re ?: id}",${re?.let { """"re":"$it",""" } ?: ""}"from":"$from","to":"$to","kind":"k","stage":"${pick(stages)}","subject":"s"$deadline,"created":"${time()}","by":"seat:$from"""")
        messages += id
        when (random.nextInt(4)) {
            0 -> line(""""event":"refused","id":"$id","rule":"k","requirement":"r"${if (maybe(50)) ""","refusals_today":${random.nextInt(1, 4)}""" else ""}""")
            1 -> {
                line(""""event":"held","id":"$id","by":"robot:DEP-1","until":"presence"${ticketField()}${if (maybe(50)) ""","deadline":null""" else ""}""")
                if (deadline.isNotEmpty()) waiting += id
            }
            2 -> {
                val answers = re?.takeIf { it in waiting && maybe(60) }
                val released = if (maybe(20)) ""","deadline":"${time(150)}"""" else ""
                line(""""event":"delivered","id":"$id","to":["$to"],"class":"A"${if (maybe(30)) "," + counted() else ""}${ticketField()}$released${answers?.let { ""","answers":"$it"""" } ?: ""}""")
                delivered[id] = to
                answers?.let { waiting -= it }
                if (deadline.isNotEmpty() || released.isNotEmpty()) waiting += id
            }
            else -> Unit
        }
    }
}

/** Every time the state holds: when it was last folded, since when each machine is in its state, waits, holds, tickets. */
private fun State.times(): List<String> = listOfNotNull(at) +
    machines.values.flatMap { subjects -> subjects.values.map { it.since } } +
    deadlines.values.mapNotNull { it.deadline } + held.values.map { it.since } + tickets.values.map { it.at } + sessions.values + operations.map { it.since } +
    jobs.values.flatMap { listOfNotNull(it.since, it.deadline) } + holds.values.map { it.since } + solved.flatMap { listOf(it.standing.since, it.at) } +
    budgets.values.flatMap { standing -> standing.last.map { it.at } }

/**
 * What "every time in the state is a time of the log" reads of the state — [times], and the refusals' days — and what
 * it leaves out, each with its reason (S2.8 T4). The fold's determinism compares the whole state and declares nothing.
 */
val TIMES_IN_THE_STATE = Projection(
    "every time in the state (FoldDeterminismSpec)",
    compares = setOf("at", "machines", "deadlines", "held", "tickets", "sessions", "operations", "refusals", "jobs", "holds", "solved", "budgets"),
    leavesOut = mapOf(
        "seq" to "a line's number, not a time",
        "budgetRefusals" to "counts of refusals per budget, not times (S5.5)",
        "settings" to "the commits of the settings writes, not times (S5.8)",
        "rules" to "the hash of the rule set in force, not a time",
        "counters" to "counts, not times",
        "unread" to "message ids, not times",
        "hops" to "counts per thread, not times",
        "answered" to "message ids, not times",
        "wakes" to "counts of deliveries, not times",
        "pushes" to "how each stage's last push ended, not a time (S4.14)",
        "conformances" to "how each stage's last conformance ended, not a time (S4.5)",
        "unjudged" to "the lines of the log themselves, held as they were read",
        "opened" to "a line's number, not a time",
        "pending" to "not read: a pending message's deadline is a time, and nothing here asks it — a Found line of S2.8",
        "delivered" to "not read: a delivery's `at` is a time, and nothing here asks it — a Found line of S2.8",
    ),
)

/**
 * What "the generated logs exercise every record and every question the state answers" asks of the state, and what it
 * does not ask, each with its reason (S2.8 T4): a field no generated log fills would leave the fold's determinism
 * unproved for it.
 */
val QUESTIONS_THE_LOGS_EXERCISE = Projection(
    "every question the state answers (FoldDeterminismSpec)",
    compares = setOf("deadlines", "held", "tickets", "unread", "refusals", "counters", "answered", "operations", "sessions", "jobs"),
    leavesOut = mapOf(
        "seq" to "every line moves it",
        "at" to "every line moves it",
        "rules" to "not asked: the record list asks for a `rules` line, not that one is applied — a Found line of S2.8",
        "machines" to "not asked: the record list asks for a `transition` line, not that one is applied — a Found line of S2.8",
        "pending" to "not asked: a message line with no record after it is generated, and not asked for — a Found line of S2.8",
        "hops" to "not asked: deliveries are generated, threads of more than one are not asked for — a Found line of S2.8",
        "delivered" to "not asked: the record list asks for a `delivered` line, not that one is applied — a Found line of S2.8",
        "wakes" to "never filled: the generator requests no `seat.wake` — a Found line of S2.8",
        "pushes" to "never filled: the generator's operations are not `project.commit_push` — FactsSpec asks it (S4.14)",
        "conformances" to "never filled: the generator's operations are not `office.conformance` — TheProbesOfAConformanceSpec asks it (S4.5)",
        "unjudged" to "not asked: an unfinished last judgement is generated, and not asked for — a Found line of S2.8",
        "opened" to "not asked: an unfinished last judgement is generated, and not asked for — a Found line of S2.8",
        "holds" to "not asked: the generator writes a robot's held and no hold of a source, nor a released — TheFoldOfHoldsSpec asks it (S5.6)",
        "solved" to "not asked: the generator writes no released — TheFoldOfHoldsSpec asks it (S5.6)",
        "budgets" to "not asked: the generator writes no budget record — TheFoldOfBudgetsSpec asks it (S5.5)",
        "budgetRefusals" to "not asked: the generator writes no refusal that names a budget — TheFoldOfBudgetsSpec asks it (S5.5)",
        "settings" to "not asked: the generator writes no settings write — TheFoldOfSettingsSpec asks it (S5.8)",
    ),
)

class FoldDeterminismSpec : StringSpec({
    "a valid log cut at every line, folded in two parts, gives the state of folding it whole — and folding it twice changes nothing" {
        (1..150).forEach { seed ->
            val lines = LogGenerator(seed).generate(size = 10 + seed % 50)
            val whole = fold(lines)
            withClue("seed $seed") {
                fold(lines, whole) shouldBe whole
                (0..lines.size).forEach { cut -> fold(lines.drop(cut), fold(lines.take(cut))) shouldBe whole }
            }
        }
    }
    "every time in the state is a time of the log: taken from the records, never from a clock" {
        (1..150).forEach { seed ->
            val lines = LogGenerator(seed).generate(size = 10 + seed % 50)
            val state = folded(lines)
            val logged = lines.flatMap {
                listOfNotNull(it.at.value, (it as? Message)?.deadline?.value, (it as? Expired)?.deadline?.value, (it as? Delivered)?.deadline?.value, (it as? Held)?.deadline?.value,
                    (it as? kp.model.Job)?.deadline?.value)
            }
            withClue("seed $seed") {
                logged shouldContainAll state.times()
                lines.map { utc(it.at.value).toLocalDate().toString() } shouldContainAll state.refusals.values.map { it.day }
            }
        }
    }
    "the generated logs exercise every record and every question the state answers" {
        val states = (1..150).map { seed -> LogGenerator(seed).generate(size = 10 + seed % 50) }
        states.flatten().map { (it as? Record)?.event ?: "message" }.toSet() shouldBe
            setOf("message", "delivered", "refused", "held", "expired", "transition", "fact", "op", "rules", "read", "judged", "voided", "job")
        val folded = states.map { folded(it) }
        listOf(
            folded.any { it.deadlines.values.any { wait -> wait.expiries > 0 } },
            folded.any { it.held.isNotEmpty() },
            folded.any { it.tickets.values.any { ticket -> ticket.answeredBy != null } },
            folded.any { it.unread.isNotEmpty() },
            folded.any { it.refusals.isNotEmpty() },
            folded.any { it.counters.isNotEmpty() },
            folded.any { it.deadlines.values.any { wait -> wait.deadline == null } },
            folded.any { it.answered.isNotEmpty() },
            folded.any { it.operations.isNotEmpty() },
            folded.any { it.sessions.isNotEmpty() },
            folded.any { it.jobs.values.any { job -> job.askedAgain > 0 } },
            folded.any { it.jobs.values.any { job -> job.deadline == null } },
        ) shouldBe List(12) { true }
    }
})
