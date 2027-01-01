package kp.engine

import kp.model.BudgetRecord
import kp.model.Delivered
import kp.model.Envelope
import kp.model.Expired
import kp.model.Held
import kp.model.Job
import kp.model.Judged
import kp.model.Message
import kp.model.Op
import kp.model.Read
import kp.model.Refused
import kp.model.Released
import kp.model.Rules
import kp.model.Transition
import kp.model.Voided
import kp.model.plain
import kp.model.utc

/** A machine's subject's current state; [previous] is the state before it (what `*previous` names). */
data class MachineState(
    val state: String, val previous: String?, val since: String, val cause: String, val rule: String?,
    /** KP S5.6 T7: when the subject entered [state] — a move to the same state leaves it, where it moves [since]. */
    val entered: String = since,
)

/**
 * A message that waits for an answer by its [deadline]: the last one any line about the message carries (contracts.md
 * §2.2) — null while it is held, which suspends it.
 */
data class Wait(val kind: String, val stage: String?, val from: String, val to: String, val deadline: String?, val expiries: Int)

/** An operation requested and not yet `ok` or `failed`: which, for which message ([cause]), with what, since when. */
data class InFlight(val op: String, val cause: String, val with: Datum.Fields, val since: String)

/**
 * How the last `project.commit_push` requested for a stage ended (contracts.md §4.4, Amendment 73), as its record says it:
 * [conflict] — `failed` on a conflict, its reason `conflict: <files>`; [settled] — `ok`, naming files settled for the
 * office's lines.
 */
data class Push(val conflict: Boolean, val settled: Boolean)

/**
 * How the last `office.conformance` asked for a stage ended (contracts.md §7 "For S4.5", Amendment 118), as its record
 * says it: [ok] — the handshake passed; [probesFailed] — `ok`, and its result's `probes` is `failed`.
 */
data class Conformance(val ok: Boolean, val probesFailed: Boolean)

/**
 * An open job (contracts.md §2.2, §9 "For S5.3", Amendment 124; D-434): its id, its seat, what asked it ([cause]), when it was
 * asked ([since]), the time it promises — null once that time has passed, or when none was given — its seat's notes, and how
 * many times a start asked it again.
 */
data class OpenJob(
    val id: String, val seat: String?, val cause: String, val since: String, val deadline: String?, val notes: String?, val askedAgain: Int = 0,
    /** KP S5.6 T5: an `expired` record named it — its promised time ran out with it open; asked again, it promises anew. */
    val late: Boolean = false,
)

/** A held message: which robot held it, what releases it, since when. */
data class Hold(val by: String, val until: String, val since: String)

/**
 * KP S5.6 T1 (contracts.md §2.2 "For S5.6", Amendment 130; architecture.md §10.2): what waits, as its `held` record says it — the key
 * the `seq` of that record; what waits ([id], in words [what]); who or which rule keeps it ([by]) and [until] what; its [source] of the
 * four; the [rule] and the [requirement] that keep it, [failed] in its file form; whose it is to end ([owner]) — null on a robot's
 * `held` written before S5.6; the `held` it stands [behind]; what the office kept, to be tried again ([cause]); since when.
 */
data class OpenHold(
    val key: Long, val id: String, val by: String, val until: String, val what: String?, val source: String?, val rule: String?, val requirement: String?,
    val failed: Datum?, val owner: String?, val behind: Long?, val cause: String?, val since: String,
    /** KP S5.6 T2: what was judged when the rule kept it back, as its `held` record writes it; null for any other source. */
    val trigger: Datum? = null,
) {
    /** KP S5.6 T3: a message a robot or a queue keeps — written so before S5.6, or of the source `kept` — not a rule's wait. */
    val robotsMessage: Boolean get() = isRobotsMessage(by, source)
}

/** Whether a `held` record [by] whom, of [source], is a message a robot or a queue keeps (contracts.md §2.2, §8). */
internal fun isRobotsMessage(by: String, source: String?): Boolean = by.startsWith(ROBOT_BY) && (source == null || source == KEPT)
private const val KEPT = "kept"

