package kp.engine

import kp.model.utc
import kp.rules.ArgSpec
import kp.rules.ArgType
import kp.rules.Destination
import kp.rules.managerOf
import kp.rules.PARTIES
import kp.rules.Effect
import kp.rules.Event
import kp.rules.FactCall
import kp.rules.Kind
import kp.rules.Literal
import kp.rules.MessageClass
import kp.rules.Requirement
import kp.rules.Robot
import kp.rules.RuleSet
import kp.rules.Transition
import kp.rules.Value
import kp.rules.Window
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * The mailroom's guard (architecture.md §1): the rule set applied to a trigger. Pure — it reads no file, no clock
 * and no world; "now" is a fact like any other. The class a kind goes under where its cases say none is read through the
 * gauge `approves`, at the position the rule set's settings put in force (KP S5.8 T4, T6; contracts.md §4.3).
 */
class Engine(private val rules: RuleSet) {
    /**
     * The facts [judge] will read that the table must supply (contracts.md §4.4): every fact its requirements, class
     * cases and effects may read, but those of source L, which the engine answers from the state — and `now`.
     */
    fun needs(state: State, trigger: Trigger): List<Need> {
        val context = Context.of(trigger, state) ?: return emptyList()
        return Needs(rules, state, context).collect()
    }

    /** What is to happen: deliver or refuse, which transitions fire, which counters move, which effects are requested, under which class. */
    fun judge(state: State, trigger: Trigger, facts: Facts): Decision {
        val context = Context.of(trigger, state) ?: return Decision.create(Outcome.NOTHING)
        return Judgement(rules, state, context, facts).run()
    }

    /**
     * What holds for every kind (contracts.md §4.1), for an arriving message a robot keeps instead of its addressee: the
     * refusal when the sender's role, the `args`, a cap, the thread, the body, the addressee or a ticket answered once
     * breaks it — null when it may be kept. The kind's own requirements are judged when it is let go.
     */
    fun admit(state: State, trigger: Trigger.Arrival, facts: Facts): Decision? {
        val context = Context.of(trigger, state) ?: return null
        return Judgement(rules, state, context, facts).admission()
    }

    /**
     * Whether [stage] has ended (contracts.md §2.2, Amendment 57): it is in a state no transition leaves — a terminal state
     * of the stage machine, today `exited` and `closed`. No stage — a message about none — never ends.
     */
    fun ended(state: State, stage: String?): Boolean = stage?.let(state::stage)?.let { rules.lifecycle.stage.states[it]?.terminal } == true

    /**
     * The open waits (contracts.md §2.2): the state's, but those about a stage that has ended — such a stage has none, and
     * nothing of it expires, whether the wait was opened before its end or after (Amendment 57).
     */
    fun waits(state: State): Map<String, Wait> = state.deadlines.filterValues { !ended(state, it.stage) }

    /**
     * The tickets open in Bora's inbox (contracts.md §2.2): the state's open ones, but those about a stage that has ended —
     * they end with its waits and leave the inbox (Amendment 61).
     */
    fun tickets(state: State): Map<Long, Ticket> = state.openTickets().filterValues { ticket ->
        !ended(state, state.delivered[ticket.item]?.stage ?: state.pending[ticket.item]?.stage)
    }

    /**
     * Whether [seat] gets a message of [kind] addressed to [to] only as a quiet copy (contracts.md §2.2, Amendment 61): it
     * is not the addressee — [to] itself, or a seat of that role — and every role of the kind's `cc` it holds is one the
     * kind names `quiet`. Such a copy wakes no seat: it is the seat's unread mail, read at its next wake.
     */
    fun quietCopy(kind: String, to: String, seat: String): Boolean {
        val declared = rules.kinds[kind] ?: return false
        if (declared.quiet.isEmpty() || roleOwns(to, seat)) return false
        val copied = declared.cc.filter { roleOwns(it, seat) }
        return copied.isNotEmpty() && copied.all { it in declared.quiet }
    }

    /**
     * Whether the delivery of [kind] records its stage's list as it stands (contracts.md §2.2, Amendment 62): its `replies`
     * name a kind that a rule asks `list.sections_changed` of — the kind's own requirements, or those of a transition on
     * it. Read from the rules, never written in the daemon (contracts.md §2.2, Amendment 62).
     */
    fun recordsTheList(kind: String): Boolean = rules.kinds[kind]?.replies.orEmpty().any { reply ->
        val kinds = rules.kinds[reply]?.require.orEmpty()
        val transitions = rules.lifecycle.machines.values.flatMap { it.transitions }.filter { it.kind == reply }.flatMap { it.require }
        (kinds + transitions).any { reads(it, SECTIONS_CHANGED) }
    }

    /**
     * KP S5.10 T3, T8: whether the delegation [under] of this rule set admits the item [item] — a message delivered or held — by its
     * pattern alone, as the guard reads it at an act: what the dry run of a delegation says of the items open now. [facts] supplies
     * `now`, the company's zone and the repository of the item's stage.
     */
    fun admits(state: State, under: String, item: String, facts: Facts): Boolean {
        val asking = View("", "", "", "", "", null, item, item, Datum.Fields(emptyMap()), null, false, under)
        return Delegating(Evaluation(rules, state, Context(Event.MESSAGE, null, asking, null), facts)).answer(FactRef(ADMITS, emptyMap())) == Datum.Bool(true)
    }

    /** KP S5.10 T3: each delegation of the rule set as it stands on [state] — [facts] gives `now` and the company's zone. */
    fun standings(state: State, facts: Facts): List<Standing> = standings(rules, state, facts)

    /** KP S5.10 T8: the Deputy's ledger — every act and every counsel, oldest first, and what the Admin did after each. */
    fun ledger(state: State): List<LedgerEntry> = ledger(rules, state)

    /** KP S5.10 T3: the facts [admits] reads of the table for [item]: `now`, the company's zone, the repository of its stage. */
    fun admitsNeeds(state: State, item: String): List<Need> = listOfNotNull(Need(NOW, emptyMap()), Need(CLOCK_ZONE, emptyMap()),
        (state.delivered[item] ?: state.heldView(item))?.stage?.let { Need(STAGE_REPOSITORY, mapOf(STAGE_PARAM to Need.Param.Known(Datum.Text(it)))) })

    /** The facts [react] will read that the table must supply: as [needs], for the robots' files. */
    fun hears(state: State, trigger: Trigger): List<Need> = RobotNeeds(rules, state, trigger).collect()

    /**
     * The robots' half (contracts.md §8, architecture.md §1): what each active robot's rules do with [trigger] — a
     * fact, a delivery, an arrival, an expiry, presence, an operation's result — and, for an arrival, whether a robot
     * holds it; for a [Trigger.Release], what is released. For an arrival a queue takes once it has handed over a job,
     * [queued] is the table about that job's stage, as the queue reads it when it lets one go: whether the queue lets it go at once (S4.18 B1).
     */
    fun react(state: State, trigger: Trigger, facts: Facts, queued: Facts? = null): Reaction = Reacting(rules, state, trigger, facts, queued).run()

    /**
     * KP S5.6 T7 (architecture.md §10.2): whether what the effect of [rule] declared waits, about [subject], waits no more — its
     * `until` holds now, read with `{trigger: seat}` as the subject. Null when the rule declares none.
     */
    fun ended(state: State, rule: String, subject: Datum, facts: Facts): Boolean? {
        val until = declared(rule) ?: return null
        return Evaluation(rules, state, declaring(subject), facts).holds(until)
    }

