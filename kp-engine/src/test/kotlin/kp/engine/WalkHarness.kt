package kp.engine

import kp.model.Envelope
import kp.model.Message
import kp.model.parseLine
import kp.rules.Allotment
import kp.rules.BudgetScope
import kp.rules.Destination
import kp.rules.managerOf
import java.io.File

/**
 * One step of a walk as either side saw it: refused or not, the transitions it fired, and every stage's state. S5.6: what it kept
 * back ([held]: a rule a `wait:` kept, or an operation whose performer answered `waiting`) and what it let go ([released]).
 */
data class TraceStep(
    val step: Int, val refused: Boolean, val fired: List<String>, val stages: Map<String, String>,
    val held: List<String> = emptyList(), val released: List<String> = emptyList(),
)

/** What the Python walker prints for [walk]: a walk's name in `rules/walks/`, or the path of a walk file elsewhere. */
private fun walker(walk: String): List<String> {
    val process = ProcessBuilder(File(root, "build/python/bin/python").path, "scripts/check-rules.py", "--trace", walk)
        .directory(root).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readLines()
    process.waitFor()
    return output
}

private fun pythonWalk(name: String): List<String> {
    val output = walker(name)
    val failures = output.filter { it.startsWith("FAIL walk ") }
    check(failures.isEmpty()) { failures.joinToString("\n") }
    return output
}

/** The walker's failures of [walk], each as it prints it after `FAIL `. */
fun walkerFailures(walk: String): List<String> = walker(walk).filter { it.startsWith("FAIL walk ") }.map { it.removePrefix("FAIL ") }

/** A walk of the specs' own, written to a file under build/: its path, which the walker and [engineTrace] take as a name. */
fun fixtureWalk(yaml: String): String {
    val folder = File(root, "build/fixture-walks").apply { mkdirs() }
    return File.createTempFile("walk-", ".yaml", folder).apply { writeText(yaml); deleteOnExit() }.path
}

/** The walk as the Python walker read it — from `rules/walks/`, or from the file [name] names (its `WALK` line). */
fun walkDefinition(name: String): Datum.Fields =
    parseDatum(walker(name).single { it.startsWith("WALK ") }.removePrefix("WALK ")) as Datum.Fields

/** The Python walker's own steps (`check-rules.py --trace`): the second opinion. */
fun walkerTrace(name: String): List<TraceStep> = pythonWalk(name).filter { it.startsWith("TRACE ") }.map { line ->
    val step = (parseDatum(line.removePrefix("TRACE ")) as Datum.Fields).fields
    TraceStep(
        (step.getValue("step") as Datum.Number).value.toInt(),
        (step.getValue("refused") as Datum.Bool).value,
        (step.getValue("fired") as Datum.Items).items.map { (it as Datum.Text).value },
        (step.getValue("stages") as Datum.Fields).fields.mapValues { (it.value as Datum.Text).value },
        (step["held"] as? Datum.Items)?.items.orEmpty().map { (it as Datum.Text).value },
        (step["released"] as? Datum.Items)?.items.orEmpty().map { (it as Datum.Text).value },
    )
}

/** The same walk through the engine, with a fake mailroom that writes what each decision says and folds it. */
fun engineTrace(name: String, rules: kp.rules.RuleSet? = null): List<TraceStep> = walkDefinition(name).let { WalkThrough(it, rules ?: withItsSettings(it)).run() }

/**
 * KP S5.8 T6: master's rule set read with the walk's `settings: {company: …, project: …}` — each written as its file writes it, with its
 * version — or master's own where the walk gives none.
 */
fun withItsSettings(walk: Datum.Fields): kp.rules.RuleSet {
    val settings = (walk.fields["settings"] as? Datum.Fields)?.fields.orEmpty()
    if (settings.isEmpty()) return master
    fun file(scope: String) = (settings[scope] as? Datum.Fields)?.let { Datum.Fields(mapOf("version" to Datum.Number(java.math.BigDecimal.ONE)) + it.fields).json() }
    return ruleSet(listOfNotNull(file("company")?.let { kp.rules.COMPANY_SETTINGS to it }, file("project")?.let { kp.rules.PROJECT_SETTINGS to it }).toMap())
}

