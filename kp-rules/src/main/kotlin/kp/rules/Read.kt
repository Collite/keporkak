package kp.rules

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** One file being typed: every problem found in it names the file and, where there is one, the rule's id. */
internal class Doc(val file: String, private val report: Report) {
    fun problem(id: String?, message: String) = report.add(file, id, message)

    fun mapping(node: Node?, id: String?, what: String): Node.Mapping? = when (node) {
        is Node.Mapping -> node
        null -> null
        else -> null.also { problem(id, "$what must be a map") }
    }

    fun sequence(node: Node?, id: String?, what: String): List<Node>? = when (node) {
        is Node.Sequence -> node.items
        null -> null
        else -> null.also { problem(id, "$what must be a list") }
    }

    fun text(node: Node?, id: String?, what: String): String? = when {
        node == null -> null
        node is Node.Scalar && node.literal is Literal.Text -> (node.literal as Literal.Text).value
        else -> null.also { problem(id, "$what must be text") }
    }

    fun texts(node: Node?, id: String?, what: String): List<String>? =
        sequence(node, id, what)?.mapNotNull { text(it, id, "$what's item") }

    fun textMap(node: Node?, id: String?, what: String): Map<String, String>? =
        mapping(node, id, what)?.entries?.mapNotNull { (key, value) -> text(value, id, "$what.$key")?.let { key to it } }?.toMap()

    fun bool(node: Node?, id: String?, what: String): Boolean? = when {
        node == null -> null
        node is Node.Scalar && node.literal is Literal.Bool -> (node.literal as Literal.Bool).value
        else -> null.also { problem(id, "$what must be true or false") }
    }

    fun whole(node: Node?, id: String?, what: String): Int? {
        val number = ((node as? Node.Scalar)?.literal as? Literal.Number)?.value
        return when {
            node == null -> null
            number != null && number.signum() >= 0 && number.stripTrailingZeros().scale() <= 0 -> number.toInt()
            else -> null.also { problem(id, "$what must be a whole number") }
        }
    }

    fun literal(node: Node?, id: String?, what: String): Literal? = when (node) {
        null -> null
        is Node.Scalar -> node.literal
        else -> null.also { problem(id, "$what must be a single value") }
    }

    fun duration(node: Node?, id: String?, what: String): Duration? {
        val text = (node as? Node.Scalar)?.text
        return when {
            node == null || (node as? Node.Scalar)?.literal == Literal.Null -> null
            text != null && duration(text) != null -> duration(text)
            else -> null.also { problem(id, "$what must be a duration such as 15m, 4h or 1d") }
        }
    }

    /** Version 1 is the only one there is. */
    fun version(fields: Fields) {
        val version = fields["version"]
        if (version == null || (version as? Node.Scalar)?.literal != Literal.Number(java.math.BigDecimal.ONE)) problem(null, "version must be 1")
    }

    fun fields(node: Node.Mapping, id: String?) = Fields(node, this, id)
}

private val durationForm = Regex("([0-9]+(?:\\.[0-9]+)?)(s|m|h|d)")

/**
 * A duration as the rules — and every fact that returns one — write it (contracts.md §4.4): a number and a unit,
 * `0s`, `42.5s`, `15m`, `4h`, `1d`. Null for anything else; a bare number is not this form.
 */
fun duration(text: String): Duration? = durationForm.matchEntire(text)?.let { match ->
    val amount = match.groupValues[1].toDouble()
    when (match.groupValues[2]) {
        "s" -> amount.seconds
        "m" -> amount.minutes
        "h" -> amount.hours
        else -> amount.days
    }
}

/** Strict access to one map: [close] reports every key that no reader asked for. */
internal class Fields(val node: Node.Mapping, private val doc: Doc, private val id: String?) {
    private val asked = mutableSetOf<String>()
    operator fun get(key: String): Node? {
        asked += key
        return node.entries[key]
    }
    fun has(key: String) = key in node.entries
    val keys: Set<String> get() = node.entries.keys
    fun close() {
        for (key in node.entries.keys - asked) doc.problem(id, "unknown field '$key'")
    }
}

internal val requirementForms = listOf("fact", "arg", "msg", "re", "counter", "attest", "signed", "op", "holds", "any", "not", "always")
internal val comparisons = Operator.entries.associateBy { it.key }
/** KP S5.10 T1: the form of a delegation's pattern, `{item: <field>}`. */
internal const val ITEM = "item"
/** KP S5.10 T5: the block of `engagement.yaml` that admits the Deputy's act for the Admin. */
internal const val FOR_THE_ADMIN = "for_the_admin"
private val references = setOf("cap", "gauge", "arg", "msg", "re", "roster", "office", "budget", "engagement", "robot", "trigger")

/** The forms of contracts.md §4.1 — requirements, values, effects — read for one rule (its [id]) of one file. */
internal class Forms(private val doc: Doc, private val id: String?, private val items: Boolean = false) {
    private fun problem(message: String) = doc.problem(id, message)

    /** A list of requirements; a literal number anywhere inside it is a problem (contracts.md §4). */
    fun requirements(node: Node?): List<Requirement> {
        val items = when (node) {
            is Node.Sequence -> node.items
            else -> return emptyList<Requirement>().also { problem("require must be a list") }
        }
        if (items.any(::holdsNumber)) problem("literal number inside a requirement")
        return items.mapNotNull(::requirement)
    }

    /** One requirement standing alone (an effect's `if:`, a class case, `active_when`, `next_when`). */
    fun single(node: Node): Requirement? {
        if (holdsNumber(node)) problem("literal number inside a requirement")
        return requirement(node)
    }

    private fun requirement(node: Node): Requirement? {
        val mapping = node as? Node.Mapping
        // KP S5.10 T1: `{item: …}` is a form of a delegation's pattern alone.
        val forms = mapping?.entries?.keys?.filter { it in requirementForms || (items && it == ITEM) }.orEmpty()
        if (mapping == null || forms.size != 1) return null.also { problem("unknown requirement form") }
        val form = forms.single()
        val fields = Fields(mapping, doc, id)
        val target = fields[form]!!
        return when (form) {
            "any" -> (target as? Node.Sequence)?.items?.mapNotNull(::requirement)?.let { Requirement.Any(it) }
                .also { if (target !is Node.Sequence) problem("any must contain requirements") }
            "not" -> {
                if (target is Node.Mapping && "not" in target.entries) problem("a requirement negates a negation")
                requirement(target)?.let { Requirement.Not(it) }
            }
            "always" -> ((target as? Node.Scalar)?.literal as? Literal.Bool)?.let { Requirement.Always(it.value) }
                .also { if (it == null) problem("always must be boolean") }
            else -> {
                val name = (target as? Node.Scalar)?.text ?: return null.also { problem("requirement name must be a string") }
                named(form, name, fields)
            }
        }.also { fields.close() }
    }