    /** KP S5.6 T7: the facts [ended] reads. */
    fun endNeeds(state: State, rule: String, subject: Datum): List<Need> {
        val until = declared(rule) ?: return emptyList()
        return (listOf(Need(NOW, emptyMap())) + Needs(rules, state, declaring(subject)).apply { requirement(until) }.needs).distinct()
    }

    private fun declared(rule: String): Requirement? = rules.lifecycle.machines.values.flatMap { it.transitions }.firstOrNull { it.id == rule }
        ?.effects?.filterIsInstance<Effect.Hold>()?.firstOrNull()?.until

    /**
     * KP S5.5 T3, T9: what [asks] spend — a robot's rule that acts, a turn booked at its end — read against [state] on the company's
     * local day of [now] in [zone]: one `budget` record each, in order. A budget the rules do not name spends nothing.
     */
    fun spent(state: State, asks: List<BudgetAsk>, now: String, zone: String?, turnOf: String? = null): List<Spent> {
        val budgeting = Budgeting(rules, state, localDay(now, zoneOf(zone?.let(Datum::Text))))
        asks.forEach { ask -> budgeting.spend(ask.budget, ask.subject, ask.units, ask.rule, ask.tokens) }
        // KP S5.9 T5: a turn of the stage [turnOf] is booked to its phase too, where the phase was handed over.
        turnOf?.let { stage -> asks.forEach { ask -> budgeting.phaseTurn(stage, ask.tokens, ask.rule) } }
        return budgeting.entries.toList()
    }

    /** KP S5.5 T6, T10: what is left of [budget] for [subject] as [state] holds it on [day]; null when unknown or only counted. */
    fun left(state: State, budget: String, subject: String, day: String): Long? = Budgeting(rules, state, day).left(budget, subject)

    /**
     * KP S5.8 T11: what is left of [budget] for [subject] on the company's [day], as the gauge that sets its limit says it — where the
     * cap decides, the table's value less what was spent; null for a budget the rules do not name, or one only counted.
     */
    fun limitLeft(state: State, budget: String, subject: String, day: String): Long? = Budgeting(rules, state, day).limitLeft(budget, subject)

    /**
     * KP S5.8 T5, T11: the limit of [gauge] for [subject] — a stage, a seat, the office — on the company's [day]: where the cap decides,
     * the table's value in the position in force; where the budget does, its ceiling. Null for a gauge of classes or none.
     */
    fun limit(state: State, gauge: String, subject: String, day: String): Long? {
        val table = rules.engagement.gauges[gauge] ?: return null
        val budget = (table.sets as? kp.rules.GaugeSets.Limit)?.budget?.let(rules.engagement.budgets::get) ?: return null
        val phase = subject.takeIf { budget.per == kp.rules.BudgetScope.STAGE }?.let(::phaseOf)
        val limit = limitAt(table, positionOf(rules, gauge, phase, handedOverOf(state, phase))) ?: return null
        if (limit.decides == kp.rules.Decides.CAP) return limit.value.toLong()
        return Budgeting(rules, state, day).ceiling(budget.name, subject) ?: limit.value.toLong()
    }

    /** KP S5.5 T10: [budget] for [subject] as [state] holds it on the company's [day]; null for a budget the rules do not name. */
    fun budget(state: State, budget: String, subject: String, day: String): BudgetNow? = Budgeting(rules, state, day).now(budget, subject)

    /** KP S5.5 T8: the company's local day of [at] in [zone] — an IANA name; UTC when null or no zone. */
    fun day(at: String, zone: String?): String = localDay(at, zoneOf(zone?.let(Datum::Text)))

    /**
     * KP S5.5 T9 (D-417): where the turn of [seat] that [kind] woke is booked — the budget `turns` names for the kind (null [kind]: a
     * robot's wake of its own seat), when it holds the seat; else the default, the stage's — and the subject it is kept for. Null
     * where none is named, or the default is a stage's and the turn is about none.
     */
    fun booked(kind: String?, seat: String, stage: String?): Pair<String, String>? {
        val turns = rules.engagement.turns ?: return null
        val budgets = rules.engagement.budgets
        val named = (if (kind == null) turns.wake else turns.kinds[kind])?.let(budgets::get)
            ?.takeIf { budget -> budget.per != kp.rules.BudgetScope.SEAT || budget.roles.any { roleOwns(it, seat) } }
        val budget = named ?: budgets[turns.default] ?: return null
        return subjectOf(budget, stage, seat)?.let { budget.name to it }
    }

    /** KP S5.5 T1: whose [budget] for [subject] is. */
    fun owner(budget: String, subject: String): String? = rules.engagement.budgets[budget]?.let { ownerOf(rules, it, subject) }

    /** KP S5.5 T1: the subject [budget] is kept for in a message about [stage] from [seat]. */
    fun subject(budget: String, stage: String?, seat: String?): String? = rules.engagement.budgets[budget]?.let { subjectOf(it, stage, seat) }

    /** What `{trigger: …}` reads when a declared wait is read again: its subject, as `seat` (a late job's) and as `subject` (an ask's thread). */
    private fun declaring(subject: Datum) = Context(Event.FACT, null, null, null, trigger = Datum.Fields(mapOf(SEAT_FIELD to subject, SUBJECT_FIELD to subject)))

    /** KP S5.6 T7: the facts [kept] reads — the `wait:` of the robot's rule [rule] heard on [trigger], and what its sends carry. */
    fun keptNeeds(state: State, trigger: Trigger, rule: String): List<Need> = RobotNeeds(rules, state, trigger).kept(rule)

    /**
     * KP S5.6 T7 (architecture.md §10.2): the robot's rule [rule], kept back by its `wait:` when it heard [trigger] — its `if` held
     * then — tried once more: its `wait:` alone is read now, and when it holds the rule does what it would have done; null while it
     * fails. A rule on a fact hears its trigger once: it is not heard again.
     */
    fun kept(state: State, trigger: Trigger, rule: String, facts: Facts): Reaction? = Reacting(rules, state, trigger, facts).kept(rule)

    /**
     * For an arrival a robot's queue would take, once it has handed over a job: the [Trigger.Release] about that job, whose
     * needs ([hears]) the caller collects about the job's stage and hands to [react] (S4.18 B1; Amendment 87). Null otherwise.
     */
    fun queued(state: State, trigger: Trigger): Trigger.Release? = queued(rules, state, trigger)

    /** The robots that keep messages now, each as the [Trigger.Release] that asks what of it is released. */
    fun holders(state: State): List<Trigger.Release> = holders(rules, state)

    /** The facts [turnEnds] will read for [seat] that the table must supply (contracts.md §4.4): none of source L. */
    fun turnNeeds(state: State, seat: String): List<Need> = TurnGating(rules, state, seat).needs()

    /**
     * The gate at a turn's end (contracts.md §4.3, §11): given the state, the seat whose turn is about to end and the
     * blocks so far, end the turn, or block it with the gate's rule in its prose. The cap is the rules'.
     */
    fun turnEnds(state: State, seat: String, blocks: Int, facts: Facts): Gate = TurnGating(rules, state, seat).judge(blocks, facts)

