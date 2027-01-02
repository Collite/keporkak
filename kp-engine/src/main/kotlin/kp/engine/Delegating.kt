package kp.engine

import kp.model.utc
import kp.rules.Delegation
import kp.rules.FactCall
import kp.rules.ItemField
import kp.rules.Literal
import kp.rules.Reserved
import kp.rules.Value
import java.time.LocalDate

/**
 * KP S5.10 T1, T4 to T10 (D-369, D-370, D-382, D-430 to D-433; architecture.md §10.6; contracts.md §4 "For S5.10", Amendment 137): the
 * facts of a delegation, its act and its ledger — answered from the rule set's delegations and the folded state, never from a message's
 * words. The item an act answers is the message its `re` names; for a robot's rule, the message it hears. Which kind reverses an act,
 * signs a delegation, advises or proposes, and how many reversals end one, are the rules' parameters: no kind is named here.
 */
internal class Delegating(private val evaluation: Evaluation) {
    private val rules = evaluation.rules
    private val state = evaluation.state
    private val context = evaluation.context

    fun answer(ref: FactRef): Datum? {
        fun param(name: String): String? = (ref.params[name] as? Datum.Text)?.value
        val under = param(ID) ?: context.message?.under
        return when (ref.name) {
            "delegation.of_act" -> reversedUnder()?.let(Datum::Text)
            "delegation.named" -> Datum.Bool(under != null && under in rules.delegations)
            "delegation.in_force" -> Datum.Bool(under?.let(rules.delegations::get)?.let(::inForce) == true)
            "delegation.admits" -> admits(ref, under)
            "delegation.left" -> under?.let(rules.delegations::get)?.let { left(it, param(BUDGET)) }
            "delegation.reversals" -> (under ?: reversedUnder())?.let { delegation -> param(KIND)?.let { Datum.of(reversals(delegation, it, param(SIGNED_BY))) } }
            "delegation.item_open" -> Datum.Bool(itemOpen())
            "delegation.asked_by_a_seat" -> param(KIND)?.let { kind -> Datum.Bool(item()?.let { it.kind == kind && !raisedByTheOffice(it.by) } == true) }
            "kind.reserved" -> reserved()
            "ledger.agreements_in_a_row" -> param(KIND)?.let { agreements(it, ref) }?.let { Datum.of(it) }
            else -> null
        }
    }

    /**
     * The item still waits for the Admin: a message to him — delivered or held — with a ticket still open; or, one that raises no
     * ticket (a budget's light told to him), one neither he nor an act for him has answered. His answer first: his word stands.
     */
    private fun itemOpen(): Boolean {
        val item = item() ?: return false
        if (item.to != BORA) return false
        val tickets = state.tickets.values.filter { it.item == item.id }
        if (tickets.isNotEmpty()) return Engine(rules).tickets(state).values.any { it.item == item.id }
        val answered = state.delivered.values.any { it.re == item.id && it.id != context.message?.id && (it.signed || (it.under != null && rules.kinds[it.kind]?.from?.contains(BORA) == true)) }
        return !answered
    }

    /**
     * The Admin's limit (m-dsk-038501): an item a seat asked — the Principal, the TeamLead, a coder, QA, any seat — as opposed to one the
     * office raised: a robot's rule, an effect, an expiry, the mailroom, or a rehearsal playing a role with no seat (contracts.md §12,
     * Amendment 46). What is not surely the office's is a seat's — the Admin's own `as` of a role included.
     */
    private fun raisedByTheOffice(by: String): Boolean = OFFICE_RAISED.any(by::startsWith)

    /** The delegation of the act the judged message answers: what a reversal of it counts under. */
    private fun reversedUnder(): String? = context.message?.re?.let(state.delivered::get)?.under

    /** The item an act answers — delivered, or held by a robot — as a delivery; null when the act names none. */
    private fun item(): Delivery? = context.message?.re?.let { state.delivered[it] ?: state.heldView(it) }