    private fun named(form: String, name: String, fields: Fields): Requirement? {
        val comparison = if (form in setOf("attest", "signed", "op", "holds")) null else comparison(fields)
        return when (form) {
            "fact" -> Requirement.Fact(call(fields, name), comparison)
            "arg" -> Requirement.Arg(name, comparison)
            "counter" -> Requirement.Counter(name, comparison)
            "attest" -> Requirement.Attest(name)
            "holds" -> Requirement.Holds(name)
            "msg" -> MessageField.entries.firstOrNull { it.key == name }?.let { Requirement.Message(it, comparison) }
                .also { if (it == null) problem("unknown message field") }
            "re" -> ReplyField.entries.firstOrNull { it.key == name }?.let { Requirement.Reply(it, comparison) }
                .also { if (it == null) problem("unknown reply field") }
            ITEM -> ItemField.entries.firstOrNull { it.key == name }?.let { Requirement.Item(it, comparison) }
                .also { if (it == null) problem("unknown item field") }
            "signed" -> if (name == "bora") Requirement.Signed(name) else null.also { problem("unknown signer") }
            else -> Outcome.entries.firstOrNull { it.key == (fields["eq"] as? Node.Scalar)?.text }?.let { Requirement.Operation(name, it) }
                .also { if (it == null) problem("unknown operation result") }
        }
    }

    private fun comparison(fields: Fields): Comparison? {
        val present = fields.keys.filter { it in comparisons }
        if (present.size > 1) problem("more than one comparison in one requirement")
        val operator = present.firstOrNull() ?: return null
        return value(fields[operator]!!)?.let { Comparison(comparisons.getValue(operator), it) }
    }

    /** `{fact: <name>, <params…>}`: every key but the name and a comparison is a parameter. */
    private fun call(fields: Fields, name: String): FactCall {
        val params = fields.keys.filter { it != "fact" && it !in comparisons }.associateWith { key ->
            value(fields[key]!!, fieldsAllowed = key == "where" || key == "since")
        }
        return FactCall(name, params.filterValues { it != null }.mapValues { it.value!! })
    }

    /** A value (contracts.md §4.1). A plain map is a value only where a form takes one ([fieldsAllowed]). */
    fun value(node: Node, fieldsAllowed: Boolean = false): Value? = when (node) {
        is Node.Scalar -> Value.Constant(node.literal)
        is Node.Sequence -> Value.Items(node.items.mapNotNull { value(it) })
        is Node.Mapping -> when {
            "fact" in node.entries -> {
                val fields = Fields(node, doc, id)
                (fields["fact"] as? Node.Scalar)?.text?.let { Value.Fact(call(fields, it)) }
                    .also { if (it == null) problem("requirement name must be a string") }
            }
            node.entries.size == 1 && node.entries.keys.single() in references -> reference(node.entries.keys.single(), node.entries.values.single())
            fieldsAllowed -> fields(node)
            else -> null.also { problem("unknown value form ${node.entries.keys.joinToString(", ", "{", "}")}") }
        }
    }

    fun fields(node: Node.Mapping): Value.Fields =
        Value.Fields(node.entries.mapNotNull { (key, item) -> value(item, fieldsAllowed = key == "since" || key == "where")?.let { key to it } }.toMap())

    private fun reference(key: String, target: Node): Value? {
        val name = (target as? Node.Scalar)?.text ?: return null.also { problem("{$key: …} must name a text") }
        return when (key) {
            "cap" -> Value.Cap(name)
            "gauge" -> Value.Gauge(name)
            "arg" -> Value.Arg(name)
            "msg" -> MessageField.entries.firstOrNull { it.key == name }?.let { Value.Message(it) }.also { if (it == null) problem("unknown message field") }
            "re" -> ReplyField.entries.firstOrNull { it.key == name }?.let { Value.Reply(it) }.also { if (it == null) problem("unknown reply field") }
            "engagement" -> Value.Engagement(name)
            "robot" -> Value.Robot(name)
            "trigger" -> Value.Trigger(name)
            else -> Value.Pool(PoolFile.entries.single { it.key == key }, name)
        }
    }

    /** A transition's effect: `emit`, `do`, `count`, (S5.4 T5) `hold` or (S5.5 T3, T6) `spend` and `move`, each with an optional `if:` and `wait:`. */
    fun effect(node: Node): Effect? = effectOf(node, setOf("emit", "do", "count", "hold", SPEND, MOVE), "unknown effect")

    /** A kind's expiry effect: `emit`, `report`, `transition`, `do` or `wait`. */
    fun expiry(node: Node): Effect? = effectOf(node, setOf("emit", "report", "transition", "do", "wait"), "invalid expiry effect")

    /** KP S5.5 T3, T6, T8: a kind's effect at its delivery — `spend`, `move` or `reset`, each with an optional `if:`. */
    fun delivery(node: Node): Effect? = effectOf(node, setOf(SPEND, MOVE, RESET), "invalid effect of a kind: spend, move or reset")

    private fun effectOf(node: Node, allowed: Set<String>, refusal: String): Effect? {
        val mapping = node as? Node.Mapping
        // S5.4 T5: on a transition's effect `wait:` stands beside `if:`; on an expiry `{wait: again}` is an effect of its own.
        val forms = setOf("emit", "do", "count", "report", "transition", "hold", SPEND, MOVE, RESET) + (if (WAIT_AGAIN in allowed) setOf(WAIT_AGAIN) else emptySet())
        val kinds = mapping?.entries?.keys?.filter { it in forms }.orEmpty()
        if (mapping == null || kinds.size != 1 || kinds.single() !in allowed) return null.also { problem(refusal) }
        val fields = Fields(mapping, doc, id)
        val condition = fields["if"]?.let(::single)
        val wait = if (WAIT_AGAIN in allowed || RESET in allowed) emptyList() else fields["wait"]?.let(::requirements).orEmpty()
        if (kinds.single() == "hold") return hold(fields, condition, wait).also { fields.close() }
        if (kinds.single() == SPEND || kinds.single() == MOVE) return units(kinds.single(), fields, condition, wait).also { fields.close() }
        val name = doc.text(fields[kinds.single()], id, kinds.single()) ?: return null
        val effect = when (kinds.single()) {
            "emit" -> {
                val to = fields["to"]?.let { value(it) }
                val args = arguments(fields["args"])
                if (!fields.has("to")) problem("an emit names its destination")
                to?.let { Effect.Emit(name, it, args, condition, wait) }
            }
            "do" -> Effect.Do(name, arguments(fields["with"]), condition, wait)
            "count" -> Effect.Count(name, condition, wait)
            "report" -> MessageClass.entries.firstOrNull { it.name == (fields["class"] as? Node.Scalar)?.text }
                ?.let { Effect.Report(name, it, condition) }.also { if (it == null) problem("a report names its class: A, B or C") }
            "wait" -> if (name == "again") Effect.Wait(condition) else null.also { problem("wait must be again") }
            RESET -> if (name == Window.DAY.key) Effect.Reset(Window.DAY, condition) else null.also { problem("reset must be day") }
            else -> Effect.Transition(name, condition)
        }
        fields.close()
        return effect
    }

