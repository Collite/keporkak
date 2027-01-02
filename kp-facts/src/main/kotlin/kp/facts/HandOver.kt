package kp.facts

/**
 * KP S5.9 T1 (D-353, D-383; architecture.md §10.12; contracts.md §4 "For S5.9", Amendment 136): a phase's hand-over, the file
 * `phase-p<n>.md` in its effort's folder of the project. Its front matter — the lines between a first line `---` and the next
 * `---` — is what the office reads, as it reads a list's head; what follows it is the Planner's prose, which no fact reads.
 *
 * The front matter is a small, fixed form, read line by line and never guessed:
 * - a key at the line's start, `<key>: <value>` — `goal`, `border`, `planned_under` — or `<key>:` alone, with its lines below it,
 *   each indented: `done`, `stages`, `checks`, `budget`, `positions`;
 * - below `done:` and `stages:`, items `- <text>`; a `done` item is `- <id>: <sentence>`; `stages:` may also be `[S2.1, S2.2]`;
 * - below `checks:`, `budget:` and `positions:`, fields `<name>: <value>`; `positions: {}` is none;
 * - a blank line, and a line whose text begins `#`, is nothing; a comment `# …` after a blank ends a line; a value may stand in
 *   `'…'` or `"…"`, which hold a `#`.
 *
 * A key it does not know, a line of no form, a key said twice: what cannot be read says the file, the line and the words.
 */
internal class HandOver(val text: Text) {
    /** Each key the front matter holds, by its name, in the file's order. */
    val keys: Map<String, Entry>

    init {
        val lines = text.lines
        if (lines.firstOrNull()?.trim() != FENCE) throw Missing("${text.path} has no front matter: its first line is not '$FENCE'")
        val end = (1 until lines.size).firstOrNull { lines[it].trim() == FENCE } ?: throw Missing("${text.cite(0)}: the front matter opened by '$FENCE' is never closed")
        val read = LinkedHashMap<String, Entry>()
        var open: Entry? = null
        for (index in 1 until end) {
            val line = uncomment(lines[index])
            if (line.isBlank()) continue
            if (!line[0].isWhitespace()) {
                val (key, value) = KEY.matchEntire(line)?.destructured ?: throw unread(index, "no '<key>: <value>'")
                if (key !in KEYS) throw unread(index, "the office reads no key '$key' — it reads ${KEYS.joinToString(", ")}")
                read[key]?.let { throw Missing("${text.cite(listOf(it.index, index))}: two keys '$key'") }
                val entry = Entry(key, index, unquote(value).takeIf { it.isNotEmpty() })
                read[key] = entry
                open = entry.takeIf { value.isBlank() }
                continue
            }
            val under = open ?: throw unread(index, "an indented line under no key that holds lines")
            val body = line.trim()
            if (body.startsWith("- ") || body == "-") under.items += Line(index, unquote(body.removePrefix("-").trim()))
            else FIELD.matchEntire(body)?.destructured?.let { (name, value) -> under.fields += Field(name, unquote(value), index) }
                ?: throw unread(index, "neither an item '- …' nor a field '<name>: <value>'")
        }
        keys = read
    }

    /** What cannot be read at the line [index] (from 0): the file and the line, the words, and why. */
    fun unread(index: Int, why: String): Missing = Missing("${text.cite(index)}: '${text.lines[index].trim()}' — $why")

    /** The key [name]; what was missing when the front matter does not hold it. */
    fun key(name: String): Entry = keys[name] ?: throw Missing("${text.path}'s front matter has no '$name:'")

    /** The value of a key said on its own line, `<key>: <value>`. */
    fun scalar(name: String): Pair<String, Int> = key(name).let { entry ->
        if (entry.items.isNotEmpty() || entry.fields.isNotEmpty()) throw unread(entry.index, "'$name:' takes its value on its own line")
        (entry.value ?: throw unread(entry.index, "'$name:' has no value")) to entry.index
    }