/**
 * KP S5.5 T4: what each step of the walk left of each budget, as the engine's harness folded it — (budget, subject) → what is left
 * (null for one only counted) — after the agreement with the caps was checked at that step.
 */
fun engineBudgets(name: String, rules: kp.rules.RuleSet? = null): List<Map<Pair<String, String>, Long?>> =
    walkDefinition(name).let { WalkThrough(it, rules ?: withItsSettings(it)).also { walk -> walk.run() }.budgets }

private fun Datum?.text(): String? = (this as? Datum.Text)?.value
private fun Datum?.fields(): Map<String, Datum> = (this as? Datum.Fields)?.fields.orEmpty()

/**
 * A fake mailroom for one walk. It seeds the walk's initial states as records, hands each step to the engine with the
 * walk's facts as the table, and writes the message, the `delivered` or `refused` record, the `transition` records and
 * the requested operations — every line through kp-model's reader, so each is a valid line of contracts.md §2 — and
 * folds them before the next step. Facts are looked up the walker's way: a plain value, or a map keyed by the
 * parameter the fact is asked with.
 */
private class WalkThrough(private val walk: Datum.Fields, private val master: kp.rules.RuleSet = kp.engine.master) {
    private val engine = supervised(master)
    /** KP S5.5 T4: each step's budgets, as [engineBudgets] gives them. */
    val budgets = ArrayList<Map<Pair<String, String>, Long?>>()
    /** KP S5.5 T4: what the rules emitted and what caused each — what a reply that names no message answers ([emitted]). */
    private val emits = ArrayList<Pair<Requested.Emit, String>>()
    private val definition = walk.fields
    private val stageIds = LinkedHashMap<String, String>()
    private val facts = HashMap<String, MutableMap<String, Datum>>()
    private val ids = HashMap<String, String>()
    private val messages = HashMap<String, Message>()
    private var lines = ArrayList<Envelope>()
    private var state = State()
    private var seq = 0
    private var minute = 0
    private var current = definition["stage"].text() ?: "fixture-stage"
    /**
     * S5.6: what waits, in the order kept — a judgement a `wait:` kept back, its trigger judged again after each step, or an operation
     * whose performer answered `waiting`, let go by its result — and what the step being played kept and let go.
     */
    private class Kept(val rule: String, val trigger: Trigger?, val stage: String, val operation: String? = null, val request: String? = null)
    private val kept = ArrayList<Kept>()
    private val held = ArrayList<String>()
    private val released = ArrayList<String>()
    private val moved = ArrayList<String>()

    /** The walk's clock: a minute a step — or, KP S5.5 T8, the `now` its facts give, so that a walk can cross the company's midnight. */
    private fun now() = facts[current]?.get("now").text() ?: "2026-11-15T10:%02d:00Z".format(minute)

    private fun write(json: String): Envelope {
        seq++
        val line = parseLine("""{"v":1,"seq":$seq,"at":"${now()}",""" + json.removePrefix("{"))
        lines += line
        state = folded(listOf(line), state)
        return line
    }

    private fun stage(name: String): String = stageIds.getOrPut(name) {
        val id = "WALK/P1/S1.${stageIds.size + 1}"
        val setting = definition["stages"].fields()[name].fields()
        // A seat in the seat machine's first state needs no seeding: a subject no record has moved is in it (contracts.md §2.2).
        val first = master.lifecycle.machines.getValue("seat").states.keys.first()
        check(setting["machines"].fields().all { (machine, state) -> machine == "seat" && state.text() == first }) {
            "a walk that sets companion machines is not one this harness seeds"
        }
        val initial = setting["initial"].text() ?: definition["initial"].text() ?: "planned"
        if (initial != "planned") write("""{"event":"transition","machine":"stage","subject":"$id","from":"planned","to":"$initial","cause":"m-walk-000000"}""")
        facts[name] = (definition["facts"].fields() + setting["facts"].fields()).toMutableMap()
        id
    }