/**
 * KP S5.5 T2 (contracts.md §2.2 "For S5.5", Amendment 131): a budget for one subject as its last `budget` record says it — whose it
 * is, the ceiling in force, what is left, its light, the company's day it was written on — with the [tokens] booked to it in all,
 * and its [last] movements, newest last. Read from the records alone: no setting, no clock.
 */
data class BudgetStanding(
    val budget: String, val subject: String, val owner: String?, val ceiling: Long?, val left: Long?, val light: Boolean, val day: String,
    val tokens: Long = 0, val last: List<BudgetMovement> = emptyList(),
)

/** KP S5.5 T7: one movement of a budget — when, what was spent or moved (and with which budget), reset or booked, by which rule and cause. */
data class BudgetMovement(
    val at: String, val spent: Long, val moved: Long, val with: Pair<String, String>?, val reset: Boolean, val tokens: Long?, val rule: String?,
    val cause: String, val left: Long?,
)

/** KP S5.6 T1: what waited no more — as it stood, when it ended, by what, who solved it, or why it was closed. */
data class SolvedHold(val standing: OpenHold, val at: String, val by: String, val solved: String?, val reason: String?)

/**
 * An item that waits for Bora: the message it is about, the record that raised it, and Bora's answer once given — for a
 * ticket raised when a message was held, the message itself once it is let go and waits no more (contracts.md §2.2).
 */
data class Ticket(val item: String, val raisedBy: String, val at: String, val answeredBy: String? = null)

/** A seat's refusals on one UTC day, as its last refusal that day counted them. */
data class Refusals(val day: String, val count: Long)

/** A message written and not yet delivered or refused — what its records need to know of it. */
data class Pending(
    val kind: String, val from: String, val to: String, val stage: String?, val thread: String, val re: String?, val deadline: String?,
    val by: String = "", val args: Datum.Fields = Datum.Fields(emptyMap()), val signed: Boolean = false,
    /** KP S5.10 T5: the delegation the message names; null on any but the Deputy's act for the Admin. */
    val under: String? = null,
)

/**
 * A delivered message, as the engine reads it back: what `log.count`, `request.open`, a `{re: …}` requirement and a
 * kind's `max_fires` window count or compare. [at] is when it was delivered; [messageClass] the class it went under.
 */
data class Delivery(
    val id: String, val kind: String, val from: String, val to: String, val stage: String?, val thread: String, val re: String?,
    val by: String, val args: Datum.Fields, val messageClass: String, val at: String, val signed: Boolean = false,
    /** KP S5.10 T5, T8: the delegation the message named — the Deputy's act or counsel under it; the ledger reads it. */
    val under: String? = null,
)

/**
 * The state the mailroom works from — a fold of the log (architecture.md §3). It applies recorded outcomes and
 * never consults a rule; every time in it is taken from a line's `at`.
 */