    /**
     * What [seat] may send about [stage] at [now] (contracts.md §5, `whoami`): every kind its role owns, in the rules'
     * order — to whom, what answers it, its deadline, its window and how many firings are left in it, read from the
     * rules and [state]. It decides nothing: a send is judged when it arrives.
     */
    fun allowed(state: State, seat: String, stage: String?, now: String, zone: String? = null): List<Allowance> =
        rules.kinds.values.filter { kind -> kind.from.any { roleOwns(it, seat) } }.map { kind ->
            // S5.4 T12: what is left of `max_fires` counts the messages not in reply to a kind capped apart.
            val others: ((Delivery) -> Boolean)? = kind.maxFiresInReplyTo.takeIf { it.isNotEmpty() }?.let { apart -> { it.re?.let(state.delivered::get)?.kind !in apart } }
            // KP S5.8 T5: a cap read through its gauge, in the position in force for the stage — on the company's day of [now].
            val gauged = kind.maxFiresGauge?.let { Evaluation(rules, state, Context(Event.FACT, null, null, null, about = stage, trigger = Datum.Fields(mapOf(SEAT_FIELD to Datum.Text(seat)))), Facts(mapOf(FactRef(NOW) to Datum.Text(now)) + listOfNotNull(zone?.let { FactRef(CLOCK_ZONE) to Datum.Text(it) }))) }
            val left = maximum(rules, kind) { gauged?.gauge(it)?.toBigDecimal() }?.let { (it.toLong() - fires(state, kind, seat, stage, null, kind.maxFiresByRobots?.let { false }, others, { zoneOf(zone?.let(Datum::Text)) }) { now }).coerceAtLeast(0) }
            Allowance(kind.name, describe(kind.to), kind.replies, kind.deadline?.let(::written), kind.window.key, left)
        }
}

/** Whether [requirement] — or one it holds, `any` or `not` — reads the fact [fact]. */
private fun reads(requirement: Requirement, fact: String): Boolean = when (requirement) {
    is Requirement.Fact -> requirement.fact.name == fact
    is Requirement.Any -> requirement.items.any { reads(it, fact) }
    is Requirement.Not -> reads(requirement.item, fact)
    else -> false
}

/** The fact a rule reads of a list against what it was at a delivery (contracts.md §2.2, §4.4, Amendment 62). */
private const val SECTIONS_CHANGED = "list.sections_changed"

/**
 * One kind a seat may send (contracts.md §5, `whoami`'s `allowed`): its addressee as the rules write it, the kinds that
 * answer it, its deadline as the rules write a duration, its window, and how many firings are left in it — null when
 * nothing counts it.
 */
data class Allowance(val kind: String, val to: String, val replies: List<String>, val deadline: String?, val window: String, val left: Long?)

/** What the gate at a turn's end says (contracts.md §4.3, §11). */
sealed interface Gate {
    /**
     * The turn may end. [capped]: a requirement failed, but the blocks so far had reached the cap — the turn ends, and
     * that is what the fact the cap writes records.
     */
    data class End(val capped: Boolean) : Gate

    /** The turn may not end yet; [reason] is the gate's `rule`, in the rules' own prose. */
    data class Block(val reason: String) : Gate
}

/**
 * The gate of `engagement.yaml` at a turn's end, applied to one seat (contracts.md §4.3): its requirements are read with
 * `{trigger: seat}` as the seat whose turn is ending; a failed requirement blocks while the blocks so far are under the
 * cap, and at the cap the turn ends. The cap is the rules' — no number is written here. A gate whose cap cannot be
 * read holds no one: the turn ends.
 */
private class TurnGating(private val rules: RuleSet, private val state: State, seat: String) {
    private val context = Context(Event.FACT, null, null, null, trigger = Datum.Fields(mapOf(SEAT_FIELD to Datum.Text(seat))))

    fun needs(): List<Need> {
        val gate = rules.engagement.turnGate ?: return emptyList()
        return Needs(rules, state, context).apply { gate.require.forEach(::requirement); value(gate.maxConsecutiveBlocks) }.needs.toList()
    }

    fun judge(blocks: Int, facts: Facts): Gate {
        val gate = rules.engagement.turnGate ?: return Gate.End(capped = false)
        val evaluation = Evaluation(rules, state, context, facts)
        val failed = evaluation.firstFailure(gate.require) ?: return Gate.End(capped = false)
        val cap = (evaluation.value(gate.maxConsecutiveBlocks) as? Datum.Number)?.value
        if (cap == null || blocks.toBigDecimal() >= cap) return Gate.End(capped = true)
        return Gate.Block(gate.rule ?: render(failed))
    }
}

/** KP S5.5 T8: the fact of the company's time zone, as the vocabulary names it. */
const val CLOCK_ZONE = "clock.zone"
/** KP S5.8 T12 (D-429): the fact of the company's local day of now. */
const val CLOCK_TODAY = "clock.today"
/** KP S5.9 T10: the fact of a decision that stands until the company's day ends. */
internal const val STANDING_OPEN = "standing.open"
/** KP S5.8 T11: the fact of what is left of a budget, as its gauge says it. */
private const val BUDGET_LEFT = "budget.left"
/** KP S5.5 T2: the day a judgement with no `now` reads — none on a log; a walk's or a check's that supplies none. */
private const val EPOCH = "1970-01-01T00:00:00Z"

/** What `{trigger: seat}` reads at a turn's end, and the argument a message about no stage names its seat by (Amendment 120). */
private const val SEAT_FIELD = "seat"
/** KP S5.6 T11: the subject of a declared wait, as `{trigger: subject}` reads it. */
private const val SUBJECT_FIELD = "subject"

/** A duration as the rules write one (contracts.md §4.4): whole hours, else whole minutes, else seconds. */
private fun written(duration: Duration): String = when {
    duration.inWholeHours > 0 && duration.inWholeHours.hours == duration -> "${duration.inWholeHours}h"
    duration.inWholeMinutes > 0 && duration.inWholeMinutes.minutes == duration -> "${duration.inWholeMinutes}m"
    else -> "${duration.inWholeSeconds}s"
}

/** The caps the engine enforces for every kind, by their names in `engagement.yaml:caps` (contracts.md §2.1, §4.1). */
private const val BODY_LINES = "body_lines"
private const val HOPS = "hops_per_thread"
private const val MAX_FIRES_DEFAULT = "max_fires_default"
/** What a robot's send is `by`: `robot:<rule>` (contracts.md §8). */
internal const val ROBOT_BY = "robot:"

private const val MAILROOM = "mailroom"
/** KP S5.10 T5: the rule a refusal of the Deputy's act for the Admin names — the block of `engagement.yaml` that judged it. */
private const val FOR_THE_ADMIN = "for_the_admin"
/** KP S5.10 T7: an act spends one unit, as a robot's rule does. */
private val ONE_UNIT = java.math.BigInteger.ONE.toLong()
/** KP S5.10: the facts that read a delegation's end or the item's repository, and that fact with its parameter. */
private val ITEM_READERS = setOf("delegation.in_force", "delegation.admits", "delegation.left", "kind.reserved")
private const val STAGE_REPOSITORY = "stage.repository"
private const val ADMITS = "delegation.admits"
private const val STAGE_PARAM = "stage"

/** The `by` of an emit the rules declare: a transition's effect, a kind's expiry (contracts.md §2.1). */
private val DECLARED = listOf("effect:", "expiry:")

private class Judgement(private val rules: RuleSet, private val state: State, private val context: Context, facts: Facts) {
    private val evaluation = Evaluation(rules, state, context, facts)
    private val machines = Machines(rules, state)
    /** S5.4 T5: the first effect kept back by its `wait:` — the transition that requested it and the requirement that failed. */
    private var kept: Pair<String, Requirement>? = null
    /** S5.6 T2: that effect, resolved as it would have been requested — what the office keeps, and names in its `held` record. */
    private var keptEffect: Requested? = null
    /** KP S5.5 T3: what the judgement spends, moves and starts again — read on the company's local day of `now`. */
    private var opened: Budgeting? = null
    /** KP S5.5 T11 (D-460): the budget a refusal at its spent cap names — its name, its subject, its owner. */
    private var spentCap: SpentCap? = null
    private val budgeting: Budgeting get() = opened ?: Budgeting(rules, state, today() ?: localDay(now() ?: state.at ?: EPOCH, zone())).also { opened = it }

