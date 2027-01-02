package kp.engine

import kp.model.utc
import kp.rules.Allotment
import kp.rules.Budget
import kp.rules.BudgetScope
import kp.rules.Literal
import kp.rules.RuleSet
import kp.rules.Window
import java.math.BigDecimal
import java.time.ZoneId

/**
 * KP S5.5 T2 (contracts.md §2.2 "For S5.5", Amendment 131; architecture.md §10.3): one `budget` record a judgement writes — the
 * [budget] and the [subject] it is kept for, its [owner], and what the judgement saw: the [ceiling] in force, what is [left], whether
 * its [light] is on, the company's local [day]. [spent] units spent, [moved] units moved in or out, [with] the other side of a move —
 * null when the Admin added them; [reset] its day begun anew; [tokens] a turn's tokens booked to it. [lit]: the light went on in
 * this judgement — off before it, on after: the trigger, fired once. Null [ceiling] and [left]: a budget only counted.
 */
data class Spent(
    val budget: String, val subject: String, val owner: String, val ceiling: Long?, val left: Long?, val light: Boolean, val day: String,
    val rule: String?, val spent: Long = 0, val moved: Long = 0, val with: Pair<String, String>? = null, val reset: Boolean = false,
    val tokens: Long? = null, val lit: Boolean = false,
)

/** KP S5.5 T10: a budget as it stands now: its ceiling, what is left, its light, whose it is; null ceiling and left — only counted. */
data class BudgetNow(val ceiling: Long?, val left: Long?, val light: Boolean, val owner: String)

/** KP S5.5 T11 (D-460): a cap that is spent, as the budget it is: its name, its subject, its owner. */
data class SpentCap(val budget: String, val subject: String, val owner: String)

/** What a judgement asks of a budget, before it is read against the state: spend or move [units] of [budget] for [subject]. */
data class BudgetAsk(val budget: String, val subject: String, val units: Long, val rule: String?, val giver: String? = null, val tokens: Long? = null)

/** The subject of a budget kept for the office: one for all. */
const val OFFICE_SUBJECT = "office"

/**
 * KP S5.5 T2, T3, T6, T8: a judgement's budgets — what it spends, moves and starts again, each read against the state and the
 * records this judgement wrote before it. It decides nothing: no outcome changes by it, it only says what is left. [day] is the
 * company's local day of the judgement; [zone] reads a past record's day.
 */
internal class Budgeting(private val rules: RuleSet, private val state: State, private val day: String) {
    val entries = ArrayList<Spent>()

    /** [units] of [name] spent for [subject] by [rule]; a budget the rules do not name spends nothing. */
    fun spend(name: String, subject: String, units: Long, rule: String?, tokens: Long? = null): Spent? {
        val budget = rules.engagement.budgets[name] ?: return null
        val (ceiling, left, before) = standing(budget, subject)
        val after = left?.minus(units)
        return record(Spent(name, subject, owner(budget, subject), ceiling, after, light(ceiling, after), day, rule, spent = units, tokens = tokens), before)
    }

    /**
     * [units] moved to [name] for [subject]: given from [giver]'s own of the budget the table's `from` names — none when [giver] is
     * null, the Admin's signed act, who adds from nothing. Both records are written; units are moved, never made, but by him.
     */
    fun move(name: String, subject: String, units: Long, rule: String?, giver: String?): List<Spent> {
        val budget = rules.engagement.budgets[name] ?: return emptyList()
        val source = giver?.let { budget.from }?.let(rules.engagement.budgets::get)
        val from = source?.let { it.name to subjectFor(it, subject, giver) }
        val given = from?.let { (sourceName, sourceSubject) ->
            val (ceiling, left, before) = standing(source, sourceSubject)
            record(Spent(sourceName, sourceSubject, owner(source, sourceSubject), ceiling?.minus(units), left?.minus(units), light(ceiling?.minus(units), left?.minus(units)),
                day, rule, moved = -units, with = name to subject), before)
        }
        val (ceiling, left, before) = standing(budget, subject)
        val added = record(Spent(name, subject, owner(budget, subject), ceiling?.plus(units), left?.plus(units), light(ceiling?.plus(units), left?.plus(units)),
            day, rule, moved = units, with = from), before)
        return listOfNotNull(given, added)
    }