    /**
     * The end has not come: none given, an instant not yet past, or a date whose start in the company's zone is not yet past — read
     * on the judgement's `now`. Unknown `now`, not in force.
     */
    private fun inForce(delegation: Delegation): Boolean {
        val ends = delegation.ends ?: return true
        val now = (evaluation.fact(FactCall(NOW, emptyMap())) as? Datum.Text)?.value ?: return false
        runCatching { LocalDate.parse(ends) }.getOrNull()?.let { date ->
            return LocalDate.parse(localDay(now, zoneOf(evaluation.fact(FactCall(CLOCK_ZONE, emptyMap()))))).isBefore(date)
        }
        return utc(now).isBefore(utc(ends))
    }

    /**
     * The pattern holds for the item's observed fields. Under a delegation: that one's, for the item the act answers. Without one — a
     * robot's rule on an arriving message — some delegation in force whose reversals are under the number that ends one admits it.
     */
    private fun admits(ref: FactRef, under: String?): Datum {
        if (under != null) {
            val delegation = rules.delegations[under] ?: return Datum.Bool(false)
            val item = item() ?: return Datum.Bool(false)
            return Datum.Bool(holds(delegation, item.kind, item.stage, item.from))
        }
        val message = context.message ?: return Datum.Bool(false)
        val kind = (ref.params[KIND] as? Datum.Text)?.value
        val ends = (ref.params[ENDS] as? Datum.Number)?.value?.toLong()
        return Datum.Bool(rules.delegations.values.any { delegation ->
            inForce(delegation) && (kind == null || ends == null || reversals(delegation.id, kind, (ref.params[SIGNED_BY] as? Datum.Text)?.value) < ends) &&
                holds(delegation, message.kind, message.stage, message.from)
        })
    }

    /** Every requirement of the pattern holds for the item — its kind, stage, effort, phase, repository and asking seat. */
    private fun holds(delegation: Delegation, kind: String, stage: String?, from: String): Boolean {
        val before = evaluation.item
        evaluation.item = { field ->
            when (field) {
                ItemField.KIND -> Datum.Text(kind)
                ItemField.SEAT -> Datum.Text(from)
                ItemField.STAGE -> stage?.let(Datum::Text)
                ItemField.EFFORT -> stage?.substringBefore('/')?.let(Datum::Text)
                ItemField.PHASE -> stage?.let(::phaseOf)?.let(Datum::Text)
                ItemField.REPOSITORY -> repository(stage)
            }
        }
        return try { delegation.pattern.all { evaluation.holds(it) } } finally { evaluation.item = before }
    }

    /** The stage's repository, as the fact `stage.repository` has it; unknown for an item about no stage. */
    private fun repository(stage: String?): Datum? = stage?.let { evaluation.fact(FactCall(REPOSITORY_FACT, mapOf(STAGE to Value.Constant(Literal.Text(it))))) }

    /**
     * Only the Admin's own signature: a kind reserved, or reserved per repository where the item's stage's repository is not one the
     * company's `delegable` names for it — unknown repository, reserved.
     */
    private fun reserved(): Datum? {
        val kind = context.message?.kind?.let(rules.kinds::get) ?: return null
        return Datum.Bool(when (kind.reserved) {
            null, Reserved.NO -> false
            Reserved.YES -> true
            Reserved.PER_REPOSITORY -> {
                val repository = (repository(item()?.stage ?: context.message.stage) as? Datum.Text)?.value
                repository == null || repository !in rules.settings.company?.delegable?.get(kind.name).orEmpty()
            }
        })
    }

    /** The acts under [delegation]: its messages of a kind the Admin sends, in delivery order. */
    private fun acts(delegation: String): List<Delivery> = state.delivered.values.filter { it.under == delegation && rules.kinds[it.kind]?.from?.contains(BORA) == true }

