package kp.engine

import kp.model.utc
import kp.rules.BudgetScope
import kp.rules.Gauge
import kp.rules.GaugePosition
import kp.rules.GaugeSets
import kp.rules.Moved
import kp.rules.RuleSet

/**
 * KP S5.8 T6 (D-420, D-455, D-461; architecture.md §10.4): the position of a gauge a judgement saw — [position], and the [scope] it
 * was read at: `phase <effort>/P<n>`, `project`, `company`, or `preset` where no setting names one and the first preset stands.
 */
data class Seen(val gauge: String, val position: String, val scope: String) {
    /** As a judgement's record names it among what it observed: `careful (project)`. */
    override fun toString(): String = "$position ($scope)"
}

/**
 * KP S5.9 T4: a phase's last handing over, as the state holds it — when it was delivered ([at]) and the positions its file set ([positions],
 * gauge to position), as the message carried them and its guard held them to the file.
 */
data class HandedOver(val at: String, val positions: Map<String, String>, val budget: Map<String, String> = emptyMap())

/**
 * KP S5.8 T6, T8; KP S5.9 T4 (D-420, D-455): the position of [gauge] in force at a judgement about [phase] — the phase's own, else the
 * project's, else the company's, else the first preset. The phase's own is the latest of: its move said `--now`; for a phase [handedOver],
 * the position its handing over set, and a move of its own said without `--now` before it, each in force from the handing over. A
 * `--now` move of the project or the company later than the phase's own reaches the running phase: it then reads the project's, else
 * the company's. A move of the project or the company said without `--now` waits for the next handing over: it is in force for a phase
 * handed over at or after it, and passed over for a phase handed over before it or never — that phase reads the scope below, as it did.
 * The rules' settings are those of the commit in force; the handing over is the state's: nothing here reads a file or a clock.
 */
fun positionOf(rules: RuleSet, gauge: String, phase: String?, handedOver: HandedOver? = null): Seen {
    val project = rules.settings.project
    val company = rules.settings.company
    val from = handedOver?.at
    val own = listOfNotNull(
        phase?.let { project?.phases?.get(it)?.get(gauge) }?.takeIf { it.now },
        handedOver?.positions?.get(gauge)?.let { Moved(it, at = from, now = true) },
        phase?.let { project?.waiting?.get(it)?.get(gauge) }?.takeIf { from != null && !later(it, Moved(it.position, at = from)) }?.copy(at = from, now = true),
    ).reduceOrNull { kept, next -> if (later(next, kept)) next else kept }
    if (own != null && listOfNotNull(project?.gauges?.get(gauge), company?.gauges?.get(gauge)).none { it.now && later(it, own) }) {
        return Seen(gauge, own.position, "$PHASE_SCOPE $phase")
    }
    fun inForce(move: Moved) = move.now || from != null && !later(move, Moved(move.position, at = from))
    project?.gauges?.get(gauge)?.takeIf(::inForce)?.let { return Seen(gauge, it.position, PROJECT_SCOPE) }
    company?.gauges?.get(gauge)?.takeIf(::inForce)?.let { return Seen(gauge, it.position, COMPANY_SCOPE) }
    return Seen(gauge, rules.engagement.presets.firstOrNull().orEmpty(), PRESET_SCOPE)
}

/**
 * KP S5.9 T4: [phase]'s last handing over in [state] — the last delivered message that names it in `args.phase` and carries its
 * positions and its budget, when the phase has left `open` — or null for a phase never handed over, and for none.
 */
fun handedOverOf(state: State, phase: String?): HandedOver? {
    if (phase == null || state.machine(PHASE_MACHINE, phase) == null) return null
    val delivery = state.delivered.values.lastOrNull { delivered ->
        (delivered.args.fields[PHASE_MACHINE] as? Datum.Text)?.value == phase && delivered.args.fields[POSITIONS] is Datum.Fields && delivered.args.fields[BUDGET_ARG] is Datum.Fields
    } ?: return null
    fun texts(arg: String) = (delivery.args.fields[arg] as? Datum.Fields)?.fields.orEmpty().mapNotNull { (key, value) ->
        when (value) {
            is Datum.Text -> key to value.value
            is Datum.Number -> key to value.value.toPlainString()
            else -> null
        }
    }.toMap()
    return HandedOver(delivery.at, texts(POSITIONS), texts(BUDGET_ARG))
}

/** KP S5.9 T4, T5: the args a phase's handing over carries its positions and its budget in. */
internal const val POSITIONS = "positions"
internal const val BUDGET_ARG = "budget"

/**
 * KP S5.8 T6: the phase whose position a judgement about [stage] reads for [gauge]: the stage's phase — but for a gauge of a limit
 * whose budget is kept for a seat or for the office, none: such a budget is no phase's, and its position is the project's or the
 * company's.
 */
fun phaseFor(rules: RuleSet, gauge: String, stage: String?): String? {
    val budget = (rules.engagement.gauges[gauge]?.sets as? GaugeSets.Limit)?.budget?.let(rules.engagement.budgets::get)
    if (budget != null && budget.per != BudgetScope.STAGE) return null
    return stage?.let(::phaseOf)
}

/** KP S5.8 T11: the limit of [gauge] at [seen] — its value and who decides — or null for a gauge of classes or a position not built. */
internal fun limitAt(gauge: Gauge, seen: Seen): GaugePosition.Limit? = gauge.positions[seen.position] as? GaugePosition.Limit

/** KP S5.8 T4: the gauge that sets the classes — "what the Admin approves"; null where the rules have none. */
internal fun classesGauge(rules: RuleSet): Gauge? = rules.engagement.gauges.values.firstOrNull { it.sets == GaugeSets.Classes }

/** KP S5.8 T11: the gauge that sets [budget]'s limit; null where none does. */
internal fun gaugeOfBudget(rules: RuleSet, budget: String): Gauge? =
    rules.engagement.gauges.values.firstOrNull { (it.sets as? GaugeSets.Limit)?.budget == budget }

/** Whether [move] was made after [than]: a move with no time is no later. */
private fun later(move: Moved, than: Moved): Boolean {
    val at = move.at?.let { runCatching { utc(it) }.getOrNull() } ?: return false
    val before = than.at?.let { runCatching { utc(it) }.getOrNull() } ?: return true
    return at.isAfter(before)
}

/** KP S5.8 T6: the scopes a position is read at, as a judgement's record and `kp settings` name them. */
const val PHASE_SCOPE = "phase"
const val PROJECT_SCOPE = "project"
const val COMPANY_SCOPE = "company"
const val PRESET_SCOPE = "preset"

/** KP S5.8 T6: the key a judgement's `observed` names the position of a gauge under: `gauge <name>`. */
fun seenKey(gauge: String): String = "gauge $gauge"
