package kp.engine

import kp.rules.Action
import kp.rules.Destination
import kp.rules.Intercept
import kp.rules.MessageClass
import kp.rules.Requirement
import kp.rules.Robot
import kp.rules.RobotTrigger
import kp.rules.RuleSet

/**
 * What a robot's rule sends (contracts.md §8): through the mailroom like any seat's message, from the robot's [role],
 * `by: robot:<rule>`. [to] and [args] are resolved — they may come from the trigger. A send that answers a message is
 * [re] it, and is about its [stage].
 */
data class RobotSend(val rule: String, val role: String, val kind: String, val to: String?, val args: Map<String, Datum>, val re: String?, val stage: String?)

/** A robot's `{wake: <mode>}`: its own seat, in one of its persona's modes — it reaches nobody else. */
data class RobotWake(val rule: String, val role: String, val mode: String)

/**
 * An arriving message a robot takes instead of its addressee (contracts.md §2.2 `held`, §8): [by] the rule, [until]
 * what releases it. One the Deputy holds waits for Bora — it gets a [ticket] — and one QA's queue holds waits for QA.
 */
data class RobotHold(val by: String, val until: String, val ticket: Boolean, val messageClass: MessageClass?, val role: String = "")

/**
 * S5.4 T5 (architecture.md §10.2): a robot's rule kept back — its `if` holds and a requirement of its `wait:` fails: HOLD, the
 * rule and that requirement as a refusal names one. Nothing of the rule is done; the mailroom writes no `held` for it before S5.6.
 */
data class RobotWait(val rule: String, val requirement: String, val failed: Datum, val role: String = "")

/**
 * What the robots do with one trigger: the rules that fired, in order, their sends and wakes; for an arrival, whether a
 * robot keeps the message; for a [Trigger.Release], the held messages to deliver now, in order.
 */
class Reaction internal constructor(
    val fired: List<String>,
    val sends: List<RobotSend>,
    val wakes: List<RobotWake>,
    val held: RobotHold?,
    val released: List<String>,
    /** Every fact the robots read, by [FactRef]'s written form. */
    val observed: Map<String, Datum>,
    /** S5.4 T5: the rules kept back by their `wait:`, in order; none on master. */
    val waits: List<RobotWait> = emptyList(),
    /** KP S5.5 T3: what the rules that acted spend, in order — one unit each; the mailroom writes their `budget` records ([Engine.spent]). */
    val spends: List<BudgetAsk> = emptyList(),
) {
    val isEmpty: Boolean get() = fired.isEmpty() && held == null && released.isEmpty()

    override fun toString(): String = "Reaction(fired=$fired, sends=$sends, wakes=$wakes, held=$held, released=$released)"

    internal companion object {
        val NONE = Reaction(emptyList(), emptyList(), emptyList(), null, emptyList(), emptyMap())
    }
}

/**
 * The engine applied to the robots' files (architecture.md §1): each active robot's rules that [trigger] fires —
 * read with the same evaluator and requirement forms as the guard's, `{robot: …}` from the robot's own thresholds —
 * and what they keep and let go. A rule `for: persona` is never read.
 */