    /** S5.4 T5: HOLD — the rule kept back and its `wait` requirement that failed, in the refusal's terms; S5.6 T2: and what it kept. */
    private fun keptBack(rule: String, requirement: Requirement) = Decision.create(
        Outcome.HOLD, rule = rule, requirement = render(requirement), failed = form(requirement),
        unsupplied = evaluation.unsupplied.toList(), observed = evaluation.observed.toMap(), attested = evaluation.attested(), kept = keptEffect,
    )

    fun run(): Decision = if (context.event == Event.MESSAGE) arrival() else fire()

    private fun refuse(rule: String, requirement: String, failed: Requirement? = null) = Decision.create(
        Outcome.REFUSE, rule = rule, requirement = requirement, failed = failed?.let(::form),
        unsupplied = evaluation.unsupplied.toList(), observed = evaluation.observed.toMap(), attested = evaluation.attested(), spentCap = spentCap,
    )

    /** What holds for every kind, and a ticket answered once: the refusal, or null. */
    fun admission(): Decision? {
        val message = context.message!!
        val kind = rules.kinds[message.kind] ?: return refuse(message.kind, "kinds: no '${message.kind}'")
        forTheAdmin(kind, message)?.let { return it }
        everyKind(kind, message)?.let { (requirement, failed) -> return refuse(kind.name, requirement, failed) }
        answeredTicket(message)?.let { ticket -> return refuse(kind.name, "ticket #$ticket: answered once") }
        return null
    }

    /**
     * KP S5.10 T5 (D-432, D-433; architecture.md §10.6): a message that names a delegation (`under`). Only a seat of the role
     * `engagement.yaml:for_the_admin` names may name one. Of a kind the Admin sends it is that seat's act for him: the block's
     * requirements are judged first, and the first that fails refuses it, named; when all of them are met it stands over who may send
     * and over the Admin's signature — and the judgement goes on as for any message. A kind of the seat's own is judged as its own.
     */
    private fun forTheAdmin(kind: Kind, message: View): Decision? {
        message.under ?: return null
        val block = rules.engagement.forTheAdmin
        if (block == null || !roleOwns(block.role, message.from)) return refuse(kind.name, "under: only ${block?.role ?: "no role"}'s seat names a delegation")
        if (BORA !in kind.from) return null
        evaluation.firstFailure(block.require)?.let { return refuse(FOR_THE_ADMIN, render(it), it) }
        evaluation.forTheAdmin = true
        return null
    }

    /** `on: message` — what holds for every kind, the kind's own requirements, then the candidates of every machine. */
    private fun arrival(): Decision {
        val message = context.message!!
        admission()?.let { return it }
        val kind = rules.kinds.getValue(message.kind)
        // S5.4 T6 (D-458): a word to the sender's own manager is refused for want of no right — no requirement of its kind, no
        // arrow's — and of no count; its form is checked as any other's (what holds for every kind, less the caps: [everyKind]).
        val upward = toTheManager(kind, message)
        if (!upward) evaluation.firstFailure(kind.require)?.let { return refuse(kind.name, kind.guard ?: render(it), it) }
        val fired = fireMachines(kind)
        kept?.let { (rule, requirement) -> return keptBack(rule, requirement) }
        if (!upward && fired.moves.isEmpty() && rules.lifecycle.machines.values.any { machine -> machine.transitions.any { it.kind == kind.name && it.on == Event.MESSAGE } }) {
            val (candidate, _) = fired.first ?: return refuse(kind.name, kind.fires ?: "fires: -")
            val failure = evaluation.firstFailure(candidate.require)
            return refuse(candidate.id, (candidate.guard ?: failure?.let(::render).orEmpty()) + lacking(kind, fired), failure)
        }
        val messageClass = classify(kind)
        // What waits for Bora (contracts.md §2.2, Amendment 15): a class-B item — but Bora's own message never waits for Bora.
        val deadline = kind.deadline?.let { duration -> now()?.let { plus(it, duration) } ?: return refuse(kind.name, "deadline: $duration") }
        // KP S5.5 T3: what its delivery does to a budget — after what its arrows did; it changes nothing of the outcome.
        effects(kind.effects, kind.name)
        // KP S5.10 T7 (D-370): an act under a delegation with no budget of its own spends one unit of the Deputy's day budget — the one
        // `for_the_admin` reads with `delegation.left`.
        if (evaluation.forTheAdmin && message.under?.let(rules.delegations::get)?.budget == null) deputyBudget()?.let { name ->
            rules.engagement.budgets[name]?.let { subjectOf(it, message.stage, message.from) }?.let { subject -> budgeting.spend(name, subject, ONE_UNIT, FOR_THE_ADMIN) }
        }
        return Decision.create(
            Outcome.DELIVER, rule = fired.rule(), unsupplied = evaluation.unsupplied.toList(), moves = fired.moves, counted = evaluation.moved.toMap(),
            effects = fired.effects, messageClass = messageClass,
            // KP S5.10 T5: the Deputy's act for the Admin is his, done: it waits for no one, as his own message does not.
            waitsForBora = messageClass == MessageClass.B && message.from != BORA && !evaluation.forTheAdmin, deadline = deadline,
            observed = evaluation.observed.toMap(), attested = evaluation.attested(),
            // KP S5.10 T5: the Deputy's act for the Admin answers the item it names, as his own signed answer would.
            answers = if (evaluation.forTheAdmin) message.re else answers(kind, message), budgets = spentNow(),
        )
    }

    /** KP S5.10 T7: the budget `for_the_admin`'s `delegation.left` names — the Deputy's day budget; null where it names none. */
    private fun deputyBudget(): String? = deputyBudget(rules)

    /**
     * The waiting message this delivery answers (contracts.md §4.2, §2.2): the one its `re` names, when it waits and its kind
     * lists this one in `replies`. With no `re` (Amendment 61): the one waiting message of its stage whose kind lists this
     * one and whose addressee is the sender's role — the sender itself, or a role it holds; none when two or more wait, and
     * none for a message about no stage, or about a stage that has ended.
     */
    private fun answers(kind: Kind, message: View): String? {
        fun answered(wait: Wait) = kind.name in rules.kinds[wait.kind]?.replies.orEmpty()
        message.re?.let { re -> return re.takeIf { state.deadlines[re]?.let(::answered) == true } }
        val stage = message.stage ?: return null
        return Engine(rules).waits(state).filter { (_, wait) -> wait.stage == stage && answered(wait) && (wait.to == message.from || roleOwns(wait.to, message.from)) }
            .keys.singleOrNull()
    }