    /**
     * KP S5.5 T3, T6: `{spend: <budget>, units: <n>}` or `{move: <budget>, units: <n>}` — the budget a name, or (a move's) a value such
     * as `{arg: budget}`; `units` a value, one when the rule names none. Whether a name is a budget is the rule set's to say.
     */
    private fun units(form: String, fields: Fields, condition: Requirement?, wait: List<Requirement>): Effect? {
        val budget = fields[form]?.let { value(it) } ?: return null
        if (form == SPEND && budget !is Value.Constant) problem("spend names its budget")
        val units = fields["units"]?.let { value(it) } ?: Value.Constant(Literal.Number(java.math.BigDecimal.ONE))
        return if (form == SPEND) Effect.Spend(budget, units, condition, wait) else Effect.Move(budget, units, condition, wait)
    }

    /**
     * S5.4 T5: `{hold: <subject>, release: <role | reports_to>, until: <requirement>}` — the subject a value, whose the release is
     * a role (checked against the engagement at load) or `reports_to`, and the one requirement that ends it.
     */
    private fun hold(fields: Fields, condition: Requirement?, wait: List<Requirement>): Effect? {
        val subject = fields["hold"]?.let { value(it) }
        val release = fields["release"]?.let { doc.text(it, id, "release") }.also { if (!fields.has("release")) problem("a hold names whose the release is: release") }
        val until = fields["until"]?.let(::single).also { if (!fields.has("until")) problem("a hold names the requirement that ends it: until") }
        if (subject == null || release == null || until == null) return null
        return Effect.Hold(subject, release, until, condition, wait)
    }

    /** An effect's `with:` or `args:`, or a send's `args:`: named values. */
    fun arguments(node: Node?): Map<String, Value> = when (node) {
        null -> emptyMap()
        is Node.Mapping -> node.entries.mapNotNull { (key, item) -> value(item, fieldsAllowed = true)?.let { key to it } }.toMap()
        else -> emptyMap<String, Value>().also { problem("arguments must be a map") }
    }

    private fun holdsNumber(node: Node): Boolean = when (node) {
        is Node.Scalar -> (node.literal as? Literal.Number)?.value?.signum()?.let { it != 0 } ?: false
        is Node.Sequence -> node.items.any(::holdsNumber)
        is Node.Mapping -> node.entries.values.any(::holdsNumber)
    }
}

// rules/stage-lifecycle.yaml

private val companionMachines = listOf("found_item", "flag_thread", "seat", "phase", "presence")

internal fun readLifecycle(doc: Doc, node: Node): Lifecycle? {
    val fields = doc.fields(doc.mapping(node, null, "the lifecycle") ?: return null, null)
    doc.version(fields)
    val states = states(doc, fields["states"], "stage") ?: return null.also { if (!fields.has("states")) doc.problem(null, "missing states") }
    val stage = Machine("stage", states, transitions(doc, fields["transitions"]))
    val companions = companionMachines.filter { fields.has(it) }.mapNotNull { name ->
        val machine = doc.fields(doc.mapping(fields[name], null, name) ?: return@mapNotNull null, null)
        val machineStates = states(doc, machine["states"], name) ?: emptyMap()
        Machine(name, machineStates, transitions(doc, machine["transitions"])).also { machine.close() }
    }.associateBy { it.name }
    val active = doc.texts(fields["active_states"], null, "active_states") ?: emptyList()
    val counters = doc.mapping(fields["counters"], null, "counters")?.entries?.mapNotNull { (name, declaration) ->
        val counter = doc.fields(doc.mapping(declaration, null, "counter $name") ?: return@mapNotNull null, null)
        val scope = Scope.entries.firstOrNull { it.key == (counter["scope"] as? Node.Scalar)?.text }
        counter.close()
        if (scope == null) null.also { doc.problem(null, "counter $name: scope must be stage, seat or effort") } else Counter(name, scope)
    }?.associateBy { it.name } ?: emptyMap()
    fields.close()
    return Lifecycle(stage, companions, active, counters)
}

/** The stage machine's states are a map with their flags; a companion's may be a plain list of names. */
private fun states(doc: Doc, node: Node?, machine: String): Map<String, State>? = when (node) {
    is Node.Sequence -> node.items.mapNotNull { doc.text(it, null, "a $machine state") }.associateWith { State(it, null, false, false, false) }
    is Node.Mapping -> node.entries.map { (name, flags) ->
        val state = flags as? Node.Mapping
        if (state == null) doc.problem(null, "state $name must be a map")
        val read = state?.let { doc.fields(it, null) }
        State(
            name,
            read?.get("desc")?.let { doc.text(it, null, "state $name's desc") },
            read?.get("terminal")?.let { doc.bool(it, null, "state $name's terminal") } ?: false,
            read?.get("bora_gate")?.let { doc.bool(it, null, "state $name's bora_gate") } ?: false,
            read?.get("overlay")?.let { doc.bool(it, null, "state $name's overlay") } ?: false,
        ).also { read?.close() }
    }.associateBy { it.name }
    null -> null
    else -> null.also { doc.problem(null, "$machine states must be a map or a list") }
}

private fun transitions(doc: Doc, node: Node?): List<Transition> =
    (doc.sequence(node, null, "transitions") ?: emptyList()).mapNotNull { transition(doc, it) }

private fun transition(doc: Doc, node: Node): Transition? {
    val mapping = doc.mapping(node, null, "a transition") ?: return null
    val id = (mapping.entries["id"] as? Node.Scalar)?.text
    val owner = id ?: "${(mapping.entries["from"] as? Node.Scalar)?.text}→${(mapping.entries["to"] as? Node.Scalar)?.text}"
    val fields = doc.fields(mapping, owner)
    fields["id"]
    val from = (fields["from"] as? Node.Scalar)?.text
    val to = (fields["to"] as? Node.Scalar)?.text
    if (!fields.has("require")) {
        // Reported once; the arrow still counts for the machine's exits and reachability, as check-rules.py counts it.
        doc.problem(owner, "guard has no machine form")
        val kind = (fields["kind"] as? Node.Scalar)?.text
        return if (id != null && from != null && to != null) Transition(id, from, to, kind, Event.MESSAGE, null, emptyList(), emptyList()) else null
    }
    listOf("id", "on", "effects").filterNot { fields.has(it) }.forEach { doc.problem(owner, "missing $it") }
    val forms = Forms(doc, owner)
    val eventName = (fields["on"] as? Node.Scalar)?.text ?: "message"
    val event = Event.entries.firstOrNull { it.key == eventName }
    if (event == null) doc.problem(owner, "unknown trigger '$eventName'")
    val kind = fields["kind"]?.let { doc.text(it, owner, "kind") }
    val guard = fields["guard"]?.let { doc.text(it, owner, "guard") }
    val require = forms.requirements(fields["require"])
    val effects = (doc.sequence(fields["effects"], owner, "effects") ?: emptyList()).mapNotNull(forms::effect)
    if (from == null || to == null) doc.problem(owner, "a transition names its from and to states")
    fields.close()
    if (id == null || from == null || to == null || event == null) return null
    return Transition(id, from, to, kind, event, guard, require, effects)
}

