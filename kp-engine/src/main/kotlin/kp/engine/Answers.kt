package kp.engine

import kp.model.utc
import kp.rules.FactCall
import kp.rules.duration
import kp.rules.roleOf

/**
 * The facts whose source is exactly L (contracts.md §4.4): the engine answers them itself, from the folded state.
 * Null is unknown — a fact this state cannot answer.
 */
internal class Answers(private val evaluation: Evaluation) {
    private val state = evaluation.state
    private val context = evaluation.context
    private val machines = Machines(evaluation.rules, state)

    fun answer(ref: FactRef): Datum? {
        fun param(name: String): String? = (ref.params[name] as? Datum.Text)?.value
        val stage = param("stage") ?: context.stage
        val thread = param("thread") ?: context.message?.thread
        return when (ref.name) {
            "stage.state" -> stage?.let { machines.state(STAGE_MACHINE, it) }?.let(Datum::Text)
            "phase.state" -> (param("phase") ?: stage?.let(::phaseOf))?.let { machines.state(PHASE_MACHINE, it) }?.let(Datum::Text)
            // KP S5.9 T3 (architecture.md §10.12): the phase before the one named — `P<n-1>` of its effort — has exited, which its exit
            // asked with its retro delivered (PHASE-01); the first phase of an effort, `P0`, has none before it.
            "phase.before_exited" -> param("phase")?.let(::beforeExited)
            // KP S5.9 T10 (D-428): the decision that stands unless overruled, which this message answers, is still open — delivered on
            // the company's day of now, and not reversed yet.
            "standing.open" -> context.message?.re?.let(::standingOpen)
            // KP S5.9 T11: the message's sender holds the role named — a seat of it, or the role itself as `kp as` speaks it.
            "sender.holds" -> param("role")?.let { role -> context.message?.from?.let { Datum.Bool(roleOwns(role, it)) } }
            // KP S5.9 T11: the phase named — else the stage's — was handed over: the state holds its handing over.
            "phase.handed_over" -> (param("phase") ?: stage?.let(::phaseOf))?.let { Datum.Bool(handedOverOf(state, it) != null) }
            "seat.state" -> param("seat")?.let { machines.state(SEAT_MACHINE, it) }?.let(Datum::Text)
            "seat.inbox_replayed" -> param("seat")?.let { Datum.Bool(state.unread(it).isEmpty()) }
            "bora.present" -> Datum.Bool(machines.state(PRESENCE_MACHINE, BORA) == PRESENT)
            "bora.absent_since" -> state.machine(PRESENCE_MACHINE, BORA)?.takeIf { it.state != PRESENT }?.let { Datum.Text(it.since) }
            "thread.hops" -> thread?.let { Datum.of(state.hops(it)) }
            "thread.state" -> thread?.let { machines.state(FLAG_MACHINE, it) }?.let(Datum::Text)
            "thread.open" -> thread?.let { Datum.Bool(machines.leaves(FLAG_MACHINE, machines.state(FLAG_MACHINE, it))) }
            "queue.names" -> stage?.let { queued(it) }
            "log.count" -> count(ref)
            "request.open" -> stage?.let { at -> param("kind")?.let { kind -> Datum.Bool(state.delivered.values.any { it.kind == kind && it.stage == at && it.id !in state.answered }) } }
            "review.open_blockers" -> stage?.let(::openBlockers)
            // How the stage's last push ended (contracts.md §4.4, Amendment 73): false before any.
            "project.push_conflict" -> stage?.let { Datum.Bool(state.pushes[it]?.conflict == true) }
            "project.push_settled" -> stage?.let { Datum.Bool(state.pushes[it]?.settled == true) }
            // How the stage's last conformance ended (contracts.md §7 "For S4.5", Amendment 118): false while none has ended, and after `failed`.
            "stage.probes_failed" -> stage?.let { Datum.Bool(state.conformances[it]?.probesFailed == true) }
            "refusals.today" -> param("seat")?.let { seat -> now()?.let { Datum.of(state.refusalsOn(seat, utc(it).toLocalDate().toString())) } }
            // A stage of any effort in an active state or `paused` (contracts.md §9 "For S4.34", Amendment 121): the set the swap's
            // performer is held by (`OfficeOperations.holding`). At T-106 the stage whose exit is judged is `exited`, and none of it; a
            // `merged` stage is in an active state, and in flight (review-079 B1).
            "office.work_in_flight" -> Datum.Bool(workInFlight())
            // KP S5.6 T4 (contracts.md §7 "For S5.6", Amendment 130): what the swap's performer waited for before, now the swap's
            // `wait:` — an operation in flight but the swap itself, and but a robot's wake kept for a seat that is not live.
            "office.operations_in_flight" -> Datum.Bool(operationsInFlight())
            // KP S5.6 T5: a job of the seat is open past its promised time — an `expired` record named it, and no `closed` since.
            "job.late" -> param("seat")?.let { seat -> Datum.Bool(state.openJobs(seat).any { it.late }) }
            // KP S5.5 T6 (D-415): whether [sender] may add to the budget — the Admin always, else a role its `tops_up` names.
            "budget.may_top_up" -> param("budget")?.let { name -> param("sender")?.let { sender -> Datum.Bool(mayTopUp(name, sender)) } }
            // KP S5.5 T6: what is left of the budget [sender] gives from when it adds to this one — its own of the table's `from`; unknown for none.
            "budget.giveable" -> param("budget")?.let { name -> param("sender")?.let { sender -> giveable(name, sender, stage) } }
            // KP S5.8 T11: what is left of the budget for the judgement's subject, as the gauge that sets its limit says it — where the
            // cap decides, the table's value less what was spent in the window.
            "budget.left" -> param("budget")?.let { name -> evaluation.left(name)?.let { Datum.of(it) } }
            // KP S5.10: a delegation, its act and its ledger (Delegating).
            in DELEGATION_FACTS -> Delegating(evaluation).answer(ref)
            else -> null
        }
    }