data class State(
    /** The `seq` of the last line folded; a line at or below it has been folded already. */
    val seq: Long = 0,
    val at: String? = null,
    /** The hash of the rule set in force: the last `rules` record. */
    val rules: String? = null,
    /** machine → subject → state; the machines are `stage` and its five companions. */
    val machines: Map<String, Map<String, MachineState>> = emptyMap(),
    /** subject → counter → value: the last value a record carried. */
    val counters: Map<String, Map<String, Long>> = emptyMap(),
    /** Messages on the log whose delivery or refusal is not (yet) recorded, by id. */
    val pending: Map<String, Pending> = emptyMap(),
    /** Open waits by message id: delivered or held, a deadline, and no answer or final expiry yet. */
    val deadlines: Map<String, Wait> = emptyMap(),
    val held: Map<String, Hold> = emptyMap(),
    val tickets: Map<Long, Ticket> = emptyMap(),
    /** party → ids delivered to it and in no `read` record of it, in delivery order. */
    val unread: Map<String, List<String>> = emptyMap(),
    /**
     * thread → its hops: its delivered messages that a seat, a robot or Bora sent (contracts.md §2.1, Amendment 102). A
     * message the mailroom itself sends — an arrow's emit, what it says of a refusal or an expiry — is not counted.
     */
    val hops: Map<String, Int> = emptyMap(),
    /** seat → its refusals on the day of its last refusal. */
    val refusals: Map<String, Refusals> = emptyMap(),
    /** Every delivered message, by id, in delivery order. */
    val delivered: Map<String, Delivery> = emptyMap(),
    /** The ids of delivered messages a later `delivered` record `answers` (contracts.md §2.2, Amendment 8). */
    val answered: Set<String> = emptySet(),
    /** seat → when its last `seat.start` ended `ok`: where its `session` window begins (contracts.md §4.2). */
    val sessions: Map<String, String> = emptyMap(),
    /** The operations in flight, in the order they were requested (contracts.md §4.4). */
    val operations: List<InFlight> = emptyList(),
    /** stage → how its last `project.commit_push` ended (Amendment 73): the stage its cause, a delivered message, names. */
    val pushes: Map<String, Push> = emptyMap(),
    /** stage → how its last `office.conformance` ended (Amendment 118): the stage its cause, a delivered message, names. */
    val conformances: Map<String, Conformance> = emptyMap(),
    /**
     * role → mode → how many messages had been delivered when that robot's own seat was last woken in that mode: a
     * wake is an `op` `seat.wake` with its `role` and `mode`, counted when it is `ok` (`log.count … since: {wake: …}`).
     */
    val wakes: Map<String, Map<String, Int>> = emptyMap(),
    /**
     * The lines read of the judgement no `judged` line has closed yet (contracts.md §3, Amendment 23), in order: none is
     * applied until it is. The first stands for the judgement's first line — when a `voided` record opened it, the line
     * that record carries again.
     */
    val unjudged: List<Envelope> = emptyList(),
    /** The `seq` of the first line on disk of the judgement [unjudged] holds; null when none is open. */
    val opened: Long? = null,
    /**
     * The open jobs, by id, in the order they were asked (KP S5.3; contracts.md §2.2, Amendment 124): a `job` record `asked`
     * or `asked_again` with no `closed` after it — what `job.open` and `seat.job_done` read.
     */
    val jobs: Map<String, OpenJob> = emptyMap(),
    /** KP S5.6 T1: the holds that stand, by the `seq` of their `held` record, oldest first. */
    val holds: Map<Long, OpenHold> = emptyMap(),
    /** KP S5.6 T1: the holds that ended, in the order they ended — what `:holds` shows of the last day. */
    val solved: List<SolvedHold> = emptyList(),
    /** KP S5.5 T2: (budget, subject) → its last `budget` record, in the order each was first written. */
    val budgets: Map<Pair<String, String>, BudgetStanding> = emptyMap(),
    /** KP S5.5 T11 (D-460): (budget, subject) → the messages refused at its spent cap, each a `refused` record that names it. */
    val budgetRefusals: Map<Pair<String, String>, Long> = emptyMap(),
    /**
     * KP S5.8 T2 (D-449): scope → the commit of its last settings write — the `company`'s, the `project`'s — as the `ok` of the operation
     * `settings.write` names it: the commit the office reads that scope's settings at, never the working file.
     */
    val settings: Map<String, String> = emptyMap(),
) {
    /** KP S5.6 T1: what stands held on [id] — what waits — if anything does. */
    fun standingOn(id: String): OpenHold? = holds.values.firstOrNull { it.id == id }

    /** KP S5.6 T8: what waited no more within the day before the last line folded — what `:holds` shows of what was solved. */
    fun solvedWithinADay(): List<SolvedHold> {
        val last = at?.let(::utc) ?: return solved
        val since = last.minus(java.time.temporal.ChronoUnit.DAYS.duration)
        return solved.filter { !utc(it.at).isBefore(since) }
    }

    /** [seat]'s open jobs, oldest first. */
    fun openJobs(seat: String): List<OpenJob> = jobs.values.filter { it.seat == seat }

    fun stage(id: String): String? = machine("stage", id)?.state
    fun machine(machine: String, subject: String): MachineState? = machines[machine]?.get(subject)
    fun presence(subject: String): String? = machine("presence", subject)?.state
    fun counter(subject: String, name: String): Long = counters[subject]?.get(name) ?: 0L
    fun unread(seat: String): List<String> = unread[seat].orEmpty()
    fun openTickets(): Map<Long, Ticket> = tickets.filterValues { it.answeredBy == null }
    fun hops(thread: String): Int = hops[thread] ?: 0
    /** The seat's refusals on [day] (UTC, `yyyy-mm-dd`); the state keeps only the day of its last refusal. */
    fun refusalsOn(seat: String, day: String): Long = refusals[seat]?.takeIf { it.day == day }?.count ?: 0L
}