    /** The `done` sentences, each by its id, in the file's order; what cannot be read names its line. */
    fun done(): List<Done> {
        val entry = key(DONE)
        if (entry.value != null || entry.fields.isNotEmpty()) throw unread(entry.index, "'$DONE:' holds items '- <id>: <sentence>'")
        if (entry.items.isEmpty()) throw unread(entry.index, "'$DONE:' holds no sentence")
        val done = entry.items.map { item ->
            val (id, sentence) = DONE_ITEM.matchEntire(item.text)?.destructured ?: throw unread(item.index, "a '$DONE' sentence without an id '- <id>: <sentence>'")
            Done(id, unquote(sentence), item.index)
        }
        done.groupBy { it.id }.values.firstOrNull { it.size > 1 }?.let { twice -> throw Missing("${text.cite(twice.map { it.index })}: two '$DONE' sentences of the id ${twice.first().id}") }
        done.firstOrNull { it.sentence.isEmpty() }?.let { throw unread(it.index, "the '$DONE' sentence ${it.id} says nothing") }
        return done
    }

    /** The first stages, as the plan names them (`S2.1`), in the file's order. */
    fun stages(): List<Line> {
        val entry = key(STAGES)
        if (entry.fields.isNotEmpty()) throw unread(entry.index, "'$STAGES:' holds items '- S<n.m>' or '[S<n.m>, …]'")
        val stages = entry.value?.let { value ->
            if (entry.items.isNotEmpty()) throw unread(entry.index, "'$STAGES:' holds its stages on its line or below it, not both")
            val inner = INLINE.matchEntire(value)?.groupValues?.get(1) ?: throw unread(entry.index, "'$STAGES:' holds '[S<n.m>, …]' on its line")
            inner.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { Line(entry.index, unquote(it)) }
        } ?: entry.items
        if (stages.isEmpty()) throw unread(entry.index, "'$STAGES:' names no stage")
        stages.firstOrNull { !STAGE.matches(it.text) }?.let { throw unread(it.index, "'${it.text}' is no stage S<n.m>") }
        return stages
    }

    /** The fields of [name] — `checks`, `budget`, `positions` — by their names; `{}` is none. */
    fun fields(name: String): List<Field> {
        val entry = key(name)
        if (entry.items.isNotEmpty()) throw unread(entry.items.first().index, "'$name:' holds fields '<name>: <value>', not items")
        if (entry.value != null) {
            if (entry.value == EMPTY) return emptyList()
            throw unread(entry.index, "'$name:' holds its fields below it, or '$EMPTY' for none")
        }
        entry.fields.groupBy { it.name }.values.firstOrNull { it.size > 1 }?.let { twice -> throw Missing("${text.cite(twice.map { it.index })}: two fields '${twice.first().name}' under '$name:'") }
        return entry.fields
    }

    /** One key of the front matter: its [name], its line, the [value] said on that line, and the items or fields below it. */
    class Entry(val name: String, val index: Int, val value: String?) {
        val items = ArrayList<Line>()
        val fields = ArrayList<Field>()
    }

    /** An item's [text] at the line [index]. */
    data class Line(val index: Int, val text: String)

    /** A field [name]: [value] at the line [index]. */
    data class Field(val name: String, val value: String, val index: Int)

    /** A `done` sentence: its [id], the [sentence], its line. */
    data class Done(val id: String, val sentence: String, val index: Int)

    companion object {
        const val FENCE = "---"
        const val GOAL = "goal"
        const val DONE = "done"
        const val STAGES = "stages"
        const val BORDER = "border"
        const val CHECKS = "checks"
        const val BUDGET = "budget"
        const val POSITIONS = "positions"
        const val PLANNED_UNDER = "planned_under"
        /** The keys the office reads, in the order the template writes them (architecture.md §10.12). */
        val KEYS = listOf(GOAL, DONE, STAGES, BORDER, CHECKS, BUDGET, POSITIONS, PLANNED_UNDER)
        /** The levels a check is said at (architecture.md §10.13). */
        val LEVELS = listOf("L1", "L2", "L3")
        /** The budget's four numbers (D-353, D-364): stages, the reserve the testing stage is paid from, tokens, days. */
        val BUDGET_KEYS = listOf("stages", "reserve", "tokens", "days")
        private const val EMPTY = "{}"
        private val KEY = Regex("^([a-z_]+):(?:\\s+(.*))?\\s*$")
        private val FIELD = Regex("^([A-Za-z0-9_.-]+):(?:\\s+(.*))?\\s*$")
        private val DONE_ITEM = Regex("^([A-Za-z][A-Za-z0-9_.-]*):\\s+(.+)$")
        private val INLINE = Regex("^\\[(.*)]$")
        private val STAGE = Regex("^S[0-9]+\\.[0-9]+$")

        /**
         * [line] without its comment: from a `#` at its start, or after a blank, that no quote holds — a value begun by `'` or `"`
         * holds its `#` to its closing quote.
         */
        fun uncomment(line: String): String {
            var quote: Char? = null
            line.forEachIndexed { at, c ->
                val after = at == 0 || line[at - 1].isWhitespace()
                when {
                    quote != null -> if (c == quote) quote = null
                    (c == '\'' || c == '"') && (after || line[at - 1] == ':') -> quote = c
                    c == '#' && after -> return line.substring(0, at).trimEnd()
                }
            }
            return line
        }

        /** A value as written: trimmed, and out of the quotes that stand around it. */
        private fun unquote(value: String?): String {
            val trimmed = value.orEmpty().trim()
            return if (trimmed.length >= 2 && (trimmed.startsWith("'") && trimmed.endsWith("'") || trimmed.startsWith("\"") && trimmed.endsWith("\""))) trimmed.substring(1, trimmed.length - 1) else trimmed
        }
    }
}

