package kp.daemon.seats

import kp.daemon.Office
import kp.model.Delivered
import kp.model.Envelope
import kp.model.Expired
import kp.model.Fact
import kp.model.Held
import kp.model.Message
import kp.model.Op
import kp.model.Refused
import kp.model.Transition
import java.time.Duration
import java.time.Instant

/**
 * `stage.quiet_for(stage)` (contracts.md §2.2, §4.4, Amendment 70; source L+O): for a stage in an active state, the time since
 * the last record about it while no wait is open for it, no operation of it is in flight and no seat bound to it is in a
 * turn; zero otherwise. It compares nothing with a threshold — `POOL-18` does.
 *
 * A record is about the stage when it names it — a message of it, a transition of its machine, a fact reported for it — or
 * when it is about a message of it: its delivery, refusal, hold or expiry, an operation it caused. The reports of this fact
 * itself are not: the watch's own word does not end the quiet it measures. A seat's turn in flight is what the daemon
 * holds of it ([inTurn]): a seat whose turn ended while a call of it runs in the background is not in a turn.
 */
internal class StageQuiet(private val office: () -> Office?, private val now: () -> Instant, private val inTurn: (String) -> Boolean) {
    /** What [stage]'s quiet reads now, with its evidence; null when the office is not attached. */
    fun of(stage: String): Pair<Duration, String>? {
        val office = office() ?: return null
        val state = office.state
        val machine = state.machine(STAGE, stage)
        if (machine == null || machine.state !in office.rules.ruleSet.lifecycle.activeStates) return Duration.ZERO to "$stage is ${machine?.state ?: "not on the log"}, not in an active state"
        state.deadlines.entries.firstOrNull { it.value.stage == stage }?.let { (id, wait) -> return Duration.ZERO to "a wait is open for $stage: ${wait.kind} $id" }
        state.operations.firstOrNull { state.delivered[it.cause]?.stage == stage }?.let { return Duration.ZERO to "an operation of $stage is in flight: ${it.op} for ${it.cause}" }
        if (inTurn(stage)) return Duration.ZERO to "a seat bound to $stage is in a turn"
        val last = last(office.counted(), stage) ?: return Duration.ZERO to "the log holds no record about $stage"
        val quiet = Duration.between(last.second, now()).coerceAtLeast(Duration.ZERO)
        return quiet to "nothing in flight for $stage since ${last.first} at ${last.second}"
    }

    /** The last record about [stage] — `seq <n>` — and its time. */
    private fun last(lines: List<Envelope>, stage: String): Pair<String, Instant>? {
        val ofTheStage = HashSet<String>()
        var last: Envelope? = null
        for (line in lines) {
            val about = when (line) {
                is Message -> (line.stage?.value == stage).also { if (it) ofTheStage += line.id.value }
                is Transition -> line.machine == STAGE && line.subject == stage
                is Fact -> line.stage == stage && line.fact != QUIET_FOR
                is Delivered -> line.id in ofTheStage
                is Refused -> line.id in ofTheStage
                is Held -> line.id in ofTheStage
                is Expired -> line.id in ofTheStage
                is Op -> line.cause in ofTheStage
                else -> false
            }
            if (about) last = line
        }
        return last?.let { "seq ${it.seq}" to java.time.OffsetDateTime.parse(it.at.value).toInstant() }
    }

    companion object {
        const val QUIET_FOR = "stage.quiet_for"
        private const val STAGE = "stage"

        /** A duration as the rules write one: whole minutes, else seconds. */
        fun written(duration: Duration): String = if (duration.toSeconds() % 60 == 0L && !duration.isZero) "${duration.toMinutes()}m" else "${duration.toSeconds()}s"
    }
}
