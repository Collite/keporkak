package kp.facts

/**
 * A stage's list, read line by line as Amendment 32 says: a section is the text from a line that begins `## ` to the
 * next, named by the heading's text up to the first ` (`; the header's three lines on the line that begins `rolls:`; the
 * tasks, the DONE items and the Found lines of their sections.
 */
internal class StageList(val text: Text) {
    /** By its name, each section's lines (from 0), its heading first: every section of that name, in their order. */
    private val sections: Map<String, List<IntRange>> = buildMap<String, MutableList<IntRange>> {
        val headings = text.lines.indices.filter { text.lines[it].startsWith("## ") }
        headings.forEachIndexed { at, index ->
            val name = text.lines[index].removePrefix("## ").substringBefore(" (").trim()
            val end = headings.getOrNull(at + 1)?.minus(1) ?: text.lines.lastIndex
            getOrPut(name) { ArrayList() } += index..end
        }
    }

    /**
     * Every section of the list by its name, in its order, with its lines (contracts.md §2.2, Amendment 62): a line that
     * begins `## ` and what follows to the next, and before the first what stands there — the section `(head)`. Two
     * sections of one name are [Ambiguous], each heading cited.
     */
    fun whole(): Map<String, IntRange> {
        val headings = text.lines.indices.filter { text.lines[it].startsWith("## ") }
        sections.forEach { (name, named) -> if (named.size > 1) throw Ambiguous("${text.cite(named.map { it.first })}: ${times(named.size)} sections '$name'") }
        val head = HEAD to (0 until (headings.firstOrNull() ?: text.lines.size))
        if (HEAD in sections) throw Ambiguous("${text.cite(listOf(0) + sections.getValue(HEAD).map { it.first })}: two sections '$HEAD'")
        return linkedMapOf(head) + sections.entries.sortedBy { it.value.single().first }.associate { it.key to it.value.single() }
    }

    /** Each section's digest by its name, in the list's order: the SHA-256 of its lines, each ended by a line feed, in hex (Amendment 62). */
    fun digests(): Map<String, String> = whole().mapValues { (_, range) -> sha256(range.joinToString("") { text.lines[it] + "\n" }) }

    /** The one section named [name]: none is missing; two or more of that name are [Ambiguous], each heading cited. */
    fun section(name: String): IntRange {
        val named = sections[name] ?: throw Missing("${text.path} has no section '$name'")
        return named.singleOrNull() ?: throw Ambiguous("${text.cite(named.map { it.first })}: ${times(named.size)} sections '$name'")
    }

    /** The lines of [name]'s section after its heading, each with its index. */
    private fun body(name: String): List<IndexedValue<String>> = section(name).drop(1).map { IndexedValue(it, text.lines[it]) }

    /**
     * The value of [label] on the one line that begins `rolls:` — up to the next ` · ` or the line's end, trimmed; null
     * when it has none. Two or more such lines are [Ambiguous], each cited.
     */
    fun header(label: String): Pair<String?, Int> {
        val lines = text.lines.indices.filter { text.lines[it].startsWith("$ROLLS:") }
        if (lines.isEmpty()) throw Missing("${text.path} has no line that begins '$ROLLS:'")
        val index = lines.singleOrNull() ?: throw Ambiguous("${text.cite(lines)}: ${times(lines.size)} lines that begin '$ROLLS:'")
        val segment = text.lines[index].split(" · ").map { it.trim() }.firstOrNull { it.startsWith("$label:") }
            ?: throw Missing("${text.cite(index)}: no '$label:'")
        return segment.removePrefix("$label:").trim().ifEmpty { null } to index
    }

    /**
     * The head line's `Pins:` (contracts.md §4.4, Amendment 118): the value of the one ` · `-separated segment that begins
     * `Pins:` on a line before the first heading, with that line; null when none does. Two such segments are [Ambiguous].
     */
    fun pins(): Pair<String, Int>? {
        val head = 0 until (text.lines.indices.firstOrNull { text.lines[it].startsWith("## ") } ?: text.lines.size)
        val found = head.flatMap { index -> text.lines[index].split(" · ").map { it.trim() }.filter { it.startsWith("$PINS:") }.map { it.removePrefix("$PINS:").trim() to index } }
        if (found.size > 1) throw Ambiguous("${text.cite(found.map { it.second })}: ${times(found.size)} '$PINS:'")
        return found.singleOrNull()
    }

    /**
     * The moves the head line's `Pins:` holds (Amendment 118): each item — the value split at `,` or `;` — that reads
     * `<what> <old> → <new>`, a backquote around a word taken off. `none moved`, a pin named with no arrow, an item the
     * arrow does not make a move of, or no `Pins:` at all is none.
     */
    fun moves(): List<Move> = pins()?.first.orEmpty().split(ITEMS).mapNotNull { item ->
        MOVE.matchEntire(item.trim())?.destructured?.let { (what, old, new) -> Move(bare(what), bare(old), bare(new)) }
    }