/** The file of [phase]'s hand-over in its effort's folder: `phase-p<n>.md`. */
internal fun handOverFile(phase: PhaseId): String = "phase-p${phase.n.toInt()}.md"

/** [phase]'s hand-over, read from its effort's folder; what was missing when there is none. */
internal fun Reading.handOver(phase: PhaseId = phase()): HandOver = HandOver(Folder.of(where, phase.effort).read(handOverFile(phase)))

/** `handover.goal(phase)`: the phase's goal, as written. */
internal fun Reading.handOverGoal(): Observation = handOver().let { file -> file.scalar(HandOver.GOAL).let { (goal, at) -> Observation.Value(goal, file.text.cite(at)) } }

/** `handover.border(phase)`: the phase's border, as written. */
internal fun Reading.handOverBorder(): Observation = handOver().let { file -> file.scalar(HandOver.BORDER).let { (border, at) -> Observation.Value(border, file.text.cite(at)) } }

/** `handover.planned_under(phase)`: the settings' commit the phase was planned under, a commit's sha of 7 to 40 hex digits. */
internal fun Reading.handOverPlannedUnder(): Observation {
    val file = handOver()
    val (commit, at) = file.scalar(HandOver.PLANNED_UNDER)
    if (!SHA.matches(commit)) throw file.unread(at, "'$commit' is no commit: 7 to 40 hex digits")
    return Observation.Value(commit, file.text.cite(at))
}

/** `handover.done(phase)`: each `done` sentence by its id, in the file's order. */
internal fun Reading.handOverDone(): Observation {
    val file = handOver()
    val done = file.done()
    return Observation.Value(done.associateTo(LinkedHashMap()) { it.id to it.sentence }, file.text.cite(listOf(file.key(HandOver.DONE).index) + done.map { it.index }))
}

/** `handover.stages(phase)`: the first stages, as the plan names them. */
internal fun Reading.handOverStages(): Observation {
    val file = handOver()
    val stages = file.stages()
    return Observation.Value(stages.map { it.text }, file.text.cite(listOf(file.key(HandOver.STAGES).index) + stages.map { it.index }))
}

/** `handover.checks(phase)`: what is checked at each level, by the level (`L1`, `L2`, `L3`). */
internal fun Reading.handOverChecks(): Observation {
    val file = handOver()
    val checks = file.fields(HandOver.CHECKS)
    checks.firstOrNull { it.name !in HandOver.LEVELS }?.let { throw file.unread(it.index, "'${it.name}' is no level: ${HandOver.LEVELS.joinToString(", ")}") }
    checks.firstOrNull { it.value.isEmpty() }?.let { throw file.unread(it.index, "the level ${it.name} names no check") }
    return Observation.Value(checks.associateTo(LinkedHashMap()) { it.name to it.value }, file.text.cite(listOf(file.key(HandOver.CHECKS).index) + checks.map { it.index }))
}