    /**
     * What the engine enforces for every kind with no requirement written (contracts.md §4.1, §2.1): the sender's
     * role owns the kind, `args` against the declaration, the body's line cap, the thread's hop cap — not for a message the
     * mailroom itself sends (Amendment 102) — `max_fires`
     * within the window — `null` is `caps.max_fires_default`, and no count on a kind only the mailroom sends — and the addressee, when a seat, a robot or Bora names
     * one: an emit the rules declare is addressed by the rule that declares it. A refusal quotes the rule file's field.
     */
    private fun everyKind(kind: Kind, message: View): Pair<String, Requirement?>? {
        // KP S5.10 T5: the Deputy's act for the Admin, admitted by `for_the_admin`, stands over "who may send".
        if (!evaluation.forTheAdmin && kind.from.none { roleOwns(it, message.from) }) return "from: ${kind.from.joinToString(" | ")}" to null
        arguments(kind, message.args)?.let { return it to null }
        val bodyLines = cap(BODY_LINES)
        if (bodyLines != null && lines(message.body).toBigDecimal() > bodyLines) return "caps.$BODY_LINES: ${bodyLines.toPlainString()}" to null
        val hops = cap(HOPS)
        // S5.4 T6 (D-458): no count refuses a word to the sender's own manager — not the thread's hops, not `max_fires`.
        if (toTheManager(kind, message)) return null
        // A message the mailroom itself sends is no hop and is never refused by the cap (Amendment 102).
        if (hops != null && countsAsHop(message.from) && state.hops(message.thread).toBigDecimal() >= hops) return "caps.$HOPS: ${hops.toPlainString()}" to null
        // S5.17 T6: a robot's send of a kind that caps the robots' sends apart is counted among those, against that cap.
        val robots = kind.maxFiresByRobots
        val byRobot = robots?.let { message.by.startsWith(ROBOT_BY) }
        // S5.4 T12: a message in reply to a kind the kind caps apart is counted among those replies, against that cap; any other
        // among the others, against `max_fires`.
        val apart = kind.maxFiresInReplyTo
        val inReply = message.re?.let { state.delivered[it]?.kind }?.takeIf { it in apart }
        val among: ((Delivery) -> Boolean)? = if (apart.isEmpty()) null else { delivery ->
            val replied = delivery.re?.let { state.delivered[it]?.kind }
            if (inReply != null) replied == inReply else replied !in apart
        }
        val maximum = when {
            inReply != null -> apart.getValue(inReply).toBigDecimal()
            byRobot == true && robots != null -> robots.toBigDecimal()
            else -> maximum(rules, kind) { evaluation.gauge(it)?.toBigDecimal() }
        }
        if (maximum != null && fires(state, kind, message.from, message.stage, (message.args.fields[SEAT_FIELD] as? Datum.Text)?.value, byRobot, among, ::zone, ::today, ::now).toBigDecimal() >= maximum) {
            val written = when {
                inReply != null -> "max_fires_in_reply_to: {$inReply: ${apart.getValue(inReply)}}"
                byRobot == true -> "max_fires_by_robots: ${kind.maxFiresByRobots}"
                kind.maxFires != null -> "max_fires: ${kind.maxFires}"
                // KP S5.8 T5: the cap read through its gauge — its value, and the position the judgement saw.
                kind.maxFiresGauge != null -> "max_fires: {gauge: ${kind.maxFiresGauge}} = ${maximum.toPlainString()}, ${evaluation.seen(kind.maxFiresGauge!!)}"
                else -> "caps.$MAX_FIRES_DEFAULT: ${maximum.toPlainString()}"
            }
            // KP S5.5 T11 (D-460): the cap is a budget's — the refusal names it and its owner, and nothing of it waits.
            val named = (inReply == null && byRobot != true).takeIf { it }?.let { capped(kind, message) }
            spentCap = named
            return "$written, window: ${kind.window.key}" + (named?.let { " — the budget ${it.budget} of ${it.subject} is spent; it is ${it.owner}'s" } ?: "") to null
        }
        if (!declared(message) && !addressed(kind.to, message)) return "to: ${describe(kind.to)}" to null
        return null
    }

    /**
     * A ticket is answered once (contracts.md §2.2, §6): a signed message whose `re` names an item every ticket of which
     * is answered is a second answer. Its number — the last raised for the item — or null when this is no second answer.
     */
    private fun answeredTicket(message: View): Long? {
        val item = message.re?.takeIf { message.signed } ?: return null
        val tickets = state.tickets.filterValues { it.item == item }
        return tickets.keys.maxOrNull()?.takeIf { tickets.values.all { it.answeredBy != null } }
    }

    /**
     * An addressee no seat, robot or Bora named (contracts.md §4.1, §2.1): an emit the rules declare — `by` a
     * transition's effect or a kind's expiry — or the one message the mailroom sends of itself, `by: mailroom`.
     */
    private fun declared(message: View): Boolean = message.by == MAILROOM || DECLARED.any(message.by::startsWith)

    /**
     * The addressee is a party the kind's `to` names (contracts.md §4.1): a seat of one of its roles, or one of its
     * parties; the sender of the message this one answers, for `{re: from}`; any seat — not a party — for `a seat`.
     */
    private fun addressed(to: Destination, message: View): Boolean = when (to) {
        is Destination.Parties -> to.names.any { roleOwns(it, message.to) }
        is Destination.Reply -> (evaluation.value(Value.Reply(to.field)) as? Datum.Text)?.value == message.to
        Destination.AnySeat -> message.to !in PARTIES && rules.engagement.roles.keys.any { roleOwns(it, message.to) }
        // S5.4 T3: the sender's manager — its role's asks_first, else its reports_to.
        Destination.Manager -> rules.engagement.managerOf(message.from)?.let { roleOwns(it, message.to) } == true
    }

    private fun cap(name: String) = (rules.engagement.caps[name] as? Literal.Number)?.value

    /** S5.4 T6: [message] is of a kind addressed `{manager: from}` and goes to the sender's own manager. */
    private fun toTheManager(kind: Kind, message: View): Boolean = kind.to == Destination.Manager && addressed(kind.to, message)

    /** A body's lines, as a reader counts them: a last line end opens no line. */
    private fun lines(body: String?): Int = body?.lines()?.let { if (it.last().isEmpty()) it.size.dec() else it.size } ?: 0

    /**
     * What each arrow of [kind] from the state lacked (S4.12 T4, D-177): where none holds, the refusal's words name each
     * candidate the first subject had, in file order, with the first requirement it failed — its `rule` and `failed` stay
     * the first arrow's. A reviewer refused by `T-21` for a pass learns that `T-23` lacked `blockers: []`.
     */
    private fun lacking(kind: Kind, fired: Fired): String {
        val arrows = fired.candidates.ifEmpty { return "" }
        return " — none of ${kind.name}'s arrows from ${fired.from ?: "its state"} holds: " +
            arrows.joinToString(" · ") { arrow -> "${arrow.id} lacks ${evaluation.firstFailure(arrow.require)?.let(::render) ?: "nothing"}" }
    }

    /** `args` against the kind's declaration (contracts.md §2.1): an unknown key is refused, then each declared one. */
    private fun arguments(kind: Kind, args: Datum.Fields): String? {
        args.fields.keys.firstOrNull { it !in kind.args }?.let { return "args: '$it' is not declared" }
        kind.args.forEach { (name, spec) ->
            val value = args.fields[name]
            if (value == null && spec.required) return "args: '$name' is required"
            if (value != null && !typed(value, spec)) return "args: '$name' is not ${describe(spec)}"
        }
        return null
    }

    private fun typed(value: Datum, spec: ArgSpec): Boolean {
        if (spec.enum != null && spec.enum!!.map(::literal).none { it == value }) return false
        val type = when (spec.type) {
            null -> true
            ArgType.STRING -> value is Datum.Text
            ArgType.ARRAY -> value is Datum.Items
            ArgType.OBJECT -> value is Datum.Fields
            ArgType.BOOLEAN -> value is Datum.Bool
            ArgType.INTEGER -> value is Datum.Number && value.value.stripTrailingZeros().scale() <= 0
            ArgType.NUMBER -> value is Datum.Number
        }
        val items = spec.items?.let { item -> (value as? Datum.Items)?.items?.all { typed(it, item) } } ?: true
        val fields = spec.requiredFields.all { it in ((value as? Datum.Fields)?.fields ?: return spec.requiredFields.isEmpty()) }
        return type && items && fields
    }