// rules/message-kinds.yaml

private val kindFields = listOf("args", "class", "window", "max_fires", "deadline", "expiry")

internal fun readKinds(doc: Doc, node: Node): Map<String, Kind>? {
    val fields = doc.fields(doc.mapping(node, null, "the kinds file") ?: return null, null)
    doc.version(fields)
    fields["refused_by_construction"]?.let { doc.texts(it, null, "refused_by_construction") }
    val kinds = doc.mapping(fields["kinds"], null, "kinds") ?: return null.also { doc.problem(null, "missing kinds") }
    fields.close()
    return kinds.entries.mapNotNull { (name, definition) -> kind(doc, name, definition) }.associateBy { it.name }
}

private fun kind(doc: Doc, name: String, node: Node): Kind? {
    val fields = doc.fields(doc.mapping(node, name, "a kind") ?: return null, name)
    kindFields.filterNot { fields.has(it) }.forEach { doc.problem(name, "missing $it") }
    if (!fields.has("require")) doc.problem(name, "guard has no machine form")
    val forms = Forms(doc, name)
    val from = doc.text(fields["from"], name, "from")?.split("|")?.map { it.trim() }
    val to = destination(doc, name, fields["to"])
    val cc = fields["cc"]?.let { doc.texts(it, name, "cc") } ?: emptyList()
    // A quiet copy is a copy (contracts.md §2.2, Amendment 61): a role it names that the kind does not copy is refused.
    val quiet = fields["quiet"]?.let { doc.texts(it, name, "quiet") } ?: emptyList()
    quiet.filterNot { it in cc }.forEach { doc.problem(name, "quiet names '$it', which is not in its cc") }
    val prose = listOf("fires", "guard", "reply", "note", "on_expiry").associateWith { fields[it]?.let { node -> doc.text(node, name, it) } }
    val replies = fields["replies"]?.let { doc.texts(it, name, "replies") } ?: emptyList()
    val args = doc.mapping(fields["args"], name, "args")?.entries?.mapNotNull { (arg, spec) -> argSpec(doc, name, arg, spec)?.let { arg to it } }?.toMap() ?: emptyMap()
    val classRule = classRule(doc, name, forms, fields["class"])
    // KP S5.8 T5: `max_fires: {gauge: <name>}` — the cap read through its gauge.
    val maxFiresNode = fields["max_fires"]
    val maxFiresGauge = (maxFiresNode as? Node.Mapping)?.let { mapping ->
        (mapping.entries["gauge"] as? Node.Scalar)?.text?.takeIf { mapping.entries.size == 1 } ?: null.also { doc.problem(name, "max_fires must be a whole number, null or {gauge: <name>}") }
    }
    val maxFires = maxFiresNode?.takeIf { it !is Node.Mapping }?.let { if ((it as? Node.Scalar)?.literal == Literal.Null) null else doc.whole(it, name, "max_fires") }
    // S5.17 T6: a robot's sends of the kind have a cap of their own, apart from the seats' (P5 retro item 14).
    val maxFiresByRobots = fields["max_fires_by_robots"]?.let { doc.whole(it, name, "max_fires_by_robots") }
    // S5.4 T12: the replies to some kinds have a cap of their own, apart from the others'.
    val inReplyTo = doc.mapping(fields["max_fires_in_reply_to"], name, "max_fires_in_reply_to")?.entries
        ?.mapNotNull { (replied, cap) -> doc.whole(cap, name, "max_fires_in_reply_to.$replied")?.let { replied to it } }?.toMap() ?: emptyMap()
    // KP S5.9 T5: `phase` is a phase's budget's window only, never a kind's.
    val window = Window.entries.firstOrNull { it.key == (fields["window"] as? Node.Scalar)?.text }?.takeIf { it != Window.PHASE }
    if (window == null) doc.problem(name, "invalid window")
    val deadline = doc.duration(fields["deadline"], name, "deadline")
    val expiry = (doc.sequence(fields["expiry"], name, "expiry") ?: emptyList()).mapNotNull(forms::expiry)
    val require = if (fields.has("require")) forms.requirements(fields["require"]) else emptyList()
    val opens = fields["opens"]?.let { opens(doc, name, it, deadline) }
    // KP S5.5 T3, T6, T8: what its delivery does to a budget.
    val effects = fields["effects"]?.let { (doc.sequence(it, name, "effects") ?: emptyList()).mapNotNull(forms::delivery) }.orEmpty()
    // KP S5.10 T2 (D-367, D-433): what the Admin sends says whether it is reserved to his own signature; nothing else says it.
    val reserved = fields["reserved"]?.let { node ->
        val text = when (val literal = (node as? Node.Scalar)?.literal) { is Literal.Bool -> literal.value.toString(); is Literal.Text -> literal.value; else -> null }
        Reserved.entries.firstOrNull { it.key == text } ?: null.also { doc.problem(name, "reserved must be true, false or per-repository") }
    }
    if (from != null && BORA_ROLE in from && !fields.has("reserved")) doc.problem(name, "reserved: a kind the Admin sends says whether only his own signature sends it — true, false or per-repository")
    if (from != null && BORA_ROLE !in from && fields.has("reserved")) doc.problem(name, "reserved: only a kind the Admin sends says it")
    fields.close()
    if (from == null || to == null || classRule == null || window == null) return null
    return Kind(name, from, to, cc, prose["fires"], prose["guard"], prose["reply"], replies, prose["note"], prose["on_expiry"],
        args, classRule, maxFires, window, deadline, expiry, require, quiet, opens, maxFiresByRobots, inReplyTo, effects, maxFiresGauge, reserved)
}

/**
 * A kind's `opens` (contracts.md §4.2, §9 "For S5.3", Amendment 124): `{job: {closes: [<kinds>], promised: <duration>}}` —
 * `closes` a list of kinds, `promised` a positive duration, which a kind with no [deadline] must give. Whether each kind of
 * `closes` is one its addressee sends is the rule set's to say ([jobsCheck]).
 */
private fun opens(doc: Doc, name: String, node: Node, deadline: Duration?): Opens? {
    val outer = (node as? Node.Mapping)?.entries
    val job = (outer?.get("job") as? Node.Mapping)?.entries
    if (outer == null || outer.keys != setOf("job") || job == null) return null.also { doc.problem(name, "opens must be {job: {closes, promised}}") }
    (job.keys - setOf("closes", "promised")).sorted().forEach { doc.problem(name, "opens.job: unknown field '$it'") }
    val closes = (job["closes"] as? Node.Sequence)?.items?.map { (it as? Node.Scalar)?.text }
    if (closes.isNullOrEmpty() || closes.any { it == null }) return null.also { doc.problem(name, "opens.job.closes must be a list of kinds") }
    val promised = job["promised"]?.let { promised -> (promised as? Node.Scalar)?.text?.let(::duration)?.takeIf { it.isPositive() } ?: null.also { doc.problem(name, "opens.job.promised must be a duration such as 30m") } }
    if (job["promised"] == null && deadline == null) doc.problem(name, "opens.job.promised is needed: the kind has no deadline")
    return Opens(closes.filterNotNull(), promised)
}

