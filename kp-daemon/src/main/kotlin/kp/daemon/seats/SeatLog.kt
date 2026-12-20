package kp.daemon.seats

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Envelope
import kp.model.Message
import kp.model.Op
import kp.model.Transition

/**
 * What the log says of the seats (contracts.md §2.2, §4.4): which the state holds live — the seat machine moved them to
 * `ready`, `busy` or `idle`, or a `seat.start` or `seat.reseat` ended `ok` for them, and nothing moved them to `gone` or
 * `retired` since — and, for each seat it started, in the order of their last starts, the role and the stage it was last
 * started for and the last session a start or a re-seat named. Read from the lines as they count (a voided judgement's
 * left out).
 */
internal class SeatLog(lines: List<Envelope>) {
    /**
     * A seat as the log names it: its role and stage from the request that started it, and its last session; [cause] is
     * the message whose judgement requested that start.
     */
    data class Known(val role: String?, val stage: String?, val session: String?, val cause: String? = null)

    val live: Set<String>
    val known: Map<String, Known>

    init {
        val stages = HashMap<String, String?>()
        val alive = LinkedHashSet<String>()
        val seats = LinkedHashMap<String, Known>()
        for (line in lines) {
            when (line) {
                is Message -> stages[line.id.value] = line.stage?.value
                is Transition -> if (line.machine == SEAT) when (line.to) {
                    in LIVE -> alive += line.subject
                    in DOWN -> alive -= line.subject
                }
                is Op -> {
                    val with = line.with?.text(SEAT)
                    val result = line.result?.text(SEAT) ?: with
                    when {
                        // A seat started again is known from its last start, and comes last: the order is the starts' (Amendment 47).
                        line.op == START && line.phase == REQUESTED && with != null ->
                            seats[with] = Known(line.with?.text(ROLE), stages[line.cause], seats.remove(with)?.session, line.cause)
                        line.op in SEATING && line.phase == OK && result != null -> {
                            alive += result
                            seats[result] = (seats[result] ?: Known(null, null, null)).copy(session = line.result?.text(SESSION) ?: seats[result]?.session)
                        }
                        line.op in ENDING && line.phase == OK && result != null -> alive -= result
                    }
                }
                else -> Unit
            }
        }
        live = alive
        known = seats
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val SEAT = "seat"
        const val ROLE = "role"
        const val SESSION = "session"
        const val REQUESTED = "requested"
        const val OK = "ok"
        const val START = "seat.start"
        val SEATING = setOf("seat.start", "seat.reseat")
        val ENDING = setOf("seat.kill", "seat.retire")
        val LIVE = setOf("ready", "busy", "idle")
        val DOWN = setOf("gone", "retired")
    }
}

/**
 * What the log says of a scheduled seat [seat] of the role [role] (contracts.md §2.2, §4.4 "For S4.6", Amendment 119), read
 * from the lines as they count:
 *
 * - [starting]: a `seat.start` of the seat requested since it was last retired, in flight or ended `ok` — a seat being
 *   started, or started and on its way to `ready`, which is live: one job asks one start. A start that failed, or none since
 *   the seat was retired, is none: a seat left `provisioned` by it — or by Bora's word to a seat never started, which the
 *   seat machine reads as its first state — is asked again.
 * - [kept]: the robots' wakes of the role (`seat.wake` with a role and no seat) the log holds as waiting for the seat:
 *   requested since the seat was last `ready`, and ended by no `ok` that names the role and the rule (the seats' result of a
 *   robot's wake, [Seats]). A wake a start of the daemon recorded `failed`, `interrupted`, is still kept: it was waiting when
 *   the daemon before ended — how a kept wake outlives a restart. A wake that `failed` for another reason is no wake that
 *   waits (review-076 B1): its result names no role, so it ends the oldest kept wake of its cause when its reason names the
 *   role — "… holds the role retro", as master failed every wake of a role no seat held. "The daemon is stopping", a stop's,
 *   leaves it kept, as an interrupted one is.
 * - [readySince]: when the seat was last moved to `ready`; null when it has not been since it was last started.
 */
internal class ScheduledLog(lines: List<Envelope>, seat: String, role: String) {
    /** A robot's wake the log holds as kept: the message or fact that caused it, its rule and its mode, and when it was asked. */
    data class Wake(val cause: String, val rule: String?, val mode: String?, val at: String)

    val starting: Boolean
    val kept: List<Wake>
    val readySince: String?

    init {
        var start: String? = null
        var ready: String? = null
        val wakes = ArrayList<Wake>()
        for (line in lines) {
            when (line) {
                is Transition -> if (line.machine == SEAT && line.subject == seat) when (line.to) {
                    RETIRED -> { start = null; ready = null }
                    READY -> { ready = line.at.value; wakes.clear() }
                    else -> if (line.to in DOWN_OR_UP) ready = null
                }
                is Op -> when {
                    line.op == START && line.phase == REQUESTED && line.with?.text(SEAT) == seat -> { start = line.cause; ready = null }
                    line.op == START && line.cause == start && line.phase == FAILED -> start = null
                    line.op == WAKE && line.with?.text(SEAT) == null -> when {
                        line.phase == REQUESTED && line.with?.text(ROLE) == role ->
                            wakes += Wake(line.cause, line.with?.text(RULE), line.with?.text(MODE), line.at.value)
                        line.phase == OK && line.result?.text(ROLE) == role ->
                            wakes.firstOrNull { it.cause == line.cause && it.rule == line.result?.text(RULE) }?.let(wakes::remove)
                        line.phase == FAILED && line.reason !in STILL_WAITING && line.reason.orEmpty().contains("the role $role") ->
                            wakes.firstOrNull { it.cause == line.cause }?.let(wakes::remove)
                    }
                }
                else -> Unit
            }
        }
        starting = start != null
        kept = wakes
        readySince = ready
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val SEAT = "seat"
        const val ROLE = "role"
        const val RULE = "rule"
        const val MODE = "mode"
        const val REQUESTED = "requested"
        const val OK = "ok"
        const val FAILED = "failed"
        const val START = "seat.start"
        const val WAKE = "seat.wake"
        const val READY = "ready"
        const val RETIRED = "retired"
        /** The reasons a wake's `failed` leaves it waiting: a start's for an operation in flight, and the daemon's stop. */
        val STILL_WAITING = setOf("interrupted", "the daemon is stopping")
        /** A move that leaves `ready`: the seat is not ready since then. */
        val DOWN_OR_UP = setOf("gone", "provisioned", "busy", "idle")
    }
}

/**
 * A seat a `session-report` being judged asks to start (contracts.md §4.4, Amendment 47): what the report names — the
 * role — its stage, and the request it answers, whose level a start reads. Before any seat is held, this is the seat.
 */
internal data class Reported(val role: String?, val stage: String?, val request: String?)

/** What [arriving] — the message being judged — names of [seat], when it is a `session-report` that asks to start it; else null. */
internal fun reported(arriving: Message?, seat: String): Reported? = arriving
    ?.takeIf { it.kind == SESSION_REPORT && (it.args?.get(REPORTED_SEAT) as? JsonPrimitive)?.contentOrNull == seat }
    ?.let { Reported((it.args?.get(REPORTED_ROLE) as? JsonPrimitive)?.contentOrNull, it.stage?.value, it.re?.value) }

private const val SESSION_REPORT = "session-report"
private const val REPORTED_SEAT = "seat"
private const val REPORTED_ROLE = "role"