internal class Reacting(
    private val rules: RuleSet, private val state: State, private val trigger: Trigger, private val facts: Facts,
    /** For an arrival a queue takes, the table about its last job's stage ([queued]): what its `next_when` reads (S4.18 B1). */
    private val queued: Facts? = null,
) {
    private val context = Context.ofRobots(trigger, state)
    private val observed = LinkedHashMap<String, Datum>()

    private fun evaluation(robot: Robot) = Evaluation(rules, state, context!!, facts, robot)

    private fun Evaluation.active(robot: Robot): Boolean = holds(robot.activeWhen).also { observed.putAll(this.observed) }

    /** KP S5.6 T7: [Engine.kept] — the robot's rule [id] done when its `wait:` holds now, its `if` read when it was kept; else null. */
    fun kept(id: String): Reaction? {
        context ?: return null
        val robot = rules.robots.values.firstOrNull { robot -> robot.rules.any { it.id == id } } ?: return null
        val rule = robot.rules.single { it.id == id }
        val evaluation = evaluation(robot)
        if (evaluation.firstFailure(rule.wait) != null) return null
        val sends = ArrayList<RobotSend>()
        val wakes = ArrayList<RobotWake>()
        val spends = ArrayList<BudgetAsk>()
        rule.then.forEach { action ->
            when (action) {
                is Action.Send -> sends += RobotSend(rule.id, robot.role, action.kind, (evaluation.value(action.to) as? Datum.Text)?.value,
                    filled(action.args.mapValues { evaluation.value(it.value) ?: Datum.Null }, context.stage), context.message?.id, context.stage)
                is Action.Wake -> wakes += RobotWake(rule.id, robot.role, action.mode)
                is Action.Spend -> ask(action.budget, rule.id)?.let { spends += it }
            }
        }
        return Reaction(listOf(rule.id), sends, wakes, null, emptyList(), evaluation.observed.toMap(), spends = spends)
    }

    fun run(): Reaction {
        context ?: return Reaction.NONE
        if (trigger is Trigger.Release) return freed(trigger)
        val fired = ArrayList<String>()
        val sends = ArrayList<RobotSend>()
        val wakes = ArrayList<RobotWake>()
        val waits = ArrayList<RobotWait>()
        val spends = ArrayList<BudgetAsk>()
        rules.robots.values.forEach { robot ->
            val evaluation = evaluation(robot)
            if (!evaluation.active(robot)) return@forEach
            robot.rules.filter { !it.forPersona && hears(it.on!!) }.forEach { rule ->
                val failure = evaluation.firstFailure(rule.condition)
                observed.putAll(evaluation.observed)
                if (failure != null) return@forEach
                // S5.4 T5: all of its `if` holds; a failing `wait` keeps it back — HOLD, nothing of it done.
                evaluation.firstFailure(rule.wait)?.let { kept ->
                    observed.putAll(evaluation.observed)
                    waits += RobotWait(rule.id, render(kept), form(kept), robot.role)
                    return@forEach
                }
                fired += rule.id
                rule.then.forEach { action ->
                    when (action) {
                        is Action.Send -> sends += RobotSend(rule.id, robot.role, action.kind, (evaluation.value(action.to) as? Datum.Text)?.value,
                            filled(action.args.mapValues { evaluation.value(it.value) ?: Datum.Null }, context.stage), context.message?.id, context.stage)
                        is Action.Wake -> wakes += RobotWake(rule.id, robot.role, action.mode)
                        is Action.Spend -> ask(action.budget, rule.id)?.let { spends += it }
                    }
                }
                observed.putAll(evaluation.observed)
            }
        }
        val held = (trigger as? Trigger.Arrival)?.let { keeps(sends) }
        return Reaction(fired, sends, wakes, held, emptyList(), observed.toMap(), waits, spends)
    }

    /** KP S5.5 T3: one unit of [budget] the rule [rule] spends — for the stage it heard of, the seat it names, or the office. */
    private fun ask(budget: String, rule: String): BudgetAsk? {
        val seat = (context!!.trigger.fields[SEAT] as? Datum.Text)?.value ?: context.message?.from
        val subject = rules.engagement.budgets[budget]?.let { subjectOf(it, context.stage, seat) } ?: return null
        return BudgetAsk(budget, subject, ONE, rule)
    }

    /**
     * Whether [robot]'s queue would hand over the next request now, its last job [job] (S4.18 B1): that job waits no more — a
     * wait as the engine has it — and the queue's `next_when` holds in the job's own context, read from [queued]. With no
     * such table, not: the request is held, and [freed] asks.
     */
    private fun free(robot: Robot, job: String): Boolean {
        val table = queued ?: return false
        if (job in Engine(rules).waits(state)) return false
        val asked = Context.ofRobots(Trigger.Release(robot.role, job), state) ?: return false
        val evaluation = Evaluation(rules, state, asked, table, robot)
        return evaluation.holds(checkNotNull(robot.queue).nextWhen).also { observed.putAll(evaluation.observed) }
    }

    /** Whether a rule's `on` is this trigger (contracts.md §8). */
    private fun hears(on: RobotTrigger): Boolean = hears(on, trigger, context)

    /**
     * Whether an active robot takes the arriving message (contracts.md §8), asked in their order: the lowest `order:` first
     * (Amendment 45; D-118), as the rule set keeps them.
     * Its queue takes a request of a kind the queue orders that is addressed to the robot's role, held `by` the queue's own
     * id, unless it would let it go in the same arrival (S4.18 T5, B1; contracts.md §2.2 "For S4.18", Amendment 87): none
     * waits before it, and the queue has handed over no job — or the last one waits no more and its `next_when` holds, read
     * from [queued], the table about that job's stage, as [freed] reads it. Such a request is not held: it is the queue's
     * still, no robot after it keeps it, and it goes to its addressee. One held is handed over by [freed]; its `held` record
     * names what releases it — the `next_when` of the last job handed over, about that job's stage.
     * Its `intercepts` — a
     * kind, or a class and an addressee — route the message to the robot, which holds it when its rules answer the
     * asker with a kind addressed back to the asker (`to: {re: from}`, as DEP-1 says: send it "to the asker"); a message a robot
     * intercepts and answers otherwise goes on to its addressee.
     */
    private fun keeps(sends: List<RobotSend>): RobotHold? {
        val message = context!!.message!!
        val kind = rules.kinds[message.kind] ?: return null
        rules.robots.values.forEach { robot ->
            val evaluation = evaluation(robot)
            if (!evaluation.active(robot)) return@forEach
            val queue = robot.queue
            if (queue != null && message.kind in queue.order && roleOwns(robot.role, message.to)) {
                val job = handedOver(state, robot)
                if (state.held.values.none { it.by == ROBOT + queue.id } && (job == null || free(robot, job))) return null
                val about = job?.let(state.delivered::get)?.stage
                return RobotHold(ROBOT + queue.id, releasedBy(queue.nextWhen) + (about?.let { "($STAGE=$it)" } ?: ""), ticket = false, classOf(rules, kind, evaluation), robot.role)
            }
            val messageClass = classOf(rules, kind, evaluation).also { observed.putAll(evaluation.observed) }
            val intercepted = robot.intercepts.any { intercept ->
                when (intercept) {
                    is Intercept.Kind -> intercept.name == message.kind
                    is Intercept.ClassTo -> intercept.messageClass == messageClass && intercept.to == message.to
                }
            }
            // KP S5.10 T4: a robot always active intercepts only while its `intercept_when` holds.
            if (!intercepted || (robot.interceptWhen != null && !evaluation.holds(robot.intercepting).also { observed.putAll(evaluation.observed) })) return@forEach
            val answer = sends.firstOrNull { it.role == robot.role && rules.kinds[it.kind]?.to is Destination.Reply } ?: return@forEach
            return RobotHold(ROBOT + answer.rule, releasedBy(robot.intercepting), ticket = true, messageClass, robot.role)
        }
        return null
    }

    /**
     * The messages the robot of [asked] keeps whose holding has ended, in the order to deliver them. What its
     * `intercepts` took is released, in the order it was held, once the robot is no longer active. Its queue hands
     * over one request at a time: none while the last one handed over still waits for its answer — a wait as the engine
     * has it, so none about a stage that has ended — none until its `next_when` holds for that last one; then the first
     * waiting by the queue's order of kinds, then first come.
     */
    private fun freed(asked: Trigger.Release): Reaction {
        val robot = rules.robots[asked.robot] ?: return Reaction.NONE
        val evaluation = evaluation(robot)
        val queueIds = setOfNotNull(robot.queue?.let { ROBOT + it.id })
        val ruleIds = robot.rules.map { ROBOT + it.id }.toSet()
        val held = state.held.filterValues { it.by in ruleIds || it.by in queueIds }
        val intercepted = held.filterValues { it.by in ruleIds }.keys.toList()
        val released = ArrayList<String>()
        // KP S5.10 T4: let go once what keeps it — `intercept_when`, else `active_when` — no longer holds.
        if (intercepted.isNotEmpty() && !evaluation.holds(robot.intercepting).also { observed.putAll(evaluation.observed) }) released += intercepted
        val queue = robot.queue
        val waiting = held.filterValues { it.by in queueIds }.keys.toList()
        if (queue != null && waiting.isNotEmpty()) {
            val job = asked.job
            // The waits as the engine has them (contracts.md §2.2, Amendments 57 and 63): a job about a stage that has ended waits no more.
            val free = job == null || (job !in Engine(rules).waits(state) && evaluation.holds(queue.nextWhen))
            observed.putAll(evaluation.observed)
            if (free) waiting.sortedBy { id -> state.pending[id]?.kind?.let(queue.order::indexOf) ?: Int.MAX_VALUE }.firstOrNull()?.let { released += it }
        }
        return Reaction(emptyList(), emptyList(), emptyList(), null, released, observed.toMap())
    }

    /** What a `held` record names as ending it: the machine the requirement reads (`presence`), or the first fact it reads. */
    private fun releasedBy(requirement: Requirement): String = facts(requirement).firstOrNull()?.let { machineRead(it) ?: it } ?: render(requirement)

    private fun facts(requirement: Requirement): List<String> = when (requirement) {
        is Requirement.Fact -> listOf(requirement.fact.name)
        is Requirement.Any -> requirement.items.flatMap(::facts)
        is Requirement.Not -> facts(requirement.item)
        else -> emptyList()
    }
}

