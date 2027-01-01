package kp.rules

import java.time.Instant
import java.time.LocalDate

/**
 * KP S5.10 T1 (D-367, D-370, D-382, D-430; architecture.md §10.6; contracts.md §3 "For S5.10", Amendment 137): a delegation is a file
 * of the company's settings folder, `delegations/<id>.yaml`, named to [Rules.load] under this prefix, and read — as the settings are — at
 * the commit of the last settings write.
 */
const val DELEGATIONS = "settings/delegations/"

/** The name [Rules.load] takes a delegation's file under: `settings/delegations/<id>.yaml`. */
internal val delegationFile = Regex("settings/delegations/([a-z0-9][a-z0-9-]*)\\.yaml")

/** The forms a delegation's pattern is written in: `{item: <field>}`, and `any` and `not` of them. */
private val patternForms = setOf(ITEM, "any", "not")

/**
 * KP S5.10 T1, T2: one delegation's file — `version: 1`, `id` (its file's name), `words`, `pattern`, and, optional, `ends` and `budget`.
 * The pattern reads the item's observed fields alone ([ItemField]): any other form or field is refused with the field named, and so
 * is a pattern that could admit a kind reserved to the Admin ([Reserved.YES]) — a kind it does not rule out.
 */
internal fun readDelegation(doc: Doc, node: Node, id: String, kinds: Map<String, Kind>): Delegation? {
    val fields = doc.fields(doc.mapping(node, id, "a delegation") ?: return null, id)
    doc.version(fields)
    val named = fields["id"]?.let { doc.text(it, id, "id") }
    if (named != null && named != id) doc.problem(id, "id: '$named' is not the file's name '$id'")
    val words = fields["words"]?.let { doc.text(it, id, "words") }?.trim()
    if (words.isNullOrEmpty()) doc.problem(id, "words: the Admin's own words, which the Deputy reads — none are written")
    val patternNode = fields["pattern"]
    val admitted = patternNode?.let { admitted(doc, id, it) } ?: false.also { if (patternNode == null) doc.problem(id, "pattern: none — no pattern, no act (D-382)") }
    val pattern = if (admitted) Forms(doc, id, items = true).requirements(patternNode).also { pattern ->
        if (pattern.isEmpty()) return@also doc.problem(id, "pattern: empty — no pattern, no act (D-382)")
        kindsNamed(pattern).filterNot { it in kinds }.forEach { doc.problem(id, "pattern: unknown kind '$it'") }
        kinds.values.filter { it.reserved == Reserved.YES }.forEach { kind ->
            if (couldAdmit(pattern, kind.name)) doc.problem(id, "pattern: it could admit '${kind.name}', which is reserved to the Admin's own signature — rule it out")
        }
    } else emptyList()
    val ends = fields["ends"]?.let { doc.text(it, id, "ends") }?.also { ends ->
        if (runCatching { Instant.parse(ends) }.isFailure && runCatching { LocalDate.parse(ends) }.isFailure)
            doc.problem(id, "ends: '$ends' is neither a date (2027-02-01) nor an instant (2027-02-01T00:00:00Z)")
    }
    val budget = fields["budget"]?.let { budget(doc, id, it) }
    fields.close()
    if (words.isNullOrEmpty() || !admitted) return null
    return Delegation(id, words, pattern, ends, budget)
}

/** `budget: {units: <n>, per: seat | day}` — units a seat a day, or units a day. */
private fun budget(doc: Doc, id: String, node: Node): DelegationBudget? {
    val read = doc.fields(doc.mapping(node, id, "budget") ?: return null, id)
    val units = read["units"]?.let { doc.whole(it, id, "budget.units") }
    val per = read["per"]?.let { doc.text(it, id, "budget.per") }
    read.close()
    return when {
        units == null || units < 1 -> null.also { doc.problem(id, "budget.units: a whole number above zero") }
        per != "seat" && per != "day" -> null.also { doc.problem(id, "budget.per: seat (units a seat a day) or day (units a day)") }
        else -> DelegationBudget(units, per == "seat")
    }
}

/**
 * Whether every requirement of the pattern is of a form it may be written in, and names a field it may read: each that is not is
 * refused with the field named. A pattern with one such is not read further.
 */