    /**
     * KP S5.9 T10: whether the copy [re] — a decision that stands until the company's day ends — was delivered on the company's day of
     * now, and no other message of this kind answered it yet; unknown with no such delivery, or no now.
     */
    private fun standingOpen(re: String): Datum? {
        val copy = state.delivered[re] ?: return null
        val now = now() ?: return null
        val zone = zoneOf(evaluation.fact(FactCall(CLOCK_ZONE, emptyMap())))
        val today = (evaluation.fact(FactCall(CLOCK_TODAY, emptyMap())) as? Datum.Text)?.value ?: localDay(now, zone)
        val answered = state.delivered.values.any { it.re == re && it.kind == context.kind && it.id != context.message?.id }
        return Datum.Bool(localDay(copy.at, zone) == today && !answered)
    }

    /** KP S5.9 T3: whether the phase before [phase] has exited — true for an effort's `P0`; unknown for no phase id. */
    private fun beforeExited(phase: String): Datum? {
        if (!PHASE_ID.matches(phase)) return null
        val n = phase.substringAfterLast("/P").toIntOrNull() ?: return null
        if (n == 0) return Datum.Bool(true)
        return Datum.Bool(machines.state(PHASE_MACHINE, "${phase.substringBeforeLast("/P")}/P${n.dec()}") == EXITED_PHASE)
    }

    /** KP S5.5 T6: the Admin may add to any budget the rules name; another sender, when a role it holds is one the budget's `tops_up` names. */
    private fun mayTopUp(name: String, sender: String): Boolean {
        val budget = evaluation.rules.engagement.budgets[name] ?: return false
        if (sender == BORA) return true
        val manager = budget.roles.firstOrNull()?.let(evaluation.rules.engagement.roles::get)?.reportsTo
        return budget.topsUp.any { role -> roleOwns(if (role == REPORTS_TO_WORD) manager ?: return@any false else role, sender) }
    }

    /** KP S5.5 T6: what is left of [sender]'s own of the budget it gives from when it adds to [name], on the company's day of `now`. */
    private fun giveable(name: String, sender: String, stage: String?): Datum? {
        val from = evaluation.rules.engagement.budgets[name]?.from?.let(evaluation.rules.engagement.budgets::get) ?: return null
        val subject = subjectOf(from, stage, sender) ?: return null
        val now = now() ?: return null
        val day = localDay(now, zoneOf(evaluation.fact(FactCall(CLOCK_ZONE, emptyMap()))))
        return Budgeting(evaluation.rules, state, day).left(from.name, subject)?.let { Datum.of(it) }
    }

    /** Whether a stage of any effort is in an active state of the lifecycle or `paused`: never unknown. */
    private fun workInFlight(): Boolean {
        val holding = evaluation.rules.lifecycle.activeStates.toSet() + PAUSED
        return state.machines[STAGE_MACHINE].orEmpty().values.any { it.state in holding }
    }

    /**
     * Whether an operation is in flight on this office (contracts.md §7, §4.4): any but `office.swap`, and but a robot's `seat.wake` of
     * a role — one that names no seat — while the mailroom keeps a wake for a seat of that role (KP S5.6 T3): it cannot be given,
     * and the start after the swap finds it again (S4.34, Amendment 121). Never unknown.
     */
    private fun operationsInFlight(): Boolean {
        val kept = state.holds.values.filter { it.by == MAILROOM_PARTY && it.source == KEPT_SOURCE }.mapNotNull { evaluation.rules.engagement.roleOf(it.id) }.toSet()
        return state.operations.any { flight ->
            val role = (flight.with.fields[ROLE_FIELD] as? Datum.Text)?.value
            flight.op != SWAP && !(flight.op == SEAT_WAKE_OP && SEAT_MACHINE !in flight.with.fields && role in kept)
        }
    }

    private fun now(): String? = (evaluation.fact(FactCall(NOW, emptyMap())) as? Datum.Text)?.value

    /**
     * In a signed queue (contracts.md §4.4, Amendment 12): the last signed delivery that carries `stages` names this
     * one. The wave was checked when that message was delivered; it is not checked again.
     */
    private fun queued(stage: String): Datum? {
        val queue = state.delivered.values.lastOrNull { it.signed && it.args.fields[STAGES] is Datum.Items } ?: return Datum.Bool(false)
        return Datum.Bool(Datum.Text(stage) in (queue.args.fields.getValue(STAGES) as Datum.Items).items)
    }

