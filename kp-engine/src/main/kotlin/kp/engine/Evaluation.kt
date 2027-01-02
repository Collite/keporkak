package kp.engine

import kp.model.utc
import kp.rules.Comparison
import kp.rules.FactCall
import kp.rules.Kind
import kp.rules.Literal
import kp.rules.MessageClass
import kp.rules.MessageField
import kp.rules.Operator
import kp.rules.PoolFile
import kp.rules.ReplyField
import kp.rules.Requirement
import kp.rules.Robot
import kp.rules.RuleSet
import kp.rules.Scope
import kp.rules.Source
import kp.rules.Value
import kp.rules.duration
import java.math.BigDecimal
import kotlin.time.DurationUnit

/**
 * One judgement's reading of the rules (contracts.md §4.1): requirements and values against the context, the state
 * and the table of facts. It remembers every fact it read and which the table did not supply, and the counters the
 * judgement has moved so far.
 */
internal class Evaluation(val rules: RuleSet, val state: State, val context: Context, private val facts: Facts, val robot: Robot? = null) {
    val observed = LinkedHashMap<String, Datum>()
    val unsupplied = LinkedHashSet<FactRef>()
    /** Counter → its new value, for every counter this judgement moved. */
    val moved = LinkedHashMap<String, Long>()
    /**
     * KP S5.10 T5 (D-432): the message is the Deputy's act for the Admin and `engagement.yaml:for_the_admin` admitted it — it stands
     * over "who may send" and over `{signed: bora}`, and over nothing else; a reserved kind is never so admitted.
     */
    var forTheAdmin: Boolean = false
    /** KP S5.10 T1, T4, T5: the observed fields of the item a delegation's pattern is read against, `{item: …}`; null outside one. */
    var item: ((kp.rules.ItemField) -> Datum?)? = null

    /** The first of [requirements] that fails, evaluated in order; null when none does. */
    fun firstFailure(requirements: List<Requirement>): Requirement? = requirements.firstOrNull { !holds(it) }

    fun holds(requirement: Requirement, blocks: Boolean = true): Boolean = when (requirement) {
        is Requirement.Fact -> compare(fact(requirement.fact), requirement.comparison)
        is Requirement.Arg -> compare(arg(requirement.name), requirement.comparison)
        is Requirement.Message -> compare(field(requirement.field), requirement.comparison)
        is Requirement.Reply -> compare(reply(requirement.field), requirement.comparison)
        is Requirement.Counter -> compare(Datum.of(counter(requirement.name)), requirement.comparison)
        is Requirement.Attest -> requirement.name in attested()
        is Requirement.Signed -> (context.message?.signed == true && context.message.from == requirement.signer) || (forTheAdmin && requirement.signer == BORA)
        is Requirement.Item -> compare(item?.invoke(requirement.field), requirement.comparison)
        is Requirement.Operation -> context.operation == requirement.operation && context.ok == (requirement.outcome == kp.rules.Outcome.OK)
        is Requirement.Any -> requirement.items.any { holds(it, blocks) }
        is Requirement.Not -> !holds(requirement.item, blocks)
        is Requirement.Always -> requirement.holds
        // A block that names a block is refused when the rules load (Amendment 9); here it is never followed.
        is Requirement.Holds -> blocks && rules.engagement.blocks[requirement.block]?.all { holds(it, blocks = false) } == true
    }

    /** What the sender attested: `args.attest`. */
    fun attested(): List<String> = (context.args.fields["attest"] as? Datum.Items)?.items?.mapNotNull { (it as? Datum.Text)?.value }.orEmpty()

    /** No comparison: "is true" (an arg: "present and not empty"). A value that is unknown never compares. */
    private fun compare(actual: Datum?, comparison: Comparison?): Boolean {
        if (actual == null) return false
        if (comparison == null) return truthy(actual)
        val expected = value(comparison.value) ?: return false
        return when (comparison.operator) {
            Operator.EQ -> same(actual, expected)
            Operator.NE -> !same(actual, expected)
            Operator.IN -> member(actual, expected)
            Operator.GT -> order(actual, expected)?.let { it > 0 } == true
            Operator.GTE -> order(actual, expected)?.let { it >= 0 } == true
            Operator.LT -> order(actual, expected)?.let { it < 0 } == true
            Operator.LTE -> order(actual, expected)?.let { it <= 0 } == true
        }
    }

