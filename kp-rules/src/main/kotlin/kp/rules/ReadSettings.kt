package kp.rules

import java.time.ZoneId

/**
 * KP S5.8 T1 (architecture.md §10.1; contracts.md §3 "For S5.8", Amendment 132): the two roots beside the product's rule files, by the
 * name [Rules.load] takes their texts under — the company's settings and the project's. Each is optional: before the first settings
 * write there is none, and every gauge stands at the first preset.
 */
const val COMPANY_SETTINGS = "settings/company.yaml"
const val PROJECT_SETTINGS = "settings/project.yaml"

/** KP S5.8 T1: the two settings files, as [Rules.load] names them. */
val SETTINGS_FILES: List<String> = listOf(COMPANY_SETTINGS, PROJECT_SETTINGS)

/**
 * KP S5.8 T1, T4, T8, T10, T12: one settings file, read against the engagement's [gauges] and [budgets]. The company's holds
 * `gauges`, `zone` and `allotments`; the project's `gauges`, `phases` and `waiting` — a phase's moves said without `--now`, kept for its
 * next hand-over (review-095 B1). A gauge's position is one its table builds — a position
 * named and not built is refused (D-457) — and a phase is `<effort>/P<n>`.
 */
internal fun readSettings(doc: Doc, node: Node, company: Boolean, gauges: Map<String, Gauge>, budgets: Map<String, Budget>): ScopeSettings? {
    val fields = doc.fields(doc.mapping(node, null, "a settings file") ?: return null, null)
    doc.version(fields)
    val positions = fields["gauges"]?.let { positions(doc, it, "gauges", gauges) }.orEmpty()
    val zone = if (!company) null else fields["zone"]?.let { doc.text(it, null, "zone") }?.also { zone ->
        if (runCatching { ZoneId.of(zone) }.isFailure) doc.problem(null, "zone: '$zone' is no time zone (an IANA name, Europe/Prague)")
    }
    val allotments = if (!company) emptyMap() else doc.mapping(fields["allotments"], null, "allotments")?.entries?.mapNotNull { (budget, value) ->
        allotted(doc, budget, value, budgets)?.let { budget to it }
    }?.toMap().orEmpty()
    fun byPhase(key: String): Map<String, Map<String, Moved>> = if (company) emptyMap() else doc.mapping(fields[key], null, key)?.entries?.mapNotNull { (phase, value) ->
        if (!PHASE.matches(phase)) null.also { doc.problem(null, "$key: '$phase' is no phase (KP/P5)") }
        else positions(doc, value, "$key.$phase", gauges)?.let { phase to it }
    }?.toMap().orEmpty()
    val phases = byPhase("phases")
    val waiting = byPhase("waiting")
    // KP S5.10 T11 (D-379): by a kind reserved per repository, the repositories a delegation may admit it for — the company's only.
    val delegable = if (!company) emptyMap() else doc.mapping(fields["delegable"], null, "delegable")?.entries?.mapNotNull { (kind, value) ->
        doc.texts(value, null, "delegable.$kind")?.let { kind to it }
    }?.toMap().orEmpty()
    fields.close()
    return ScopeSettings(positions, zone, allotments, phases, waiting, delegable)
}

/** The positions of one block, gauge by gauge: `{position, by, at, now}`, the position a built one of the gauge's table. */
private fun positions(doc: Doc, node: Node, owner: String, gauges: Map<String, Gauge>): Map<String, Moved>? =
    doc.mapping(node, null, owner)?.entries?.mapNotNull { (name, value) ->
        val read = doc.fields(doc.mapping(value, null, "$owner.$name") ?: return@mapNotNull null, null)
        val position = read["position"]?.let { doc.text(it, null, "$owner.$name.position") }
        val by = read["by"]?.let { doc.text(it, null, "$owner.$name.by") }
        val at = read["at"]?.let { doc.text(it, null, "$owner.$name.at") }
        val now = read["now"]?.let { doc.bool(it, null, "$owner.$name.now") } ?: false
        read.close()
        val gauge = gauges[name] ?: return@mapNotNull null.also { doc.problem(null, "$owner: unknown gauge '$name'") }
        when {
            position == null -> null.also { doc.problem(null, "$owner.$name: missing position") }
            position !in gauge.positions -> null.also { doc.problem(null, "$owner.$name: '$position' is no position of the gauge — ${gauge.built.joinToString(" or ")}") }
            position !in gauge.built -> null.also { doc.problem(null, "$owner.$name: the position '$position' is not built — ${gauge.built.joinToString(" or ")}") }
            else -> name to Moved(position, by, at, now)
        }
    }?.toMap()

/** A budget's starting allotment as `kp budget set` wrote it: `{units, by, at}` of a budget that has one. */
private fun allotted(doc: Doc, budget: String, node: Node, budgets: Map<String, Budget>): Allotted? {
    val read = doc.fields(doc.mapping(node, null, "allotments.$budget") ?: return null, null)
    val units = read["units"]?.let { doc.whole(it, null, "allotments.$budget.units") }
    val by = read["by"]?.let { doc.text(it, null, "allotments.$budget.by") }
    val at = read["at"]?.let { doc.text(it, null, "allotments.$budget.at") }
    read.close()
    return when {
        budgets[budget] == null -> null.also { doc.problem(null, "allotments: unknown budget '$budget'") }
        budgets.getValue(budget).allotment == null -> null.also { doc.problem(null, "allotments.$budget: the budget is only counted, and has no allotment to set") }
        units == null || units < 1 -> null.also { doc.problem(null, "allotments.$budget: units, a whole number above zero") }
        else -> Allotted(units, by, at)
    }
}

private val PHASE = Regex("[A-Z][A-Z0-9]*/P[0-9]+")