    /** Every budget of the day's window begins its day anew: one record for each subject it holds, and one for the office's. */
    fun reset(rule: String?): List<Spent> = rules.engagement.budgets.values.filter { it.window == Window.DAY }.flatMap { budget ->
        val subjects = state.budgets.keys.filter { it.first == budget.name }.map { it.second }
            .ifEmpty { listOf(OFFICE_SUBJECT).takeIf { budget.per == BudgetScope.OFFICE }.orEmpty() }
        subjects.map { subject ->
            val start = allotment(budget, subject)
            record(Spent(budget.name, subject, owner(budget, subject), start, start, false, day, rule, reset = true), before = null)
        }
    }

    /** What is left of [name] for [subject] now — null when the rules name no such budget, or it is only counted. */
    fun left(name: String, subject: String): Long? = rules.engagement.budgets[name]?.let { standing(it, subject).second }

    /** KP S5.5 T10: [name] for [subject] as it stands now — its ceiling, what is left, its light; a window that turned starts it again. */
    fun now(name: String, subject: String): BudgetNow? = rules.engagement.budgets[name]?.let { budget ->
        standing(budget, subject).let { (ceiling, left, light) -> BudgetNow(ceiling, left, light == true, owner(budget, subject)) }
    }

    private fun record(spent: Spent, before: Boolean?): Spent = spent.copy(lit = spent.light && before != true).also { entries += it }

    /**
     * The ceiling in force, what is left and whether the light was on, as the last record of this judgement or of the log says — or,
     * where none is, or the record's day is not this one for a budget of the day's window, the start: the allotment, its light off.
     */
    private fun standing(budget: Budget, subject: String): Triple<Long?, Long?, Boolean?> {
        val written = entries.lastOrNull { it.budget == budget.name && it.subject == subject }
        if (written != null) return Triple(written.ceiling, written.left, written.light)
        val standing = state.budgets[budget.name to subject]
        if (standing == null || budget.window == Window.DAY && standing.day != day) return Triple(allotment(budget, subject), allotment(budget, subject), null)
        return Triple(standing.ceiling, standing.left, standing.light)
    }

    /**
     * KP S5.8 T11: what is left of [name] for [subject] as the gauge that sets its limit says it now — where the budget decides, what
     * is left of it; where the cap decides, the table's value less what was spent in the window, whatever was added to it. A budget no
     * gauge sets: what is left of it. Null when the rules name no such budget, or it is only counted.
     */
    fun limitLeft(name: String, subject: String): Long? {
        val budget = rules.engagement.budgets[name] ?: return null
        val (ceiling, left, _) = standing(budget, subject)
        val gauge = gaugeOfBudget(rules, name) ?: return left
        val limit = limitAt(gauge, phaseOf(budget, subject).let { phase -> positionOf(rules, gauge.name, phase, handedOverOf(state, phase)) }) ?: return left
        if (limit.decides == kp.rules.Decides.BUDGET) return left
        // What was spent in the window: the ceiling less what is left — a unit added raises both.
        val spent = if (ceiling != null && left != null) ceiling - left else 0L
        return limit.value.toLong() - spent
    }

    /** KP S5.8 T11: the ceiling of [name] for [subject] now — the start and what was added to it; null when unknown or only counted. */
    fun ceiling(name: String, subject: String): Long? = rules.engagement.budgets[name]?.let { standing(it, subject).first }