    /** One move of a pin: [what] moves from [old] to [new]. */
    data class Move(val what: String, val old: String, val new: String)

    /** The ids `SC-<n>` the `Scope fence` section names, in their order by number. */
    fun stopConditions(): List<String> = section(FENCE).flatMap { index ->
        SC.findAll(text.lines[index]).map { sc -> sc.value to held(sc.value.removePrefix("SC-"), sc.value, text.cite(index)) }
    }.distinct().sortedBy { it.second }.map { it.first }

    /** The tasks of the `Tasks` section: each line that begins `- [ ] T<n>` or `- [x] T<n>`, with the lines after it up to the next. */
    fun tasks(): List<Task> {
        val lines = body(TASKS)
        val starts = lines.filter { TASK.containsMatchIn(it.value) }
        return starts.mapIndexed { at, start ->
            val (tick, number) = TASK.find(start.value)!!.destructured
            held(number, "T$number", text.cite(start.index))
            val next = starts.getOrNull(at + 1)?.index ?: (section(TASKS).last + 1)
            val own = (start.index until next).map { text.lines[it] }
            Task("T$number", start.index, closed = tick == "x" && own.any { DONE_SHA.containsMatchIn(it) })
        }
    }

    /** The DONE items: the lines of the `DONE` section that begin `- `, the n-th being `D<n>`. */
    fun doneItems(): List<Int> = body(DONE).filter { it.value.startsWith("- ") }.map { it.index }

    /**
     * The lines of `Found while doing` that open an item and hold more than its mark: a line that begins `- `, `* `, or a
     * number with `.` or `)` and a space (S4.19 T3). A line indented under an item is that item's; a blank line, a bare mark
     * and any other line are no Found line. S5.17 T5 (P5 retro item 13): nor is a line whose text begins `STUCK:` — a coder's word
     * that it cannot go on ([stuck]): it asks for something, and is not a discovery to triage, so it holds no merge.
     */
    fun found(): List<Int> = items(FOUND).filterNot { (_, text) -> text.startsWith(STUCK) }.map { it.first }

    /** S5.17 T5: the lines of `Found while doing` whose text begins `STUCK:`, each with that text — what the TeamLead is told. */
    fun stuck(): List<Pair<Int, String>> = items(FOUND).filter { (_, text) -> text.startsWith(STUCK) }

    /** The items of [section]: each line that opens one and holds more than its mark (S4.19 T3), with its text after the mark. */
    private fun items(section: String): List<Pair<Int, String>> = body(section).mapNotNull { line ->
        ITEM.matchAt(line.value, 0)?.let { line.value.substring(it.range.last + 1) }?.takeIf { it.isNotBlank() }?.let { line.index to it.trim() }
    }

    /** A task: its id `T<n>`, its line, and whether it is closed — ticked, and one of its lines holds `done <sha>`. */
    data class Task(val id: String, val index: Int, val closed: Boolean)

    companion object {
        const val ROLLS = "rolls"
        const val PINS = "Pins"
        private val ITEMS = Regex("[,;]")
        private val MOVE = Regex("^(.+?)\\s+(\\S+)\\s+→\\s+(\\S+)$")
        private fun bare(word: String): String = word.trim().removeSurrounding("`")
        const val FENCE = "Scope fence"
        const val TASKS = "Tasks"
        const val DONE = "DONE"
        const val FOUND = "Found while doing"
        /** S5.17 T5: what a coder's Found line begins with when it cannot go on (the list's "Where it breaks", its last words). */
        const val STUCK = "STUCK:"
        /** The section of what stands before the first heading (Amendment 62). */
        const val HEAD = "(head)"
        val SC = Regex("\\bSC-[0-9]+\\b")
        val TASK = Regex("^- \\[([ x])\\] T([0-9]+)(?![0-9])")
        /** What opens an item of a list (S4.19 T3): its mark at the line's start — `-`, `*`, or a number and `.` or `)` — and a space. */
        val ITEM = Regex("(?:[-*]|[0-9]+[.)]) ")
        val DONE_SHA = Regex("(?<![A-Za-z0-9])done [0-9a-fA-F]{7,40}(?![0-9A-Za-z])")
    }
}

/** The SHA-256 of [text]'s UTF-8 bytes, in hex. */
private fun sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

/** "two", or the number [n] in digits. */
private fun times(n: Int): String = if (n == 2) "two" else n.toString()

/** How [stageList] says that a stage has no list at all — its pattern after it. */
internal const val NO_LIST = "no file"