    /** A value (contracts.md §4.1, §4.8), or null when it is unknown. */
    fun value(value: Value): Datum? = when (value) {
        is Value.Constant -> literal(value.literal)
        is Value.Items -> value.items.map { value(it) ?: return null }.let(Datum::Items)
        is Value.Fields -> value.fields.mapValues { value(it.value) ?: return null }.let(Datum::Fields)
        is Value.Cap -> rules.engagement.caps[value.name]?.let(::literal)
        is Value.Gauge -> gauge(value.name)?.let { Datum.of(it) }
        is Value.Arg -> arg(value.path)
        is Value.Fact -> fact(value.fact)
        is Value.Message -> field(value.field)
        is Value.Reply -> reply(value.field)
        is Value.Pool -> pool(value.file, value.path)
        is Value.Engagement -> rules.engagement.values[value.path]?.let(::literal)
        // In a robot's rule, its own thresholds (contracts.md §8); elsewhere, those of the robot file of the kind's sender.
        is Value.Robot -> (robot ?: senderRobot())?.thresholds?.get(value.threshold)?.let(::literal)
        // A field of what triggered a robot's rule — its seat, stage, sender, or a path into its `args`.
        is Value.Trigger -> value.path.split('.').fold(context.trigger as Datum?) { at, key -> (at as? Datum.Fields)?.fields?.get(key) }
    }

    private fun arg(path: String): Datum? = path.split('.').fold(context.args as Datum?) { at, key -> (at as? Datum.Fields)?.fields?.get(key) }

    private fun field(field: MessageField): Datum? = context.message?.let {
        when (field) {
            MessageField.BY -> Datum.Text(it.by)
            // KP S5.10 T5 (D-432): the Deputy's act for the Admin is read as his — "for the Admin" — by the kind's own guard.
            MessageField.FROM -> Datum.Text(if (forTheAdmin) BORA else it.from)
            MessageField.TO -> Datum.Text(it.to)
            MessageField.STAGE -> it.stage?.let(Datum::Text)
            MessageField.THREAD -> Datum.Text(it.thread)
        }
    }

    private fun reply(field: ReplyField): Datum? = context.replyTo?.let {
        Datum.Text(when (field) {
            ReplyField.KIND -> it.kind
            ReplyField.CLASS -> if (context.replyHeld) heldClass(it)?.name ?: return null else it.messageClass
            ReplyField.FROM -> it.from
            ReplyField.TO -> it.to
        })
    }

    /** A held message has no class on the log yet: the one it would go under now, read in its own context. */
    private fun heldClass(held: Delivery): MessageClass? = rules.kinds[held.kind]?.let { kind ->
        classOf(rules, kind, Evaluation(rules, state, heldContext(held), facts, robot).also { observed.putAll(it.observed); unsupplied.addAll(it.unsupplied) })
    }

    fun heldContext(held: Delivery) = Context(kp.rules.Event.MESSAGE, held.kind, held.view(), held.re?.let(state.delivered::get))

    /** `{roster: …}` and `{budget: …}` from their one file; `{office: …}` from this office's entry — the office in the message's id. */
    private fun pool(file: PoolFile, path: String): Datum? {
        val entries = rules.pool.values[file].orEmpty()
        val entry = if (file != PoolFile.OFFICE) entries.singleOrNull() else {
            val office = context.message?.id?.removePrefix("m-")?.substringBefore('-')
            entries.getOrNull(rules.pool.offices.keys.indexOf(office))
        }
        return entry?.get(path)?.let(::literal)
    }

    /** A `{robot: …}` outside a robot names a threshold of the robot file of the kind's own sender (contracts.md §4.1). */
    private fun senderRobot() = context.message?.from?.let { from -> rules.robots.values.firstOrNull { roleOwns(it.role, from) } }

