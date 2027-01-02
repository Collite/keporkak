package kp.facts

/**
 * KP S5.9 T11, T12 (D-364, D-387; architecture.md §10.12): a stage list's kind — `kind: testing` on its `rolls:` line, a segment as
 * `touches:` is, makes it the phase's testing stage; any other list is a building stage — and what the exit of a phase handed over
 * reads: the testing stage's exit, and that each of the hand-over's `done` sentences is answered.
 */

/** `list.kind(stage)`: `testing` when the list's `rolls:` line says `kind: testing`, else `build`. */
internal fun Reading.listKind(): Observation {
    val list = stageList()
    val (kind, index) = kindOf(list)
    return Observation.Value(kind, list.text.cite(index))
}

/** The kind a list's `rolls:` line says — `testing`, or `build` when it says none — with that line; another word is not read. */
internal fun kindOf(list: StageList): Pair<String, Int> {
    val index = list.text.lines.indexOfFirst { it.startsWith("${StageList.ROLLS}:") }.takeIf { it >= 0 } ?: throw Missing("${list.text.path} has no line that begins '${StageList.ROLLS}:'")
    val said = list.text.lines[index].split(" · ").map { it.trim() }.firstOrNull { it.startsWith("$KIND:") }?.removePrefix("$KIND:")?.trim() ?: return BUILD to index
    if (said !in KINDS) throw Missing("${list.text.cite(index)}: '$KIND: $said' — a list is of the kind ${KINDS.joinToString(" or ")}")
    return said to index
}

/**
 * `plan.testing_exited(phase)`: the phase's testing stage — the one list of the phase whose kind is `testing` — has exited, as the log
 * says it. False with no testing stage; unknown with two.
 */
internal fun Reading.testingExited(): Observation {
    val phase = phase()
    val folder = Folder.of(where, phase.effort)
    val n = phase.n.toInt()
    val testing = folder.files("tasks-p$n-s$n.", ".md").filter { name -> kindOf(StageList(folder.read(name))).first == TESTING }
    val file = when (testing.size) {
        0 -> return Observation.Value(false, "${folder.prefix}tasks-p$n-s$n.*.md: no list of ${phase.id} is of the kind $TESTING")
        1 -> testing.single()
        else -> throw Ambiguous("${testing.size} testing stages of ${phase.id}: ${testing.joinToString(", ") { folder.prefix + it }}")
    }
    val stage = "${phase.id}/S" + (TESTING_LIST.find(file)?.groupValues?.get(1) ?: throw Missing("${folder.prefix}$file names no stage"))
    val state = log.state(stage)
    return Observation.Value(state?.state == EXITED_STATE, "${folder.prefix}$file: $stage " + (state?.state ?: "not in the log"))
}

/** `handover.done_answered(phase, ids)`: each of the hand-over's `done` sentences is among the ids the exit's request answers. */
internal fun Reading.doneAnswered(): Observation {
    val file = handOver()
    val done = file.done()
    val answered = asked.texts("ids").toSet()
    val open = done.filterNot { it.id in answered }
    return Observation.Value(open.isEmpty(), if (open.isEmpty()) "${file.text.cite(done.map { it.index })}: each answered"
        else "${file.text.cite(open.map { it.index })}: not answered — ${open.joinToString(", ") { it.id }}")
}

private const val KIND = "kind"
private const val TESTING = "testing"
private const val BUILD = "build"
private val KINDS = listOf(BUILD, TESTING)
private const val EXITED_STATE = "exited"
private val TESTING_LIST = Regex("^tasks-p[0-9]+-s([0-9]+\\.[0-9]+)-")