    /**
     * An argument's form, as a refusal says it (S4.12 T4): its enum's values, or its type — and of a list, its items: `array:
     * a list of objects, each with id`, `array: a list of strings`; of an object, its required fields.
     */
    private fun describe(spec: ArgSpec): String = spec.enum?.joinToString(" | ", "one of ") { render(it) }
        ?: spec.type?.let { type -> type.key + (form(spec, many = false)?.let { ": $it" } ?: "") } ?: "valid"

    /** What a list holds or an object needs, in words; null for a form the type says whole. */
    private fun form(spec: ArgSpec, many: Boolean): String? = when {
        spec.enum != null -> (if (many) "each " else "") + spec.enum!!.joinToString(" | ", "one of ") { render(it) }
        spec.type == ArgType.ARRAY -> spec.items?.let { items -> form(items, many = true) ?: (items.type?.key?.plus("s") ?: "values") }?.let { if (it.startsWith("each ")) "a list, $it" else "a list of $it" }
        spec.type == ArgType.OBJECT && spec.requiredFields.isNotEmpty() -> (if (many) "objects, each with " else "an object with ") + spec.requiredFields.joinToString(" and ")
        spec.type == ArgType.OBJECT && many -> "objects"
        else -> null
    }

    private fun classify(kind: Kind): MessageClass = classOf(rules, kind, evaluation)

    /**
     * `on: op-result`, `on: expiry`, `on: fact` — the same evaluation; an expiry adds its kind's `expiry` effects, and
     * says whether the wait goes on: its new deadline, or null when it is over.
     */
    private fun fire(): Decision {
        val kind = context.kind?.let(rules.kinds::get)
        val fired = fireMachines(kind)
        val expiry = if (context.event == Event.EXPIRY && kind != null) effects(kind.expiry.filter { it !is Effect.Transition && it !is Effect.Wait }, kind.name) else emptyList()
        kept?.let { (rule, requirement) -> return keptBack(rule, requirement) }
        val deadline = kind?.takeIf { context.event == Event.EXPIRY }?.let { waitAgain(it, fired.moves) }
        val effects = fired.effects + expiry
        val reported = expiry.filterIsInstance<Requested.Report>().firstOrNull()
        return Decision.create(
            if (fired.moves.isEmpty() && effects.isEmpty()) Outcome.NOTHING else Outcome.FIRE,
            rule = fired.rule() ?: kind?.name?.takeIf { effects.isNotEmpty() }, unsupplied = evaluation.unsupplied.toList(),
            moves = fired.moves, counted = evaluation.moved.toMap(), effects = effects, messageClass = reported?.messageClass,
            waitsForBora = reported != null, deadline = deadline, observed = evaluation.observed.toMap(), budgets = spentNow(),
        )
    }

    /**
     * `{wait: again}` (contracts.md §4.2, Amendment 13): when one of the kind's holds, read after the expiry's
     * transitions moved their counters, the wait starts again for the kind's deadline, counted from now. A wait holds
     * only when this expiry fired a transition that moved a counter its `if` reads: an expiry that counts nothing —
     * the stage in no state the transition starts from — ends the wait, as does one with no `now`.
     */
    private fun waitAgain(kind: Kind, moves: List<Move>): String? {
        val counted = moves.flatMap { it.counted.keys }.toSet()
        val again = kind.expiry.filterIsInstance<Effect.Wait>().any { wait ->
            val condition = wait.condition ?: return@any false
            countersRead(condition).any { it in counted } && evaluation.holds(condition)
        }
        if (!again) return null
        return kind.deadline?.let { duration -> now()?.let { plus(it, duration) } }
    }

    /** The counters a requirement reads, wherever it reads one. */
    private fun countersRead(requirement: Requirement): Set<String> = when (requirement) {
        is Requirement.Counter -> setOf(requirement.name)
        is Requirement.Any -> requirement.items.flatMap(::countersRead).toSet()
        is Requirement.Not -> countersRead(requirement.item)
        else -> emptySet()
    }

    /**
     * What the machines fired; [first] the first candidate and its subject, [candidates] all of that subject's, and [from]
     * its state — what a refusal names when none held.
     */
    private class Fired(
        val moves: List<Move>, val effects: List<Requested>, val first: Pair<Transition, String>?,
        val candidates: List<Transition> = emptyList(), val from: String? = null,
    ) {
        /** The rule a `delivered` record names: the stage machine's transition, else the first that fired. */
        fun rule(): String? = (moves.firstOrNull { it.machine == STAGE_MACHINE } ?: moves.firstOrNull())?.rule
    }

    /**
     * Each machine in turn (contracts.md §4.1, choosing among transitions), and each subject it moves (§2.2) in turn: its
     * candidates for this trigger, from that subject's state, in file order; the first whose requirements are all met
     * fires, and its effects apply before the next is read. A seat transition that names no seat is read for each seat
     * bound to the stage: one move per seat. An expiry's `{transition: …, if: …}` keeps a candidate only while its `if` holds.
     */
    private fun fireMachines(kind: Kind?): Fired {
        val gated = kind?.takeIf { context.event == Event.EXPIRY }?.expiry?.filterIsInstance<Effect.Transition>()?.associateBy { it.id }.orEmpty()
        val moves = ArrayList<Move>()
        val effects = ArrayList<Requested>()
        var first: Pair<Transition, String>? = null
        var firstCandidates: List<Transition> = emptyList()
        var firstFrom: String? = null
        rules.lifecycle.machines.values.forEach { machine ->
            machines.subjects(machine, context).forEach subject@{ subject ->
                val candidates = machines.candidates(machine, subject, context).filter { gated[it.id]?.condition?.let(evaluation::holds) ?: true }
                if (first == null) first = candidates.firstOrNull()?.let {
                    firstCandidates = candidates
                    firstFrom = machines.state(machines.recordName(machine.name), subject)
                    it to subject
                }
                val selected = candidates.firstOrNull { evaluation.firstFailure(it.require) == null } ?: return@subject
                val from = machines.state(machines.recordName(machine.name), subject) ?: return@subject
                val to = machines.destination(selected, machine, subject) ?: return@subject
                val before = evaluation.moved.toMap()
                effects += effects(selected.effects, selected.id)
                moves += Move(machines.recordName(machine.name), subject, from, to, selected.id, evaluation.moved.filter { before[it.key] != it.value })
            }
        }
        return Fired(moves, effects, first, firstCandidates, firstFrom)
    }

    /** Effects in order, each `if` decided as it is reached; a count moves its counter for the effects after it. */
    private fun effects(effects: List<Effect>, rule: String): List<Requested> = effects.mapNotNull { effect ->
        if (effect.condition?.let(evaluation::holds) == false) return@mapNotNull null
        // S5.4 T5: an effect whose `wait:` fails keeps its rule back — the first such is the judgement's HOLD.
        evaluation.firstFailure(effect.wait)?.let { failed ->
            if (kept == null) {
                kept = rule to failed
                keptEffect = effect.takeIf { it !is Effect.Count }?.let { requested(it, rule) }
            }
            return@mapNotNull null
        }
        requested(effect, rule)
    }