private fun admitted(doc: Doc, id: String, node: Node): Boolean {
    var ok = true
    fun walk(node: Node) {
        when (node) {
            is Node.Sequence -> node.items.forEach(::walk)
            is Node.Mapping -> {
                val form = node.entries.keys.firstOrNull { it in patternForms || it in requirementForms }
                val foreign = node.entries.keys.filter { it in requirementForms && it !in patternForms }
                if (foreign.isNotEmpty() || form == null) {
                    ok = false
                    val field = foreign.firstOrNull() ?: node.entries.keys.firstOrNull() ?: "{}"
                    doc.problem(id, "pattern: '$field' is not a field a delegation may read — {item: ${ItemField.entries.joinToString(" | ") { it.key }}}, any, not")
                    return
                }
                when (form) {
                    ITEM -> {
                        val field = (node.entries[ITEM] as? Node.Scalar)?.text
                        if (ItemField.entries.none { it.key == field }) {
                            ok = false
                            doc.problem(id, "pattern: the item's '${field ?: node.entries[ITEM]}' is not a field a delegation may read — ${ItemField.entries.joinToString(", ") { it.key }}")
                        }
                        node.entries.filterKeys { it != ITEM && it !in comparisons }.keys.forEach { other ->
                            ok = false
                            doc.problem(id, "pattern: '$other' is not a field a delegation may read — {item: <field>, eq | ne | in: …}")
                        }
                    }
                    "any" -> walk(node.entries.getValue("any"))
                    "not" -> walk(node.entries.getValue("not"))
                }
            }
            is Node.Scalar -> Unit
        }
    }
    // A comparison's value is a literal, or a list of them: no reference — no fact, no argument, no field of the message.
    fun valueOk(node: Node): Boolean = when (node) {
        is Node.Scalar -> true
        is Node.Sequence -> node.items.all(::valueOk)
        is Node.Mapping -> false
    }
    fun check(node: Node) {
        when (node) {
            is Node.Sequence -> node.items.forEach(::check)
            is Node.Mapping -> node.entries.forEach { (key, value) ->
                if (key in comparisons && !valueOk(value)) {
                    ok = false
                    doc.problem(id, "pattern: '${(value as Node.Mapping).entries.keys.joinToString()}' is not a field a delegation may read — a value is written out")
                } else check(value)
            }
            is Node.Scalar -> Unit
        }
    }
    if (node !is Node.Sequence) return false.also { doc.problem(id, "pattern: a list of requirements, each {item: <field>, …}") }
    walk(node)
    if (ok) check(node)
    return ok
}

/** The kinds a pattern names: every literal an `{item: kind}` compares with. */
internal fun kindsNamed(pattern: List<Requirement>): Set<String> = pattern.flatMap(::kindsIn).toSet()

private fun kindsIn(requirement: Requirement): List<String> = when (requirement) {
    is Requirement.Item -> if (requirement.field == ItemField.KIND) requirement.comparison?.value?.let(::texts).orEmpty() else emptyList()
    is Requirement.Any -> requirement.items.flatMap(::kindsIn)
    is Requirement.Not -> kindsIn(requirement.item)
    else -> emptyList()
}

private fun texts(value: Value): List<String> = when (value) {
    is Value.Constant -> listOfNotNull((value.literal as? Literal.Text)?.value)
    is Value.Items -> value.items.flatMap(::texts)
    else -> emptyList()
}

/**
 * KP S5.10 T2: whether [pattern] could admit an item of [kind] — read with the kind known and every other field unknown, three ways:
 * it could unless some requirement is surely false for it. A pattern that does not rule a reserved kind out could admit it.
 */
fun couldAdmit(pattern: List<Requirement>, kind: String): Boolean = pattern.none { judge(it, kind) == Tri.FALSE }

private enum class Tri { TRUE, FALSE, UNKNOWN }

private fun judge(requirement: Requirement, kind: String): Tri = when (requirement) {
    is Requirement.Item -> if (requirement.field != ItemField.KIND) Tri.UNKNOWN else compareKind(kind, requirement.comparison)
    is Requirement.Any -> requirement.items.map { judge(it, kind) }.let { all ->
        if (Tri.TRUE in all) Tri.TRUE else if (Tri.UNKNOWN in all) Tri.UNKNOWN else Tri.FALSE
    }
    is Requirement.Not -> when (judge(requirement.item, kind)) { Tri.TRUE -> Tri.FALSE; Tri.FALSE -> Tri.TRUE; Tri.UNKNOWN -> Tri.UNKNOWN }
    else -> Tri.UNKNOWN
}

private fun compareKind(kind: String, comparison: Comparison?): Tri {
    comparison ?: return Tri.TRUE
    val values = texts(comparison.value)
    val hit = when (comparison.operator) {
        Operator.EQ -> values.singleOrNull() == kind
        Operator.NE -> values.singleOrNull() != kind
        Operator.IN -> kind in values
        else -> return Tri.UNKNOWN
    }
    return if (hit) Tri.TRUE else Tri.FALSE
}