private fun destination(doc: Doc, name: String, node: Node?): Destination? = when {
    node == null -> null.also { doc.problem(name, "missing to") }
    node is Node.Mapping -> {
        val reply = (node.entries["re"] as? Node.Scalar)?.text?.let { field -> ReplyField.entries.firstOrNull { it.key == field } }
        val manager = node.entries.size == 1 && (node.entries["manager"] as? Node.Scalar)?.text == "from"
        if (node.entries.size == 1 && reply != null) Destination.Reply(reply) else if (manager) Destination.Manager
        else null.also { doc.problem(name, "to must be roles, {re: from}, {manager: from} or 'a seat'") }
    }
    (node as? Node.Scalar)?.text == "a seat" -> Destination.AnySeat
    else -> doc.text(node, name, "to")?.let { text -> Destination.Parties(text.split("|").map { it.trim() }) }
}

private fun argSpec(doc: Doc, kind: String, arg: String, node: Node): ArgSpec? {
    val mapping = node as? Node.Mapping
    if (mapping == null || mapping.entries.keys.none { it == "type" || it == "enum" }) return null.also { doc.problem(kind, "untyped argument '$arg'") }
    val fields = doc.fields(mapping, kind)
    val type = fields["type"]?.let { typeNode -> ArgType.entries.firstOrNull { it.key == (typeNode as? Node.Scalar)?.text }.also { if (it == null) doc.problem(kind, "argument '$arg' has an unknown type") } }
    val enum = fields["enum"]?.let { doc.sequence(it, kind, "argument '$arg' enum")?.mapNotNull { item -> doc.literal(item, kind, "argument '$arg' enum item") } }
    val required = fields["required"]?.let { doc.bool(it, kind, "argument '$arg' required") } ?: false
    val items = fields["items"]?.let { argSpec(doc, kind, "$arg[]", it) }
    val requiredFields = fields["required_fields"]?.let { doc.texts(it, kind, "argument '$arg' required_fields") } ?: emptyList()
    fields.close()
    return ArgSpec(type, enum, required, items, requiredFields)
}

private fun classRule(doc: Doc, name: String, forms: Forms, node: Node?): ClassRule? {
    val mapping = node as? Node.Mapping
    val default = MessageClass.entries.firstOrNull { it.name == (mapping?.entries?.get("default") as? Node.Scalar)?.text }
    if (mapping == null || default == null) return null.also { if (node != null) doc.problem(name, "invalid class") }
    val fields = doc.fields(mapping, name)
    fields["default"]
    val cases = (fields["cases"]?.let { doc.sequence(it, name, "class cases") } ?: emptyList()).mapNotNull { case ->
        val entry = case as? Node.Mapping
        val messageClass = MessageClass.entries.firstOrNull { it.name == (entry?.entries?.get("class") as? Node.Scalar)?.text }
        val condition = entry?.entries?.get("if")
        if (entry == null || messageClass == null || condition == null || entry.entries.keys != setOf("if", "class")) return@mapNotNull null.also { doc.problem(name, "invalid class case") }
        forms.single(condition)?.let { ClassCase(it, messageClass) }
    }
    fields.close()
    return ClassRule(default, cases)
}

// rules/engagement.yaml