    /** One effect as it is requested, or null for one that requests nothing of the mailroom (a count moves its counter here). */
    private fun requested(effect: Effect, rule: String): Requested? =
        when (effect) {
            is Effect.Count -> null.also { evaluation.count(effect.counter) }
            is Effect.Emit -> Requested.Emit(rule, effect.kind, (evaluation.value(effect.to) as? Datum.Text)?.value, filled(resolved(effect.args), context.stage))
            is Effect.Do -> Requested.Do(rule, effect.operation, resolved(effect.with))
            is Effect.Report -> Requested.Report(rule, effect.to, effect.messageClass)
            // KP S5.6 T5: the effect that declares what waits — the mailroom writes its `held` record.
            is Effect.Hold -> effect.let { (subject, owner, until) -> Requested.Waits(rule, evaluation.value(subject) ?: Datum.Null, owner, render(until), form(until)) }
            // KP S5.5 T3, T6, T8: a budget spent, units moved, the day begun anew — written as `budget` records; nothing requested.
            is Effect.Spend -> null.also { budget(effect.budget)?.let { (name, subject) -> budgeting.spend(name, subject, units(effect.units), rule) } }
            is Effect.Move -> null.also { budget(effect.budget)?.let { (name, subject) -> budgeting.move(name, subject, units(effect.units), rule, giver()) } }
            is Effect.Reset -> null.also { budgeting.reset(rule) }
            is Effect.Transition, is Effect.Wait -> null
        }

    /** KP S5.5 T11: the budget said of [kind]'s `max_fires`, for the subject [message] spends it for; null when none is. */
    private fun capped(kind: Kind, message: View): SpentCap? {
        // KP S5.8 T11: or the budget whose limit the gauge its max_fires reads sets.
        val budget = rules.engagement.budgets.values.firstOrNull { (it.allotment as? kp.rules.Allotment.MaxFires)?.kind == kind.name }
            ?: kind.maxFiresGauge?.let { gauge -> (rules.engagement.gauges[gauge]?.sets as? kp.rules.GaugeSets.Limit)?.budget?.let(rules.engagement.budgets::get) } ?: return null
        val subject = subjectOf(budget, message.stage, (message.args.fields[SEAT_FIELD] as? Datum.Text)?.value ?: message.from) ?: return null
        return SpentCap(budget.name, subject, ownerOf(rules, budget, subject))
    }

    /** KP S5.5 T3: the budget [value] names and the subject it is kept for in this judgement; null when it names none. */
    private fun budget(value: kp.rules.Value): Pair<String, String>? {
        val name = (evaluation.value(value) as? Datum.Text)?.value ?: return null
        val budget = rules.engagement.budgets[name] ?: return null
        val seat = (context.args.fields[SEAT_FIELD] as? Datum.Text)?.value ?: context.message?.from
        val phase = (context.args.fields[PHASE_MACHINE] as? Datum.Text)?.value?.takeIf { PHASE_ID.matches(it) }
        return subjectOf(budget, context.stage, seat, phase)?.let { name to it }
    }

    /** KP S5.5 T3: a count of units as the rule writes it; none when it is no whole number. */
    private fun units(value: kp.rules.Value): Long = (evaluation.value(value) as? Datum.Number)?.value?.toLong() ?: 0L

    /**
     * KP S5.5 T6: who gives the units a move adds — the sender; null for the Admin's signed message, who adds from nothing of his —
     * and (KP S5.10 T7, D-456) for the Deputy's act for him under a delegation: units he adds, in his name.
     */
    private fun giver(): String? = context.message?.takeUnless { (it.signed && it.from == BORA) || evaluation.forTheAdmin }?.from

    /** KP S5.5 T2: the records this judgement writes of its budgets. */
    private fun spentNow(): List<Spent> = opened?.entries?.toList().orEmpty()

    /** KP S5.5 T8: the company's time zone as the fact `clock.zone` gives it; null — UTC — when unknown. */
    private fun zone(): java.time.ZoneId? = zoneOf(evaluation.fact(FactCall(CLOCK_ZONE, emptyMap())))

    private fun resolved(values: Map<String, Value>): Map<String, Datum> = values.mapValues { evaluation.value(it.value) ?: Datum.Null }

    private fun now(): String? = (evaluation.fact(FactCall(NOW, emptyMap())) as? Datum.Text)?.value

    /** KP S5.8 T12 (D-429): the company's local day of now, as the fact `clock.today` gives it; null where it is not given. */
    private fun today(): String? = (evaluation.fact(FactCall(CLOCK_TODAY, emptyMap())) as? Datum.Text)?.value
}

private fun before(at: String, since: String): Boolean = utc(at).isBefore(utc(since))
private fun plus(at: String, duration: Duration): String =
    utc(at).plusSeconds(duration.inWholeSeconds).atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME).replace("+00:00", "Z")

/**
 * How many times [kind] may fire in its window (contracts.md §4.2): its `max_fires` — KP S5.8 T5: read through its [gauge] where it
 * names one, the limit in the position in force — ; `null` is `caps.max_fires_default`
 * — but on a kind only the mailroom sends, each of its emits is bounded by the rule that declares it (Amendment 16),
 * and there is no count.
 */
internal fun maximum(rules: RuleSet, kind: Kind, gauge: (String) -> java.math.BigDecimal? = { null }): java.math.BigDecimal? =
    kind.maxFiresGauge?.let(gauge) ?: kind.maxFires?.toBigDecimal()
        ?: (rules.engagement.caps[MAX_FIRES_DEFAULT] as? Literal.Number)?.value?.takeUnless { kind.from == listOf(MAILROOM) || kind.maxFiresGauge != null }

/**
 * [kind]'s deliveries in the window a message [from] about [stage] falls in — the stage's, or the sender's own. [now]
 * is read only for a window of a day: a judgement observes what it reads. For a message about no stage a stage's window
 * is read as a day is (contracts.md §4.2, Amendment 58): the sender's deliveries of the kind about no stage on the day of
 * the judgement — else a kind about no stage would fire its `max_fires` times in an office's life. Amendment 120 (S4.33):
 * a message about no stage whose `seat` argument names [seat] counts only those of them that name the same seat — a seat's
 * day count is its own; one that names no seat counts them all, as before. S5.17 T6: [robots] true counts only the robots' sends
 * of the kind, false only the others' — for a kind with `max_fires_by_robots`; null counts them all.
 */
internal fun fires(
    state: State, kind: Kind, from: String, stage: String?, seat: String?, robots: Boolean? = null, among: ((Delivery) -> Boolean)? = null,
    zone: () -> java.time.ZoneId? = { null }, day: () -> String? = { null }, now: () -> String?,
): Int {
    // S5.4 T12: [among], when given, keeps only the deliveries counted with this one — the replies to one kind, or the others.
    val earlier = state.delivered.values.filter { it.kind == kind.name && (robots == null || it.by.startsWith(ROBOT_BY) == robots) && (among == null || among(it)) }
    val bySender = earlier.filter { it.from == from }
    // KP S5.5 T8: a window of a day is the company's local day — the zone the fact `clock.zone` gives, else UTC — as a budget's is.
    // KP S5.8 T12: the day is the fact `clock.today` where it is given — the company's local day of now.
    fun today(deliveries: List<Delivery>) = now()?.let { at -> zone().let { z -> (day() ?: localDay(at, z)) to z } }?.let { (today, z) -> deliveries.count { localDay(it.at, z) == today } } ?: deliveries.size
    fun named(delivery: Delivery) = seat == null || (delivery.args.fields[SEAT_FIELD] as? Datum.Text)?.value == seat
    return when (kind.window) {
        Window.STAGE -> if (stage == null) today(bySender.filter { it.stage == null && named(it) }) else earlier.count { it.stage == stage }
        Window.DAY -> today(bySender)
        Window.RETURN -> state.machine(PRESENCE_MACHINE, BORA)?.since?.let { since -> bySender.count { !before(it.at, since) } } ?: bySender.size
        Window.SESSION -> state.sessions[from]?.let { since -> bySender.count { !before(it.at, since) } } ?: bySender.size
        // KP S5.9 T5: no kind's window is a phase — the loader refuses one; were it read, the stage's count.
        Window.PHASE -> earlier.count { it.stage == stage }
    }
}

