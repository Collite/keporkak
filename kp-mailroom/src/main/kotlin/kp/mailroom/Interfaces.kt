package kp.mailroom

import kp.engine.Datum
import kp.engine.FactRef
import kp.model.Message
import java.time.Instant

/**
 * The world's side of a judgement (architecture.md §2, `kp-facts`): the facts the engine names, observed. An observer
 * compares nothing with a limit; the rules do.
 */
fun interface FactSource {
    /** [fact]'s value for a judgement about [stage] (null: about no stage); null when it cannot be supplied — it is then unknown. */
    fun observe(fact: FactRef, stage: String?): Datum?

    /**
     * KP S6.7 T1 (contracts.md §2.2, Amendment 138): [observe], and when the fact is unknown because its reader could not read it,
     * why — the file, the line and the words. A source that reads nothing of its own says no cause.
     */
    fun read(fact: FactRef, stage: String?): kp.engine.FactAnswer = kp.engine.FactAnswer(observe(fact, stage))
}

/** The operations the rules request (architecture.md §2, `kp-ops`). A performer retries nothing by itself (§7). */
fun interface Operations {
    /** Performs [request] and reports its result through [done] — now or later, once. */
    fun perform(request: OperationRequest, done: (OperationResult) -> Unit)

    /**
     * What [request] works on (contracts.md §7, Amendment 36): a checkout — a stage's worktree, a main checkout, the
     * project checkout — named as the performer names it. Operations on one checkout are performed one after another,
     * in the order requested; on two, side by side. Null: on no checkout another operation works on. A seat's
     * operation — its wake among them — works on its seat, whatever this says — its re-seat on a lane of its own, so that a
     * wake held does not make it wait (S4.27), every other on the seat's lane.
     */
    fun on(request: OperationRequest): String? = null

    /**
     * What [request] — requested, with no result when the mailroom starts — left on disk, as the journal says it: a
     * half-made worktree, a merge in progress. Only read: nothing touches it (contracts.md §4.4, §7). Null: nothing to
     * say.
     */
    fun left(request: OperationRequest): String? = null

    /**
     * The result of [request] — requested, with no result when the mailroom starts — that the performer can tell from what
     * the operation left, though it did not perform it here: the one exception to Amendment 36, `office.swap`'s, whose helper
     * wrote its result while the daemon was gone (Amendment 104). Null — every other operation, and the default: it is
     * recorded `failed`, `interrupted`, as before.
     */
    fun ended(request: OperationRequest): OperationResult? = null
}

/** One operation, for the message whose judgement requested it ([cause]), with its resolved `with:`. */
data class OperationRequest(val operation: String, val cause: String, val with: Datum.Fields)

sealed interface OperationResult {
    /** `ok`, with what the operation gives back (`ok(seat)`, `ok(sha)` — contracts.md §4.4). */
    data class Ok(val result: Datum.Fields = Datum.Fields(emptyMap())) : OperationResult
    /** `failed`, with its reason. Open for [Waiting] alone: a reader that knows only `ok` and `failed` reads a wait as no `ok`. */
    open class Failed(val reason: String) : OperationResult {
        override fun equals(other: Any?): Boolean = other is Failed && other.javaClass == javaClass && other.reason == reason
        override fun hashCode(): Int = reason.hashCode()
        override fun toString(): String = "Failed(reason=$reason)"
    }
    /**
     * KP S5.6 T4 (architecture.md §10.2, source 3): the performer's own check for the race keeps it back — [on] what. No result: the
     * request stays in flight, the mailroom writes a `held` of the source `waiting`, and tries the request again at its release.
     */
    class Waiting(val on: String) : Failed("waiting on $on") {
        override fun toString(): String = "Waiting(on=$on)"
    }
}

/**
 * How a delivered message reaches a seat (architecture.md §2, `kp-driver`; contracts.md §4.4, Amendment 22): an idle
 * seat — a live session, no turn in flight — is prompted with it, a wake the mailroom records as the operation
 * `seat.wake`.
 */
interface Deliveries {
    /** Whether [seat] is idle: a message to it would be its next prompt. A busy seat finds it in its inbox. */
    fun idle(seat: String): Boolean

    /** Prompts [seat] with [message]; false when it could not — the message then waits in its inbox. */
    fun wake(seat: String, message: Message): Boolean

    /** The wake's result: `ok` once [seat] is prompted with [message], else `failed` with the reason. */
    fun prompt(seat: String, message: Message): OperationResult =
        if (wake(seat, message)) OperationResult.Ok() else OperationResult.Failed("$seat could not be prompted")

    /** The seats with a live session when the mailroom starts: each that is idle with unread mail is woken with the oldest. */
    fun live(): Set<String> = emptySet()
}

/** The time, in UTC — the only clock the mailroom reads (architecture.md §3: deadlines are timers on it). */
fun interface Clock {
    fun now(): Instant
}

/**
 * The texts of the rule set's files by their path in the repository — `rules/…`, `robots/…`, `pool/…`,
 * `agents/<role>/AGENT.md` — as `kp-rules` takes them. Reading the files is the daemon's.
 */
fun interface RuleTexts {
    fun read(): Map<String, String>

    /**
     * KP S5.8 T1, T2 (D-449; architecture.md §10.1): the texts with the company's settings and the project's, each as the commit its
     * last settings write made holds it — [settings], scope → commit, as the log names them — never the working file. A scope the log
     * names no commit for has none. A reader with no settings reads as [read].
     */
    fun read(settings: Map<String, String>): Map<String, String> = read()
}