internal fun readEngagement(doc: Doc, node: Node): Engagement? {
    val mapping = doc.mapping(node, null, "the engagement file") ?: return null
    val fields = doc.fields(mapping, null)
    doc.version(fields)
    listOf("roles", "graduation", "mailroom_declared_effects", "presets", "gauges").filterNot { fields.has(it) }.forEach { doc.problem(null, "missing $it") }
    val principles = fields["principles"]?.let { doc.texts(it, null, "principles") } ?: emptyList()
    val roles = doc.mapping(fields["roles"], null, "roles")?.entries?.map { (role, definition) ->
        val prose = doc.mapping(definition, role, "a role")?.let { doc.fields(it, role) }
        Role(prose?.get("host")?.let { doc.text(it, role, "host") }, prose?.get("may")?.let { doc.text(it, role, "may") },
            prose?.get("never")?.let { doc.text(it, role, "never") },
            reportsTo = prose?.get(REPORTS_TO)?.let { doc.text(it, role, REPORTS_TO) },
            asksFirst = prose?.get("asks_first")?.let { doc.text(it, role, "asks_first") },
            outside = prose?.get("outside")?.let { doc.text(it, role, "outside") },
            beside = prose?.get("beside")?.let { doc.bool(it, role, "beside") } ?: false).also { prose?.close() }.let { role to it }
    }?.toMap() ?: emptyMap()
    line(doc, roles)
    val classes = doc.textMap(fields["classes"], null, "classes")?.mapNotNull { (key, prose) ->
        MessageClass.entries.firstOrNull { it.name == key }?.let { it to prose }.also { if (it == null) doc.problem(null, "unknown class '$key'") }
    }?.toMap() ?: emptyMap()
    val graduation = doc.mapping(fields["graduation"], null, "graduation")?.let { doc.fields(it, null) }?.let { read ->
        Graduation(read["rule"]?.let { doc.text(it, null, "graduation.rule") }, read["N"]?.let { doc.whole(it, null, "graduation.N") },
            read["never"]?.let { doc.texts(it, null, "graduation.never") } ?: emptyList()).also { read.close() }
    } ?: Graduation(null, null, emptyList())
    val caps = doc.mapping(fields["caps"], null, "caps")?.entries?.mapNotNull { (cap, value) -> doc.literal(value, null, "cap $cap")?.let { cap to it } }?.toMap() ?: emptyMap()
    val presence = doc.mapping(fields["presence"], null, "presence")?.let { doc.fields(it, null) }?.let { read ->
        Presence(doc.duration(read["idle_hours_to_absent"], null, "presence.idle_hours_to_absent"),
            read["signals"]?.let { doc.texts(it, null, "presence.signals") } ?: emptyList(),
            read["while_absent"]?.let { doc.text(it, null, "presence.while_absent") },
            read["on_return"]?.let { doc.text(it, null, "presence.on_return") }).also { read.close() }
    }
    val declared = doc.texts(fields["mailroom_declared_effects"], null, "mailroom_declared_effects") ?: emptyList()
    val secondKey = doc.mapping(fields["second_key"], null, "second_key")?.let { doc.fields(it, "second_key") }?.let { read ->
        val forms = Forms(doc, "second_key")
        val otherwise = doc.mapping(read["otherwise"], "second_key", "otherwise")?.entries?.get("class")
        SecondKey(read["rule"]?.let { doc.text(it, "second_key", "rule") }, forms.requirements(read["require"]),
            MessageClass.entries.firstOrNull { it.name == (otherwise as? Node.Scalar)?.text } ?: MessageClass.B.also { doc.problem("second_key", "otherwise must name a class") })
            .also { read.close() }
    }
    // KP S5.8 T4 (D-418, D-457): the columns every gauge's table builds, and the gauges — the autonomy profiles are the gauge of classes.
    val presets = fields["presets"]?.let { doc.texts(it, null, "presets") }.orEmpty()
    if (fields.has("presets") && presets.isEmpty()) doc.problem(null, "presets: at least one, the first in force where no setting names another")
    presets.groupBy { it }.filterValues { it.size > 1 }.keys.forEach { doc.problem(null, "presets: '$it' is named twice") }
    val gauges = doc.mapping(fields["gauges"], null, "gauges")?.entries?.mapNotNull { (name, node) -> gauge(doc, name, node, presets) }
        ?.associateBy { it.name } ?: emptyMap()
    val qa = doc.mapping(fields["qa"], null, "qa")?.let { doc.fields(it, null) }?.let { read ->
        EngagementQa(read["instances_per_office"]?.let { doc.whole(it, null, "qa.instances_per_office") } ?: 1,
            read["queue"]?.let { doc.text(it, null, "qa.queue") }, read["computer_use"]?.let { doc.textMap(it, null, "qa.computer_use") } ?: emptyMap(),
            read["candidates"]?.let { doc.text(it, null, "qa.candidates") }, read["durable_roll"]?.let { doc.text(it, null, "qa.durable_roll") },
            read["rollback"]?.let { doc.text(it, null, "qa.rollback") }, read["exclusivity"]?.let { doc.text(it, null, "qa.exclusivity") }).also { read.close() }
    }
    val identity = fields["identity"]?.let { doc.textMap(it, null, "identity") } ?: emptyMap()
    val unguarded = fields["what_no_guard_holds"]?.let { doc.texts(it, null, "what_no_guard_holds") } ?: emptyList()
    val stopGate = doc.mapping(fields["stop_gate"], null, "stop_gate")?.let { doc.fields(it, "stop_gate") }?.let { read ->
        val forms = Forms(doc, "stop_gate")
        val blocks = read["max_consecutive_blocks"]?.let { forms.value(it) }
        StopGate(read["rule"]?.let { doc.text(it, "stop_gate", "rule") },
            blocks ?: Value.Constant(Literal.Null).also { doc.problem("stop_gate", "max_consecutive_blocks names its cap") },
            forms.requirements(read["require"])).also { read.close() }
    }
    // S5.17 T9: the facts whose failure is no fault of the seat that sent the message — its refusal is not counted.
    val notCounted = fields["refusals_not_counted"]?.let { doc.texts(it, null, "refusals_not_counted") } ?: emptyList()
    // S5.17 T10 (#203): the kinds a carried-out retire records read with it.
    val withARetire = fields["read_with_a_retire"]?.let { doc.texts(it, null, "read_with_a_retire") } ?: listOf("retire")
    val permissions = fields["permissions"]?.let { doc.textMap(it, null, "permissions") } ?: emptyMap()
    if (fields["permissions"] != null) {
        // What a request no deny: word covers gets (contracts.md §4.3, §10): these keys and these values, no other.
        permissions.keys.filterNot { it in PERMISSIONS }.forEach { doc.problem(null, "permissions: unknown key '$it'") }
        for ((key, values) in PERMISSIONS) {
            val value = permissions[key]
            if (value == null) doc.problem(null, "permissions: missing $key")
            else if (value !in values) doc.problem(null, "permissions.$key must be ${values.joinToString(" or ")}")
        }
    }
    // KP S5.5 T1 (D-407, D-415): the budgets, by name; whom a refusal names (S5.4 T2).
    val budgets = doc.mapping(fields["budgets"], null, "budgets")?.entries?.mapNotNull { (name, node) -> budget(doc, name, node, roles, caps) }
        ?.associateBy { it.name } ?: emptyMap()
    budgets.values.forEach { budget ->
        budget.from?.takeIf { it !in budgets }?.let { doc.problem(null, "budgets.${budget.name}: from names unknown budget '$it'") }
    }
    val light = doc.mapping(fields["budget_light"], null, "budget_light")?.let { doc.fields(it, null) }?.let { read ->
        val quarter = (read["quarter"]?.let { doc.literal(it, null, "budget_light.quarter") } as? Literal.Number)?.value
            ?.takeIf { it > java.math.BigDecimal.ZERO && it < java.math.BigDecimal.ONE }
        val last = read["last"]?.let { doc.whole(it, null, "budget_light.last") }
        read.close()
        if (quarter == null || last == null) null.also { doc.problem(null, "budget_light: quarter, a fraction between 0 and 1, and last, a whole number") }
        else BudgetLight(quarter, last)
    }
    val refusals = fields["refusals"]?.let { node ->
        val read = doc.textMap(node, null, "refusals") ?: return@let null
        if (read != mapOf("ask" to REPORTS_TO)) null.also { doc.problem(null, "refusals: only ask: $REPORTS_TO") } else Refusals(REPORTS_TO)
    }
    // KP S5.5 T9: where a turn is booked — by budget, the kinds whose wake books to it; `wake`, a robot's; `default`, any other.
    val turns = doc.mapping(fields["turns"], null, "turns")?.let { doc.fields(it, null) }?.let { read ->
        val default = read["default"]?.let { doc.text(it, null, "turns.default") }
        val wake = read["wake"]?.let { doc.text(it, null, "turns.wake") }
        val kinds = doc.mapping(read["kinds"], null, "turns.kinds")?.entries?.flatMap { (budget, node) ->
            (doc.texts(node, null, "turns.kinds.$budget") ?: emptyList()).map { it to budget }
        }?.toMap() ?: emptyMap()
        read.close()
        (listOfNotNull(default, wake) + kinds.values).filterNot { it in budgets }.distinct().forEach { doc.problem(null, "turns: '$it' is no budget") }
        if (default == null) null.also { doc.problem(null, "turns: a default budget, the stage's") } else Turns(default, wake, kinds)
    }
    gauges.values.forEach { gauge ->
        val limit = gauge.sets as? GaugeSets.Limit ?: return@forEach
        if (limit.budget !in budgets) doc.problem(null, "gauges.${gauge.name}: sets the limit of unknown budget '${limit.budget}'")
    }
    gauges.values.groupBy { (it.sets as? GaugeSets.Limit)?.budget }.filterKeys { it != null }.filterValues { it.size > 1 }
        .forEach { (budget, same) -> doc.problem(null, "gauges: ${same.joinToString(" and ") { it.name }} both set the limit of budget '$budget'") }
    if (gauges.values.count { it.sets == GaugeSets.Classes } > 1) doc.problem(null, "gauges: one gauge sets the classes, not ${gauges.values.count { it.sets == GaugeSets.Classes }}")
    budgets.values.forEach { budget ->
        val gauge = (budget.allotment as? Allotment.Gauge)?.gauge ?: return@forEach
        if ((gauges[gauge]?.sets as? GaugeSets.Limit)?.budget != budget.name) doc.problem(null, "budgets.${budget.name}: allotment {gauge: $gauge} names no gauge of its limit")
    }
    // KP S5.10 T5 (D-432): what admits the Deputy's act for the Admin, under a delegation — a block of requirements, as second_key.
    val forTheAdmin = doc.mapping(fields["for_the_admin"], null, FOR_THE_ADMIN)?.let { doc.fields(it, FOR_THE_ADMIN) }?.let { read ->
        val forms = Forms(doc, FOR_THE_ADMIN)
        val role = read["role"]?.let { doc.text(it, FOR_THE_ADMIN, "role") }
        if (role != null && role !in roles) doc.problem(FOR_THE_ADMIN, "role: unknown role '$role'")
        ForTheAdmin(read["rule"]?.let { doc.text(it, FOR_THE_ADMIN, "rule") }, role ?: "".also { doc.problem(FOR_THE_ADMIN, "role: the role that acts for the Admin") },
            forms.requirements(read["require"])).also { read.close() }
    }
    // KP S5.10 T6, T9, T10: the numbers of the delegations, read as `{engagement: delegations.<name>}`.
    doc.mapping(fields["delegations"], null, "delegations")
    fields.close()
    return Engagement(principles, roles, classes, graduation, caps, presence, declared, secondKey, qa, identity, unguarded,
        stopGate, permissions, flatten(mapping), notCounted, withARetire, budgets, refusals, light, turns, presets, gauges, forTheAdmin)
}