    /**
     * The start of [budget] for [subject]: the allotment the company's settings set for it (KP S5.8 T10), else its units, its cap's
     * value, its kind's `max_fires`, or (KP S5.8 T11) its gauge's value in the position in force; null for a budget only counted.
     */
    private fun allotment(budget: Budget, subject: String): Long? {
        if (budget.allotment == null) return null
        rules.settings.company?.allotments?.get(budget.name)?.let { return it.units.toLong() }
        return when (val allotment = budget.allotment) {
            is Allotment.Units -> allotment.units.toLong()
            is Allotment.Cap -> (rules.engagement.caps[allotment.cap] as? Literal.Number)?.value?.toLong()
            is Allotment.MaxFires -> rules.kinds[allotment.kind]?.maxFires?.toLong()
            is Allotment.Gauge -> rules.engagement.gauges[allotment.gauge]?.let { gauge ->
                limitAt(gauge, phaseOf(budget, subject).let { phase -> positionOf(rules, gauge.name, phase, handedOverOf(state, phase)) })?.value?.toLong()
            }
            null -> null
        }
    }

    /** KP S5.8 T6: the phase whose position a budget of [subject] reads — a stage's budget, its stage's phase; a seat's or the office's, none. */
    private fun phaseOf(budget: Budget, subject: String): String? = subject.takeIf { budget.per == BudgetScope.STAGE }?.let(::phaseOf)

    /** The light (D-416): on at the last quarter of the ceiling, at the latest at the last units left — as `budget_light` says. */
    private fun light(ceiling: Long?, left: Long?): Boolean {
        val rule = rules.engagement.budgetLight ?: return false
        if (ceiling == null || left == null) return false
        return BigDecimal.valueOf(left) <= BigDecimal.valueOf(ceiling).multiply(rule.quarter) || left <= rule.last.toLong()
    }

    /** Whose [budget] for [subject] is: its owner, or the spender's manager by `reports_to` — the Admin at the top of the line. */
    fun owner(budget: Budget, subject: String): String = ownerOf(rules, budget, subject)

    /** The giver's own of [source]: its stage's — the one the units go to — its seat's, or the office's. */
    private fun subjectFor(source: Budget, subject: String, giver: String): String = when (source.per) {
        BudgetScope.STAGE -> subject
        BudgetScope.SEAT -> giver
        BudgetScope.OFFICE -> OFFICE_SUBJECT
    }
}

/** KP S5.5 T1: whose [budget] for [subject] is — its owner, or by `reports_to` the spender's manager, else the Admin (GI-1). */
fun ownerOf(rules: RuleSet, budget: Budget, subject: String): String {
    if (budget.owner != REPORTS_TO) return budget.owner
    val role = if (budget.per == BudgetScope.SEAT) budget.roles.firstOrNull { roleOwns(it, subject) } else budget.roles.firstOrNull()
    return role?.let(rules.engagement.roles::get)?.reportsTo ?: ADMIN
}

/** KP S5.5 T1: the subject a budget is kept for, in a judgement about [stage] by [sender]: the stage, the seat, or the office. */
internal fun subjectOf(budget: Budget, stage: String?, seat: String?): String? = when (budget.per) {
    BudgetScope.STAGE -> stage
    BudgetScope.SEAT -> seat
    BudgetScope.OFFICE -> OFFICE_SUBJECT
}

/** KP S5.5 T8: the company's local day of [at] in [zone] — `yyyy-mm-dd` — the day a cap's and a budget's window of a day turn at. */
internal fun localDay(at: String, zone: ZoneId?): String =
    (zone?.let { utc(at).atZone(java.time.ZoneOffset.UTC).withZoneSameInstant(it).toLocalDate() } ?: utc(at).toLocalDate()).toString()

/** KP S5.5 T8: a zone as the fact `clock.zone` gives it; null — UTC — when it is unknown or no zone. */
internal fun zoneOf(datum: Datum?): ZoneId? = (datum as? Datum.Text)?.value?.let { runCatching { ZoneId.of(it) }.getOrNull() }

private const val REPORTS_TO = "reports_to"
/** The Admin, as a budget's owner names him. */
private const val ADMIN = "bora"