/**
 * Folds [lines], in `seq` order, onto [from]. A line whose `seq` is not above the state's has been folded already
 * and is skipped, so folding the same lines twice changes nothing.
 *
 * A judgement is applied when its `judged` line is read (contracts.md §2.2, §3): until then its lines wait in
 * [State.unjudged]. A `voided` record keeps the judgement's first line, which it carries again in the judgement it
 * opens, and lets the others go — they count for nothing; a judgement whose first line is not among them leaves
 * nothing. A hand log has neither record: each of its lines is a judgement of its own, applied as it is read.
 */
fun fold(lines: Iterable<Envelope>, from: State = State()): State = lines.fold(from) { state, line ->
    val seq = line.seq.longValueExact()
    if (seq <= state.seq) state else state.read(line, seq).copy(seq = seq, at = line.at.value)
}

/**
 * The state with the open judgement's lines applied as they were written — what the writer of that judgement reads
 * while it writes it, and what a re-judging reads before each line (`kp check`). A whole log needs none of it.
 */
fun State.settled(): State = unjudged.fold(copy(unjudged = emptyList(), opened = null)) { state, line -> Folding(state).apply(line).state }

private fun State.read(line: Envelope, seq: Long): State = when {
    line is Judged -> settled()
    line is Voided -> copy(unjudged = listOfNotNull(unjudged.firstOrNull()?.takeIf { opened == line.first }), opened = seq)
    line is Message && line.by.startsWith(HAND) -> Folding(this).apply(line).state
    else -> copy(unjudged = unjudged + line, opened = opened ?: seq)
}

/**
 * One line's changes to the state. What ends a wait, from the records alone (contracts.md §2.2): the `delivered`
 * record that `answers` it — which also answers its ticket; an `ok` or `failed` operation the message caused, for a
 * request to the daemon; an expiry without a new deadline. A wait's deadline is the last one a line about it carries.
 * A ticket is also answered by any signed delivery whose `re` names its item (Amendment 13).
 */
private class Folding(state: State) {
    private var s = state

