package kp.facts

/**
 * KP S5.9 T13 (D-362, D-377; architecture.md §10.13): a list says the level of every test it names and the tests of its pull request's
 * gate. A test is named between backquotes, `<module>:<SpecClass>` or `python:<test module>`, a case after a `/` if it names one; its
 * level is `[L1]`, `[L2]` or `[L3]` right after it. The gate's tests are those of the head's line that begins `gate:`. Read as
 * `just list-check` reads them (`scripts/list-check.py`).
 */
internal object Levels {
    /** A test named, and the level after it when one is. */
    val TEST = Regex("`((?:python|[a-z][a-z0-9-]*):[A-Za-z_][A-Za-z0-9_.]*(?:/[^`]+)?)`(?:\\s*\\[(L[123])])?")
    const val GATE = "gate:"

    /** Each test [list] names, with its line and its level — null where it says none. */
    fun tests(list: StageList): List<Triple<String, Int, String?>> = list.text.lines.flatMapIndexed { index, line ->
        TEST.findAll(line).map { Triple(it.groupValues[1], index, it.groupValues[2].ifEmpty { null }) }.toList()
    }

    /** The head's line that begins `gate:` — the lines before the first `## ` — with its index; null when the head has none. */
    fun gate(list: StageList): Pair<Int, String>? {
        val head = list.text.lines.indices.takeWhile { !list.text.lines[it].startsWith("## ") }
        val lines = head.filter { list.text.lines[it].startsWith(GATE) }
        if (lines.size > 1) throw Ambiguous("${list.text.cite(lines)}: ${lines.size} lines that begin '$GATE'")
        return lines.singleOrNull()?.let { it to list.text.lines[it] }
    }
}

/** `list.tests_without_level(stage)`: how many tests the list names with no level. */
internal fun Reading.testsWithoutLevel(): Observation {
    val list = stageList()
    val bare = Levels.tests(list).filter { it.third == null }
    return Observation.Value(bare.size, if (bare.isEmpty()) "${list.text.path}: each test it names carries its level"
        else "${list.text.cite(bare.map { it.second })}: no level — ${bare.joinToString(", ") { it.first }}")
}

/** `list.gate_tests(stage)`: the tests the head's `gate:` line names, in its order; none when it has no such line. */
internal fun Reading.gateTests(): Observation {
    val list = stageList()
    val (index, line) = Levels.gate(list) ?: return Observation.Value(emptyList<String>(), "${list.text.path} has no line '${Levels.GATE}' in its head")
    return Observation.Value(Levels.TEST.findAll(line).map { it.groupValues[1] }.toList(), list.text.cite(index))
}
