package kp.engine

import kp.rules.RuleSet
import kp.rules.Requirement
import kp.rules.Value

/**
 * KP S5.10 T3 (D-367, D-369): a delegation as it stands now — [inForce], its end not come; [ended], by the reversals under it, which
 * number [reversals]; [left], what is left of its budget today (its own, else the Deputy's); [acts], the acts under it, oldest first.
 */
data class Standing(val id: String, val inForce: Boolean, val ended: Boolean, val reversals: Long, val left: Long?, val acts: List<String>)

/**
 * KP S5.10 T8 (D-369; architecture.md §10.1: "the Deputy's ledger … a view over the log, no store"): one act of the Deputy's, or one
 * counsel — [id], the item it answers ([item], of [itemKind]), the delegation it was under; [acted] whether it was an act for the
 * Admin; [did], the kind it sent, or the outcome it would have given; [answer], the Admin's own signed answer to the item, or his
 * taking back of the act, when there is one; [agreed] — an act he did not take back, a counsel whose outcome his answer gave too;
 * null while he has said nothing: silence is not agreement.
 */
data class LedgerEntry(
    val id: String, val at: String, val item: String?, val itemKind: String?, val delegation: String, val acted: Boolean, val did: String,
    val answer: String?, val agreed: Boolean?,
)

/** KP S5.10: what the rules' guard reads as the kind that reverses an act and the kind that signs a delegation — its own parameters. */
internal fun reversing(rules: RuleSet): Pair<String?, String?> {
    val call = rules.engagement.forTheAdmin?.require?.firstNotNullOfOrNull { (it as? Requirement.Fact)?.fact?.takeIf { fact -> fact.name == REVERSALS } }
    fun text(name: String) = ((call?.params?.get(name) as? Value.Constant)?.literal as? kp.rules.Literal.Text)?.value
    return text(KIND) to text(SIGNED_BY)
}

/**
 * KP S5.10 T3: each delegation of [rules] as it stands on [state] — read with the facts of the guard itself, `now` and the zone in
 * [facts]: the same answers an act would get.
 */
internal fun standings(rules: RuleSet, state: State, facts: Facts): List<Standing> {
    val (kind, signedBy) = reversing(rules)
    return rules.delegations.keys.sorted().map { id ->
        val asking = View("", "", "", "", "", null, "", null, Datum.Fields(emptyMap()), null, false, id)
        val evaluation = Evaluation(rules, state, Context(kp.rules.Event.MESSAGE, null, asking, null), facts)
        val delegating = Delegating(evaluation)
        fun ask(name: String, params: Map<String, Datum> = emptyMap()) = delegating.answer(FactRef(name, params))
        val reversals = kind?.let { ask(REVERSALS, listOfNotNull(KIND to Datum.Text(it), signedBy?.let { SIGNED_BY to Datum.Text(it) }).toMap()) }
        val count = (reversals as? Datum.Number)?.value?.toLong() ?: 0
        val ends = (rules.engagement.values[ENDS_AFTER] as? kp.rules.Literal.Number)?.value?.toLong()
        val budget = deputyBudget(rules)
        val left = (ask(LEFT, listOfNotNull(budget?.let { BUDGET to Datum.Text(it) }).toMap()) as? Datum.Number)?.value?.toLong()
        val acts = state.delivered.values.filter { it.under == id && rules.kinds[it.kind]?.from?.contains(BORA) == true }.map { it.id }
        Standing(id, ask(IN_FORCE) == Datum.Bool(true), ends != null && count >= ends, count, left, acts)
    }
}

/** KP S5.10 T7: the Deputy's day budget, as `for_the_admin`'s `delegation.left` names it; null where it names none. */
internal fun deputyBudget(rules: RuleSet): String? = rules.engagement.forTheAdmin?.require?.firstNotNullOfOrNull { requirement ->
    ((requirement as? Requirement.Fact)?.fact?.takeIf { it.name == LEFT }?.params?.get(BUDGET) as? Value.Constant)?.literal?.let { (it as? kp.rules.Literal.Text)?.value }
}

/**
 * KP S5.10 T8: every act and every counsel of the Deputy's, oldest first — a message that names a delegation — with what the Admin did
 * after it: his taking back of an act, his own signed answer to an item counselled on.
 */
internal fun ledger(rules: RuleSet, state: State): List<LedgerEntry> {
    val (kind, _) = reversing(rules)
    val delivered = state.delivered.values.toList()
    return delivered.filter { it.under != null }.map { message ->
        val item = message.re?.let { state.delivered[it] ?: state.heldView(it) }
        val acted = rules.kinds[message.kind]?.from?.contains(BORA) == true
        if (acted) {
            val reversed = delivered.firstOrNull { it.signed && it.kind == kind && it.re == message.id }
            LedgerEntry(message.id, message.at, item?.id, item?.kind, message.under!!, true, message.kind, reversed?.id, reversed == null)
        } else {
            val answer = item?.let { asked -> delivered.firstOrNull { it.signed && it.re == asked.id } }
            val would = (message.args.fields[OUTCOME] as? Datum.Text)?.value ?: (message.args.fields[DEFAULT] as? Datum.Text)?.value ?: message.kind
            val agreed = answer?.let { it.args.fields[OUTCOME] != null && it.args.fields[OUTCOME] == message.args.fields[OUTCOME] }
            LedgerEntry(message.id, message.at, item?.id, item?.kind, message.under!!, false, would, answer?.id, agreed)
        }
    }
}

private const val REVERSALS = "delegation.reversals"
private const val IN_FORCE = "delegation.in_force"
private const val LEFT = "delegation.left"
private const val KIND = "kind"
private const val SIGNED_BY = "signed_by"
private const val BUDGET = "budget"
private const val OUTCOME = "outcome"
private const val DEFAULT = "default"
/** The engagement's number of reversals that ends a delegation — its guard's `lt`, as the file writes it. */
private const val ENDS_AFTER = "delegations.reversals_to_end"