    fun apply(line: Envelope): Folding = apply {
        val at = line.at.value
        when (line) {
            is Message -> {
                val args = Datum.of(line.plainArgs) as Datum.Fields
                s = s.copy(pending = s.pending + (line.id.value to Pending(line.kind, line.from.value, line.to.value, line.stage?.value, line.thread.value, line.re?.value, line.deadline?.value, line.by, args, line.signed, line.under)))
            }
            is Transition -> {
                val before = s.machine(line.machine, line.subject)
                val previous = if (line.from != line.to) line.from else before?.previous
                val moved = MachineState(line.to, previous, at, line.cause, line.rule, entered = if (line.from != line.to || before == null) at else before.entered)
                s = s.copy(machines = s.machines + (line.machine to (s.machines[line.machine].orEmpty() + (line.subject to moved))))
                count(line.subject, line.counted)
            }
            is Delivered -> {
                val message = s.pending[line.id]
                message?.stage?.let { count(it, line.counted) }
                raise(line.ticket, line.id, line.event, at)
                if (message != null) {
                    val delivery = Delivery(line.id, message.kind, message.from, message.to, message.stage, message.thread, message.re, message.by, message.args, line.deliveryClass, at, message.signed, message.under)
                    s = s.copy(delivered = s.delivered + (line.id to delivery))
                    wait(line.id, message, if (line.carriesDeadline) Carried(line.deadline?.value) else null)
                    if (countsAsHop(message.from)) s = s.copy(hops = s.hops + (message.thread to s.hops(message.thread).inc()))
                    // A report of the seat that carries a deadline moves its oldest open job's (S5.3 T8, Amendment 124).
                    line.deadline?.value?.takeIf { line.carriesDeadline }?.let { deadline ->
                        s.openJobs(message.from).firstOrNull()?.let { open -> s = s.copy(jobs = s.jobs + (open.id to open.copy(deadline = deadline))) }
                    }
                }
                line.answers?.let { answered ->
                    s = s.copy(answered = s.answered + answered, deadlines = s.deadlines - answered)
                    answer(answered, line.id)
                }
                // Bora answers an item by any signed delivery whose `re` names it (Amendment 13): an item that does not wait too.
                message?.takeIf { it.signed }?.re?.let { answer(it, line.id) }
                // The ticket raised when a message was held closes when it is let go (contracts.md §2.2, Amendments 21, 23): it no
                // longer waits — unless its delivery waits for Bora in its own right: a class-B item that is not his own message.
                if (line.id in s.held && !(line.deliveryClass == CLASS_B && message?.from != BORA)) answer(line.id, line.id)
                letGo(line.id, at)
                s = s.copy(
                    pending = s.pending - line.id,
                    held = s.held - line.id,
                    unread = s.unread + line.to.associateWith { party -> s.unread(party) + line.id },
                )
            }
            is Refused -> {
                // KP S5.5 T11 (D-460): a refusal at a spent cap is counted on that budget's line.
                (line.plain()[BUDGET_NAMED] as? Map<*, *>)?.let { named ->
                    val key = (named[BUDGET_NAMED] as? String ?: return@let) to (named[SUBJECT_NAMED] as? String ?: return@let)
                    s = s.copy(budgetRefusals = s.budgetRefusals + (key to (s.budgetRefusals[key] ?: 0L).inc()))
                }
                // `refusals.today` is a seat's (contracts.md §4.4): a refusal of Bora's message, or of a robot's, is counted for no one.
                s.pending[line.id]?.takeIf { it.by.startsWith(SEAT_BY) }?.let { message ->
                    val day = utc(at).toLocalDate().toString()
                    val earlier = s.refusals[message.from]?.takeIf { it.day == day }?.count ?: 0L
                    s = s.copy(refusals = s.refusals + (message.from to Refusals(day, line.refusalsToday?.longValueExact() ?: earlier.inc())))
                }
                // A held message refused when it is let go waits no more, and the ticket raised when it was held closes (contracts.md §2.2, Amendment 21).
                if (line.id in s.held) answer(line.id, line.id)
                letGo(line.id, at)
                s = s.copy(pending = s.pending - line.id, held = s.held - line.id, deadlines = s.deadlines - line.id)
            }
            is Held -> {
                // KP S5.6 T1: every `held` stands in `holds`, a robot's too — one record. A robot keeping again what another let go replaces it.
                val robots = isRobotsMessage(line.by, line.source)
                s.standingOn(line.id)?.takeIf { robots && it.robotsMessage }?.let { s = s.copy(holds = s.holds - it.key) }
                val standing = OpenHold(line.seq.longValueExact(), line.id, line.by, line.until, line.what, line.source, line.rule, line.requirement,
                    line.plain()[FAILED_FORM]?.let(Datum::of), line.owner, line.behind, line.cause, at, line.plain()[TRIGGER]?.let(Datum::of))
                s = s.copy(holds = s.holds + (standing.key to standing))
                if (!robots) return@apply
                s = s.copy(held = s.held + (line.id to Hold(line.by, line.until, at)))
                raise(line.ticket, line.id, line.event, at)
                s.pending[line.id]?.let { wait(line.id, it, if (line.carriesDeadline) Carried(line.deadline?.value) else null) }
            }
            is Expired -> {
                raise(line.ticket, line.id, line.event, at)
                // A job's promised time passed (S5.3 T8): the job stays open, its deadline the record's — null, it is over.
                s.jobs[line.id]?.let { open -> s = s.copy(jobs = s.jobs + (line.id to open.copy(deadline = line.deadline?.value, late = true))) }
                val next = line.deadline?.value
                val open = s.deadlines[line.id]
                if (next == null) letGo(line.id, at)
                s = when {
                    next == null -> s.copy(deadlines = s.deadlines - line.id, held = s.held - line.id, pending = if (line.id in s.held) s.pending - line.id else s.pending)
                    open != null -> s.copy(deadlines = s.deadlines + (line.id to open.copy(deadline = next, expiries = open.expiries.inc())))
                    else -> s
                }
            }
            is Op -> {
                // A result ends its request: by operation and cause — and a wake's by its seat too, which its result names
                // as its request does, so that two wakes of one message end apart (contracts.md §4.4, Amendment 28). A result
                // that names no seat ends a request that names none — a robot's own seat woken in a mode — before one that
                // does: operations run outside the mailroom's lock, and their results come in any order (§7, Amendment 36).
                val seat = (line.plain()[WITH] as? Map<*, *>)?.get(SEAT)
                val ended = if (line.phase == REQUESTED) null else s.operations.filter { it.op == line.op && it.cause == line.cause }.let { mine ->
                    if (seat != null) mine.firstOrNull { (it.with.fields[SEAT] as? Datum.Text)?.value == seat }
                    else mine.firstOrNull { SEAT !in it.with.fields } ?: mine.firstOrNull()
                }
                if (line.op == SEAT_WAKE && line.phase == OK) ended?.let(::woken)
                // A wake is no operation its message asked for (contracts.md §2.2, §4.4, Amendment 22): its result ends no wait.
                s = if (line.phase == REQUESTED) s.copy(operations = s.operations + InFlight(line.op, line.cause, Datum.of(line.plain()[WITH] ?: emptyMap<String, Any?>()) as Datum.Fields, at))
                else s.copy(deadlines = if (line.op == SEAT_WAKE) s.deadlines else s.deadlines - line.cause, operations = s.operations.minusFirst { it === ended })
                if (line.op == SEAT_START && line.phase == OK) seatUp(line)?.let { seat -> s = s.copy(sessions = s.sessions + (seat to at)) }
                if (line.op == COMMIT_PUSH && line.phase != REQUESTED) s.delivered[line.cause]?.stage?.let { stage ->
                    val settled = ((line.plain()[RESULT] as? Map<*, *>)?.get(SETTLED) as? String).orEmpty().isNotEmpty()
                    val conflict = line.phase == FAILED && line.reason.orEmpty().startsWith(CONFLICT)
                    s = s.copy(pushes = s.pushes + (stage to Push(conflict, line.phase == OK && settled)))
                }
                // KP S5.8 T2: a settings write names the commit its scope is read at from then on.
                if (line.op == SETTINGS_WRITE && line.phase == OK) settingsWritten(line.plain()[RESULT])?.let { (scope, commit) -> s = s.copy(settings = s.settings + (scope to commit)) }
                if (line.op == CONFORMANCE && line.phase != REQUESTED) s.delivered[line.cause]?.stage?.let { stage ->
                    val probesFailed = (line.plain()[RESULT] as? Map<*, *>)?.get(PROBES) == PROBES_FAILED
                    s = s.copy(conformances = s.conformances + (stage to Conformance(line.phase == OK, line.phase == OK && probesFailed)))
                }
            }
            is Read -> {
                val seen = line.ids.toSet()
                val left = s.unread(line.seat).filterNot { it in seen }
                s = s.copy(unread = if (left.isEmpty()) s.unread - line.seat else s.unread + (line.seat to left))
            }
            is Rules -> s = s.copy(rules = line.hash)
            is Job -> job(line, at)
            is BudgetRecord -> budget(line, at)
            // KP S5.6 T7: what waits no more; a robot's message stays held until its delivery or its refusal, which answer its ticket.
            is Released -> s.holds[line.held]?.let { standing -> solve(standing, at, line.by, line.solved, line.reason) }
            else -> Unit
        }
    }

