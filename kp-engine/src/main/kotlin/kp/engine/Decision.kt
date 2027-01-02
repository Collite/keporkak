package kp.engine

import kp.rules.MessageClass

/**
 * What a judgement comes to. A message is delivered or refused; any other trigger fires something or nothing. S5.4 T5
 * (architecture.md §10.2): HOLD — the rule applies, every one of its `require` holds, and a `wait:` of one of its effects fails:
 * it is kept back, and the decision's `rule`, `requirement` and `failed` name that rule and that requirement. No rule on master
 * has a `wait:`, so no judgement on master comes to HOLD.
 */
enum class Outcome { DELIVER, REFUSE, FIRE, NOTHING, HOLD }

/**
 * One machine's move, as its `transition` record needs it (contracts.md §2.2): the machine by its record name, the
 * subject, the states, the rule, and the new values of the counters its effects moved.
 */
data class Move(val machine: String, val subject: String, val from: String, val to: String, val rule: String, val counted: Map<String, Long> = emptyMap())

/** An effect the judgement requests, its `if` already decided (contracts.md §4.1, §4.2). Values are resolved. */
sealed interface Requested {
    /** The transition or expiry that requested it. */
    val rule: String
    data class Emit(override val rule: String, val kind: String, val to: String?, val args: Map<String, Datum>) : Requested
    data class Do(override val rule: String, val operation: String, val with: Map<String, Datum>) : Requested
    /** An item in Bora's inbox: the `expired` record that carries `report: bora`. */
    data class Report(override val rule: String, val to: String, val messageClass: MessageClass) : Requested
    /**
     * KP S5.6 T5 (architecture.md §10.2, source 4): what a rule declares waits — its [subject], whose it is to end ([owner]: a role,
     * or `reports_to`, the manager of the subject's role) and the requirement that ends it ([until], rendered, and [form], its file form).
     */
    data class Waits(override val rule: String, val subject: Datum, val owner: String, val until: String, val form: Datum) : Requested
}

/**
 * The engine's judgement. Only `kp-engine` constructs one (architecture.md §2): it carries everything the `delivered`
 * or `refused` record and the `transition` records need, and the effects requested.
 */
class Decision private constructor(
    val outcome: Outcome,
    /** The transition fired (the stage machine's first), or the rule that refused: a transition id or a kind's name. */
    val rule: String?,
    /** A refusal's requirement, in the rule file's own prose (contracts.md §4: what a refusal quotes). */
    val requirement: String?,
    /**
     * The first requirement that failed, in its file form — the `refused` record's `failed` (contracts.md §2.2). Null
     * when what failed is one the engine enforces for every kind with no requirement written: [requirement] names it.
     */
    val failed: Datum?,
    /** Facts the judgement read that the table did not supply: unknown, so what read them failed. */
    val unsupplied: List<FactRef>,
    val moves: List<Move>,
    /** The new values of every counter the judgement moved. */
    val counted: Map<String, Long>,
    val effects: List<Requested>,
    val messageClass: MessageClass?,
    /** Class B: the outcome waits for Bora (a ticket) — unless it is Bora's own message (contracts.md §2.2). */
    val waitsForBora: Boolean,
    /**
     * The deadline a delivery sets, when its kind has one. For an expiry: the wait's new deadline when it goes on, null
     * when it is over (the `expired` record's `deadline`, contracts.md §2.2).
     */
    val deadline: String?,
    /** Every fact the judgement read, by [FactRef]'s written form; a fact not supplied is [UNKNOWN_FACT]. */
    val observed: Map<String, Datum>,
    /** What the sender attested (`args.attest`). */
    val attested: List<String>,
    /**
     * The waiting message this delivery answers — the `delivered` record's `answers` (contracts.md §2.2, §4.2): the
     * one its `re` names, when that message waits and its kind's `replies` lists this kind.
     */
    val answers: String?,
    /**
     * S5.6 T2 (architecture.md §10.2): on HOLD, the effect its `wait:` kept back, resolved as it would have been requested — what the
     * mailroom names in the `held` record; null for any other outcome, or for an effect that requests nothing (a count).
     */
    val kept: Requested? = null,
    /** KP S5.5 T2: the `budget` records the judgement writes — what it spent, moved or begun anew — in order; they change no outcome. */
    val budgets: List<Spent> = emptyList(),
    /** KP S5.5 T11 (D-460): on REFUSE at a spent cap, the budget the cap is — what the `refused` record names; null for any other. */
    val spentCap: SpentCap? = null,
) {
    override fun toString(): String =
        "Decision($outcome, rule=$rule, requirement=$requirement, failed=$failed, unsupplied=$unsupplied, moves=$moves, counted=$counted, " +
            "effects=$effects, class=$messageClass, waitsForBora=$waitsForBora, deadline=$deadline, observed=$observed, attested=$attested, answers=$answers)"

    internal companion object {
        @JvmOverloads
        fun create(
            outcome: Outcome = Outcome.NOTHING,
            rule: String? = null,
            requirement: String? = null,
            failed: Datum? = null,
            unsupplied: List<FactRef> = emptyList(),
            moves: List<Move> = emptyList(),
            counted: Map<String, Long> = emptyMap(),
            effects: List<Requested> = emptyList(),
            messageClass: MessageClass? = null,
            waitsForBora: Boolean = false,
            deadline: String? = null,
            observed: Map<String, Datum> = emptyMap(),
            attested: List<String> = emptyList(),
            answers: String? = null,
            kept: Requested? = null,
            budgets: List<Spent> = emptyList(),
            spentCap: SpentCap? = null,
        ): Decision = Decision(outcome, rule, requirement, failed, unsupplied, moves, counted, effects, messageClass, waitsForBora, deadline, observed, attested, answers, kept, budgets, spentCap)
    }
}

/** How [Decision.observed] writes a fact the table did not supply, and nobody said why: no reader was asked, or none answers it. */
val UNKNOWN_FACT: Datum = Datum.Fields(mapOf("unknown" to Datum.Text("not supplied")))

/**
 * KP S6.7 T1 (contracts.md §2.2, Amendment 138): how [Decision.observed] writes a fact its reader was asked and could not read —
 * `{"unknown": "could not be read", "cause": <the file, the line, the words>}`. To a guard it is unknown, as [UNKNOWN_FACT] is.
 */
fun unreadable(cause: String): Datum = Datum.Fields(mapOf(UNKNOWN to Datum.Text(NOT_READ), CAUSE to Datum.Text(cause)))

/** Whether [value], as a judgement's `observed` writes it, is a fact that was unknown — not supplied, or could not be read. */
fun isUnknown(value: Datum): Boolean = value is Datum.Fields && UNKNOWN in value.fields

/** The cause [value] carries when it is a fact that could not be read ([unreadable]); null for any other. */
fun causeOf(value: Datum): String? = ((value as? Datum.Fields)?.takeIf { (it.fields[UNKNOWN] as? Datum.Text)?.value == NOT_READ }?.fields?.get(CAUSE) as? Datum.Text)?.value

private const val UNKNOWN = "unknown"
private const val CAUSE = "cause"
private const val NOT_READ = "could not be read"