    private fun observe(ref: FactRef): Datum? {
        if (ref.name == "now") return Datum.Text(now())
        // KP S6.7 T5: the mailroom's reading of a ticket's lines — `scripts/check-rules.py` reads each walk's lines as the mailroom does;
        // here, with no mailroom, a walk's table may say it, else its lines are taken as known.
        if (ref.name == "request.lines_unknown") return facts.getValue(current)[ref.name] ?: Datum.Text("")
        val value = facts.getValue(current)[ref.name] ?: return null
        if (value !is Datum.Fields) return value
        val key = listOf("of", "seat", "id", "dimension", "subscription", "pointer", "name", "phase", "stage").firstNotNullOfOrNull { ref.params[it] } ?: return null
        val named = key.text() ?: key.json()
        // KP S5.9 T3, T10: a phase or a stage as the walk writes it, `P<n>` or `S<n.m>`, stands for the id it is played as.
        return value.fields[named] ?: value.fields[named.substringAfterLast('/')].takeIf { ref.params["phase"] == key || ref.params["stage"] == key }
    }

    fun run(): List<TraceStep> {
        stage(current)
        // KP S5.9 T3: each phase the walk's `phases:` starts elsewhere than `open`, as its record would have left it.
        definition["phases"].fields().forEach { (phase, state) ->
            if (state.text() != "open") write("""{"event":"transition","machine":"phase","subject":"${phaseId(phase)}","from":"open","to":"${state.text()}","cause":"m-walk-000000"}""")
        }
        definition["seats"].fields().keys.forEach { seat ->
            write("""{"event":"transition","machine":"seat","subject":"$seat","from":"provisioned","to":"ready","cause":"m-walk-000000"}""")
        }
        val steps = (definition["steps"] as Datum.Items).items.map { it.fields() }
        // What each step expects is read with the daemon's harness's own reader, before a step is played (KP S5.2 T6).
        steps.forEachIndexed { index, step -> Expectations.read(step["expect"], "walk ${definition["name"].text()} step ${index + 1}") }
        return steps.mapIndexed { index, step ->
            minute = index + 1
            current = step["stage"].text() ?: current
            val stageId = stage(current)
            facts.getValue(current).putAll(step["facts"].fields())
            held.clear(); released.clear(); moved.clear()
            val decision = if (step["operation"] != null) result(step) else arrival(step, index + 1, stageId).also { byItsRule(step, index + 1, it) }
            val refused = decision?.let { it.outcome == Outcome.REFUSE || it.outcome == Outcome.HOLD && seats(step) } == true
            decision?.takeIf { it.outcome != Outcome.HOLD }?.moves?.forEach { moved += it.rule }
            tryAgain()
            agree("walk ${definition["name"].text()} step ${index + 1}")
            budgets += state.budgets.mapValues { it.value.left }
            TraceStep(index + 1, refused, moved.toList(), stageIds.mapValues { (_, id) -> state.stage(id) ?: "planned" }, held.toList(), released.toList())
        }
    }

    /**
     * A refused step is refused by the rule it names, `expect.refused_by` — the walker holds it to the same (S2.8, the
     * retro of P1): another rule refusing it, a refusal where the walk names none, or a delivery where it names one fails.
     */
    private fun byItsRule(step: Map<String, Datum>, number: Int, decision: Decision) {
        val named = Expectations.read(step["expect"], "walk ${definition["name"].text()} step $number")["refused_by"].text()
        val walk = "walk ${definition["name"].text()} step $number"
        // S5.6 T2: a seat's message a `wait:` keeps back is refused by that rule, and nothing of it waits.
        val refused = decision.outcome == Outcome.REFUSE || decision.outcome == Outcome.HOLD && seats(step)
        if (refused && decision.rule != named) throw AssertionError("$walk: refused by ${decision.rule}, the walk names ${named ?: "no rule"}")
        if (!refused && named != null) throw AssertionError("$walk: ${decision.outcome}, the walk expects a refusal by $named")
    }