/**
 * KP S5.8 T4 (D-418, D-419, D-457): one gauge of `engagement.yaml:gauges` — `what` (prose), `sets: class` or `limits: <a budget>`, and
 * `positions`: each preset a built position — of classes a map of kind to class, of a limit `{value: <n>, decides: cap | budget}` —
 * and any other named `not built`, which a setting is refused for until it is built.
 */
private fun gauge(doc: Doc, name: String, node: Node, presets: List<String>): Gauge? {
    val owner = "gauges.$name"
    val read = doc.fields(doc.mapping(node, null, owner) ?: return null, null)
    fun problem(message: String) = doc.problem(null, "$owner: $message")
    val what = read["what"]?.let { doc.text(it, null, "$owner.what") }
    val setsNode = read["sets"]
    val limitsNode = read["limits"]
    val sets = when {
        setsNode != null && limitsNode != null -> null
        (setsNode as? Node.Scalar)?.text == CLASS_WORD -> GaugeSets.Classes
        setsNode == null -> (limitsNode as? Node.Scalar)?.text?.let(GaugeSets::Limit)
        else -> null
    }.also { if (it == null) problem("sets: class, or limits: <a budget>") }
    val written = doc.mapping(read["positions"], null, "$owner.positions")?.entries.orEmpty()
    val positions = written.entries.associate { (position, value) ->
        position to if ((value as? Node.Scalar)?.text == NOT_BUILT) null else sets?.let { position(doc, owner, position, value, it) }
    }
    read.close()
    // A preset left out, or named not built, is a column missing; one written wrongly is its own problem, said once.
    presets.filter { it !in written || (written[it] as? Node.Scalar)?.text == NOT_BUILT }.forEach { problem("the preset '$it' is a column of every table: a position built") }
    positions.filter { (position, value) -> position !in presets && value != null }.keys.forEach { problem("'$it' is no preset: named, it is not built") }
    return sets?.let { Gauge(name, what, it, positions) }
}

/** KP S5.8 T4: one built position — of classes a map of values, of a limit `{value: <n above zero>, decides: cap | budget}`. */
private fun position(doc: Doc, owner: String, position: String, node: Node, sets: GaugeSets): GaugePosition? = when (sets) {
    GaugeSets.Classes -> doc.mapping(node, null, "$owner.positions.$position")?.entries
        ?.mapNotNull { (key, value) -> doc.literal(value, null, "$owner.positions.$position.$key")?.let { key to it } }?.toMap()?.let(GaugePosition::Classes)
    is GaugeSets.Limit -> doc.mapping(node, null, "$owner.positions.$position")?.let { doc.fields(it, null) }?.let { read ->
        val value = (read["value"] as? Node.Scalar)?.literal.let { it as? Literal.Number }?.value?.takeIf { it.signum() > 0 && it.stripTrailingZeros().scale() <= 0 }?.toInt()
        val decides = Decides.entries.firstOrNull { it.key == (read["decides"] as? Node.Scalar)?.text }
        read.close()
        if (value == null || decides == null) null.also { doc.problem(null, "$owner.positions.$position: {value: <a whole number above zero>, decides: cap | budget}") }
        else GaugePosition.Limit(value, decides)
    }
}

/** KP S5.8 T4: the words of a gauge's table. */
private const val CLASS_WORD = "class"
internal const val NOT_BUILT = "not built"

/**
 * KP S5.5 T1: one budget of `engagement.yaml:budgets` — `per` (stage, seat, office; KP S5.9 T5: phase), `roles` (a list; for a stage's,
 * the role that spends it), `owner` (a role, `bora` or `reports_to`), `allotment` (a whole number, `{cap: …}` or `{max_fires: <kind>}`;
 * a phase's, `{handover: <part>}`; absent, the budget is only counted), `window` (stage or day; a phase's, phase), `tops_up` (a list of roles or `reports_to`) and `from` (a budget). Whether a
 * `max_fires` names a kind is the rule set's to say ([kp.rules.check]).
 */
private fun budget(doc: Doc, name: String, node: Node, roles: Map<String, Role>, caps: Map<String, Literal>): Budget? {
    val owner = "budgets.$name"
    val read = doc.fields(doc.mapping(node, null, owner) ?: return null, null)
    fun problem(message: String) = doc.problem(null, "$owner: $message")
    val per = BudgetScope.entries.firstOrNull { it.key == (read["per"] as? Node.Scalar)?.text }.also { if (it == null) problem("per must be stage, seat, office or phase") }
    val spenders = read["roles"]?.let { doc.texts(it, null, "$owner.roles") }.orEmpty()
    spenders.filterNot { it in roles }.forEach { problem("roles names unknown role '$it'") }
    // KP S5.9 T5: a phase's budget is spent by what is booked to the phase — a proposal of its stages, their turns, its days — not by a role.
    if (per != null && per != BudgetScope.OFFICE && per != BudgetScope.PHASE && spenders.isEmpty()) problem("a budget of a ${per.key} names the roles that spend it")
    val whose = read["owner"]?.let { doc.text(it, null, "$owner.owner") }.also { if (it == null) problem("missing owner") }
    whose?.takeIf { it != REPORTS_TO && it != BORA_ROLE && it !in roles }?.let { problem("owner names unknown role '$it'") }
    val allotment = read["allotment"]?.let { allotment(it, caps, ::problem) }
    // KP S5.9 T5 (the triage of SC-8, m-dsk-038543): a phase's budget runs from its hand-over to its exit, and starts at its hand-over's number.
    val phase = per == BudgetScope.PHASE
    val window = Window.entries.firstOrNull { it.key == (read["window"] as? Node.Scalar)?.text }
        ?.takeIf { if (phase) it == Window.PHASE else it == Window.STAGE || it == Window.DAY }
        .also { if (it == null) problem(if (phase) "a budget of a phase has the window phase" else "window must be stage or day") }
    if (phase && allotment !is Allotment.Handover) problem("a budget of a phase starts at its hand-over's number: allotment {handover: stages | reserve | tokens | days}")
    if (!phase && allotment is Allotment.Handover) problem("allotment {handover: …} is a phase's budget's only")
    val topsUp = read["tops_up"]?.let { doc.texts(it, null, "$owner.tops_up") }.orEmpty()
    topsUp.filterNot { it == REPORTS_TO || it in roles }.forEach { problem("tops_up names unknown role '$it'") }
    val from = read["from"]?.let { doc.text(it, null, "$owner.from") }
    if (from != null && topsUp.isEmpty()) problem("from names the budget a top-up gives from, and nobody but the Admin tops it up")
    read.close()
    if (per == null || whose == null || window == null) return null
    return Budget(name, per, spenders, whose, allotment, window, topsUp, from)
}