    /**
     * The Admin's signed messages of [kind], each naming an act under [delegation], since he last signed it — his last signed message
     * of [signedBy] whose `id` is the delegation: signed again, it is given back.
     */
    private fun reversals(delegation: String, kind: String, signedBy: String?): Int {
        val delivered = state.delivered.values.toList()
        val signed = signedBy?.let { by -> delivered.lastOrNull { it.signed && it.kind == by && (it.args.fields[ID] as? Datum.Text)?.value == delegation } }
        val since = signed?.let { delivered.indexOf(it).inc() } ?: 0
        val acts = acts(delegation).map { it.id }.toSet()
        return delivered.drop(since).count { it.signed && it.kind == kind && it.re in acts }
    }

    /**
     * What is left of the delegation's own budget on the company's day — units a seat a day, or a day — as its acts of that day spent
     * it; with none of its own, what is left of [budget], the Deputy's day budget. The seat of an act is the one it names (`args.seat`:
     * the seat it re-seats, the seat whose budget it tops up), else the seat that asked its item.
     */
    private fun left(delegation: Delegation, budget: String?): Datum? {
        val own = delegation.budget ?: return budget?.let(evaluation::left)?.let { Datum.of(it) }
        val now = (evaluation.fact(FactCall(NOW, emptyMap())) as? Datum.Text)?.value ?: return null
        val zone = zoneOf(evaluation.fact(FactCall(CLOCK_ZONE, emptyMap())))
        val today = localDay(now, zone)
        val seat = (context.message?.args?.fields?.get(SEAT) as? Datum.Text)?.value ?: item()?.from
        fun seatOf(act: Delivery) = (act.args.fields[SEAT] as? Datum.Text)?.value ?: act.re?.let { state.delivered[it] ?: state.heldView(it) }?.from
        val spent = acts(delegation.id).count { act -> localDay(act.at, zone) == today && (!own.perSeat || seatOf(act) == seat) }
        return Datum.of((own.units - spent).coerceAtLeast(0))
    }

    /**
     * The Deputy's acts and counsels on items of [kind] the Admin agreed with, the last ones in a row: an act he did not take back
     * (`reversed_by`), a counsel (`advised_by`) whose `outcome` his answer to the item gave too. His reversal, another answer, and
     * the Deputy's proposal for the kind (`proposal`) start the count again.
     */
    private fun agreements(kind: String, ref: FactRef): Long? {
        fun param(name: String): String? = (ref.params[name] as? Datum.Text)?.value
        val reversedBy = param(REVERSED_BY) ?: return null
        val counsel = param(ADVISED_BY) ?: return null
        val proposal = param(PROPOSAL) ?: return null
        val delivered = state.delivered.values.toList()
        var row = 0L
        delivered.forEach { message ->
            val item = message.re?.let { state.delivered[it] ?: state.heldView(it) }
            when {
                message.kind == proposal && (message.args.fields[KIND] as? Datum.Text)?.value == kind -> row = 0
                message.under == null || item?.kind != kind -> Unit
                message.kind == counsel -> {
                    val answer = delivered.firstOrNull { it.signed && it.re == item.id }
                    val outcome = message.args.fields[OUTCOME]
                    if (answer != null) row = if (outcome != null && answer.args.fields[OUTCOME] == outcome) row.inc() else 0
                }
                rules.kinds[message.kind]?.from?.contains(BORA) == true ->
                    row = if (delivered.any { it.signed && it.kind == reversedBy && it.re == message.id }) 0 else row.inc()
            }
        }
        return row
    }

    private companion object {
        const val ID = "id"
        const val KIND = "kind"
        const val ENDS = "ends"
        const val SIGNED_BY = "signed_by"
        const val BUDGET = "budget"
        const val STAGE = "stage"
        const val SEAT = "seat"
        const val OUTCOME = "outcome"
        const val REVERSED_BY = "reversed_by"
        const val ADVISED_BY = "advised_by"
        const val PROPOSAL = "proposal"
        const val REPOSITORY_FACT = "stage.repository"
        /** How the `by` of what the office raised begins (kp-model's Validation.kt): a robot's rule, an effect, an expiry, the mailroom, a rehearsal. */
        val OFFICE_RAISED = listOf("robot:", "effect:", "expiry:", "mailroom", "script:")
    }
}