    /** A counter of the kind's scope, as the state has it plus what this judgement moved. */
    fun counter(name: String): Long = moved[name] ?: state.counter(counterSubject(name) ?: "", name)

    fun count(name: String) { moved[name] = counter(name).inc() }

    private fun counterSubject(name: String): String? = when (rules.lifecycle.counters[name]?.scope) {
        Scope.SEAT -> (context.args.fields["seat"] as? Datum.Text)?.value ?: context.message?.from
        Scope.EFFORT -> context.stage?.substringBefore('/')
        else -> context.stage
    }

    /** A fact's value: from the state when its source is exactly L, from the table otherwise; null when unknown. */
    fun fact(call: FactCall): Datum? {
        val params = call.params.mapValues { (_, param) -> value(param) }
        val ref = FactRef(call.name, params.mapValues { it.value ?: Datum.Null })
        val known = params.values.none { it == null }
        val value = when {
            !known -> null
            answeredByEngine(call.name) -> Answers(this).answer(ref)
            else -> facts[ref]
        }
        if (value == null) unsupplied += ref
        // KP S6.7 T1: an unknown its reader said why of keeps the cause beside "unknown"; its value to the guard is the same.
        observed.putIfAbsent(ref.toString(), value ?: facts.cause(ref)?.let(::unreadable) ?: UNKNOWN_FACT)
        return value
    }

    fun answeredByEngine(name: String): Boolean = rules.vocabulary.facts[name]?.sources == setOf(Source.L)

    /**
     * KP S5.8 T6: the position of [gauge] in force at this judgement — looked up by scope for the judgement's phase ([phaseFor]) —
     * which the judgement's record names among what it observed, `gauge <name>`.
     */
    fun seen(gauge: String): Seen = phaseFor(rules, gauge, context.stage).let { phase -> positionOf(rules, gauge, phase, handedOverOf(state, phase)) }.also { seen ->
        observed.putIfAbsent(seenKey(gauge), Datum.Text(seen.toString()))
    }

    /**
     * KP S5.8 T5, T11: `{gauge: <name>}` — the limit in the position in force: where the cap decides, the table's value; where the
     * budget does, its ceiling for this judgement's subject — the start and what was added to it. Null for no gauge of a limit.
     */
    fun gauge(name: String): Long? {
        val gauge = rules.engagement.gauges[name] ?: return null
        val limit = limitAt(gauge, seen(name)) ?: return null
        if (limit.decides == kp.rules.Decides.CAP) return limit.value.toLong()
        val budget = (gauge.sets as? kp.rules.GaugeSets.Limit)?.budget?.let(rules.engagement.budgets::get) ?: return limit.value.toLong()
        val subject = subjectOf(budget, context.stage, seat()) ?: return limit.value.toLong()
        return budgeting().ceiling(budget.name, subject) ?: limit.value.toLong()
    }

    /**
     * KP S5.8 T11: what is left of [name] for this judgement's subject, as the gauge that sets its limit says it (the fact `budget.left`);
     * null for a budget the rules do not name, one only counted, or one kept for a stage in a judgement about none.
     */
    fun left(name: String): Long? {
        val budget = rules.engagement.budgets[name] ?: return null
        gaugeOfBudget(rules, name)?.let { seen(it.name) }
        val subject = subjectOf(budget, context.stage, seat()) ?: return null
        return budgeting().limitLeft(name, subject)
    }

    /** The seat a budget of seats is kept for in this judgement: the message's `seat`, the trigger's, else the sender. */
    private fun seat(): String? = (context.args.fields[SEAT] as? Datum.Text)?.value ?: (context.trigger.fields[SEAT] as? Datum.Text)?.value ?: context.message?.from