/** `handover.budget(phase)`: the budget's four numbers — stages, reserve, tokens, days — each a whole number, by its name. */
internal fun Reading.handOverBudget(): Observation {
    val file = handOver()
    val budget = file.fields(HandOver.BUDGET)
    budget.firstOrNull { it.name !in HandOver.BUDGET_KEYS }?.let { throw file.unread(it.index, "the budget has no '${it.name}': it is ${HandOver.BUDGET_KEYS.joinToString(", ")}") }
    budget.firstOrNull { !WHOLE.matches(it.value) }?.let { throw file.unread(it.index, "the budget's ${it.name} is no number: a whole number, at least 0") }
    budget.firstOrNull { it.value.toLongOrNull() == null }?.let { throw file.unread(it.index, "the budget's ${it.name} is too large to hold") }
    HandOver.BUDGET_KEYS.firstOrNull { key -> budget.none { it.name == key } }?.let { throw file.unread(file.key(HandOver.BUDGET).index, "the budget has no number for '$it'") }
    val values = HandOver.BUDGET_KEYS.associateWithTo(LinkedHashMap()) { key -> budget.single { it.name == key }.value.toLong().toString() }
    return Observation.Value(values, file.text.cite(listOf(file.key(HandOver.BUDGET).index) + budget.map { it.index }))
}

/** `handover.positions(phase)`: each gauge the hand-over sets otherwise than the project and the company, to its position; none by default. */
internal fun Reading.handOverPositions(): Observation {
    val file = handOver()
    val entry = file.keys[HandOver.POSITIONS] ?: return Observation.Value(emptyMap<String, String>(), "${file.text.path}'s front matter has no '${HandOver.POSITIONS}:' — none")
    val positions = file.fields(HandOver.POSITIONS)
    positions.firstOrNull { it.value.isEmpty() }?.let { throw file.unread(it.index, "the gauge ${it.name} is given no position") }
    return Observation.Value(positions.associateTo(LinkedHashMap()) { it.name to it.value }, file.text.cite(listOf(entry.index) + positions.map { it.index }))
}

/** A commit's sha as a hand-over names it. */
private val SHA = Regex("^[0-9a-f]{7,40}$")

/** A whole number, at least 0. */
private val WHOLE = Regex("^[0-9]+$")

/**
 * KP S5.9 T2, T3: `handover.passes(phase)` — the hand-over passes its check, as `just handover-check` reads it: every part the office
 * reads can be read (a `done` sentence has its id, the budget has its four numbers, …); each first stage is a row of the phase in
 * its effort's plan; each position names a gauge of the rules and a position its table builds. False, with each problem in its
 * evidence; unknown with no file, or with the gauges not handed over.
 */
internal fun Reading.handOverPasses(): Observation {
    val phase = phase()
    val file = handOver(phase)
    val problems = ArrayList<String>()
    fun part(read: Reading.() -> Observation): Observation.Value? = try {
        read() as? Observation.Value
    } catch (missing: Missing) {
        null.also { problems += missing.message }
    } catch (ambiguous: Ambiguous) {
        null.also { problems += ambiguous.message }
    } catch (large: TooLarge) {
        null.also { problems += large.message }
    }
    listOf(Reading::handOverGoal, Reading::handOverDone, Reading::handOverBorder, Reading::handOverChecks, Reading::handOverBudget, Reading::handOverPlannedUnder).forEach { part(it) }
    part(Reading::handOverStages)?.let { stages ->
        val plan = try {
            waves.plan(phase.effort)
        } catch (missing: Missing) {
            null.also { problems += missing.message }
        }
        if (plan != null) {
            val rows = plan.rows.filter { it.n.toInt() == phase.n.toInt() }.map { it.local }
            @Suppress("UNCHECKED_CAST")
            (stages.value as List<String>).filterNot { it in rows }.forEach { problems += "${stages.evidence}: $it is not in ${plan.text.path}'s rows of ${phase.id}" }
        }
    }
    part(Reading::handOverPositions)?.let { positions ->
        val gauges = where.gauges ?: throw Missing("the gauges of the rules were not handed to this reader: ${file.text.path}'s positions cannot be held against them")
        @Suppress("UNCHECKED_CAST")
        (positions.value as Map<String, String>).forEach { (gauge, position) ->
            val built = gauges[gauge]
            if (built == null) problems += "${positions.evidence}: the rules have no gauge '$gauge'"
            else if (position !in built) problems += "${positions.evidence}: the gauge $gauge builds no position '$position' — it builds ${built.sorted().joinToString(", ")}"
        }
    }
    return Observation.Value(problems.isEmpty(), if (problems.isEmpty()) "${file.text.path} passes its check" else problems.joinToString("; "))
}