    private fun result(step: Map<String, Datum>): Decision? {
        val request = ids.getValue(step["request"].text()!!)
        val operation = step["operation"].text()!!
        // S5.6 T4: a performer that answers `waiting` gives no result: the request stays in flight, held until its result lets it go.
        if (step["result"].text() == WAITING) {
            if (kept.none { it.operation == operation && it.request == request }) kept += Kept(operation, null, current, operation, request)
            held += operation
            return null
        }
        kept.firstOrNull { it.operation == operation && it.request == request }?.let { waited -> kept -= waited; released += operation }
        val ok = (step["result"].text() ?: "ok") == "ok"
        // The push's two facts are the engine's (S4.14, Amendment 73): the record says what the step's facts say of it.
        val facts = step["facts"].fields()
        fun holds(fact: String) = operation == "project.commit_push" && facts[fact] == Datum.Bool(true)
        // S5.17 T3: a failed step's `reason:` is the reason the operation gave — what `{trigger: reason}` reads.
        val reason = step["reason"].text()?.takeUnless { ok }
        val told = when {
            !ok && holds("project.push_conflict") -> ""","reason":"conflict: (the walk's)""""
            reason != null -> ""","reason":${Datum.Text(reason).json()}"""
            ok && holds("project.push_settled") -> ""","result":{"settled":"(the walk's)"}"""
            // So is stage.probes_failed (S4.5, Amendment 118): a conformance's `ok` says its probes as the stage's table says the fact.
            ok && operation == "office.conformance" ->
                ""","result":{"probes":"${if ((facts["stage.probes_failed"] ?: this.facts.getValue(current)["stage.probes_failed"]) == Datum.Bool(true)) "failed" else "passed"}"}"""
            else -> ""
        }
        write("""{"event":"op","op":"$operation","phase":"${if (ok) "ok" else "failed"}","cause":"$request"$told}""")
        val trigger = Trigger.Result(request, operation, ok, result = Datum.Fields(listOfNotNull(reason?.let { "reason" to Datum.Text(it) }).toMap()))
        val decision = engine.judge(state, trigger, Facts.collect(engine.needs(state, trigger), ::observe))
        if (decision.outcome == Outcome.HOLD) keep(decision, trigger) else record(decision, request)
        return decision
    }

    /** S5.6 T2: a judgement a `wait:` kept back — nothing of it written but that it waits; its trigger is judged again after each step. */
    private fun keep(decision: Decision, trigger: Trigger) {
        kept += Kept(checkNotNull(decision.rule), trigger, current)
        held += checkNotNull(decision.rule)
    }

    /**
     * S5.6 T7: what a `wait:` kept back, judged again after each step in the order kept: one whose rule now fires is let go — written
     * as its decision says, its moves the step's — and one still kept stays. A message so let go is delivered then.
     */
    private fun tryAgain() {
        val here = current
        for (waiting in kept.filter { it.trigger != null }) {
            kept -= waiting
            current = waiting.stage
            val trigger = checkNotNull(waiting.trigger)
            val decision = engine.judge(state, trigger, Facts.collect(engine.needs(state, trigger), ::observe))
            if (decision.outcome == Outcome.HOLD) {
                kept += waiting
                continue
            }
            released += waiting.rule
            decision.moves.forEach { moved += it.rule }
            when (trigger) {
                is Trigger.Arrival -> if (decision.outcome == Outcome.REFUSE) write(refusedRecord(decision, trigger.message.id.value)) else {
                    write(deliveredRecord(decision, trigger.message.id.value, trigger.message.to.value))
                    record(decision, trigger.message.id.value)
                }
                is Trigger.Result -> record(decision, trigger.request)
                else -> error("a walk keeps back only a message or a result")
            }
        }
        current = here
    }

