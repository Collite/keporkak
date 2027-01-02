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
 * `stage.quiet_for(stage)` (contracts.md §2.2, §4.4, Amendments 70 and 79; source L+O): for a stage in an active state, the time
 * since the later of the last record about it and the last line any of its seats' agents wrote — in a turn or out of one — while
 * no ticket for Bora is open for it and no operation of it is in flight; zero otherwise. A wait that is no ticket — a reply a
 * seat owes — does not make it zero: a stage in `re_review` whose `repair-done` waits is as quiet as its seats. It compares
 * nothing with a threshold — `POOL-18` does.
 *
 * A record is about the stage when it names it — a message of it, a transition of its machine, a fact reported for it — or
 * when it is about a message of it: its delivery, refusal, hold or expiry, an operation it caused. The reports of this fact
 * itself are not: the watch's own word does not end the quiet it measures. What an agent last wrote is the driver's to tell
 * ([heard]: the latest of the stage's seats', null when none was heard since the daemon started); the daemon reads no
 * transcript. `seat.silent_for` keeps its own meaning: a turn in flight.
 */
internal class StageQuiet(private val office: () -> Office?, private val now: () -> Instant, private val heard: (String) -> Instant?) {
    /** What [stage]'s quiet reads now, with its evidence; null when the office is not attached. */
    fun of(stage: String): Pair<Duration, String>? {
        val office = office() ?: return null
        val state = office.state
        val machine = state.machine(STAGE, stage)
        if (machine == null || machine.state !in office.rules.ruleSet.lifecycle.activeStates) return Duration.ZERO to "$stage is ${machine?.state ?: "not on the log"}, not in an active state"
        state.openTickets().entries.firstOrNull { (_, ticket) -> stageOf(state, ticket.item) == stage }
            ?.let { (number, ticket) -> return Duration.ZERO to "a ticket for Bora is open for $stage: #$number, ${ticket.item}" }
        state.operations.firstOrNull { state.delivered[it.cause]?.stage == stage }?.let { return Duration.ZERO to "an operation of $stage is in flight: ${it.op} for ${it.cause}" }
        val record = last(office.counted(), stage, alarms(office))
        val line = heard(stage)
        val (since, what) = when {
            record == null && line == null -> return Duration.ZERO to "the log holds no record about $stage"
            record == null || (line != null && line.isAfter(record.second)) -> line!! to "an agent of $stage's seats last wrote a line"
            else -> record.second to "the last record about $stage is ${record.first}"
        }
        val quiet = Duration.between(since, now()).coerceAtLeast(Duration.ZERO)
        return quiet to "$what at $since; no ticket for Bora and no operation of it in flight"
    }

    /** The stage of message [id] — delivered, held or pending; null when the log knows none. */
    private fun stageOf(state: kp.engine.State, id: String): String? =
        state.delivered[id]?.stage ?: state.pending[id]?.stage

    /**
     * KP S6.7 T4 (contracts.md §4 "For S6.7", Amendment 138): who sends the quiet's own alarm — `robot:<id>` of each rule in force that
     * hears this fact (POOL-18) — read from the rules, so that no rule is named here.
     */
    private fun alarms(office: Office): Set<String> = office.rules.ruleSet.robots.values.flatMap { it.rules }
        .filter { it.on == kp.rules.RobotTrigger.Fact(QUIET_FOR) }.map { "$ROBOT${it.id}" }.toSet()

    /**
     * The last record about [stage] — `seq <n>` — and its time. KP S6.7 T4: the alarm [alarms] send about the stage, and the
     * Admin's answer to it, are the watch's own words, as its reports are: they end no quiet, and nothing about them does —
     * after his `wait` the quiet still counts from the last thing that happened to the stage (POOL-18 rings again once it
     * has gone quiet after something new, or past its later threshold).
     */
    private fun last(lines: List<Envelope>, stage: String, alarms: Set<String>): Pair<String, Instant>? {
        val ofTheStage = HashSet<String>()
        val alarm = HashSet<String>()
        var last: Envelope? = null
        for (line in lines) {
            val about = when (line) {
                is Message -> if (line.by in alarms || line.re?.value in alarm) false.also { alarm += line.id.value }
                    else (line.stage?.value == stage).also { if (it) ofTheStage += line.id.value }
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
        /** How the log writes a robot rule as a message's author: `by: robot:<id>`. */
        private const val ROBOT = "robot:"

        /** A duration as the rules write one: whole minutes, else seconds. */
        fun written(duration: Duration): String = if (duration.toSeconds() % 60 == 0L && !duration.isZero) "${duration.toMinutes()}m" else "${duration.toSeconds()}s"
    }
}