/**
 * S5.17 T7 (P5 retro item 5): the texts a rule writes for a message it sends, each `{seat}` and `{stage}` in them filled in — with
 * the `seat` the message's own args name and the [stage] it is about — as Bora reads them; one with nothing to fill stays as written.
 */
internal fun filled(args: Map<String, Datum>, stage: String?): Map<String, Datum> {
    val seat = (args[SEAT_FIELD] as? Datum.Text)?.value
    fun fill(datum: Datum): Datum = when (datum) {
        is Datum.Text -> Datum.Text(datum.value.let { text -> seat?.let { text.replace(SEAT_HOLE, it) } ?: text }.let { text -> stage?.let { text.replace(STAGE_HOLE, it) } ?: text })
        is Datum.Items -> Datum.Items(datum.items.map(::fill))
        else -> datum
    }
    return args.mapValues { (_, value) -> fill(value) }
}
private const val SEAT_HOLE = "{seat}"
private const val STAGE_HOLE = "{stage}"

/** A kind's `to`, as a refusal quotes it and `whoami` shows it (contracts.md §4.1, §5). */
internal fun describe(to: Destination): String = when (to) {
    is Destination.Parties -> to.names.joinToString(" | ")
    is Destination.Reply -> "{re: ${to.field.key}}"
    Destination.AnySeat -> "a seat"
    Destination.Manager -> "{manager: from}"
}

/**
 * The facts a judgement may read and the table must supply, found by reading the rules, not by judging. With a
 * [robot], `{robot: …}` reads its thresholds (contracts.md §8).
 */
internal class Needs(private val rules: RuleSet, private val state: State, private val context: Context, robot: Robot? = null) {
    private val evaluation = Evaluation(rules, state, context, Facts.NONE, robot)
    private val machines = Machines(rules, state)
    val needs = LinkedHashSet<Need>()

    fun collect(): List<Need> {
        needs += Need(NOW, emptyMap())
        val kind = context.kind?.let(rules.kinds::get)
        if (context.event == Event.MESSAGE && kind != null) {
            // KP S5.10 T5: a message naming a delegation is judged by `for_the_admin` first — what it reads is asked.
            if (context.message?.under != null) rules.engagement.forTheAdmin?.require?.forEach(::requirement)
            kind.require.forEach(::requirement)
            classCases(kind)
            heldClass()
        }
        if (context.event == Event.EXPIRY && kind != null) kind.expiry.forEach(::effect)
        rules.lifecycle.machines.values.forEach { machine ->
            machines.subjects(machine, context).forEach { subject ->
                machines.candidates(machine, subject, context).forEach { transition ->
                    transition.require.forEach(::requirement)
                    transition.effects.forEach(::effect)
                    if (transition.effects.any(::onABudget)) zoned = true
                }
            }
        }
        // KP S5.5 T8: the company's time zone, where the judgement counts a window of a day or touches a budget — the day both turn at.
        if (kind != null && context.event == Event.MESSAGE && (kind.window == Window.DAY || kind.window == Window.STAGE && context.stage == null || kind.effects.isNotEmpty())) zoned = true
        // KP S5.8 T5: a cap read through its gauge reads a budget where the budget decides — on the company's day.
        if (kind != null && context.event == Event.MESSAGE && kind.maxFiresGauge != null) zoned = true
        if (zoned) { needs += Need(CLOCK_ZONE, emptyMap()); needs += Need(CLOCK_TODAY, emptyMap()) }
        return needs.toList()
    }

    /** KP S5.5 T8: whether the judgement reads the company's zone — set while the candidates are read. */
    private var zoned = false

    private fun onABudget(effect: Effect): Boolean = effect is Effect.Spend || effect is Effect.Move || effect is Effect.Reset

    /** What deciding the kind's class reads. */
    fun classCases(kind: Kind) = kind.classRule.cases.forEach { requirement(it.condition) }

    /** What a `{re: class}` of a held message reads: its kind's class cases, in its own context. */
    fun heldClass() {
        val held = context.replyTo?.takeIf { context.replyHeld } ?: return
        val kind = rules.kinds[held.kind] ?: return
        needs += Needs(rules, state, evaluation.heldContext(held)).apply { classCases(kind) }.needs
    }

    fun effect(effect: Effect) {
        effect.condition?.let(::requirement)
        // KP S5.6 T2: what an effect's `wait:` reads is asked too — unknown, a wait would always fail.
        effect.wait.forEach(::requirement)
        when (effect) {
            is Effect.Emit -> (effect.args.values + effect.to).forEach(::value)
            is Effect.Do -> effect.with.values.forEach(::value)
            else -> Unit
        }
    }

    fun requirement(requirement: Requirement) {
        when (requirement) {
            is Requirement.Fact -> { call(requirement.fact); requirement.comparison?.value?.let(::value) }
            is Requirement.Arg -> requirement.comparison?.value?.let(::value)
            is Requirement.Message -> requirement.comparison?.value?.let(::value)
            is Requirement.Reply -> requirement.comparison?.value?.let(::value)
            is Requirement.Counter -> requirement.comparison?.value?.let(::value)
            is Requirement.Any -> requirement.items.forEach(::requirement)
            is Requirement.Not -> requirement(requirement.item)
            is Requirement.Holds -> rules.engagement.blocks[requirement.block]?.filter { it !is Requirement.Holds }?.forEach(::requirement)
            else -> Unit
        }
    }

    fun value(value: Value) {
        when (value) {
            // KP S5.8 T11: a gauge's limit where the budget decides is its ceiling — on the company's day.
            is Value.Gauge -> needs += Need(CLOCK_ZONE, emptyMap())
            is Value.Fact -> call(value.fact)
            is Value.Items -> value.items.forEach(::value)
            is Value.Fields -> value.fields.values.forEach(::value)
            else -> Unit
        }
    }

    /** A fact the table must supply becomes a need; one the engine answers is not, but the facts in its parameters are. */
    private fun call(call: FactCall): Need? {
        call.params.values.forEach(::value)
        // KP S5.8 T11: what is left of a budget is read on the company's day.
        if (call.name == BUDGET_LEFT) needs += Need(CLOCK_ZONE, emptyMap())
        // KP S5.9 T10: whether a standing decision is still open is read on the company's day of now.
        if (call.name == STANDING_OPEN) { needs += Need(CLOCK_ZONE, emptyMap()); needs += Need(CLOCK_TODAY, emptyMap()) }
        // KP S5.10: a delegation's end and budget are read on the company's day, and its pattern and the reserved mark read the
        // repository of the item's stage — the item the message answers, else the message a robot hears.
        if (call.name in ITEM_READERS) {
            needs += Need(CLOCK_ZONE, emptyMap())
            val stage = context.message?.re?.let { state.delivered[it] ?: state.heldView(it) }?.stage ?: context.message?.stage
            stage?.let { needs += Need(STAGE_REPOSITORY, mapOf(STAGE_PARAM to Need.Param.Known(Datum.Text(it)))) }
        }
        if (evaluation.answeredByEngine(call.name)) return null
        val params = call.params.mapValues { (_, param) ->
            when (param) {
                is Value.Fact -> if (evaluation.answeredByEngine(param.fact.name)) evaluation.value(param)?.let { Need.Param.Known(it) } else call(param.fact)?.let { Need.Param.Of(it) }
                else -> evaluation.value(param)?.let { Need.Param.Known(it) }
            } ?: return null
        }
        return Need(call.name, params).also { needs += it }
    }
}