    /**
     * KP S5.5 T4: after every judgement, each budget said of a cap agrees with its cap (the walk's two counts of one thing) — one said of a
     * kind's `max_fires` has left what the cap leaves the kind in its window, counted as the engine counts it; one said of a cap that a
     * counter of its name is read against has left its ceiling less the counter, and that ceiling is such a cap. The local day is
     * the walk's `clock.zone`, UTC when it gives none. A budget no record has touched starts where its cap does: nothing to compare.
     */
    private fun agree(where: String) {
        val now = now()
        val zone = zoneOf(facts.getValue(current)[CLOCK_ZONE])
        val today = localDay(now, zone)
        for ((name, subject) in counted()) {
            val budget = master.engagement.budgets[name] ?: continue
            val standing = state.budgets[name to subject]
            // KP S5.8 T11: of a budget whose limit a gauge sets, what is left as the gauge says it — the count that decides.
            val left = (if (budget.allotment is Allotment.Gauge) engine.limitLeft(state, name, subject, today) else engine.left(state, name, subject, today)) ?: continue
            val cap: Long = when (val allotment = budget.allotment) {
                // KP S5.8 T11: a limit a gauge sets — the cap a kind's max_fires or a counter of the budget's name reads through it — less
                // what that count counted; a budget no cap reads (a wake's) has nothing to agree with.
                is Allotment.Gauge -> {
                    val limit = checkNotNull(engine.limit(state, allotment.gauge, subject, today))
                    val kind = master.kinds.values.firstOrNull { it.maxFiresGauge == allotment.gauge }
                    val stage = subject.takeIf { budget.per == BudgetScope.STAGE }
                    val from = subject.takeIf { budget.per == BudgetScope.SEAT } ?: ""
                    when {
                        kind != null -> limit - fires(state, kind, from, stage, null, kind.maxFiresByRobots?.let { false }, null, { zone }) { now }
                        readsThroughItsGauge(name, allotment.gauge) -> limit - state.counter(subject, name)
                        else -> continue
                    }
                }
                is Allotment.MaxFires -> {
                    val kind = master.kinds.getValue(allotment.kind)
                    val stage = subject.takeIf { budget.per == BudgetScope.STAGE }
                    val from = subject.takeIf { budget.per == BudgetScope.SEAT } ?: ""
                    checkNotNull(maximum(master, kind)).toLong() - fires(state, kind, from, stage, null, kind.maxFiresByRobots?.let { false }, null, { zone }) { now }
                }
                is Allotment.Cap -> {
                    val ceiling = standing?.ceiling ?: checkNotNull((master.engagement.caps[allotment.cap] as? kp.rules.Literal.Number)?.value?.toLong())
                    val read = master.lifecycle.machines.values.flatMap { it.transitions }.flatMap { it.require }
                        .filterIsInstance<kp.rules.Requirement.Counter>().filter { it.name == name }.mapNotNull { (it.comparison?.value as? kp.rules.Value.Cap)?.name }
                    val caps = read.mapNotNull { (master.engagement.caps[it] as? kp.rules.Literal.Number)?.value?.toLong() }.toSet()
                    if (ceiling !in caps) throw AssertionError("$where: budget $name of $subject has the ceiling $ceiling, which is no cap its counter is read against (${caps.sorted()})")
                    ceiling - state.counter(subject, name)
                }
                else -> continue
            }
            if (left != cap) throw AssertionError("$where: budget $name of $subject has $left left, its cap $cap — two counts of one thing differ")
        }
    }