    /** The blocker ids of the last delivered message of the stage that carries blockers. */
    private fun openBlockers(stage: String): Datum {
        val last = state.delivered.values.lastOrNull { it.stage == stage && it.args.fields[BLOCKERS] is Datum.Items }
        val blockers = (last?.args?.fields?.get(BLOCKERS) as? Datum.Items)?.items.orEmpty()
        return Datum.Items(blockers.mapNotNull { (it as? Datum.Fields)?.fields?.get(ID) })
    }

    /** Deliveries of a kind in a scope (contracts.md §4.4): matching `where`, within `window`, after the last `since`. */
    private fun count(ref: FactRef): Datum? {
        val kind = (ref.params["kind"] as? Datum.Text)?.value ?: return null
        val scope = (ref.params["scope"] as? Datum.Text)?.value ?: STAGE_MACHINE
        // The seat a count by seat is about: the message's, else — a robot's rule on a reported fact, which has no message (S4.6,
        // Amendment 119: POOL-23's cap) — the seat the report names, else the sender.
        val seat = (context.args.fields[SEAT_MACHINE] as? Datum.Text)?.value ?: (context.trigger.fields[SEAT_MACHINE] as? Datum.Text)?.value ?: context.message?.from
        val scoped = state.delivered.values.filter {
            when (scope) {
                "seat" -> seat != null && (it.from == seat || it.to == seat || (it.args.fields[SEAT_MACHINE] as? Datum.Text)?.value == seat)
                "phase" -> it.stage?.let(::phaseOf) == context.stage?.let(::phaseOf)
                "effort" -> it.stage?.substringBefore('/') == context.stage?.substringBefore('/')
                "office" -> true
                else -> it.stage == ((ref.params["stage"] as? Datum.Text)?.value ?: context.stage)
            }
        }
        val since = when (val after = ref.params["since"]) {
            null -> scoped
            is Datum.Text -> scoped.drop(scoped.indexOfLast { it.kind == after.value }.inc())
            // `{wake: <mode>}` counts from the entity's last wake in that mode (contracts.md §4.4, Amendment 2): in a
            // robot's rule, the robot's own; elsewhere, any entity's last.
            is Datum.Fields -> {
                val mode = (after.fields[WAKE] as? Datum.Text)?.value ?: return null
                val marks = state.wakes.filterKeys { role -> evaluation.robot?.let { it.role == role } ?: true }.values.mapNotNull { it[mode] }
                val later = state.delivered.keys.drop(marks.maxOrNull() ?: 0).toSet()
                scoped.filter { it.id in later }
            }
            else -> return null
        }
        val window = ref.params["window"]?.let { (it as? Datum.Text)?.value?.let(::duration) ?: return null }
        val inWindow = if (window == null) since else {
            val now = now()?.let(::utc) ?: return null
            since.filter { !utc(it.at).isBefore(now.minusSeconds(window.inWholeSeconds)) }
        }
        val where = (ref.params["where"] as? Datum.Fields)?.fields.orEmpty()
        return Datum.of(inWindow.count { delivery -> delivery.kind == kind && where.all { (key, value) -> delivery.args.fields[key] == value } })
    }
}

internal fun phaseOf(stage: String): String = stage.substringBeforeLast('/')

/**
 * The machine a fact the engine answers is read from, when it is read from one: what a `held` record names as what ends it
 * (contracts.md §2.2, `held.until`: `presence`).
 */
internal fun machineRead(fact: String): String? = when (fact) {
    "stage.state" -> STAGE_MACHINE
    "phase.state", "phase.before_exited" -> PHASE_MACHINE
    "seat.state", "seat.inbox_replayed" -> SEAT_MACHINE
    "bora.present", "bora.absent_since" -> PRESENCE_MACHINE
    "thread.state", "thread.open" -> FLAG_MACHINE
    else -> null
}

internal const val NOW = "now"
/** KP S5.9 T3: the phase machine's last state. */
private const val EXITED_PHASE = "exited"
/** KP S5.10: the facts [Delegating] answers. */
private val DELEGATION_FACTS = setOf("delegation.of_act", "delegation.named", "delegation.in_force", "delegation.admits", "delegation.left", "delegation.reversals",
    "delegation.item_open", "delegation.asked_by_a_seat", "kind.reserved", "ledger.agreements_in_a_row")
internal const val BORA = "bora"
internal const val PRESENT = "present"
private const val STAGES = "stages"
private const val PAUSED = "paused"
private const val SWAP = "office.swap"
private const val SEAT_WAKE_OP = "seat.wake"
private const val ROLE_FIELD = "role"
private const val MAILROOM_PARTY = "mailroom"
private const val KEPT_SOURCE = "kept"
private const val BLOCKERS = "blockers"
private const val ID = "id"
private const val WAKE = "wake"

/** KP S5.5 T6: the word for "the spender's manager" in a budget's `tops_up`. */
private const val REPORTS_TO_WORD = "reports_to"