    /**
     * A delivered or held message with a deadline waits. The deadline in force is the last one a line carries:
     * [carried] — the record's own, a time or null (held: suspended) — else the wait's, else the message's.
     */
    private fun wait(id: String, message: Pending, carried: Carried?) {
        val open = s.deadlines[id]
        val deadline = if (carried != null) carried.deadline else if (open != null) open.deadline else message.deadline
        if (open == null && deadline == null && message.deadline == null) return
        s = s.copy(deadlines = s.deadlines + (id to (open?.copy(deadline = deadline) ?: Wait(message.kind, message.stage, message.from, message.to, deadline, 0))))
    }

    /**
     * A `job` record (S5.3): `asked` opens the job, `asked_again` counts once more and gives it the record's deadline — and opens
     * one whose `asked` is not on this log — and `closed` ends it.
     */
    private fun job(line: Job, at: String) {
        val open = s.jobs[line.job]
        // S5.4 T10 (D-483): the ticket an expiry of the job raised is answered when the job closes, by what closed it.
        if (line.phase == CLOSED) answer(line.job, line.cause)
        s = when (line.phase) {
            CLOSED -> s.copy(jobs = s.jobs - line.job)
            ASKED_AGAIN -> s.copy(jobs = s.jobs + (line.job to (open?.copy(askedAgain = open.askedAgain.inc(), deadline = line.deadline?.value, notes = line.notes ?: open.notes, late = false)
                ?: OpenJob(line.job, line.seat, line.cause, at, line.deadline?.value, line.notes, askedAgain = 0.inc()))))
            else -> s.copy(jobs = s.jobs + (line.job to OpenJob(line.job, line.seat, line.cause, at, line.deadline?.value, line.notes)))
        }
    }