    /**
     * KP S5.5 T4: every budget said of a cap and each subject either count has counted: one a `budget` record names, a stage or a
     * sender of a delivery of the kind a budget is said of, a subject whose counter of the budget's name moved — so that a cap that
     * counts while its budget is never spent is found too.
     */
    private fun counted(): Set<Pair<String, String>> {
        val subjects = LinkedHashSet(state.budgets.keys)
        for (budget in master.engagement.budgets.values) when (val allotment = budget.allotment) {
            // KP S5.8 T11: a budget whose gauge a kind's max_fires reads, or a counter of its name is read against.
            is Allotment.Gauge -> {
                master.kinds.values.filter { it.maxFiresGauge == allotment.gauge }.forEach { kind ->
                    state.delivered.values.filter { it.kind == kind.name }.forEach { delivery ->
                        (if (budget.per == BudgetScope.STAGE) delivery.stage else delivery.from)?.let { subjects += budget.name to it }
                    }
                }
                if (readsThroughItsGauge(budget.name, allotment.gauge)) state.counters.filterValues { budget.name in it }.keys.forEach { subjects += budget.name to it }
            }
            is Allotment.MaxFires -> state.delivered.values.filter { it.kind == allotment.kind }.forEach { delivery ->
                (if (budget.per == BudgetScope.STAGE) delivery.stage else delivery.from)?.let { subjects += budget.name to it }
            }
            is Allotment.Cap -> state.counters.filterValues { budget.name in it }.keys.forEach { subjects += budget.name to it }
            else -> Unit
        }
        return subjects
    }

    /** KP S5.8 T11: whether a counter named [counter] is read against `{gauge: [gauge]}` by a transition's requirement. */
    private fun readsThroughItsGauge(counter: String, gauge: String): Boolean = master.lifecycle.machines.values.flatMap { it.transitions }.flatMap { it.require }
        .filterIsInstance<kp.rules.Requirement.Counter>().any { it.name == counter && (it.comparison?.value as? kp.rules.Value.Gauge)?.name == gauge }

    /** Whether [step]'s message is a seat's: not Bora's, the mailroom's or a robot's. */
    private fun seats(step: Map<String, Datum>): Boolean {
        val who = step["who"].text() ?: return false
        return who != "bora" && who != "mailroom" && step["by"].text()?.startsWith("robot:") != true
    }

    private fun arrival(step: Map<String, Datum>, index: Int, stageId: String): Decision {
        val id = "m-walk-%06d".format(index)
        step["id"].text()?.let { ids[it] = id }
        val kind = step.getValue("kind").text()!!
        val who = step["who"].text() ?: master.kinds.getValue(kind).from.first()
        val replyTo = step["re"].text()?.let { messages.getValue(ids.getValue(it)) } ?: emitted(kind, index)
        // KP S5.9 T3: a phase the step names as the walk writes it, `P<n>`, is this harness's phase of that number ([phaseId]).
        val args = (step["args"] ?: Datum.Fields(emptyMap())).let { given ->
            val phase = given.fields()["phase"].text()?.takeIf { PHASE_WORD.matches(it) } ?: return@let given
            Datum.Fields(given.fields() + ("phase" to Datum.Text(phaseId(phase))))
        }
        val to = when (val destination = master.kinds.getValue(kind).to) {
            is Destination.Parties -> destination.names.first()
            is Destination.Reply -> replyTo!!.from.value
            Destination.AnySeat -> args.fields()["seat"].text() ?: who
            Destination.Manager -> master.engagement.managerOf(who) ?: "mailroom"
        }
        val by = step["by"].text() ?: if (who == "bora") "bora-cli" else "seat:$who"
        val optional = listOfNotNull(replyTo?.let { """"re":"${it.id.value}"""" }, step["body"]?.let { """"body":${it.json()}""" },
            """"signed":true""".takeIf { step["signed"].text() == "bora" })
        val message = write("""{"id":"$id","thread":"${replyTo?.thread?.value ?: id}","from":"$who","to":"$to","kind":"$kind","stage":"$stageId",""" +
            """"subject":"$kind","created":"${now()}","by":"$by","args":${args.json()}${optional.joinToString("") { ",$it" }}}""") as Message
        messages[id] = message
        val trigger = Trigger.Arrival(message)
        val decision = engine.judge(state, trigger, Facts.collect(engine.needs(state, trigger), ::observe))
        // S5.6 T2: kept back by a `wait:` — a seat's message is refused, another waits and is judged again after each step.
        if (decision.outcome == Outcome.HOLD && seats(step)) write(refusedRecord(decision, id))
        else if (decision.outcome == Outcome.HOLD) keep(decision, trigger)
        else if (decision.outcome == Outcome.REFUSE) write(refusedRecord(decision, id))
        else {
            write(deliveredRecord(decision, id, to))
            record(decision, id)
        }
        return decision
    }

