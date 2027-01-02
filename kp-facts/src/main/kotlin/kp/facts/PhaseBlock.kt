package kp.facts

/**
 * KP S5.9 T8 (architecture.md §10.12; contracts.md §7 "For S5.9", Amendment 136): a phase handed over has its part of its effort's
 * `plan.md` written by the office — its overview and its chart, from its hand-over and its lists — between two marks, [begin] and
 * [end]; no other phase's part is touched. The overview is a table the plan's reader reads as the phase's stage rows: one row a list,
 * the hand-over's first stages first, then the others by number — its title from the list's first line, its `after` from the `after:`
 * of the list's `rolls:` line (ids and commas only, or `—`). The chart is a fenced `mermaid` flowchart of the same. Written here and
 * nowhere else: the daemon's `plan.refresh` writes it, and `plan.chart_fresh` compares the plan with it.
 */
object PhaseBlock {
    /** The mark that opens phase [n]'s block. */
    fun begin(n: Int): String = "<!-- the office writes phase P$n from its hand-over and its lists: not edited by hand -->"

    /** The mark that ends phase [n]'s block. */
    fun end(n: Int): String = "<!-- the office's phase P$n ends -->"

    /**
     * The plan as it would stand with [phase]'s block written again, read from [where] — the plan's path in the project checkout and
     * its whole text — or what could not be read. Nothing is written.
     */
    fun written(where: Checkouts, phase: String): Written = try {
        Reading(where, NoLog, Git(null), Asked(mapOf("phase" to phase))).block()
    } catch (missing: Missing) {
        Written.Failed(missing.message)
    } catch (ambiguous: Ambiguous) {
        Written.Failed(ambiguous.message)
    } catch (large: TooLarge) {
        Written.Failed(large.message)
    }

    /** What [written] gives: the plan's [path] and its [text] with the block written, or why not. */
    sealed interface Written {
        data class Ok(val path: String, val text: String, val block: String) : Written
        data class Failed(val reason: String) : Written
    }

    /** The log is not read to write a block: the hand-over and the lists say everything. */
    private object NoLog : WhatTheLogKnows {
        override fun state(stage: String): StageState? = null
        override fun stages(): Map<String, StageState> = emptyMap()
        override fun activeStates(): Set<String> = emptySet()
        override fun observedHead(message: String): String? = null
        override fun lastDelivered(stage: String, kinds: Set<String>): String? = null
        override fun worktree(stage: String): MadeWorktree? = null
        override fun lastDeliveredId(stage: String, kind: String): String? = null
        override fun sections(message: String): RecordedSections? = null
        override fun counted(): List<kp.model.Envelope> = emptyList()
        override fun now(): java.time.Instant = java.time.Instant.EPOCH
    }
}

/** KP S5.9 T8: phase [phase]'s block as the lists and the hand-over say it now, its marks included, one line feed after each line. */
internal fun Reading.renderBlock(phase: PhaseId = phase()): String {
    val n = phase.n.toInt()
    val folder = Folder.of(where, phase.effort)
    val handOver = handOver(phase)
    val first = handOver.stages().map { it.text }
    val lists = folder.files("tasks-p$n-s$n.", ".md")
    val byStage = lists.groupBy { name -> LIST_NAME.find(name)?.let { "S${it.groupValues[1]}.${it.groupValues[2]}" } }.filterKeys { it != null }
        .mapKeys { it.key!! }
    byStage.entries.firstOrNull { it.value.size > 1 }?.let { (stage, files) -> throw Ambiguous("${files.size} list files for $stage: ${files.joinToString(", ") { folder.prefix + it }}") }
    val order = first + byStage.keys.filterNot { it in first }.sortedWith(compareBy({ it.substringAfter('.').toInt() }))
    val rows = order.map { stage ->
        val file = byStage[stage]?.single()
        val text = file?.let { folder.read(it) }
        val title = text?.lines?.firstOrNull()?.let { TITLE.find(it)?.groupValues?.get(1)?.trim() }?.takeIf { it.isNotEmpty() } ?: "(no list yet)"
        val after = text?.let(::afterOf) ?: NONE
        Triple(stage, title, after) to (file?.let { folder.prefix + it } ?: "—")
    }
    val goal = handOver.scalar(HandOver.GOAL).first
    return buildString {
        appendLine(PhaseBlock.begin(n))
        appendLine("### P$n — $goal (handed over)")
        appendLine()
        appendLine("| stage | after | list |")
        appendLine("|---|---|---|")
        rows.forEach { (row, file) -> appendLine("| **${row.first} ${cell(row.second)}** | ${row.third} | $file |") }
        appendLine()
        appendLine("```mermaid")
        appendLine("flowchart LR")
        rows.forEach { (row, _) -> appendLine("  ${node(row.first)}[\"${row.first} ${row.second.replace("\"", "'")}\"]") }
        rows.forEach { (row, _) ->
            row.third.takeIf { it != NONE }?.split(",")?.map { it.trim() }?.forEach { from -> appendLine("  ${node(from)} --> ${node(row.first)}") }
        }
        appendLine("```")
        appendLine(PhaseBlock.end(n))
    }
}

