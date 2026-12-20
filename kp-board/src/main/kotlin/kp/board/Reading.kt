package kp.board

/**
 * What the board shows (KP/P4/S4.4; contracts.md §13 "For S4.4", Amendment 117): one reading, made by the daemon from the
 * fold `kp status` reads — [status] is the very reading `kp status --full` prints — and from the project and the facts it
 * already reads. Every text in it is as the log, the project or a fact gives it: a page escapes it where it writes it.
 */
data class Reading(
    val office: String,
    /** The log's `seq` the reading shows: the fold's. */
    val seq: Long,
    /** When the reading was made, as the office's clock reads it. */
    val written: String,
    val status: Status,
    /** What waits for Bora, each line as `kp inbox` prints it. */
    val inbox: List<String>,
    /** `REGISTER.md` of the project, as text. */
    val register: Known,
    val efforts: List<Effort>,
    val seats: List<Seat>,
    val budgets: Budgets,
    /** The messages of the log, in `seq` order, each with what became of it. */
    val messages: List<Mail>,
    /** The stages that have ended: their pages are written once and not again. */
    val ended: Set<String>,
)

/**
 * What `kp status` prints (contracts.md §6), as a reading: the head line, Bora's presence, the stages and the seats it shows,
 * the line that counts those left out, and held, waiting, in flight, open tickets and budgets — each an entry of its line.
 */
data class Status(
    val head: String,
    val presence: String,
    val stages: List<Position>,
    val seats: List<Position>,
    val leftOut: String?,
    val held: List<String>,
    val waiting: List<String>,
    val inFlight: List<String>,
    val openTickets: List<Long>,
    val budgets: String,
    /** A refused reload's lines, or none. */
    val reload: List<String>,
    /** Whether the board is served, or none when this office has no board (a rehearsal). */
    val board: String?,
    /**
     * S4.6 (Amendment 119): each scheduled seat the office's pool names, one line each — live with its job, or not live with what
     * waits for it and why it is not started. None for an office that names none.
     */
    val scheduled: List<String> = emptyList(),
)

/** A stage or a seat as the fold holds it: its state, since when, its counters, and whether it has ended. */
data class Position(val name: String, val state: String, val since: String, val counters: List<Pair<String, Long>>, val ended: Boolean)

/** A value read from the project or a fact: its text, or unknown with what was missing — never a zero (T3). */
sealed interface Known {
    data class Is(val text: String) : Known
    data class Unknown(val missing: String) : Known
}

/** An effort of the office: its STATUS head and newest entry, its plan's dependency chart, and its stages. */
data class Effort(
    val name: String,
    val state: Known,
    val phase: Known,
    val next: Known,
    val newest: Known,
    val chart: Known,
    val stages: List<Stage>,
)

/** A stage of an effort: its position, the seats started for it, and its pull request as the log's facts name it. */
data class Stage(val position: Position, val seats: List<String>, val pullRequest: Known)

/**
 * A seat: its position, the stage and role it was last started for, its model and effort, the `seat.*` facts the log holds
 * of it (the last of each), how long since its agent last wrote, and its transcript's path — never its text.
 */
data class Seat(
    val position: Position,
    val stage: String?,
    val role: Known,
    val model: Known,
    val effort: Known,
    val facts: List<Pair<String, String>>,
    val wrote: Known,
    val transcript: String,
)

/** The pool's budgets, the slots in use and by whom, `budget.consumption` of each subscription and window, `seat.usage`. */
data class Budgets(
    val pool: List<String>,
    val slots: List<String>,
    val consumption: List<Pair<String, Known>>,
    val usage: List<Pair<String, String>>,
)

/** A message of the log and what became of it. */
data class Mail(
    val seq: Long,
    val id: String,
    val thread: String,
    val re: String?,
    val kind: String,
    val stage: String?,
    val from: String,
    val to: String,
    val cc: List<String>,
    val at: String,
    val subject: String,
    val body: String?,
    val pointers: List<String>,
    val args: String?,
    val outcome: Outcome,
)

/** What became of a message: delivered, refused by a rule, held by a robot, or nothing yet. */
sealed interface Outcome {
    data class Delivered(val deliveryClass: String) : Outcome
    data class Refused(val rule: String, val requirement: String) : Outcome
    data class Held(val by: String, val until: String) : Outcome
    data object Pending : Outcome
}