    /**
     * KP S5.5 T4: a reply of [kind] that names no message answers the last emit of the rules whose kind it replies to — a grant-request,
     * a ruling-request: written now as the mailroom would have delivered it, `by` the rule that emitted it. Null when none waits.
     */
    private fun emitted(kind: String, index: Int): Message? {
        if (master.kinds.getValue(kind).to !is Destination.Reply) return null
        val (emit, cause) = emits.lastOrNull { (emit, _) -> kind in master.kinds[emit.kind]?.replies.orEmpty() } ?: return null
        emits.removeAll { it.first === emit }
        val id = "m-emit-%06d".format(index)
        val to = emit.to ?: return null
        val message = write("""{"id":"$id","thread":"$cause","from":"$THE_MAILROOM","to":"$to","kind":"${emit.kind}","stage":"${stage(current)}",""" +
            """"subject":"${emit.kind}","created":"${now()}","by":"effect:${emit.rule}","re":"$cause","args":${Datum.Fields(emit.args).json()}}""") as Message
        messages[id] = message
        write("""{"event":"delivered","id":"$id","to":["$to"],"class":"A"}""")
        return message
    }

    /** The transitions a decision moves, the budgets it spends (KP S5.5 T2) and the operations it requests, caused by [cause]. */
    private fun record(decision: Decision, cause: String) {
        decision.effects.filterIsInstance<Requested.Emit>().forEach { emits += it to cause }
        transitionRecords(decision, cause).forEach(::write)
        budgetRecords(decision, cause).forEach(::write)
        decision.effects.filterIsInstance<Requested.Do>().forEach { effect ->
            write("""{"event":"op","op":"${effect.operation}","phase":"requested","cause":"$cause","with":${Datum.Fields(effect.with).json()}}""")
        }
    }
}

/** KP S5.9 T3: a phase as a walk writes it, `P<n>`. */
private val PHASE_WORD = Regex("^P[0-9]+$")

/** KP S5.9 T3: a walk's phase `P<n>` as this harness plays it — of its effort, `WALK`. */
private fun phaseId(phase: String): String = if ('/' in phase) phase else "WALK/$phase"

/**
 * The walks under `rules/walks/` that need no robot: no step sent by a robot, no observed event, no robot's send, wake, rule or hold
 * expected. KP S5.9: each walk's steps as the walker reads them, asked once for all (`check-rules.py --definitions`).
 */
fun walksThatNeedNoRobot(): List<String> = definitions().mapNotNull { definition ->
    val steps = (definition.fields["steps"] as Datum.Items).items.map { it.fields() }
    val robotic = steps.any { step -> step["by"].text()?.startsWith("robot:") == true || step["event"] != null || step["expect"].fields().keys.any { it in setOf("sends", "wakes", "rules", "held") } }
    definition.fields["name"].text().takeUnless { robotic }
}

/** KP S5.9: every walk of rules/walks/ as the walker reads it, in one run of it. */
private fun definitions(): List<Datum.Fields> {
    val process = ProcessBuilder(File(root, "build/python/bin/python").path, "scripts/check-rules.py", "--definitions").directory(root).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readLines()
    check(process.waitFor() == 0) { output.joinToString("\n") }
    return output.filter { it.startsWith("WALK ") }.map { parseDatum(it.removePrefix("WALK ")) as Datum.Fields }
}

/** S5.6 T4: the result a walk's step gives for a performer that waits. */
private const val WAITING = "waiting"