/** Whether a robot rule's `on` is [trigger], in its robots' [context] (contracts.md §8): what [Reacting] reads a rule for, and [RobotNeeds] collects it for. */
internal fun hears(on: RobotTrigger, trigger: Trigger, context: Context?): Boolean = when (on) {
    is RobotTrigger.Fact -> trigger is Trigger.Changed && trigger.fact == on.name
    is RobotTrigger.Delivered -> trigger is Trigger.Delivered && context?.kind == on.kind
    is RobotTrigger.Arrives -> trigger is Trigger.Arrival && context?.kind == on.kind
    is RobotTrigger.Expired -> trigger is Trigger.Expiry && context?.kind == on.kind
    is RobotTrigger.Presence -> trigger is Trigger.Presence && trigger.state == on.state
    is RobotTrigger.Operation -> trigger is Trigger.Result && trigger.operation == on.operation && trigger.ok == (on.outcome == kp.rules.Outcome.OK)
}

/**
 * The facts [Reacting] may read and the table must supply, found by reading the robots' files: each active robot's
 * `active_when`, and the guards and the sends of **only the rules that hear the trigger** (S4.28 T5, contracts.md §4.4, §8,
 * Amendment 108) — [Reacting] reads no other; a report about no stage asks no fact for a rule that does not hear it.
 */