/** KP S5.5 T1: a budget's allotment — a whole number, `{cap: <a cap of the engagement>}` or `{max_fires: <kind>}`. */
private fun allotment(node: Node, caps: Map<String, Literal>, problem: (String) -> Unit): Allotment? {
    (node as? Node.Scalar)?.literal?.let { literal ->
        val units = (literal as? Literal.Number)?.value?.takeIf { it.signum() > 0 && it.stripTrailingZeros().scale() <= 0 }?.toInt()
        return units?.let(Allotment::Units) ?: null.also { problem("allotment must be a whole number above zero, {cap: …}, {max_fires: …}, {gauge: …} or {handover: …}") }
    }
    val entry = (node as? Node.Mapping)?.entries?.entries?.singleOrNull()
    val target = (entry?.value as? Node.Scalar)?.text
    return when {
        entry?.key == "cap" && target != null -> if (target in caps) Allotment.Cap(target) else null.also { problem("allotment {cap: $target} is no cap") }
        entry?.key == "max_fires" && target != null -> Allotment.MaxFires(target)
        // KP S5.8 T11: a budget whose limit a gauge sets starts at the value of the position in force.
        entry?.key == "gauge" && target != null -> Allotment.Gauge(target)
        // KP S5.9 T5: a phase's budget starts at the number its hand-over gives for one of its four parts.
        entry?.key == "handover" && target != null -> if (target in HANDOVER_PARTS) Allotment.Handover(target)
            else null.also { problem("allotment {handover: $target} is no part of a hand-over's budget: stages, reserve, tokens or days") }
        else -> null.also { problem("allotment must be a whole number above zero, {cap: …}, {max_fires: …}, {gauge: …} or {handover: …}") }
    }
}

/** KP S5.9 T5: the parts of a hand-over's `budget:` a phase's budget may start at. */
private val HANDOVER_PARTS = setOf("stages", "reserve", "tokens", "days")

/** KP S5.5 T1: the Admin, as a budget's owner names him — he owns what nobody above its spender does. */
internal const val BORA_ROLE = "bora"

/** An expiry's effect that starts the wait again; on a transition's effect, the field beside `if:` that keeps it back (S5.4 T5). */
private const val WAIT_AGAIN = "wait"

/** KP S5.5 T3, T6, T8: the effects on a budget. */
internal const val SPEND = "spend"
internal const val MOVE = "move"
private const val RESET = "reset"

/** S5.4: the word for "the spender's manager", "the sender's manager" — a role's own field, and what a budget or a refusal may name. */
internal const val REPORTS_TO = "reports_to"

/** S5.4 T1 (D-350): each `reports_to` and `asks_first` names a role of the engagement, and `reports_to` goes round in no circle. */
private fun line(doc: Doc, roles: Map<String, Role>) {
    roles.forEach { (name, role) ->
        role.reportsTo?.takeIf { it !in roles }?.let { doc.problem(name, "$REPORTS_TO names unknown role '$it'") }
        role.asksFirst?.takeIf { it !in roles }?.let { doc.problem(name, "asks_first names unknown role '$it'") }
        val path = mutableListOf(name)
        var next = role.reportsTo
        while (next != null && next in roles && next !in path) next = roles.getValue(next).reportsTo.also { path += next!! }
        if (next == name) doc.problem(name, "$REPORTS_TO goes round in a circle: ${(path + name).joinToString(" → ")}")
    }
}

/** `engagement.yaml:permissions`: each key and the values it may take (contracts.md §4.3, §10; D-18 (4)). */
private val PERMISSIONS = mapOf(
    "write_inside" to listOf("allow", "deny"),
    "write_outside" to listOf("allow", "deny"),
    "read" to listOf("allow", "deny"),
    "lifetime" to listOf("once"),
)

// rules/vocabulary.yaml

internal fun readVocabulary(doc: Doc, node: Node): Vocabulary? {
    val fields = doc.fields(doc.mapping(node, null, "the vocabulary") ?: return null, null)
    doc.version(fields)
    listOf("facts", "operations").filterNot { fields.has(it) }.forEach { doc.problem(null, "missing $it") }
    val facts = doc.mapping(fields["facts"], null, "facts")?.entries?.mapNotNull { (name, spec) ->
        val read = doc.fields(doc.mapping(spec, name, "a fact") ?: return@mapNotNull null, name)
        val params = when (val params = read["params"]) {
            is Node.Sequence -> doc.texts(params, name, "params")?.joinToString(", ")
            else -> params?.let { doc.text(it, name, "params") }
        } ?: ""
        val sourceText = read["source"]?.let { doc.text(it, name, "source") } ?: ""
        val sources = if (sourceText == "—") emptySet() else sourceText.split("+").mapNotNull { part ->
            Source.entries.firstOrNull { it.name == part.trim() }.also { if (it == null) doc.problem(name, "unknown source '$part'") }
        }.toSet()
        FactSpec(name, params, read["returns"]?.let { doc.text(it, name, "returns") } ?: "", sources).also { read.close() }
    }?.associateBy { it.name } ?: emptyMap()
    val operations = doc.mapping(fields["operations"], null, "operations")?.entries?.mapNotNull { (name, spec) ->
        val read = doc.fields(doc.mapping(spec, name, "an operation") ?: return@mapNotNull null, name)
        OperationSpec(name, read["requested_by"]?.let { doc.text(it, name, "requested_by") }, read["identity"]?.let { doc.text(it, name, "identity") },
            read["results"]?.let { doc.text(it, name, "results") }).also { read.close() }
    }?.associateBy { it.name } ?: emptyMap()
    val attestations = fields["attestations"]?.let { doc.textMap(it, null, "attestations") } ?: emptyMap()
    fields.close()
    return Vocabulary(facts, operations, attestations)
}