/** [stage]'s one list; what was missing when it has none, or more than one. */
internal fun Reading.stageList(stage: StageId = stage()): StageList {
    val (pattern, files) = listFiles(stage)
    return when (files.size) {
        0 -> throw Missing("$NO_LIST $pattern")
        1 -> Folder.of(where, stage.effort).let { folder -> StageList(folder.read(files.single().removePrefix(folder.prefix))) }
        else -> throw Missing("${times(files.size)} list files for ${stage.local}: ${files.joinToString(", ")}")
    }
}

/** `stage.rolls`, `stage.live`, `stage.touches`: the header's value, as written. */
internal fun Reading.headerValue(label: String): Observation {
    val list = stageList()
    val (value, index) = list.header(label)
    return Observation.Value(value ?: throw Missing("${list.text.cite(index)}: '$label:' has no value"), list.text.cite(index))
}

/** `list.moves_pin` (Amendment 118): the head line's `Pins:` holds a move. */
internal fun Reading.movesPin(): Observation {
    val list = stageList()
    val pins = list.pins() ?: return Observation.Value(false, "${list.text.path} has no '${StageList.PINS}:' before its first heading")
    val moves = list.moves()
    return Observation.Value(moves.isNotEmpty(), "${list.text.cite(pins.second)}: '${StageList.PINS}: ${pins.first}'" + if (moves.isEmpty()) " — no move" else "")
}

/**
 * `stage.moves_the_adapter` (Amendment 118): a move of the head line's `Pins:` is of the adapter, by the name the roster
 * gives it. No move is false, with no roster read. A move, with the roster's names not handed over, is true and says so:
 * the rule reads this fact under `not` (`T-35`), where an unknown would merge the adapter untried.
 */
internal fun Reading.movesTheAdapter(): Observation {
    // A list, or a head line's `Pins:`, that cannot be read — two of them, a file too large — is taken as moving the adapter,
    // never unknown: what it announces is not known, and `stage.pin_unannounced` refuses its merge by either arrow until it
    // is (Amendment 118). Unknown only for a stage with no list at all.
    fun unread(why: String) = Observation.Value(true, "$why — what it moves is not known: taken as the adapter's")
    val stage = stage()
    val (list, moves) = try {
        stageList(stage).let { list -> list to list.moves() }
    } catch (missing: Missing) {
        if (missing.message.startsWith(NO_LIST)) throw missing
        return unread(missing.message)
    } catch (ambiguous: Ambiguous) {
        return unread(ambiguous.message)
    } catch (large: TooLarge) {
        return unread(large.message)
    }
    val cited = list.pins()?.let { "${list.text.cite(it.second)}: '${StageList.PINS}: ${it.first}'" } ?: "${list.text.path} has no '${StageList.PINS}:' before its first heading"
    if (moves.isEmpty()) return Observation.Value(false, "$cited — no move")
    val adapters = where.pins?.adapters ?: return Observation.Value(true, "$cited — the roster's adapters were not handed to this reader: taken as the adapter's, to be tried")
    val adapter = moves.firstOrNull { it.what in adapters }
    return Observation.Value(adapter != null, "$cited — " + (adapter?.let { "the adapter ${it.what}, ${it.old} → ${it.new}" } ?: "no move of ${adapters.sorted().joinToString(", ")}"))
}

internal fun Reading.fenceComplete(): Observation {
    val list = stageList()
    val labels = try {
        listOf("rolls", "live", "touches").map { label -> label to list.header(label) }
    } catch (missing: Missing) {
        return Observation.Value(false, missing.message)
    }
    val empty = labels.filter { it.second.first == null }.map { it.first }
    if (empty.isNotEmpty()) return Observation.Value(false, "${list.text.cite(labels.first().second.second)}: ${empty.joinToString(", ") { "'$it:'" }} without a value")
    val stops = try {
        list.stopConditions()
    } catch (missing: Missing) {
        return Observation.Value(false, missing.message)
    }
    val fence = list.text.cite(list.section(StageList.FENCE))
    if (stops.isEmpty()) return Observation.Value(false, "$fence names no stop condition")
    return Observation.Value(true, "${list.text.cite(labels.first().second.second)}; $fence: ${stops.joinToString(", ")}")
}

internal fun Reading.stopConditions(): Observation {
    val list = stageList()
    return Observation.Value(list.stopConditions(), list.text.cite(list.section(StageList.FENCE)))
}

internal fun Reading.tasksTotal(): Observation {
    val list = stageList()
    val tasks = list.tasks()
    return Observation.Value(tasks.size, if (tasks.isEmpty()) list.text.cite(list.section(StageList.TASKS)) else list.text.cite(tasks.map { it.index }))
}