internal class RobotNeeds(private val rules: RuleSet, private val state: State, private val trigger: Trigger) {
    /** KP S5.6 T7: what the robot's rule [id] kept back reads when it is tried once more — its `wait:`, and what its sends carry. */
    fun kept(id: String): List<Need> {
        val context = Context.ofRobots(trigger, state) ?: return emptyList()
        val robot = rules.robots.values.firstOrNull { robot -> robot.rules.any { it.id == id } } ?: return emptyList()
        val rule = robot.rules.single { it.id == id }
        val reading = Needs(rules, state, context, robot)
        rule.wait.forEach(reading::requirement)
        rule.then.filterIsInstance<Action.Send>().forEach { send -> (send.args.values + send.to).forEach(reading::value) }
        return (listOf(Need(NOW, emptyMap())) + reading.needs).distinct()
    }

    fun collect(): List<Need> {
        val context = Context.ofRobots(trigger, state) ?: return emptyList()
        val needs = LinkedHashSet<Need>()
        needs += Need(NOW, emptyMap())
        rules.robots.values.forEach { robot ->
            val reading = Needs(rules, state, context, robot)
            reading.requirement(robot.activeWhen)
            robot.interceptWhen?.let(reading::requirement)
            when (trigger) {
                // A queue's next_when is asked of the last job it handed over, and not before it has handed one over (S4.18 T5).
                is Trigger.Release -> robot.queue?.takeIf { trigger.job != null }?.let { reading.requirement(it.nextWhen) }
                else -> robot.rules.filter { !it.forPersona && hears(it.on!!, trigger, context) }.forEach { rule ->
                    rule.condition.forEach(reading::requirement)
                    // KP S5.6 T2: and what its `wait:` reads.
                    rule.wait.forEach(reading::requirement)
                    rule.then.filterIsInstance<Action.Send>().forEach { send -> (send.args.values + send.to).forEach(reading::value) }
                }
            }
            if (trigger is Trigger.Arrival) rules.kinds[trigger.message.kind]?.let(reading::classCases)
            needs += reading.needs
        }
        return needs.toList()
    }
}

/**
 * For an arrival a robot's queue would take once it has handed over a job (S4.18 B1): the [Trigger.Release] that asks about
 * that job — whose needs the mailroom collects about the job's stage, as when the queue lets one go, and hands to `react` as `queued`.
 */
internal fun queued(rules: RuleSet, state: State, trigger: Trigger): Trigger.Release? {
    val message = (trigger as? Trigger.Arrival)?.message ?: return null
    return rules.robots.entries.firstNotNullOfOrNull { (file, robot) ->
        robot.queue?.takeIf { message.kind in it.order && roleOwns(robot.role, message.to.value) } ?: return@firstNotNullOfOrNull null
        handedOver(state, robot)?.let { job -> Trigger.Release(file, job) }
    }
}

/** The robots holding something, each with the last request its queue handed over: what [Trigger.Release] asks about. */
internal fun holders(rules: RuleSet, state: State): List<Trigger.Release> = rules.robots.mapNotNull { (file, robot) ->
    val ids = robot.rules.map { ROBOT + it.id } + listOfNotNull(robot.queue?.let { ROBOT + it.id })
    if (state.held.values.none { it.by in ids }) return@mapNotNull null
    Trigger.Release(file, handedOver(state, robot))
}

/** The last request [robot]'s queue handed over: the last delivered of a kind it orders, to the robot's role; none before the first. */
private fun handedOver(state: State, robot: kp.rules.Robot): String? =
    robot.queue?.let { queue -> state.delivered.values.lastOrNull { it.kind in queue.order && roleOwns(robot.role, it.to) }?.id }

private const val ROBOT = "robot:"
/** The parameter a queue's `held` record names the last job's stage by. */
private const val STAGE = "stage"

/** KP S5.5 T3: the field of a trigger that names a seat. */
private const val SEAT = "seat"
/** KP S5.5 T3: a robot's rule spends one unit when it acts. */
private val ONE = java.math.BigInteger.ONE.toLong()