/** KP S5.9 T8: the plan with phase [phase]'s block written again — in place of the one it holds, else after its last line. */
internal fun Reading.block(): PhaseBlock.Written {
    val phase = phase()
    val n = phase.n.toInt()
    val plan = waves.plan(phase.effort)
    val lines = plan.text.lines
    val begin = lines.indexOf(PhaseBlock.begin(n))
    val end = lines.indexOf(PhaseBlock.end(n))
    if ((begin < 0) != (end < 0) || begin > end) throw Missing("${plan.text.path}: phase P$n's block is opened or ended but not both, in that order")
    // A phase handed over has its rows written by the office: one of its rows outside the block is another's hand, and nothing is guessed.
    val outside = plan.rows.filter { it.n.toInt() == n && (begin < 0 || it.index !in begin..end) }
    if (outside.isNotEmpty()) throw Missing("${plan.text.cite(outside.map { it.index })}: rows of P$n outside the office's block — a phase handed over has its rows written by the office")
    val block = renderBlock(phase).removeSuffix("\n").split("\n")
    val written = if (begin < 0) lines + listOf("") + block else lines.subList(0, begin) + block + lines.subList(end + 1, lines.size)
    return PhaseBlock.Written.Ok(plan.text.path, written.joinToString("\n") + "\n", block.joinToString("\n") + "\n")
}

/** The `after:` a list's `rolls:` line names — ids and commas only — or `—`; what is no such list of ids is not read. */
private fun afterOf(text: Text): String {
    val line = text.lines.firstOrNull { it.startsWith("${StageList.ROLLS}:") } ?: return NONE
    val segment = line.split(" · ").map { it.trim() }.firstOrNull { it.startsWith("after:") }?.removePrefix("after:")?.trim() ?: return NONE
    if (segment.isEmpty() || segment == NONE || segment == "none") return NONE
    val ids = segment.split(",").map { it.trim() }
    if (ids.any { !AFTER_ID.matches(it) }) throw Missing("${text.cite(text.lines.indexOf(line))}: 'after: $segment' — ids and commas only (S<n.m> or P<n>)")
    return ids.joinToString(", ")
}

/** A node of the chart, by the stage or phase it is: `S7_1`, `P6`. */
private fun node(id: String): String = id.replace('.', '_')

/** A table cell's text: a bar is written `\|`. */
private fun cell(text: String): String = text.replace("|", "\\|")

private const val NONE = "—"
private val LIST_NAME = Regex("^tasks-p[0-9]+-s([0-9]+)\\.([0-9]+)-")
private val TITLE = Regex("—\\s+(.+?)(?:\\s+\\(PR:.*)?$")
private val AFTER_ID = Regex("^(S[0-9]+\\.[0-9]+|P[0-9]+)$")
