package kp.daemon

import kp.engine.Datum
import kp.facts.Checkouts
import kp.facts.PhaseBlock
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.ops.Performed
import java.nio.file.Files
import java.nio.file.Path

/**
 * KP S5.9 T7, T8, T11 (contracts.md §7 "For S5.9", Amendment 136; architecture.md §10.12): the three operations of a phase handed over,
 * each on the project checkout, one at a time with its other operations ([OfficeOperations] holds the lock) — `replan.commit_push`,
 * the re-plan's list committed and pushed as `project.commit_push` pushes it (a remote that moved is merged, never forced; a conflict
 * is named); `plan.refresh`, the phase's block of its effort's plan written again from its hand-over and its lists, then committed
 * and pushed; `phase.close_records`, the phase's records put into the project at its exit. Each decides nothing: the rules asked it.
 */
internal class PhaseOperations(
    private val project: Path,
    private val efforts: () -> Map<String, String>?,
    private val office: String,
    /** The project committed and pushed for a cause, as `project.commit_push` pushes it — [OfficeOperations]'s own push. */
    private val commitPush: (String) -> Performed,
    private val say: (String) -> Unit,
    /** The office's fold as it stands: what `done.restore` reads the reversed copy from. */
    private val state: () -> kp.engine.State? = { null },
) {
    /** `replan.commit_push`: the project committed and pushed for the re-plan [request] caused — its result the commit. */
    fun replan(request: OperationRequest): OperationResult {
        val file = text(request, FILE)
        val stage = text(request, STAGE) ?: return OperationResult.Failed("the re-plan names no stage")
        return answer(commitPush("re-plan of $stage${file?.let { " ($it)" }.orEmpty()}, ${request.cause}"), file?.let { mapOf(FILE to it) }.orEmpty())
    }

    /**
     * `plan.refresh`: the block of the phase the request names — its `phase`, else its stage's — written again in its effort's plan,
     * then the project committed and pushed. A plan the block is already what it would write is not written; nothing else of the
     * plan is touched. What cannot be read fails, in the reader's words.
     */
    fun refresh(request: OperationRequest): OperationResult {
        val phase = text(request, PHASE) ?: text(request, STAGE)?.substringBeforeLast('/') ?: return OperationResult.Failed("plan.refresh names no phase and no stage")
        val named = efforts() ?: return OperationResult.Failed("pool/offices.yaml names no office '$office'")
        val written = when (val block = PhaseBlock.written(Checkouts(office, project, named, emptyMap()), phase)) {
            is PhaseBlock.Written.Failed -> return OperationResult.Failed("the block of $phase cannot be written: ${block.reason}")
            is PhaseBlock.Written.Ok -> block
        }
        val file = project.resolve(written.path)
        if (Files.readString(file) != written.text) {
            Files.writeString(file, written.text)
            say("plan.refresh: the block of $phase written again in ${written.path}, for ${request.cause}")
        }
        return answer(commitPush("the plan of $phase written again, ${request.cause}"), mapOf(FILE to written.path))
    }

    /**
     * `done.restore` (S5.9 T10, D-428): the done sentences the copy the reverse [request] caused answers — `done-changed`, its `before`
     * and `after` by file — put back as they were: in each file the sentences as the re-plan wrote them are replaced by those it
     * replaced; the rest of the re-plan stays. A file whose sentences changed again since is named, and nothing of it is written.
     */
    fun restore(request: OperationRequest): OperationResult {
        val folded = state() ?: return OperationResult.Failed("the daemon has not read its fold yet")
        val copy = folded.delivered[request.cause]?.re?.let(folded.delivered::get) ?: return OperationResult.Failed("${request.cause} answers no copy the log holds")
        fun byFile(arg: String) = (copy.args.fields[arg] as? Datum.Fields)?.fields.orEmpty().mapNotNull { (file, text) -> (text as? Datum.Text)?.value?.let { file to it } }.toMap()
        val before = byFile(BEFORE)
        val after = byFile(AFTER)
        val files = before.keys.filter { it in after }
        if (files.isEmpty()) return OperationResult.Failed("${copy.id} names no done sentences to put back")
        val texts = files.associateWith { file ->
            val path = project.resolve(file).normalize()
            if (!path.startsWith(project) || !Files.isRegularFile(path)) return OperationResult.Failed("$file is no file of the project checkout")
            val now = Files.readString(path)
            if (after.getValue(file) !in now) return OperationResult.Failed("$file: its done sentences changed again since ${copy.id} — nothing was put back")
            now.replaceFirst(after.getValue(file), before.getValue(file))
        }
        texts.forEach { (file, text) -> Files.writeString(project.resolve(file), text) }
        say("done.restore: the done sentences of ${files.joinToString(", ")} put back, for ${request.cause}")
        return answer(commitPush("the done sentences put back, ${request.cause}"), mapOf(FILE to files.joinToString(", ")))
    }

    /**
     * `phase.close_records` (S5.9 T11, D-387): the phase whose exit the approval [request] caused is about — its stage's — has its
     * records put into the project at its exit, `<effort's folder>/phase-p<n>-records.md`: the indicators as [indicators] holds them
     * now, and an index of the phase's retro reports, the reviews of its stages and its kept runs (`rehearsals/s<n.m>-run/`). The log is
     * in the project already; the push that follows the exit's register carries the file.
     */
    fun closeRecords(request: OperationRequest, indicators: () -> String?): OperationResult {
        val folded = state() ?: return OperationResult.Failed("the daemon has not read its fold yet")
        val stage = folded.delivered[request.cause]?.stage ?: folded.pending[request.cause]?.stage ?: return OperationResult.Failed("${request.cause} is about no stage")
        val phase = stage.substringBeforeLast('/')
        val effort = phase.substringBefore('/')
        val n = phase.substringAfterLast("/P")
        val folder = efforts()?.get(effort)?.let { project.resolve(it).normalize() } ?: return OperationResult.Failed("the office's project names no folder for $effort")
        // In their names' order, so that the index reads the same at every exit.
        fun listed(glob: (String) -> Boolean, dir: Path = folder) = dir.takeIf { Files.isDirectory(it) }?.let { Files.list(it).use { files -> java.util.TreeSet(files.map { it.fileName.toString() }.filter(glob).toList()).toList() } }.orEmpty()
        val stagesOf = "$phase/S"
        val reviews = listed({ it.startsWith(REVIEW) && it.endsWith(MD) }).filter { Files.readString(folder.resolve(it)).contains(stagesOf) }
        val retros = listed({ it.startsWith(RETRO) && it.endsWith(MD) }).filter { it.startsWith("${RETRO}p$n") || Files.readString(folder.resolve(it)).contains(stagesOf) }
        val runs = listed({ it.startsWith("s$n.") && it.endsWith(RUN) }, project.resolve(REHEARSALS))
        val records = folder.resolve("phase-p$n-records.md")
        val relative = project.relativize(records).toString()
        val text = buildString {
            appendLine("# $phase — its records, put into the project at its exit (${request.cause})")
            appendLine()
            appendLine("## The indicators, as they stood")
            appendLine("```json")
            appendLine(indicators()?.trimEnd() ?: "(none written)")
            appendLine("```")
            appendLine()
            appendLine("## The retro's report")
            retros.ifEmpty { listOf(NONE) }.forEach { appendLine("- $it") }
            appendLine()
            appendLine("## The reviews of its stages")
            reviews.ifEmpty { listOf(NONE) }.forEach { appendLine("- $it") }
            appendLine()
            appendLine("## The kept runs")
            runs.ifEmpty { listOf(NONE) }.forEach { appendLine("- $REHEARSALS/$it/") }
        }
        Files.writeString(records, text)
        say("phase.close_records: the records of $phase put in $relative, for ${request.cause}")
        return OperationResult.Ok(Datum.Fields(mapOf(FILE to Datum.Text(relative))))
    }

    private fun answer(performed: Performed, more: Map<String, String>): OperationResult = when (performed) {
        is Performed.Ok -> OperationResult.Ok(Datum.Fields((performed.result + more).mapValues { Datum.Text(it.value.toString()) }))
        is Performed.Failed -> OperationResult.Failed(performed.reason)
    }

    private fun text(request: OperationRequest, name: String): String? = (request.with.fields[name] as? Datum.Text)?.value

    companion object {
        const val REPLAN_COMMIT_PUSH = "replan.commit_push"
        const val PLAN_REFRESH = "plan.refresh"
        const val DONE_RESTORE = "done.restore"
        const val CLOSE_RECORDS = "phase.close_records"
        private const val REVIEW = "review-"
        private const val RETRO = "retro-"
        private const val MD = ".md"
        private const val RUN = "-run"
        private const val REHEARSALS = "rehearsals"
        private const val NONE = "none"
        private const val BEFORE = "before"
        private const val AFTER = "after"
        private const val FILE = "file"
        private const val STAGE = "stage"
        private const val PHASE = "phase"
    }
}
