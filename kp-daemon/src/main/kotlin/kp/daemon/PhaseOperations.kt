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

    private fun answer(performed: Performed, more: Map<String, String>): OperationResult = when (performed) {
        is Performed.Ok -> OperationResult.Ok(Datum.Fields((performed.result + more).mapValues { Datum.Text(it.value.toString()) }))
        is Performed.Failed -> OperationResult.Failed(performed.reason)
    }

    private fun text(request: OperationRequest, name: String): String? = (request.with.fields[name] as? Datum.Text)?.value

    companion object {
        const val REPLAN_COMMIT_PUSH = "replan.commit_push"
        const val PLAN_REFRESH = "plan.refresh"
        private const val FILE = "file"
        private const val STAGE = "stage"
        private const val PHASE = "phase"
    }
}