    /** The budgets as this judgement reads them: on the company's local day of `now`. */
    private fun budgeting(): Budgeting {
        val now = (fact(FactCall(NOW, emptyMap())) as? Datum.Text)?.value ?: state.at ?: EPOCH_DAY
        return Budgeting(rules, state, localDay(now, zoneOf(fact(FactCall(CLOCK_ZONE, emptyMap())))))
    }
}

private const val SEAT = "seat"
/** KP S5.8: the day a judgement with no `now` reads. */
private const val EPOCH_DAY = "1970-01-01T00:00:00Z"

/**
 * A kind's class, in contracts.md §4.2's order: its first case that holds; else the class the profile in force gives
 * the kind; else its default. A profile's word that is not a class (`queue`) leaves the default.
 */
internal fun classOf(rules: RuleSet, kind: Kind, evaluation: Evaluation): MessageClass {
    kind.classRule.cases.firstOrNull { evaluation.holds(it.condition) }?.let { return it.messageClass }
    // KP S5.8 T4, T6: the profile in force is the position of the gauge of classes — "what the Admin approves" — at this judgement.
    val gauge = classesGauge(rules) ?: return kind.classRule.default
    val values = (gauge.positions[evaluation.seen(gauge.name).position] as? kp.rules.GaugePosition.Classes)?.values
    val preset = (values?.get(kind.name) as? Literal.Text)?.value
    return MessageClass.entries.firstOrNull { it.name == preset } ?: kind.classRule.default
}

/** A role owns a sender when the sender is the role, or a seat of it: `<role>-<n or office>` (contracts.md §1). */
internal fun roleOwns(role: String, sender: String): Boolean = sender == role || sender.startsWith("$role-")

internal fun literal(literal: Literal): Datum = when (literal) {
    is Literal.Text -> Datum.Text(literal.value)
    is Literal.Number -> Datum.Number(literal.value)
    is Literal.Bool -> Datum.Bool(literal.value)
    Literal.Null -> Datum.Null
}

internal fun truthy(value: Datum): Boolean = when (value) {
    is Datum.Bool -> value.value
    is Datum.Number -> value.value.signum() != 0
    is Datum.Text -> value.value.isNotEmpty()
    is Datum.Items -> value.items.isNotEmpty()
    is Datum.Fields -> value.fields.isNotEmpty()
    Datum.Null -> false
}

/**
 * Two sets are the same set (contracts.md §4.1); a duration is the same as another of its length, or as a number of
 * seconds — `0s` is `0` (§4.4); anything else is the same value.
 */
private fun same(actual: Datum, expected: Datum): Boolean = when {
    actual is Datum.Items && expected is Datum.Items -> actual.items.toSet() == expected.items.toSet()
    actual == expected -> true
    actual is Datum.Text || expected is Datum.Text -> seconds(actual)?.let { left -> seconds(expected)?.let { left.compareTo(it) == 0 } } == true
    else -> false
}

/** For a set, every member is in the value; for one value, it is one of the value's. */
private fun member(actual: Datum, expected: Datum): Boolean {
    val values = (expected as? Datum.Items)?.items ?: return false
    return if (actual is Datum.Items) actual.items.all { it in values } else actual in values
}

/** Numbers as numbers, durations as durations (`24h`, a number is seconds), times as times, text as text; else no order. */
private fun order(actual: Datum, expected: Datum): Int? {
    if (actual is Datum.Number && expected is Datum.Number) return actual.value.compareTo(expected.value)
    val (left, right) = listOf(actual, expected).map(::seconds)
    if (left != null && right != null && (actual is Datum.Text || expected is Datum.Text)) return left.compareTo(right)
    if (actual is Datum.Text && expected is Datum.Text) {
        val (from, to) = listOf(actual.value, expected.value).map { runCatching { utc(it) }.getOrNull() }
        if (from != null && to != null) return from.compareTo(to)
        return actual.value.compareTo(expected.value)
    }
    return null
}

private fun seconds(value: Datum): BigDecimal? = when (value) {
    is Datum.Number -> value.value
    is Datum.Text -> duration(value.value)?.let { BigDecimal.valueOf(it.toDouble(DurationUnit.SECONDS)) }
    else -> null
}