internal fun Reading.tasksOpen(): Observation {
    val list = stageList()
    val open = list.tasks().filterNot { it.closed }
    return Observation.Value(open.size, if (open.isEmpty()) list.text.cite(list.section(StageList.TASKS)) else list.text.cite(open.map { it.index }))
}

internal fun Reading.taskExists(): Observation {
    val list = stageList()
    val id = asked.text("id")
    if (!Regex("^T[0-9]+$").matches(id)) return Observation.Value(false, "'$id' is no task id T<n>")
    held(id.drop(1), id, "the parameter 'id'")
    val task = list.tasks().firstOrNull { it.id == id }
    return if (task != null) Observation.Value(true, list.text.cite(task.index)) else Observation.Value(false, "${list.text.cite(list.section(StageList.TASKS))} holds no task $id")
}

internal fun Reading.doneItemExists(): Observation {
    val list = stageList()
    val id = asked.text("id")
    val number = Regex("^D([0-9]+)$").matchEntire(id)?.groupValues?.get(1)?.let { held(it, id, "the parameter 'id'") }
        ?: return Observation.Value(false, "'$id' is no DONE item id D<n>")
    val items = list.doneItems()
    val item = items.getOrNull(number - 1)
    return if (number >= 1 && item != null) Observation.Value(true, list.text.cite(item))
    else Observation.Value(false, "${list.text.cite(list.section(StageList.DONE))} has ${items.size} DONE items")
}

/**
 * S5.17 T5: `list.found_stuck` — the Found lines that begin `STUCK:`, each its text, in the list's order; cited where they stand,
 * or the Found section when none does. Such a line is no untriaged Found line ([StageList.found]).
 */
internal fun Reading.foundStuck(): Observation {
    val list = stageList()
    val stuck = list.stuck()
    return Observation.Value(stuck.map { it.second }, if (stuck.isEmpty()) list.text.cite(list.section(StageList.FOUND)) else list.text.cite(stuck.map { it.first }))
}

internal fun Reading.foundUntriaged(): Observation {
    val list = stageList()
    val found = list.found()
    return Observation.Value(found.size, if (found.isEmpty()) list.text.cite(list.section(StageList.FOUND)) else list.text.cite(found))
}

/** `list.sections`: each section of the list by its name, in its order, with its digest (contracts.md §2.2, Amendment 62). */
internal fun Reading.listSections(): Observation {
    val list = stageList()
    return Observation.Value(list.digests(), list.text.cite(list.text.lines.indices))
}

/**
 * `list.sections_changed` (stage, since): the names of the sections whose digest now differs from the record of
 * `list.sections` the delivery of [since]'s message wrote — a section on one side only among them; the list's order, then
 * what it no longer holds (contracts.md §2.2, Amendment 62). `since` is that message's id, or its kind: the stage's last
 * delivery of that kind. Unknown with no such delivery, or no record of it, or a record of another stage's list.
 */
internal fun Reading.sectionsChanged(): Observation {
    val stage = stage()
    val since = asked.text("since")
    val (message, named) = if (MESSAGE_ID.matches(since)) since to since
        else (log.lastDeliveredId(stage.id, since) ?: throw Missing("${stage.id} has no delivered $since: no record of list.sections to compare with")).let { it to "$it ($since)" }
    val recorded = log.sections(message) ?: throw Missing("$named has no record of list.sections: the list as it stood at its delivery is not known")
    if (recorded.stage != stage.id) throw Missing("$named's record of list.sections is of ${recorded.stage}, not of ${stage.id}")
    val list = stageList(stage)
    val now = list.digests()
    val changed = now.keys.filter { recorded.sections[it] != now[it] } + recorded.sections.keys.filter { it !in now }
    val sections = list.whole()
    return Observation.Value(changed, "${list.text.cite(changed.mapNotNull(sections::get).flatten()).ifEmpty { list.text.path }} against ${recorded.record}")
}

/** A message's id as the mailroom makes it: `m-<office>-<seq>` (contracts.md §2.1). */
private val MESSAGE_ID = Regex("^m-[a-z0-9][a-z0-9-]*-[0-9]+$")

internal fun Reading.listLines(): Observation {
    val list = stageList()
    return Observation.Value(list.text.lines.size, list.text.cite(list.text.lines.indices))
}

/** `stage.cut_at`: the committer time of the oldest commit that holds a file at the list's path; none when it is in no commit. */
internal fun Reading.cutAt(): Observation {
    val list = stageList()
    val project = git.root(where.project)
    val oldest = git.commits(project, "--diff-filter=A", "--", list.text.path).minByOrNull { it.time } ?: throw Missing("${list.text.path} is in no commit")
    return Observation.Value(oldest.at, "project: commit ${oldest.short}")
}