    /**
     * KP S5.6 T1: a message a robot held is let go — delivered, refused, or its wait over: what the robot's `held` record kept ends here
     * unless a `released` record ended it first. A log written before S5.6 has no `released`: its holds end so.
     */
    private fun letGo(id: String, at: String) {
        val standing = s.holds.values.firstOrNull { it.id == id && it.robotsMessage } ?: return
        solve(standing, at, id, null, null)
    }

    private fun solve(standing: OpenHold, at: String, by: String, solved: String?, reason: String?) {
        s = s.copy(holds = s.holds - standing.key, solved = s.solved + SolvedHold(standing, at, by, solved, reason))
    }

    /** KP S5.5 T2: a `budget` record — what it says stands for its budget and subject; its tokens add up, its movement is kept. */
    private fun budget(line: BudgetRecord, at: String) {
        val key = line.budget to line.subject
        val before = s.budgets[key]
        val movement = BudgetMovement(at, line.spent, line.moved, line.with, line.reset, line.tokens, line.rule, line.cause, line.left)
        val standing = BudgetStanding(line.budget, line.subject, line.owner ?: before?.owner, line.ceiling, line.left, line.light, line.day,
            (before?.tokens ?: 0L) + (line.tokens ?: 0L), ((before?.last).orEmpty() + movement).takeLast(MOVEMENTS_KEPT))
        s = s.copy(budgets = s.budgets + (key to standing))
    }

    /** A robot's own seat woken in a mode: from here on, `log.count … since: {wake: <mode>}` counts. */
    private fun woken(wake: InFlight) {
        val role = (wake.with.fields[ROLE] as? Datum.Text)?.value ?: return
        val mode = (wake.with.fields[MODE] as? Datum.Text)?.value ?: return
        s = s.copy(wakes = s.wakes + (role to (s.wakes[role].orEmpty() + (mode to s.delivered.size))))
    }

    private fun raise(ticket: java.math.BigInteger?, item: String, event: String, at: String) {
        val number = ticket?.longValueExact() ?: return
        if (number !in s.tickets) s = s.copy(tickets = s.tickets + (number to Ticket(item, event, at)))
    }

    /** A ticket is answered once: by the first `delivered` record that `answers` its item, or that is Bora's signed reply to it. */
    private fun answer(item: String, by: String) {
        s = s.copy(tickets = s.tickets.mapValues { (_, ticket) -> if (ticket.item == item && ticket.answeredBy == null) ticket.copy(answeredBy = by) else ticket })
    }

    private fun count(subject: String, counted: Map<String, java.math.BigInteger>?) {
        if (counted.isNullOrEmpty()) return
        val values = counted.mapValues { it.value.longValueExact() }
        s = s.copy(counters = s.counters + (subject to (s.counters[subject].orEmpty() + values)))
    }

    val state: State get() = s
}

private const val HAND = "hand:"
/** KP S5.5 T11: the field of a `refused` record that names the budget of a spent cap, and its subject. */
private const val BUDGET_NAMED = "budget"
private const val SUBJECT_NAMED = "subject"
/** KP S5.5 T7: how many of a budget's last movements the state keeps — what the command that prints one budget shows. */
private const val MOVEMENTS_KEPT = 10
private const val CLOSED = "closed"
private const val ASKED_AGAIN = "asked_again"
/** The `by` of a seat's own message (contracts.md §2.1). */
private const val SEAT_BY = "seat:"
private const val CLASS_B = "B"
private const val SEAT_START = "seat.start"
private const val SEAT_WAKE = "seat.wake"
private const val ROLE = "role"
private const val MODE = "mode"
private const val REQUESTED = "requested"
private const val OK = "ok"
private const val FAILED = "failed"
private const val COMMIT_PUSH = "project.commit_push"
/** KP S5.8 T2, T7: the operation that writes a settings file and commits it, and the fields of its `ok`: the scope and the commit. */
const val SETTINGS_WRITE = "settings.write"
private const val SCOPE = "scope"
private const val COMMIT = "commit"

/** KP S5.8 T2: the scope and the commit an `ok` of `settings.write` names in its `result`; null when it names no such pair. */
private fun settingsWritten(result: Any?): Pair<String, String>? {
    val fields = result as? Map<*, *> ?: return null
    val scope = fields[SCOPE] as? String ?: return null
    val commit = fields[COMMIT] as? String ?: return null
    return scope to commit
}

/**
 * KP S5.8 T2: the commit of each scope's last settings write on [lines] — what the office reads the settings at when it starts,
 * before its fold: the same pairs the fold keeps in [State.settings].
 */
fun settingsWritten(lines: Iterable<Envelope>): Map<String, String> = lines.filterIsInstance<Op>()
    .filter { it.op == SETTINGS_WRITE && it.phase == OK }.mapNotNull { settingsWritten(it.plain()[RESULT]) }.toMap()
/** What a push's records say (contracts.md §7, Amendment 73): `failed` with `conflict: <files>`; `ok` naming what it settled. */
private const val CONFLICT = "conflict:"
private const val SETTLED = "settled"
private const val RESULT = "result"
/** What a conformance's `ok` record says of its probes (Amendment 118): `probes` is `passed` or `failed`. */
private const val CONFORMANCE = "office.conformance"
private const val PROBES = "probes"
private const val PROBES_FAILED = "failed"
private const val SEAT = "seat"
private const val WITH = "with"
private const val FAILED_FORM = "failed"
private const val TRIGGER = "trigger"

/** A deadline a line carries: a time, or null — which, on a `held` record, suspends the wait. */
private class Carried(val deadline: String?)

private fun <T> List<T>.minusFirst(match: (T) -> Boolean): List<T> = indexOfFirst(match).let { if (it < 0) this else take(it) + drop(it.inc()) }

/** The seat a `seat.start` brought up: its result's `seat` (`ok(seat)`, contracts.md §4.4), else the `seat` it was asked `with`. */
private fun seatUp(line: Op): String? {
    val plain = line.plain()
    fun seat(field: String) = ((plain[field] as? Map<*, *>)?.get(SEAT) as? String)
    return seat("result") ?: seat("with")
}

/** The sender of the messages the mailroom itself sends: an arrow's emit, what it says of a refusal or an expiry (contracts.md §2.1). */
internal const val THE_MAILROOM = "mailroom"

/**
 * Whether a message from [from] is a hop of its thread (contracts.md §2.1, Amendment 102): a seat's, a robot's or Bora's is;
 * one the mailroom itself sends is not counted against `caps.hops_per_thread`, nor refused by it.
 */
internal fun countsAsHop(from: String): Boolean = from != THE_MAILROOM
