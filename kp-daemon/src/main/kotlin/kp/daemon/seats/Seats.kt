package kp.daemon.seats

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kp.daemon.InForceRules
import kp.daemon.Office
import kp.driver.Cancel
import kp.driver.Driver
import kp.driver.Listener
import kp.driver.ObservedFact
import kp.driver.Outcome
import kp.driver.SeatFacts
import kp.driver.SessionSpec
import kp.driver.SessionToken
import kp.driver.UsageWeights
import kp.driver.UsageWindow
import kp.driver.home.ConfigHomes
import kp.driver.home.PermissionDefaults
import kp.driver.home.Places
import kp.engine.Datum
import kp.engine.FactRef
import kp.mailroom.Clock
import kp.mailroom.Deliveries
import kp.mailroom.FactSource
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Message
import kp.model.SeatId
import kp.ops.Fence
import kp.rules.Line
import kp.rules.RuleSet
import kp.seatapi.Binding
import kp.seatapi.Tokens
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * The daemon's seats (architecture.md §2, §5; contracts.md §4.4, Amendment 22): it performs the seat operations through
 * the driver, prompts an idle seat with a message delivered to it, reports what the driver observes to the mailroom as
 * facts, and keeps a pane per seat. It decides nothing — when an operation is asked for is the rules', a limit is the
 * robots' — and it compares no observation with anything: it reports what it was asked for, or what happened.
 *
 * A seat is idle when it has a live session and no turn in flight; its wake is `ok` once the prompt is on its way. A
 * turn that ends leaves the seat idle, and the mailroom wakes it with its oldest unread message. Gone and closed are
 * each reported when they happen, a retired seat's too: the daemon holds no report back and joins none — that one death
 * is one event is the rules' to say (contracts.md §4.4, Amendment 28). The silence, an open tool call, the context used
 * and the usage of every seat with a turn in flight are reported every [watchEvery]. At a start, a seat the state holds
 * live and the driver does not is reported gone.
 */
class Seats(
    /** The keporkak checkout: the renders, personas, skills, packaging data, profiles and hooks a home is built from. */
    private val keporkak: Path,
    private val officeName: String,
    /** The project checkout the daemon writes: where a stage's list and STATUS are. */
    private val project: Path,
    private val roots: Roots,
    private val agent: Agent,
    private val clock: Clock,
    val panes: Panes,
    private val say: (String) -> Unit,
    /** The rules in force while the office starts: what the roster, the offices file and the personas are read from before [attach]. */
    private val startingRules: () -> InForceRules?,
    /** The seats a rehearsal seeds: their role and stage, which no `seat.start` on the log names. */
    private val seeds: Map<String, Seed> = emptyMap(),
    /** The profile a seat's home is built with, by its stage's effort: the one in `docs/profiles` that names it, unless the caller says. */
    private val profileOf: ((String?) -> String?)? = null,
    /** Efforts' folders in the project beside those of `pool/offices.yaml`: a rehearsal's own effort's. */
    private val moreEfforts: Map<String, String> = emptyMap(),
    /** What hears each turn's end: a rehearsal whose seats play their own steps (S2.5). */
    private val turns: Turns? = null,
    /** GitHub's REST root, when the seats perform `token.mint` and answer a seat's ask for a GitHub token (S3.7): null, they do neither. */
    private val github: java.net.URI? = null,
    /** A re-seat's session is up, before its prompt is sent: a fixture's hold is told (S4.16 T7, [Seated.Hold.opened]). */
    private val opened: (String, Office) -> Unit = { _, _ -> },
    /** A re-seat that sends no prompt is about to end, its seat still opening: a fixture's hold is told (S4.17 T6, [Seated.Hold.reseated]). */
    private val reseated: (String, Office) -> Unit = { _, _ -> },
    /**
     * S4.29 (Amendment 109): the fence of the office's entry, read at each start — the pool's `fence`, `~` the office user's
     * home; null, an office without one, whose seats start as before. A fixture gives a fence on a home of its own.
     */
    private val fenceOf: (kp.rules.Office?) -> Fence? = { entry -> kp.daemon.fenceOf(entry, System.getenv()) },
    /** Where the fence's program is looked for: the daemon's own environment's `PATH`. */
    private val environment: Map<String, String> = System.getenv(),
    /** S4.6 (Amendment 119): the office machine's zone, in which `clock.due` reads its day and time — a spec gives its own. */
    private val zoneOf: ZoneId = ZoneId.systemDefault(),
    driver: (Listener, java.time.Clock) -> Driver,
) : Deliveries, AutoCloseable {
    /** A seat a rehearsal starts outside the rules, as an earlier part of the log would have left it: its role, stage and level. */
    data class Seed(val role: String, val stage: String?, val level: String? = null)

    /**
     * What hears that a seat's turn has ended (S2.5), before the seat is idle again: the seat, the message that woke it for
     * the turn — null for a re-seat's replay and a compaction — and the turn's `seat.usage` as the driver observes it then;
     * null when the turn ended without the agent's answer or reported no usage. [parts] is that usage by its parts, as the
     * agent reported them (S3.6 T6).
     */
    fun interface Turns {
        fun ended(seat: String, cause: String?, usage: Long?, parts: kp.driver.Usage?)
    }

    /** The registry of live session tokens the seat API reads (contracts.md §5). */
    val tokens = Tokens()
    /** Where the operations run, each on a thread of its own: a start takes seconds, and the mailroom does not wait for it. */
    private val work = Executors.newCachedThreadPool { Thread(it, "kp-seats-work").apply { isDaemon = true } }
    /** Where everything that reaches the mailroom from the driver goes, in order: a driver's thread never waits for the mailroom. */
    private val reporter = Executors.newSingleThreadExecutor { Thread(it, "kp-seats-report").apply { isDaemon = true } }
    private val later: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "kp-seats-watch").apply { isDaemon = true } }
    /** The follow of the project's origin ([follow]): a thread of its own, so that a fetch never holds the watch. */
    private val following: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "kp-project-follow").apply { isDaemon = true } }
    private val held = ConcurrentHashMap<String, Held>()
    private val minting = ConcurrentHashMap<String, Binding>()
    /** The SHA-256 of every session token minted here: what lets a rehearsal's evidence find one without holding it (S2.5). */
    private val minted: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val compacts = ConcurrentHashMap<String, MutableList<(OperationResult) -> Unit>>()
    /**
     * When the driver last heard each seat's agent write a line, in a turn or out of one (S4.16, Amendment 79): kept across its
     * sessions, and forgotten with the daemon — a start reads the log alone.
     */
    private val lastHeard = ConcurrentHashMap<String, Instant>()

    /**
     * The seats this daemon's start found gone because the daemon before it had ended (contracts.md §2.2, §4.4, Amendment
     * 57): `seat.ended_with_daemon` is true for each until it is seated again, and false for every other seat.
     */
    private val endedWithDaemon: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var office: Office? = null
    /** What the log knows, from the office this reports to: a stage's `worktree.create` record among it (Amendment 40). */
    private val log = kp.daemon.OfficeLog()
    @Volatile private var hookUrl: String? = null
    @Volatile private var listen: String? = null
    @Volatile private var closing = false
    private val time = object : java.time.Clock() {
        override fun instant(): Instant = clock.now()
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): java.time.Clock = this
    }
    private val listener = object : Listener {
        override fun tokenMinted(seat: SeatId, token: SessionToken) {
            minted += sha256(token.value)
            minting[seat.value]?.let { tokens.register(token.value, it) }
        }

        override fun tokenDead(seat: SeatId, token: SessionToken) = tokens.revoke(token.value)

        override fun observed(fact: ObservedFact) = this@Seats.observed(fact)

        override fun reported(seat: SeatId, report: kp.driver.SubscriptionReport) = this@Seats.reported(seat.value, report)

        override fun cost(fact: ObservedFact, ended: Boolean, first: Boolean) = this@Seats.cost(fact, ended, first)

        override fun heard(seat: SeatId, at: Instant) { lastHeard[seat.value] = at }
    }
    /** The vendor's last report of each window of each subscription, through any seat: the last stands for all (Amendment 44). */
    private val subscriptions = ConcurrentHashMap<Pair<String, String>, kp.facts.VendorReport>()
    private val driver: Driver = driver(listener, time)

    /**
     * A seat's GitHub identity (contracts.md §4.4, Amendment 35), when the seats have [github]: `token.mint` performed for a
     * seat, and the seat API's answer to its ask — with the Apps' keys in the office's secrets folder. A token handed to a
     * seat is hidden in its transcript by its prefix, as every installation token is: none is kept for it (S3.11).
     */
    val identity: GitHubIdentity? = github?.let { api ->
        GitHubIdentity(officeName, ::inForce, log, roots.secrets.resolve("apps"), api, say)
    }

    /** What hears how a turn ended. */
    private fun interface Ended {
        fun turn(end: Outcome<*>)
    }

    /** One seat's session as the daemon holds it. */
    private class Held(val binding: Binding, val session: String) {
        @Volatile var busy = false
        @Volatile var gone = false
        @Volatile var ending = false
        /**
         * S4.30 T4: set when Bora's `break` cancels the turn in flight — the `tell`s the seat held unread then — and taken when
         * that turn ends: null, no break waits for a turn's end.
         */
        val broken = java.util.concurrent.atomic.AtomicReference<Set<String>?>(null)
        /** S5.3 T6: whether this session has been sent a prompt — a scheduled seat's first is its oldest open job. */
        val prompted = java.util.concurrent.atomic.AtomicBoolean(false)
        /** S5.4 T11: whether this session, having spent its report, has been ended — once. */
        val spentEnded = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    /**
     * The office whose mailroom this reports to, and the seat API's address — `host:port` — that each session is given
     * for its messaging server and its hooks (contracts.md §10, §11).
     */
    fun attach(office: Office, listen: String) {
        this.office = office
        log.office = office
        this.listen = listen
        this.hookUrl = "http://$listen"
        // S5.3 T5 ("Where it breaks"): the retires a retired scheduled seat left unread are read, then the open jobs asked again —
        // here, before any fact is first read: an open job makes its seat owed, and the first judgement that moves a seat would
        // have POOL-23 start it with its retire still unread.
        readRetiredRetires(office)
        askAgain(office)
    }

    // ---- delivery (contracts.md §4.4, Amendment 22)

    override fun idle(seat: String): Boolean = held[seat]?.let { !it.busy && !it.gone && !it.ending } ?: false

    /** [seat] has a live session and a turn in flight (S3.5: a walk ends a seat in its turn). */
    fun busy(seat: String): Boolean = held[seat]?.let { it.busy && !it.gone && !it.ending } ?: false

    override fun wake(seat: String, message: Message): Boolean = prompt(seat, message) is OperationResult.Ok

    override fun live(): Set<String> = held.filterValues { !it.gone }.keys

    /** [seat] prompted with [message]: `ok` once the prompt is on its way; the seat is busy until its turn ends. */
    override fun prompt(seat: String, message: Message): OperationResult {
        // S4.30 T4 (Amendment 111): Bora's `break` is no prompt — the seat stays as the break left it. It is marked read here, so
        // that it never stands as the oldest mail an idle seat is woken with; its text stays on the log.
        if (boras(message, BREAK)) {
            runCatching { office?.read(seat, listOf(message.id.value)) }
            return OperationResult.Failed("Bora's break wakes no seat: $seat stays as the break left it, the break marked read")
        }
        // A retired seat reads nothing again: its tell is not kept (S4.30 T3).
        val retired = office?.state?.machine(SEAT, seat)?.state == RETIRED
        val gone = "seat $seat has no session" + when {
            !boras(message, TELL) -> ""
            retired -> ": it is retired, and cannot read Bora's tell"
            else -> ": Bora's tell is kept, and read when it is back"
        }
        val session = held[seat] ?: return OperationResult.Failed(gone)
        synchronized(session) {
            if (boras(message, TELL) && (session.gone || session.ending)) return OperationResult.Failed(gone)
            if (session.busy || session.gone || session.ending) return OperationResult.Failed(
                if (boras(message, TELL)) "seat $seat is in a turn: Bora's tell is kept, and read when the turn ends, before other mail" else "seat $seat is not idle: a turn is in flight")
            session.busy = true
        }
        return turn(seat, session, mail(message), cause = message.id.value)
    }

    /** Whether [message] is Bora's own of [kind] — one of his hands on a seat (Amendment 111). */
    private fun boras(message: Message, kind: String): Boolean = message.kind == kind && message.from.value == BORA

    /**
     * [seat] is idle after a turn: the oldest of Bora's `tell`s it has not read is its next prompt — before a robot's kept wake
     * and the mailroom's oldest mail (S4.30 T3, Amendment 111) — the seat busy at once, the tell marked read once it is sent.
     * Those it held unread when a `break` cancelled the turn that ends now are not handed by the break ([skipped]). False when
     * none waits, or the seat cannot take it now.
     */
    private fun keptTell(seat: String, session: Held, skipped: Set<String> = emptySet()): Boolean {
        val office = office ?: return false
        val tell = office.unread(seat).firstOrNull { boras(it, TELL) && it.id.value !in skipped } ?: return false
        if (!synchronized(session) { if (session.busy || session.gone || session.ending) false else true.also { session.busy = true } }) return false
        work.execute {
            val sent = turn(seat, session, mail(tell), cause = tell.id.value, onSent = { runCatching { office.read(seat, listOf(tell.id.value)) } })
            if (sent is OperationResult.Failed) say("seats: Bora's tell ${tell.id.value} to $seat was not sent: ${sent.reason}")
        }
        return true
    }

    /** Bora's `tell`s [seat] holds unread now: those a `break` leaves where they are ([keptTell]). */
    private fun unreadTells(seat: String): Set<String> = office?.unread(seat).orEmpty().filter { boras(it, TELL) }.map { it.id.value }.toSet()

    /**
     * One turn of [seat] on [text], `ok` once the prompt is sent. When the turn ends the seat is idle again: a compaction
     * asked for meanwhile is done first, then the mailroom is told. [then] hears how the turn ended; [onSent] is queued
     * for the mailroom when the prompt is sent — before anything its end queues.
     */
    private fun turn(seat: String, session: Held, text: String, then: Ended = Ended {}, onSent: (() -> Unit)? = null, cause: String? = null): OperationResult {
        val sent = CompletableFuture<String?>()
        val prompt = if (scheduledRole(seat) != null && !session.prompted.getAndSet(true)) firstPrompt(seat, text, cause) else text
        later {
            driver.prompt(SeatId(seat), prompt) {
                inTurn(seat, true)
                onSent?.let { task -> reporter.execute { task() } }
                sent.complete(null)
            }
        }.whenComplete { end, error ->
            val outcome: Outcome<*> = end ?: Outcome.Failed("the turn failed: ${error?.message ?: "?"}")
            // A prompt never sent began no turn (contracts.md §4.4, Amendment 30): its caller hears it failed, and the seat
            // is idle again without being said to be — it is not woken again for that message until another arrival.
            // S4.33 T6 (#200): idle again *before* its caller hears it — once the failed result is judged, another arrival finds
            // the seat idle and wakes it; heard first, an arrival in between found it busy and woke no one, and no turn's end
            // came after to wake it (CI 50677485973, AfterTheReviewsSpec). Only the driver's callback completes [sent] otherwise,
            // and it comes before the turn's end, so a prompt not sent by now never will be.
            if (!sent.isDone) {
                val reason = (outcome as? Outcome.Failed)?.reason ?: "the turn ended before the prompt was sent"
                reporter.execute {
                    try { ended(seat, session, turned = false) } finally { sent.complete(reason) }
                }
                return@whenComplete
            }
            val unsent = sent.complete((outcome as? Outcome.Failed)?.reason ?: "the turn ended before the prompt was sent")
            // Only a turn that ended with the agent's answer is unmarked (Amendment 70): one the daemon's stop cut, or whose
            // process ended in it, stays marked, and the seat's re-seat sends its prompt.
            if (!closing && outcome is Outcome.Ok<*>) inTurn(seat, false).also { jobs.remove(seat) }
            reporter.execute {
                if (!unsent) {
                    then.turn(outcome)
                    recorded(seat, session, outcome)
                    turns?.ended(seat, cause, (outcome as? Outcome.Ok<*>)?.let { used(seat) }, ((outcome as? Outcome.Ok<*>)?.value as? kp.driver.TurnEnd)?.usage)
                    // S5.3 T4: a turn that ended with the agent's answer closes the job of each tell it read; one cut, or whose
                    // process ended in it, leaves the job open — asked again in the seat's next session.
                    if (outcome is Outcome.Ok<*> && !closing) runCatching { office?.turnEnded(seat) }.onFailure { say("seats: $seat's turn's end was not told: ${it.message}") }
                }
                ended(seat, session, turned = !unsent)
            }
        }
        val failed = try {
            sent.get(SEND_WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            "the prompt was not sent in ${SEND_WAIT_SECONDS}s"
        }
        return if (failed == null) OperationResult.Ok() else OperationResult.Failed(failed)
    }

    /**
     * A turn ended — or, not [turned], a prompt was never sent: a compaction waiting for it, then the seat is idle again.
     * Only a turn's end tells the mailroom, which wakes the seat with its oldest unread message (contracts.md §4.4).
     */
    private fun ended(seat: String, session: Held, turned: Boolean = true) {
        val waiting = compacts.remove(seat)
        if (waiting != null && !session.gone && !closing) {
            work.execute { compact(seat, session) { result -> waiting.forEach { it(result) } } }
            return
        }
        waiting?.forEach { it(OperationResult.Failed("seat $seat has no session")) }
        // S4.30 T4: the turn a `break` cancelled has ended — the seat stays idle, and what it held unread then is not handed to it.
        val broken = session.broken.getAndSet(null)
        session.busy = false
        quietSince[seat] = clock.now()
        if (closing || session.gone || session.ending) return
        // Bora's `tell` kept for the seat is read first (S4.30 T3); then a robot's wake kept for it (Amendment 71); each turn's
        // end tells the mailroom in turn.
        if (turned && keptTell(seat, session, broken.orEmpty())) return
        if (broken != null) return
        if (keptWake(seat, session)) return
        if (turned) office?.idle(seat)
    }

    /**
     * The one record a turn's end leaves (contracts.md §4.4, Amendment 44): `seat.usage` of the window `turn` — the turn's
     * count by the pool's `usage.weights`, with its four parts, how it ended and its seat's subscription in the evidence. A
     * turn that ended without the agent's answer — a cancel, a kill, its process gone — is marked partial, with what was
     * observed of it: a cancelled turn's parts as the agent gave them, and of one with no answer nothing, so zero. The
     * watch's reports of a turn in flight are no turn's end. None is written once the daemon is stopping.
     */
    private fun recorded(seat: String, session: Held, outcome: Outcome<*>) {
        val office = office?.takeUnless { closing } ?: return
        val end = (outcome as? Outcome.Ok<*>)?.value as? kp.driver.TurnEnd
        val weights = weights()
        val count = weights?.count(end?.usage)
        val how = when {
            end == null -> "no answer, partial — ${(outcome as? Outcome.Failed)?.reason}"
            end.stopReason == CANCELLED -> "$CANCELLED, partial"
            else -> end.stopReason
        }
        val parts = if (end == null) "nothing of its parts was observed" else UsageWeights.parts(end.usage)
        val counted = weights?.let { "weighted $count by $it" } ?: "not counted: no weights are in force"
        val evidence = "$TURN_ENDED$how · $parts · $counted · subscription ${subscription(session.binding)}"
        office.recorded(FactRef(SeatFacts.USAGE, mapOf(SEAT to Datum.Text(seat), WINDOW to Datum.Text(UsageWindow.TURN.word))),
            count?.let { Datum.of(it) } ?: Datum.Null, session.binding.stage, evidence)
        office.reports?.turnEnded()
    }

    /** The weights in force (contracts.md §9, `usage.weights`): how a turn's tokens are counted when it ends. */
    private fun weights(): UsageWeights? = rules()?.pool?.budgets?.usage?.weights?.let { UsageWeights(it.input, it.output, it.cacheWrite, it.cacheRead) }

    /** A seat's subscription: the vendor of its line (Amendment 44) — the order line of the model and effort it was started with. */
    private fun subscription(binding: Binding): String =
        rules()?.pool?.roster?.order?.firstOrNull { it.model == binding.model && it.effort == binding.effort }?.vendor ?: "unknown"

    /** The `seat.usage` of [seat]'s last turn, as the driver observes it (contracts.md §4.4): null when it reported none. */
    private fun used(seat: String): Long? =
        ((driver.observe(SeatId(seat), SeatFacts.USAGE, UsageWindow.TURN) as? Outcome.Ok)?.value?.value as? JsonPrimitive)?.content?.toLongOrNull()

    /** A message as the prompt that wakes a seat with it (contracts.md §4.4: the prompt is that message). */
    private fun mail(message: Message): String = (if (message.from.value == BORA) HANDS[message.kind]?.let { "$it\n" }.orEmpty() else "") +
        "Mail ${message.id.value}: ${message.kind} from ${message.from.value}" + (message.stage?.let { " about ${it.value}" } ?: "") + ".\n" + message.json

    // ---- the operations (contracts.md §4.4)

    /**
     * The seat operations performed here; any other — a robot's own seat woken in a mode among them — by [other], which
     * also says what each works on and what one interrupted left (contracts.md §7, Amendment 36).
     */
    fun operations(other: Operations): Operations = object : Operations by other {
        // S4.27 (#151): every other member — the lane, what an interrupted one left, the result a start records for
        // `office.swap` (Amendment 104), and a new one with a default — is [other]'s, by delegation.
        override fun perform(request: OperationRequest, done: (OperationResult) -> Unit) = perform(request, done, other)
    }

    private fun perform(request: OperationRequest, judged: (OperationResult) -> Unit, other: Operations) {
        // S4.6 (Amendment 119): once a result has been judged — a `token.mint`'s moves a seat to `ready` — a scheduled seat ready
        // with a robot's wake kept is given it.
        val done: (OperationResult) -> Unit = { result -> judged(result); if (!closing) work.execute(::scheduledReady) }
        val seat = (request.with.fields[SEAT] as? Datum.Text)?.value
        when {
            // A robot's wake names a role, not a seat (contracts.md §2.2, Amendment 62): its role's standing seat is prompted.
            seat == null && request.operation == WAKE && ROLE in request.with.fields ->
                if (closing) done(OperationResult.Failed("the daemon is stopping")) else work.execute { robotWake(request, done) }
            seat == null || !performs(request.operation) -> other.perform(request, done)
            closing -> done(OperationResult.Failed("the daemon is stopping"))
            request.operation == TOKEN_MINT -> work.execute { done(mint(seat)) }
            else -> work.execute {
                // S4.27 (Amendment 106): what a re-seat does once its result is judged — its one prompt.
                var then: (() -> Unit)? = null
                val result = try {
                    when (request.operation) {
                        START -> opening(seat) { start(seat, request) }.also { if (it is OperationResult.Ok) idleAfter(seat) else failKept(seat, "the start of $seat failed") }
                        RESEAT -> kp.daemon.Journal.mark().let { from ->
                            // S4.27 T3: each re-seat's own journal line, with its seconds — at a start, the start's seats one by one.
                            opening(seat) { reseat(seat) { then = it } }.also { say("seats: $seat re-seated in ${kp.daemon.Journal.took(from)} s — ${if (it is OperationResult.Ok) "ok" else "failed"}") }
                        }
                        CANCEL -> if (brokenBy(request.cause)) breaking(seat) else cancel(seat)
                        KILL -> kill(seat)
                        RETIRE -> retire(seat)
                        else -> null.also { compact(seat, done) }
                    }
                } catch (error: Exception) {
                    OperationResult.Failed("${request.operation} of $seat failed: ${error.message ?: error.javaClass.simpleName}")
                }
                // The mailroom judges a result in [done] before it returns (contracts.md §7, Amendment 36): a re-seat's prompt
                // is sent only then, when the stage it may have moved — `paused` → `building` — is moved.
                result?.let(done)
                then?.let { prompt -> runCatching(prompt).onFailure { say("seats: the re-seat's prompt of $seat: ${it.message ?: it.javaClass.simpleName}") } }
            }
        }
    }

    /**
     * A robot's wake (contracts.md §2.2, Amendment 62): `seat.wake` with `{role, mode, rule}` performed for the office's
     * standing seat of that role — one prompt that names the rule, the mode, the rule's `when` and what triggered it, `ok`
     * once it is on its way. A role no standing seat of the office holds is `failed`, naming the role; so is a wake of a
     * seat with no session that is not about to get one — a retired seat, or one the log does not hold live ([WakeNow]).
     */
    private fun robotWake(request: OperationRequest, done: (OperationResult) -> Unit) {
        fun text(name: String) = (request.with.fields[name] as? Datum.Text)?.value
        val role = text(ROLE) ?: return done(OperationResult.Failed("seat.wake names no seat and no role"))
        val wake = Kept(request, role, text(RULE), text(MODE))
        val entry = rules()?.pool?.offices?.get(officeName)
        val standing = entry?.standing.orEmpty().firstOrNull { it.role == role }?.seat
            ?: entry?.scheduled?.seats.orEmpty().firstOrNull { it.role == role }?.seat?.let { return scheduledWake(it, wake, done) }
            ?: return done(OperationResult.Failed("no standing seat of office $officeName holds the role $role"))
        synchronized(kept) {
            val session = held[standing]?.takeUnless { it.gone || it.ending }
            val now = WakeNow.of(
                opening = standing in opening, session = session != null,
                claimed = { session != null && synchronized(session) { if (session.busy) false else true.also { session.busy = true } } },
                seating = { seating(standing) }, inUse = { inUse(standing) }, startReported = startReported,
            )
            when (now) {
                WakeNow.PROMPT -> Unit
                // Opening, in a turn, with its re-seat or provisioning in flight — or, at a start, in use with no session yet:
                // kept, one per seat and rule, and performed when the seat is next idle (Amendments 71, 89) — a second firing
                // meanwhile is answered with the first's result.
                WakeNow.KEEP -> {
                    val rules = kept.getOrPut(standing) { LinkedHashMap() }
                    rules[wake.rule]?.let { it.dones += done } ?: run { rules[wake.rule] = wake.also { it.dones += done } }
                    return
                }
                WakeNow.FAIL -> return done(OperationResult.Failed("$standing, the standing seat of the role $role, has no session"))
            }
        }
        done(prompted(standing, wake))
    }

    /** Whether the log holds [seat] live — started, and neither retired nor gone since (Amendment 89: a seat in use). */
    private fun inUse(seat: String): Boolean = office?.let { SeatLog(it.counted()).live.contains(seat) } ?: false

    /**
     * Whether this daemon's start has reported every seat the log holds live and the driver does not ([start]): until then a
     * standing seat in use has no session only because its re-seat has not been asked yet (Amendment 89).
     */
    @Volatile private var startReported = false

    /**
     * [act] — a start or a re-seat of [seat] — while a robot's wake of the seat waits for it (Amendment 71). Once it has ended,
     * a wake kept meanwhile is performed if the seat is idle: one kept after the seat's last look — a re-seat that sent no
     * prompt looks before it ends — would otherwise wait for the seat's next idle (#98 item 1).
     */
    private fun opening(seat: String, act: () -> OperationResult): OperationResult {
        opening += seat
        return try { act() } finally {
            opening -= seat
            held[seat]?.let { session -> work.execute { keptWake(seat, session) } }
        }
    }

    /**
     * [wake]'s one prompt to [standing], which is marked busy already: `ok` once it is on its way. For a scheduled seat (S4.6,
     * Amendment 119) the `ok` names the role, the rule and the mode — what tells the log which wake it ends, given late among
     * others of one cause ([ScheduledLog]; issue #30) — and the wake is the seat's job until its turn ends with the agent's
     * answer: a session that dies in it keeps it again ([died]).
     */
    private fun prompted(standing: String, wake: Kept): OperationResult {
        val session = held[standing] ?: return OperationResult.Failed("$standing has no session")
        val scheduled = scheduledRole(standing) != null
        if (scheduled) jobs[standing] = wake
        val sent = turn(standing, session, woken(wake.rule, wake.mode, wake.request.cause), cause = wake.request.cause)
        if (!scheduled || sent !is OperationResult.Ok) return sent.also { if (scheduled) jobs.remove(standing, wake) }
        return OperationResult.Ok(Datum.Fields(listOfNotNull(ROLE to wake.role, wake.rule?.let { RULE to it }, wake.mode?.let { MODE to it })
            .associate { (key, value) -> key to Datum.Text(value) }))
    }

    /**
     * A robot's wake waiting for its seat (Amendment 71): the request, its role, rule and mode, and every caller its rule asked
     * it of while it waited — each hears the one result. One the log held kept at a start has no caller ([refound]).
     */
    private class Kept(val request: OperationRequest, val role: String, val rule: String?, val mode: String?) {
        val dones = ArrayList<(OperationResult) -> Unit>()

        fun answer(result: OperationResult) = dones.forEach { it(result) }
    }

    // ---- the scheduled seats (contracts.md §2.2, §9 "For S4.6", Amendment 119)

    /** The role the office's pool names [seat] as a scheduled seat of; null for any other seat. */
    private fun scheduledRole(seat: String): String? = rules()?.pool?.offices?.get(officeName)?.scheduled?.seats.orEmpty().firstOrNull { it.seat == seat }?.role

    /**
     * A robot's wake of a role whose seat is scheduled (Amendment 119): prompted at once when the seat is live and idle, and
     * `ready` on the log; otherwise kept — one per seat and rule, a second firing meanwhile answered with the first's result —
     * and never failed: the seat not live, the office's reports are told, so that `pool.scheduled_owed` has it started
     * (POOL-23); live, it is given when the seat is next idle and `ready` ([keptWake]).
     */
    private fun scheduledWake(seat: String, wake: Kept, done: (OperationResult) -> Unit) {
        // Read before the lock of what is kept: the log's state takes the mailroom's, which a judgement holds while it asks what is kept.
        val ready = ready(seat)
        // S5.4 T11: a session that has spent its report is given no wake: the wake is kept, and the session ends ([spent]).
        val spent = held[seat]?.takeUnless { it.gone || it.ending }?.let { spent(seat, it) } == true
        val prompt = synchronized(kept) {
            val session = held[seat]?.takeUnless { it.gone || it.ending || spent }
            (seat !in opening && session != null && ready && synchronized(session) { if (session.busy) false else true.also { session.busy = true } }).also { now ->
                if (!now) kept.getOrPut(seat) { LinkedHashMap() }.let { rules -> rules[wake.rule]?.let { it.dones += done } ?: run { rules[wake.rule] = wake.also { it.dones += done } } }
            }
        }
        if (prompt) return done(prompted(seat, wake))
        if (held[seat]?.takeUnless { it.gone || it.ending } == null) office?.reports?.kept()
    }

    /** Whether the log holds [seat] `ready` (Amendment 119: a scheduled seat's kept wake is given at its first `ready`). */
    private fun ready(seat: String): Boolean = office?.state?.machine(SEAT, seat)?.state == READY

    /** The robots' wakes a scheduled seat's session was in when it died, by seat: kept again for its next session ([died]). */
    private val jobs = ConcurrentHashMap<String, Kept>()

    /** When each seat the daemon holds was last in no turn: its session opened, or its last turn ended (`seat.job_done`'s linger). */
    private val quietSince = ConcurrentHashMap<String, Instant>()

    /**
     * What the seats hold of [seat] now (Amendment 119): whether it is in a turn, since when it has been in none, and how many
     * robots' wakes they keep for it; null when they hold neither a session of it nor a wake for it.
     */
    fun now(seat: String): PoolFacts.Session? {
        val session = held[seat]?.takeUnless { it.gone || it.ending }
        // Not under the lock of what is kept: a judgement asks this holding the mailroom's lock, and a wake holds that one while it reads the log.
        val waiting = kept[seat]?.size ?: 0
        if (session == null && waiting == 0) return null
        return PoolFacts.Session(session?.busy == true, session?.let { quietSince[seat] }, waiting)
    }

    /** The office machine's zone, in which `clock.due` reads its day and time (Amendment 119): the daemon's own, or a spec's. */
    val zone: ZoneId get() = zoneOf

    /**
     * A scheduled seat's session died (Amendment 119): the robot's wake it was working on, if any, is kept again — its job is
     * tried once more in a fresh session, bound by the day's cap (POOL-23). Nothing else of the session is kept.
     */
    private fun died(seat: String) {
        val job = jobs.remove(seat) ?: return
        synchronized(kept) { kept.getOrPut(seat) { LinkedHashMap() }.putIfAbsent(job.rule, Kept(job.request, job.role, job.rule, job.mode)) }
    }

    /**
     * Every scheduled seat with a robot's wake kept that is held, idle and `ready` on the log is given its oldest (Amendment
     * 119): told after each operation's result has been judged — a `token.mint` moves a seat to `ready` — and at a turn's end.
     */
    private fun scheduledReady() {
        if (closing) return
        val waiting = synchronized(kept) { kept.keys.toList() }
        waiting.filter { scheduledRole(it) != null }.forEach { seat -> held[seat]?.let { keptWake(seat, it) } }
        // S5.3 T6: a fresh session with no wake kept and no turn yet is given its oldest open job — one asked again at a start,
        // whose wake was given to the session before; or a tell's, which that session read.
        rules()?.pool?.offices?.get(officeName)?.scheduled?.seats.orEmpty().forEach { (seat, _) -> held[seat]?.let { jobWake(seat, it) } }
    }

    /**
     * A scheduled seat's oldest open job (S5.3 T6; contracts.md §9 "For S5.3", Amendment 124): the job's id, when it was asked and
     * how often again, the time it promises and the path of the seat's notes; then the text that asked it — the robot's wake, as
     * [woken] writes it, or Bora's tell, as [mail] does — and, when what wakes the seat now is another, that after it. Null when
     * the seat has no job open.
     */
    private fun firstPrompt(seat: String, text: String, cause: String?): String {
        val office = office ?: return text
        val job = office.state.openJobs(seat).firstOrNull() ?: return text
        val notes = job.notes?.let { "${project.resolve(it)} (`$it` in the project checkout): read them first, and write there what your next session needs" }
            ?: "none named"
        val head = "Your job ${job.id}, asked ${job.since}, asked again ${job.askedAgain} times" +
            ". Promised by: ${job.deadline ?: "no time named"}. Your notes: $notes.\n"
        return head + if (job.cause == cause) text else (asking(office, job)?.let { "$it\n" }.orEmpty() + text)
    }

    /** The text that asked [job]: a message's prompt as [mail] writes it, or the robot's wake that asked it, as [woken] does. */
    private fun asking(office: Office, job: kp.engine.OpenJob): String? {
        val lines = office.counted()
        lines.filterIsInstance<Message>().firstOrNull { it.id.value == job.cause }?.let { return mail(it) }
        val role = job.seat?.let(::scheduledRole) ?: return null
        val wake = lines.filterIsInstance<kp.model.Op>().firstOrNull { op ->
            op.op == WAKE && op.phase == REQUESTED_PHASE && op.cause == job.cause && (op.with?.get(ROLE) as? JsonPrimitive)?.contentOrNull == role
        } ?: return null
        fun field(name: String) = (wake.with?.get(name) as? JsonPrimitive)?.contentOrNull
        return woken(field(RULE), field(MODE), job.cause)
    }

    /**
     * [seat], scheduled, `ready`, held idle and never prompted in this session, with a job open and no robot's wake kept for it:
     * it is given its oldest open job ([firstPrompt]). False when it is not so.
     */
    private fun jobWake(seat: String, session: Held): Boolean {
        val office = office ?: return false
        if (session.prompted.get() || !kept[seat].isNullOrEmpty() || !ready(seat) || spent(seat, session)) return false
        val job = office.state.openJobs(seat).firstOrNull() ?: return false
        val text = asking(office, job) ?: return false
        if (!synchronized(session) { if (session.busy || session.gone || session.ending || session.prompted.get()) false else true.also { session.busy = true } }) return false
        work.execute {
            val sent = turn(seat, session, text, cause = job.cause)
            if (sent is OperationResult.Failed) say("seats: the job ${job.id} of $seat was not sent: ${sent.reason}")
        }
        return true
    }

    /**
     * At a start (Amendment 119): each robot's wake of a scheduled seat's role the log holds kept — waiting when the daemon
     * before ended, recorded `failed`, `interrupted` by this start — kept again, with no caller: its request has its result.
     * Given at the seat's first `ready`, as any kept wake.
     */
    private fun refound(office: Office) {
        val lines = office.counted()
        rules()?.pool?.offices?.get(officeName)?.scheduled?.seats.orEmpty().forEach { (seat, role) ->
            ScheduledLog(lines, seat, role).kept.forEach { wake ->
                val request = OperationRequest(WAKE, wake.cause, Datum.Fields(listOfNotNull(ROLE to role, wake.rule?.let { RULE to it }, wake.mode?.let { MODE to it })
                    .associate { (key, value) -> key to Datum.Text(value) }))
                synchronized(kept) { kept.getOrPut(seat) { LinkedHashMap() }.putIfAbsent(wake.rule, Kept(request, role, wake.rule, wake.mode)) }
                say("seats: a wake of $role by ${wake.rule} (${wake.mode}), kept since ${wake.at}, waits for $seat again")
            }
        }
    }

    /**
     * `stage.quiet_for` as the daemon reads it now (Amendment 79): the last line any agent of a seat bound to the stage wrote —
     * the seats [held] binds to it; a standing seat, bound to no stage, is not one of a stage's seats.
     */
    private val quietness = StageQuiet({ office }, { clock.now() }) { stage ->
        held.entries.filter { it.value.binding.stage == stage }.mapNotNull { lastHeard[it.key] }.maxOrNull()
    }

    /** [stage]'s quiet now, with its evidence: what `stage.quiet_for` answers and the watch reports. */
    fun quiet(stage: String): Pair<Duration, String>? = quietness.of(stage)

    /** The robots' wakes kept, by standing seat and rule, oldest first (Amendment 71). */
    private val kept = ConcurrentHashMap<String, LinkedHashMap<String?, Kept>>()

    /** The seats whose start or re-seat this daemon is performing now: a robot's wake waits for it to end (Amendment 71). */
    private val opening: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether [seat]'s re-seat or start is in flight, as the log holds its operations: requested and not yet ended. */
    private fun seating(seat: String): Boolean = office?.state?.operations.orEmpty().any { operation ->
        operation.op in SEATING && (operation.with.fields[SEAT] as? Datum.Text)?.value == seat
    }

    /**
     * [seat] is idle: the oldest robot's wake kept for it is performed — the seat busy at once, its prompt sent. False when
     * none is kept, or the seat cannot take it now.
     */
    private fun keptWake(seat: String, session: Held): Boolean {
        // A scheduled seat's is given at its first `ready` (Amendment 119): after its start, its `token.mint` moves it there.
        if (kept[seat].isNullOrEmpty() || (scheduledRole(seat) != null && !ready(seat))) return false
        // S5.4 T11: never to a session that has spent its report — it stays kept, and the session ends.
        if (spent(seat, session)) return false
        val wake = synchronized(kept) {
            val rules = kept[seat]?.takeIf { it.isNotEmpty() } ?: return false
            if (!synchronized(session) { if (session.busy || session.gone || session.ending) false else true.also { session.busy = true } }) return false
            val first = rules.keys.first()
            rules.remove(first)!!.also { if (rules.isEmpty()) kept.remove(seat) }
        }
        work.execute { wake.answer(prompted(seat, wake)) }
        return true
    }

    /**
     * S5.4 T11 (D-483; contracts.md §4 "For S5.4", Amendment 129): whether [seat] is a scheduled seat whose [session] has spent its
     * report — of a kind its job `closes`, counted in the window `session`, the engine leaves it none (the Retro's one
     * `retro-report`): no wake of it can end in a report. Such a session is given no wake and
     * no job; it is ended once, as a session that dies — the log then holds the seat `gone`, its job done (`seat.job_done`),
     * POOL-24 retires it, and the wake still kept starts it fresh (POOL-23, SEAT-66). RET-1 and RET-3 shared one session, and
     * the Admin re-seated `retro-1` by hand.
     */
    private fun spent(seat: String, session: Held): Boolean {
        val office = office ?: return false
        val rules = rules() ?: return false
        val job = rules.pool.offices[officeName]?.scheduled?.seats.orEmpty().firstOrNull { it.seat == seat }?.job ?: return false
        // What is left of each kind the job closes is the engine's to count (`whoami`'s `left`): the seats read only whether none is.
        val spent = kp.engine.Engine(rules).allowed(office.state, seat, null, clock.now().toString())
            .any { it.kind in job.closes && it.window == kp.rules.Window.SESSION.key && it.left == 0L }
        if (spent && session.spentEnded.compareAndSet(false, true)) work.execute {
            say("seats: $seat has sent its report in this session: it is given nothing more, and its session ends — a fresh one takes what waits")
            kill(seat)
        }
        return spent
    }

    /** Every robot's wake kept for [seat] is `failed`, naming the seat (Amendment 71): it is retired, or its re-seat failed. */
    private fun failKept(seat: String, why: String) {
        // A scheduled seat's are never failed (Amendment 119): retired, or its start failed, it is started fresh while work waits.
        if (scheduledRole(seat) != null) return
        val wakes = synchronized(kept) { kept.remove(seat)?.values.orEmpty().toList() }
        wakes.forEach { it.answer(OperationResult.Failed(why)) }
    }

    /**
     * [seat] has a session and no turn after its start or a re-seat that sent nothing: a wake kept for it is performed. After
     * a re-seat ([reseated]), when none is, the mailroom is told the seat is idle: mail that is not a quiet copy and came while
     * its session loaded — when no seat could be woken with it — wakes it now, as it would a live seat (Amendment 70;
     * review-048 B1). A start's `ok` is the mailroom's own word for that.
     */
    private fun idleAfter(seat: String, reseated: Boolean = false) {
        val session = held[seat] ?: return
        work.execute { if (!keptWake(seat, session) && reseated && !closing) office?.idle(seat) }
    }

    /**
     * Whether [seat]'s process ended in a turn (Amendment 70): a mark under the seats' root, made when a prompt is sent and
     * taken away when its turn ends with the agent's answer — kept across the daemon's stop, which the log cannot tell.
     */
    private fun inTurn(seat: String): Boolean = Files.exists(marks.resolve(seat))

    private fun inTurn(seat: String, now: Boolean) {
        runCatching { if (now) Files.createDirectories(marks).also { Files.write(marks.resolve(seat), ByteArray(0)) } else Files.deleteIfExists(marks.resolve(seat)) }
            .onFailure { say("seats: the mark of $seat's turn could not be ${if (now) "made" else "taken away"}: ${it.message}") }
    }

    /**
     * A rehearsal crashes [seat] — through [end], or its fake agent's death: it stands for the agent's crash, which ends a seat
     * while it runs, in a turn, and its re-seat prompts it (Amendment 70). Kept apart from the turn's mark, which a turn
     * ending as the kill lands would take away.
     */
    internal fun crashing(seat: String) {
        crashed.add(seat)
    }

    /** Seats a rehearsal crashed ([crashing]) whose re-seat has not yet prompted them. */
    private val crashed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Where a seat's turn in flight is marked: under the seats' root, where no seat writes. */
    private val marks: Path get() = roots.seats.resolve(TURNS)

    /**
     * The prompt of a robot's wake (contracts.md §2.2, Amendment 62): the rule and the mode it wakes the seat in, the rule's
     * `when` as the robot's file writes it, and what triggered it — a fact the log reported, with its value and evidence;
     * a message, with its kind, sender and stage; else the cause as the request names it.
     */
    private fun woken(rule: String?, mode: String?, cause: String): String {
        val written = rules()?.robots?.values?.flatMap { it.rules }?.firstOrNull { it.id == rule }?.whenText
        return "Wake $rule: your mode $mode.\nWhen: ${written ?: "the robot's file says nothing"}.\nTriggered by: ${trigger(cause)}.\n"
    }

    /** What [cause] — a request's cause — is, as the log has it: a fact reported, a message, or the cause as written. */
    private fun trigger(cause: String): String {
        val office = office ?: return cause
        office.state.delivered[cause]?.let { message -> return "$cause, ${message.kind} from ${message.from}" + (message.stage?.let { " about $it" } ?: "") }
        val reported = office.counted().filterIsInstance<kp.model.Fact>().lastOrNull { record ->
            FactRef(record.fact, record.params.orEmpty().mapValues { (_, value) -> datum(value) ?: Datum.Null }).toString() == cause
        } ?: return cause
        return "$cause = ${reported.value}" + (reported.evidence?.let { " — $it" } ?: "")
    }

    /**
     * `seat.start` (contracts.md §4.4, §9, §10): the model and the effort for the role, the six places for the stage, the
     * home built from the persona, the session's token registered with the seat's binding before its process starts,
     * then the driver's start. Its `ok` names the seat and its session.
     */
    private fun start(seat: String, request: OperationRequest): OperationResult {
        val role = (request.with.fields[ROLE] as? Datum.Text)?.value ?: return OperationResult.Failed("seat.start of $seat names no role")
        val stage = office?.state?.delivered?.get(request.cause)?.stage
        val binding = when (val bound = bind(seat, role, stage, request.cause)) {
            is Bound.Ok -> bound.binding
            is Bound.Not -> return OperationResult.Failed(bound.why)
        }
        // A scheduled seat starts each job fresh (SE-21, Amendment 119): a new session, and a home built new — nothing of the last
        // job's is there to read. Its turn's mark goes with it.
        if (scheduledRole(seat) != null) try {
            roots.seats.resolve(seat).takeIf { Files.exists(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }?.let(::emptied)
            inTurn(seat, false)
        } catch (error: java.io.IOException) {
            return OperationResult.Failed("the home of $seat cannot be built new: ${error.message ?: error.javaClass.simpleName}")
        }
        return open(seat, binding, session = null)
    }

    /**
     * `seat.reseat` (contracts.md §4.4, Amendment 22): the session the log names loaded into a fresh process — or, when it
     * cannot be loaded, a new session started as a start starts one; then, for a seat whose process ended in a turn or that
     * holds unread mail that is not a quiet copy (Amendment 70), one prompt: pointers to the seat's list and to STATUS, and
     * every unread message, which that prompt marks read. Otherwise nothing is sent, and a robot's wake kept for the seat
     * is performed (Amendment 71). Its `ok` names the seat and its session.
     *
     * S4.27 (Amendment 106): the prompt is handed to [then], to be sent once the re-seat's result has been judged — until
     * then the stage may still be `paused`, and a message of the seat's turn would be refused and counted against it. The
     * seat is held busy from the moment its session is up, so nothing else prompts it between; the mail it replays is the
     * mail it held unread when its session came up.
     */
    private fun reseat(seat: String, then: (() -> Unit) -> Unit): OperationResult {
        val log = office?.let { SeatLog(it.counted()) }
        val known = log?.known?.get(seat)
        val before = held[seat]
        val binding = before?.binding ?: known?.role?.let { role -> (bind(seat, role, known.stage, null) as? Bound.Ok)?.binding }
            ?: seeds[seat]?.let { seed -> (bind(seat, seed.role, seed.stage, null) as? Bound.Ok)?.binding }
            ?: return OperationResult.Failed("the log names no start of seat $seat, nor its role")
        if (before != null && !before.gone) {
            before.ending = true
            blocking { driver.kill(SeatId(seat), KILL_GRACE) }
        }
        // Its one prompt only for a seat whose process ended in a turn, or that holds mail that is not a quiet copy (Amendment
        // 70): otherwise the session is loaded, nothing is sent, and its quiet copies wait as a live seat's do.
        val prompts = crashed.remove(seat) or inTurn(seat) or (office?.waking(seat) == true)
        // A seat it prompts is held busy from the moment its session is up (S4.16 T7): else, before its prompt is sent, a delivery
        // to it — a quiet copy of another seat's seat-gone — finds it idle and wakes it with its oldest unread mail, the mail the
        // replay holds: two prompts at one start (CI 47814243711).
        val opened = open(seat, binding, session = known?.session ?: before?.session, busy = prompts)
        if (opened !is OperationResult.Ok) return opened.also { failKept(seat, "the re-seat of $seat failed: ${(it as OperationResult.Failed).reason}") }
        office?.let { this.opened(seat, it) }
        if (!prompts) return opened.also { idleAfter(seat, reseated = true); office?.let { this.reseated(seat, it) } }
        val session = held.getValue(seat).also { it.busy = true }
        val unread = office?.unread(seat).orEmpty()
        then {
            // The replayed mail is marked read once the prompt is sent, before its turn's end can wake the seat with any of it.
            val read = CompletableFuture<Unit>()
            val replayed = turn(seat, session, replay(binding, unread), onSent = { runCatching { office?.read(seat, unread.map { it.id.value }) }; read.complete(Unit) })
            if (replayed is OperationResult.Failed) {
                // Not sent: the seat is idle again, its mail unread — the mailroom wakes it with that mail, as a live seat's.
                say("seats: the re-seat's prompt of $seat was not sent: ${replayed.reason}")
                idleAfter(seat, reseated = true)
            } else read.get(SEND_WAIT_SECONDS, TimeUnit.SECONDS)
        }
        return opened
    }

    /** The re-seat's one prompt: where the seat's list and STATUS are, and its unread mail. */
    private fun replay(binding: Binding, unread: List<Message>): String {
        val layout = layout(binding.stage)
        return buildString {
            append("You are ${binding.seat}, re-seated: your session was lost and is given back to you. ")
            append("Your list: ${layout.list?.let { "project:${project.relativize(it)}" } ?: "none found for ${binding.stage ?: "your work"}"}. ")
            append("STATUS: ${layout.status?.let { "project:${project.relativize(it)}" } ?: "none found"}. ")
            if (unread.isEmpty()) append("You have no unread mail.") else {
                // Bora's `tell`s first, in the order sent (S4.30 T3); then the rest, oldest first.
                val (tells, rest) = unread.partition { boras(it, TELL) }
                append(if (tells.isEmpty()) "Your unread mail, oldest first:" else "Your unread mail, Bora's word first, then oldest first:")
                (tells + rest).forEach { append("\n").append(mail(it)) }
            }
        }
    }

    /**
     * A session opened for [binding]: loaded from [session] when it can be, otherwise started. [busy]: held busy from the moment
     * it is held — a re-seat about to send its prompt (S4.16 T7) — so that no wake meets that prompt.
     */
    private fun open(seat: String, binding: Binding, session: String?, busy: Boolean = false): OperationResult {
        val layout = layout(binding.stage)
        val workingDirectory = layout.worktree
        if (!workingDirectory.isDirectory()) return OperationResult.Failed("the working directory $workingDirectory does not exist: creating it is worktree.create's")
        val rules = rules() ?: return OperationResult.Failed("no rules are in force")
        val defaults = when (val read = PermissionDefaults.of(rules.engagement.permissions)) {
            is Outcome.Ok -> read.value
            is Outcome.Failed -> return OperationResult.Failed(read.reason)
        }
        val profile = (profileOf ?: ::profile)(layout.effort) ?: return OperationResult.Failed("no profile in docs/profiles names the effort ${layout.effort}")
        // A seat with no stage works in the project checkout and writes there only its own files (Amendment 63): its working
        // directory is not in what it may write.
        val places = Places(workingDirectory, layout.scratch, project, ownFile(binding.role, layout), codeRepos(rules), listen, ownGlobs(binding.role) + notes(seat),
            writesItsWorkingDirectory = binding.stage != null)
        // S4.5 (Amendment 118): a coder of a stage whose list moves a pin is built without `pin-files`, read at each start and re-seat.
        val pinStage = pinStage(seat, binding)
        val home = when (val built = ConfigHomes(keporkak, roots.seats).build(SeatId(seat), binding.role, profile, places, defaults, pinStage)) {
            is Outcome.Ok -> built.value
            is Outcome.Failed -> return OperationResult.Failed("the home of $seat cannot be built: ${built.reason}")
        }
        val environment = SeatEnvironment.forRole(agent.environment(seat), home.path, binding.role, rules.pool, officeName, keporkak)
        val entry = rules.pool.offices[officeName]
        // S4.29 (Amendment 109): on an office that names a fence the seat's session starts inside it, through the fence's one
        // function, and never unfenced: `bwrap` not there or refusing fails the start, and the re-seat ladder takes it.
        val fence = fenceOf(entry)
        val (command, given) = if (fence == null) agent.command(seat, binding.role) to environment else {
            val handed = listOfNotNull(entry?.qaKubeconfig?.takeIf { binding.role == SeatEnvironment.QA_ROLE }?.let(::home))
            // The repository whose .git a stage's seat writes: the one its `worktree.create` record names (review-067 B1).
            val made = binding.stage?.let { stage -> office?.let { kp.daemon.worktreeOf(it.counted(), stage) } }
            val repository = made?.let { entry?.repos?.get(it.repository) }?.let(::home)
            try {
                // S4.31 (Amendment 113): with what configures its repository's git, each made when missing — bwrap binds only what is there.
                SeatFence.made(places, repository)
            } catch (error: java.io.IOException) {
                return OperationResult.Failed("$seat was not started: what its fence names cannot be made (${error.message})")
            }
            SeatFence.lacks(places, repository)?.let { say("seats: $seat starts behind the fence without its repository's .git: $it") }
            // KP S5.8 T3 (D-421, D-461): the company's settings folder and the project's settings.yaml, shown read-only.
            val settings = listOfNotNull(entry?.company?.let(::home), project.resolve("settings.yaml"))
            val behind = SeatFence.behind(places, home.path, keporkak, handed, repository, settings)
            val seated = Fence.forASeat(environment)
            when (val tried = fence.tried(fence.arguments(workingDirectory, behind), agent.command(seat, binding.role), workingDirectory, this.environment)) {
                is Fence.Tried.Refused -> return OperationResult.Failed("$seat was not started: ${tried.why} — never unfenced (contracts.md §7, Amendment 109)")
                is Fence.Tried.Holds -> tried.command to seated
            }
        }
        val spec = SessionSpec(SeatId(seat), command, workingDirectory, home.path, binding.model, binding.effort, home.servers, given, hookUrl,
            weights = UsageWeights.Source(::weights))
        minting[seat] = binding
        val started = try {
            val loaded = session?.let { blocking { driver.load(spec, it) } }
            if (loaded is Outcome.Ok) loaded else blocking { driver.start(spec) }
        } finally {
            minting.remove(seat)
        }
        return when (started) {
            is Outcome.Ok -> {
                held[seat] = Held(binding, started.value.sessionId).also { it.busy = busy }
                quietSince[seat] = clock.now()
                endedWithDaemon -= seat
                panes.open(seat, roots.seats.resolve("_transcripts/$seat.log"))
                OperationResult.Ok(Datum.Fields(mapOf(SEAT to Datum.Text(seat), SESSION to Datum.Text(started.value.sessionId))))
            }
            is Outcome.Failed -> OperationResult.Failed(started.reason)
        }
    }

    /**
     * `token.mint` (contracts.md §4.4, Amendment 35), the effect of a seat's start: a mint for the seat's role and stage, its
     * token thrown away.
     */
    private fun mint(seat: String): OperationResult {
        val binding = held[seat]?.binding ?: return OperationResult.Failed("seat $seat has no session")
        return try {
            identity!!.mint(binding)
        } catch (error: Exception) {
            OperationResult.Failed("token.mint of $seat failed: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** Whether [operation] is the seats' to perform: a seat operation, and `token.mint` when the seats have a GitHub identity. */
    fun performs(operation: String): Boolean = operation in PERFORMED || (operation == TOKEN_MINT && identity != null)

    /** `seat.cancel` (contracts.md §4.4): the turn in flight asked to end; with none, nothing to cancel, and the result says so. */
    private fun cancel(seat: String): OperationResult = when (val cancelled = blocking { driver.cancel(SeatId(seat)) }) {
        is Outcome.Ok -> OperationResult.Ok(Datum.Fields(mapOf(CANCEL_RESULT to Datum.Text(if (cancelled.value == Cancel.SENT) "sent" else "nothing in flight"))))
        is Outcome.Failed -> OperationResult.Failed(cancelled.reason)
    }

    /** Whether [cause] — a request's cause — is a `break` of Bora's (Amendment 111). */
    private fun brokenBy(cause: String): Boolean = office?.state?.delivered?.get(cause)?.let { it.kind == BREAK && it.from == BORA } == true

    /**
     * `seat.cancel` for Bora's `break` (S4.30 T4): as any cancel, and the turn it cancels ends with the seat idle — nothing it
     * held unread then is handed to it at that end ([Held.broken]). With nothing in flight, no turn's end is waited for.
     */
    private fun breaking(seat: String): OperationResult {
        val session = held[seat] ?: return cancel(seat)
        session.broken.set(unreadTells(seat))
        return cancel(seat).also { result ->
            if (result !is OperationResult.Ok || result.result.fields[CANCEL_RESULT] != Datum.Text(SENT)) session.broken.set(null)
        }
    }

    /** `seat.kill` (contracts.md §4.4): the agent's input closed, a grace, then its process tree by force; its end is reported as it happens. */
    private fun kill(seat: String): OperationResult = when (val killed = blocking { driver.kill(SeatId(seat), KILL_GRACE) }) {
        is Outcome.Ok -> OperationResult.Ok()
        is Outcome.Failed -> OperationResult.Failed(killed.reason)
    }

    /**
     * `seat.retire` (contracts.md §4.4): the session ended, the pane closed, the home kept; its end is reported like any other.
     * S5.1 T2 (§9 "For S5.1", Amendment 123; D-366, #203): a retire is read by being carried out — once the session has ended,
     * whatever the kill's outcome, and for a seat with no session alike, the seat's unread `retire`s are recorded read.
     */
    private fun retire(seat: String): OperationResult {
        val session = held[seat]
        session?.ending = true
        val ended = if (session != null && !session.gone) blocking { driver.kill(SeatId(seat), KILL_GRACE) } else Outcome.Ok(Unit)
        held.remove(seat)
        panes.close(seat)
        inTurn(seat, false)
        failKept(seat, "$seat is retired")
        readRetires(seat)
        return when (ended) {
            is Outcome.Ok -> OperationResult.Ok(Datum.Fields(mapOf(SEAT to Datum.Text(seat))))
            is Outcome.Failed -> OperationResult.Failed(ended.reason)
        }
    }

    /**
     * [seat]'s unread messages of the kind `retire` recorded read by it (S5.1 T2): the `read` record a re-seat's replay writes
     * ([Office.read]). S5.17 T10 (#203's second half): so are the other kinds `engagement.yaml`'s `read_with_a_retire` names — those
     * that end or stop a seat and ask no work of a retired one — so that a scheduled seat is not started again only to read them.
     */
    private fun readRetires(seat: String): List<String> {
        val office = office ?: return emptyList()
        val ending = rules()?.engagement?.readWithARetire?.toSet() ?: setOf(RETIRE_KIND)
        val retires = office.unread(seat).filter { it.kind in ending }.map { it.id.value }
        if (retires.isEmpty()) return retires
        return if (runCatching { office.read(seat, retires) }.onFailure { say("seats: $seat's retires were not recorded read: ${it.message}") }.isSuccess) retires else emptyList()
    }

    /**
     * At a start (S5.1 T3): each scheduled seat the log holds `retired` has its unread `retire`s recorded read, once — those a
     * daemon before S5.1 carried out and left unread, which the seat's next start would hand it (#203). Only a seat the log
     * holds retired, only the kind `retire`: a live seat's mail is never hidden. The journal says how many, per seat.
     */
    private fun readRetiredRetires(office: Office) {
        rules()?.pool?.offices?.get(officeName)?.scheduled?.seats.orEmpty().forEach { (seat, _) ->
            if (office.state?.machine(SEAT, seat)?.state != RETIRED) return@forEach
            readRetires(seat).takeIf { it.isNotEmpty() }?.let { read -> say("seats: $seat is retired; its unread retires recorded read: ${read.size} (${read.joinToString()})") }
        }
    }

    /**
     * At a start (S5.3 T5; contracts.md §9 "For S5.3", Amendment 124), as the seats are attached: every open job whose seat this
     * daemon holds no session of is asked again — once, in one judgement — after the retires a retired scheduled seat left
     * unread are read ("Where it breaks": the two together, in that order), and before any fact is first read. A scheduled seat's open job is then work that waits for it (`pool.scheduled_owed`):
     * POOL-23 starts it, within the day's cap, and its first prompt is the job. The journal names the jobs.
     */
    private fun askAgain(office: Office) {
        val live = held.filterValues { !it.gone && !it.ending }.keys
        runCatching { office.askAgain(live) }
            .onSuccess { asked -> if (asked.isNotEmpty()) say("seats: the open jobs asked again at the start: ${asked.size} (${asked.joinToString()})") }
            .onFailure { say("seats: the open jobs were not asked again: ${it.message}") }
    }

    /**
     * `seat.compact`, as the probe showed (S2.4 pre-flight): the adapter's `/compact`, sent as a prompt. A seat with a
     * turn in flight is compacted when that turn ends. `ok` when the compaction's turn ends `end_turn`.
     */
    private fun compact(seat: String, done: (OperationResult) -> Unit) {
        val session = held[seat] ?: return done(OperationResult.Failed("seat $seat has no session"))
        val now = synchronized(session) {
            if (session.busy) {
                compacts.getOrPut(seat) { java.util.Collections.synchronizedList(ArrayList()) } += done
                false
            } else true.also { session.busy = true }
        }
        if (now) compact(seat, session, done)
    }

    private fun compact(seat: String, session: Held, done: (OperationResult) -> Unit) {
        session.busy = true
        val sent = turn(seat, session, COMPACT, then = Ended { end ->
            done(when (end) {
                is Outcome.Ok<*> -> (end.value as? kp.driver.TurnEnd)?.stopReason.let { reason ->
                    if (reason == END_TURN) OperationResult.Ok() else OperationResult.Failed("the compaction's turn ended $reason")
                }
                is Outcome.Failed -> OperationResult.Failed(end.reason)
            })
        })
        if (sent is OperationResult.Failed) done(sent)
    }

    // ---- the binding (contracts.md §5, §9)

    private sealed interface Bound {
        data class Ok(val binding: Binding) : Bound
        data class Not(val why: String) : Bound
    }

    /** What [seat] is bound with: its role, the office, its stage, and the model and effort the roster gives the role there. */
    private fun bind(seat: String, role: String, stage: String?, cause: String?): Bound {
        val rules = rules() ?: return Bound.Not("no rules are in force")
        val levels = Levels(rules.pool.roster, inForce()?.texts ?: emptyMap())
        val seated = levels.line(role, asked(role, stage, cause)) { other -> lineOf(other, stage, levels) }
        return when (seated) {
            is Levels.Result.Seated -> Bound.Ok(Binding(seat, role, officeName, stage, seated.line.model, seated.line.effort))
            is Levels.Result.Unseated -> Bound.Not("$seat cannot be seated as $role: ${seated.why}")
        }
    }

    /** [role]'s line on [stage]: the binding of the seat that has it, live, else the line the roster gives it there. */
    private fun lineOf(role: String, stage: String?, levels: Levels): Line? {
        held.values.firstOrNull { it.binding.role == role && it.binding.stage == stage && !it.gone }?.binding?.let { bound ->
            return rules()?.pool?.roster?.order?.firstOrNull { it.model == bound.model && it.effort == bound.effort }
        }
        return (levels.line(role, asked(role, stage, null)) { null } as? Levels.Result.Seated)?.line
    }

    /**
     * The level a request names for [role] on [stage]: the message that caused the start, or one it answers, that names
     * it; else the last delivery about the stage that names the role and a level; else a rehearsal's seed of the role.
     */
    private fun asked(role: String, stage: String?, cause: String?): String? {
        val delivered = office?.state?.delivered ?: return null
        return Levels.asked(role, stage, cause, delivered) ?: seeds.values.firstOrNull { it.role == role && it.stage == stage }?.level
    }

    // ---- the places (contracts.md §9, §10)

    /** Where a stage's seat works: its worktree, its scratch, its list and STATUS, and its effort. */
    private class Layout(val worktree: Path, val scratch: Path, val list: Path?, val status: Path?, val effort: String?, val folder: Path? = null)

    /**
     * A stage's places: its worktree `<roots.worktrees>/<effort>-p<n>-s<n.m>` (lower case) and its scratch beside it under
     * the scratch root; its list `tasks-p<n>-s<n.m>-*.md` and `STATUS.md` in its effort's folder of the project. A seat
     * with no stage works in the project checkout, with a scratch of its own.
     */
    private fun layout(stage: String?): Layout {
        val match = stage?.let(STAGE_FORM::matchEntire) ?: return Layout(project, roots.scratch.resolve("seats"), null, null, efforts().keys.firstOrNull())
        val (effort, phase, number) = match.destructured
        val name = worktree(stage)!!
        // Normalized, as the border reads a path (Amendment 68): KP's folder `.` names `<project>/tasks-…`, never `<project>/./tasks-…`.
        val folder = efforts()[effort]?.let { project.resolve(it).normalize() }
        val list = folder?.takeIf { it.isDirectory() }?.listDirectoryEntries("tasks-p$phase-s$number-*.md")?.minByOrNull { it.name }
        val status = folder?.resolve("STATUS.md")?.takeIf { it.isRegularFile() }
        return Layout(roots.worktrees.resolve(name), roots.scratch.resolve(name), list, status, effort, folder)
    }

    /**
     * The project file [role] may write (contracts.md §2.2, Amendment 61) — which only a `…-beyond-own-…` word leaves
     * writable (kp-driver's ConfigHomes): the reviewer its record ([record]); the Pool Manager's seat none; the TeamLead, the
     * Principal and QA none but their globs ([ownGlobs]; QA's, Amendment 93: not a stage's list either); any other role its
     * stage's list, as master has it — the coder's.
     */
    private fun ownFile(role: String, layout: Layout): Path? = when (role) {
        REVIEWER -> record(layout)
        TEAMLEAD, PRINCIPAL, POOL, QA, RETRO, REAPER -> null
        else -> layout.list
    }

    /**
     * The record of the review of [layout]'s stage (contracts.md §2.2, Amendments 61 and 63): its effort's next
     * `review-<n>.md` when a reviewer of the stage is first opened, and the same record at every later open — a re-seat,
     * the daemon's restart, a re-review — once the reviewer has written it too (review-044, B2). The number is kept under
     * the seats' root, `_records/<the stage's worktree name>`, which no seat writes; none for a reviewer with no stage. One
     * record is taken at a time, so two reviewers opened together are given two.
     */
    private fun record(layout: Layout): Path? = synchronized(recording) {
        val folder = layout.folder?.takeIf { it.isDirectory() } ?: return null
        val kept = records.resolve(layout.worktree.name)
        val name = kept.takeIf { it.isRegularFile() }?.let { Files.readString(it).trim() }?.takeIf(REVIEW_RECORD::matches)
        if (name != null) return folder.resolve(name)
        return nextRecord(folder, layout.effort).also { record ->
            Files.createDirectories(kept.parent)
            Files.writeString(kept, record.name + "\n")
        }
    }

    /** Where the numbers of the stages' records are kept: under the seats' root, where no seat writes. */
    private val records: Path get() = roots.seats.resolve(RECORDS)

    /** Held while a record's number is taken: one at a time. */
    private val recording = Any()

    /**
     * The next record of a review in an effort's [folder]: `review-<n>.md`, one past the highest there and the highest kept
     * for a stage of [effort] (Amendment 63, Collite/keporkak#89: two stages in review at once), three digits at least.
     */
    private fun nextRecord(folder: Path, effort: String?): Path {
        fun number(name: String) = REVIEW_RECORD.matchEntire(name)?.groupValues?.get(1)?.toInt()
        val written = folder.listDirectoryEntries(REVIEW_GLOB).mapNotNull { number(it.name) }
        val kept = effort?.let { records.takeIf { it.isDirectory() }?.listDirectoryEntries("${it.lowercase()}-p*") }.orEmpty()
            .filter { it.isRegularFile() }.mapNotNull { number(Files.readString(it).trim()) }
        return folder.resolve("review-%03d.md".format(((written + kept).maxOrNull() ?: 0) + 1))
    }

    /**
     * S5.3 T9 (contracts.md §9 "For S5.3", Amendment 124; D-435): a scheduled seat's own notes — the one file its pool entry's
     * `job.notes` names, under `notes/` of the project checkout (the loader refuses any other path) — beside its role's report
     * files, as those are allowed ([ownGlobs]); none for any other seat. The office commits it with every changed path of the
     * project, by the `project.commit_push` the rules already ask for a delivered message.
     */
    private fun notes(seat: String): List<String> =
        rules()?.pool?.offices?.get(officeName)?.scheduled?.seats.orEmpty().firstOrNull { it.seat == seat }?.job?.notes
            ?.let { listOf(project.resolve(it).normalize().toString()) }.orEmpty()

    /**
     * What [role] may write in the project besides an own file, as globs, of each effort the office's project names ([ownGlobs]). KP S5.9
     * T7 (the triage of SC-8, m-dsk-038543): the Principal also writes the plan's rows, `plan.md`, of an effort with a phase handed over
     * ([plansHandedOver]) — of no other effort, P5's among them. Read when the seat's home is built: at its start and at a re-seat.
     */
    private fun ownGlobs(role: String): List<String> = ownGlobs(role, project, efforts().values) + if (role == PRINCIPAL) plansHandedOver() else emptyList()

    /**
     * KP S5.9 T7: the `plan.md` of each effort the office's project names that has a phase handed over — one whose last hand-over the
     * state holds — as absolute paths; none before the office's fold is read. Not an office's own file: a push that meets the Planner's
     * change of it names it, and settles nothing of it.
     */
    private fun plansHandedOver(): List<String> = office?.state?.let { plansHandedOver(it, project, efforts()) }.orEmpty()

    private fun efforts(): Map<String, String> = rules()?.pool?.offices?.get(officeName)?.project?.efforts.orEmpty() + moreEfforts

    private fun codeRepos(rules: RuleSet): List<Path> = rules.pool.offices[officeName]?.repos?.values.orEmpty().map(::home)

    /**
     * Whether [seat], bound as [binding], is a pin stage's coder (contracts.md §10, §7 "For S4.5", Amendment 118): of the role
     * coder, for a stage whose `list.moves_pin` is true — read from the list as the project has it, by the daemon's own reader
     * of the project's facts, never from a message. Every other role, a coder of another stage, and a list that cannot be
     * read keep the border; one that lifts it is said in the journal.
     */
    private fun pinStage(seat: String, binding: Binding): Boolean {
        val stage = binding.stage?.takeIf { binding.role == CODER } ?: return false
        val rules = inForce() ?: return false
        val read = runCatching { kp.daemon.ProjectWorld.of(rules, officeName, project) { }.observation(FactRef(MOVES_PIN, emptyMap()), stage)?.second }.getOrNull()
        val moves = (read as? kp.facts.Observation.Value)?.value == true
        if (moves) say("seats: $seat codes the pin stage $stage — its home is built without pin-files: ${read?.evidence}")
        return moves
    }

    /** The profile whose frontmatter names [effort] (contracts.md §10, Amendment 22): its file's name. */
    private fun profile(effort: String?): String? {
        if (effort == null) return null
        val folder = keporkak.resolve("docs/profiles").takeIf { it.isDirectory() } ?: return null
        return folder.listDirectoryEntries("*.md").sortedBy { it.name }.firstOrNull { file ->
            Files.readString(file).lineSequence().drop(1).takeWhile { it.trim() != "---" }.any { it.trim() == "effort: $effort" }
        }?.name?.removeSuffix(".md")
    }

    private fun inForce(): InForceRules? = office?.rules ?: startingRules()

    private fun rules(): RuleSet? = inForce()?.ruleSet

    // ---- the facts (contracts.md §4.4)

    /**
     * The seats' facts, and every other from [other]: what the driver observes of a seat (source O) — of a seat with no
     * session, gone and closed, and no time silent or with a tool call open; the binding of a seat that has one; and
     * `roster.model_allowed`, from the roster and the seat's binding.
     */
    fun facts(other: FactSource): FactSource = object : FactSource {
        override fun observe(fact: FactRef, stage: String?): Datum? = read(fact, stage).value

        // KP S6.7 T1: what [other] answered unknown keeps its cause; what the seats answer themselves has none.
        override fun read(fact: FactRef, stage: String?): kp.engine.FactAnswer {
            var cause: String? = null
            fun world(): Datum? = other.read(fact, stage).also { cause = it.cause }.value
            val seat = (fact.params[SEAT] as? Datum.Text)?.value
            val value = when {
                // What the world says — a walk's table in a rehearsal — else the daemon's own reading (Amendment 70).
                fact.name == StageQuiet.QUIET_FOR -> world()
                    ?: ((fact.params[STAGE_PARAM] as? Datum.Text)?.value ?: stage)?.let { quiet(it) }?.let { Datum.Text(StageQuiet.written(it.first)) }
                seat == null -> world()
                // Never unknown (Amendment 57): what the world says — a walk's table in a rehearsal — else the daemon's own start.
                fact.name == ENDED_WITH_DAEMON -> world() ?: Datum.Bool(seat in endedWithDaemon)
                fact.name in SeatFacts.names -> this@Seats.observe(seat, fact)
                fact.name == MODEL_ALLOWED -> allowed(seat, stage, other)
                fact.name in BOUND -> held[seat]?.takeIf { !it.gone }?.binding?.let { bound ->
                    Datum.Text(when (fact.name) { SEAT_ROLE -> bound.role; SEAT_MODEL -> bound.model; else -> bound.effort })
                } ?: world()
                else -> world()
            }
            return kp.engine.FactAnswer(value, cause.takeIf { value == null })
        }
    }

    private fun observe(seat: String, fact: FactRef): Datum? {
        val session = held[seat]?.takeIf { !it.gone }
        if (session == null) return when (fact.name) {
            SeatFacts.PROCESS_GONE, SeatFacts.PROTOCOL_CLOSED -> Datum.Bool(true)
            SeatFacts.SILENT_FOR, SeatFacts.TOOL_CALL_OPEN_FOR -> Datum.Text(ZERO)
            else -> null
        }
        val window = (fact.params[WINDOW] as? Datum.Text)?.value?.let { word -> UsageWindow.entries.firstOrNull { it.word == word } }
        return (driver.observe(SeatId(seat), fact.name, window) as? Outcome.Ok)?.value?.value?.let(::datum)
    }

    /**
     * `roster.model_allowed` (contracts.md §4.4): the seat's model is not reserved, or is reserved for its role — the role
     * and the model of the seat's binding while it is held; else as the world names them: in the service, from the log, and
     * for a seat a `session-report` being judged asks to start, from what the report names (Amendment 47, [PoolFacts]); in
     * a rehearsal, as its walk names them. Else its role from its name, bound on the stage asked.
     */
    private fun allowed(seat: String, stage: String?, other: FactSource): Datum? {
        val roster = rules()?.pool?.roster ?: return null
        val bound = held[seat]?.takeIf { !it.gone }?.binding
        val role = bound?.role ?: (other.observe(FactRef(SEAT_ROLE, mapOf(SEAT to Datum.Text(seat))), stage) as? Datum.Text)?.value ?: roleOf(seat)
        val model = bound?.model ?: (other.observe(FactRef(SEAT_MODEL, mapOf(SEAT to Datum.Text(seat))), stage) as? Datum.Text)?.value
            ?: ((bind(seat, role, stage, null) as? Bound.Ok)?.binding?.model) ?: return null
        return Datum.Bool(roster.reserved[model]?.contains(role) ?: true)
    }

    /** A seat's role from its name (contracts.md §1: `<role>[-<n or office>]`), or the role a rehearsal seeds it with. */
    private fun roleOf(seat: String): String = seeds[seat]?.role ?: seat.substringBefore('-')

    // ---- reporting (contracts.md §4.4, Amendment 22)

    /** What the driver observed without being asked — the process gone, the protocol closed: each reported when it happens. */
    private fun observed(fact: ObservedFact) {
        val seat = fact.subject.value
        val session = held[seat] ?: return
        if (fact.fact == SeatFacts.PROCESS_GONE) {
            session.gone = true
            session.busy = false
            if (!session.ending && scheduledRole(seat) != null) died(seat)
            reporter.execute { panes.close(seat) }
        }
        if (fact.fact in ENDS && !closing) report(seat, session, fact)
    }

    private fun report(seat: String, session: Held, fact: ObservedFact) = reporter.execute {
        if (!closing) office?.changed(FactRef(fact.fact, mapOf(SEAT to Datum.Text(seat))), datum(fact.value) ?: Datum.Null, session.binding.stage, fact.evidence)
    }

    /**
     * The watch (contracts.md §4.4, §9): for each seat with a turn in flight, its silence, its open tool call, the context
     * it has used and its usage, as the driver observes them now — reported; the robots' rules compare. Then the office's
     * stray paths, which are read every `watch.every` too ([kp.daemon.Reports], Amendment 45).
     */
    fun watch() {
        val office = office ?: return
        held.filter { (_, session) -> session.busy && !session.gone }.forEach { (seat, session) ->
            WATCHED.forEach { (name, window) ->
                val observed = driver.observe(SeatId(seat), name, window) as? Outcome.Ok ?: return@forEach
                val params = mapOf(SEAT to Datum.Text(seat)) + (window?.let { mapOf(WINDOW to Datum.Text(it.word)) } ?: emptyMap())
                datum(observed.value.value)?.let { office.changed(FactRef(name, params), it, session.binding.stage, observed.value.evidence) }
            }
        }
        office.reports?.watched()
    }

    /**
     * The seats' start, once the office is attached (contracts.md §4.4, Amendment 22): each seat the state holds live and
     * the driver does not is reported gone — the daemon's seats died with it, and come back by the rules' re-seat; with that
     * report, `seat.ended_with_daemon` is true for it, so the rules count no death for it (Amendment 57). Then
     * the watch, every [watchEvery] of the injected clock (§9; issue #42, item 2): it reports when the clock has passed
     * the next `watch.every` since the start, and not between; a clock that passes several at once is reported once.
     */
    fun start(watchEvery: Duration?) {
        val office = office ?: error("the seats are attached to no office")
        val log = SeatLog(office.counted())
        log.live.filterNot(held::containsKey).sorted().forEach { seat ->
            val stage = log.known[seat]?.stage ?: seeds[seat]?.stage
            endedWithDaemon += seat
            office.changed(FactRef(SeatFacts.PROCESS_GONE, mapOf(SEAT to Datum.Text(seat))), Datum.Bool(true), stage,
                "the daemon started; the seat's process did not outlive the one before it")
        }
        // A robot's wake kept for a seat in use with no session (Amendment 89) waited for this report: one whose seat it left
        // with no session, no start or re-seat being performed and none in flight on the log is failed — nothing would
        // perform it. One whose re-seat is in flight is performed when that re-seat ends, or failed when it fails.
        refound(office)
        val orphaned = synchronized(kept) {
            startReported = true
            kept.keys.filter { seat -> !held.containsKey(seat) && seat !in opening && !seating(seat) }
        }
        orphaned.forEach { seat -> failKept(seat, "$seat has no session, and the start asked no re-seat of it") }
        watchEvery?.let { every ->
            val began = clock.now()
            var next = began.plus(every)
            later.scheduleWithFixedDelay({
                runCatching {
                    val now = clock.now()
                    if (!closing && !now.isBefore(next)) {
                        watch()
                        next = began.plus(every.multipliedBy(Duration.between(began, now).dividedBy(every) + 1))
                    }
                }.onFailure { say("watch: ${it.message}") }
            }, LOOK_MILLIS, LOOK_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * The follow of the project's origin (contracts.md §7, Amendment 73): [act] every [every] of the injected clock, as the
     * watch is timed — once the clock has passed the next period since this began, and not between; a clock that passes
     * several at once follows once. A follow that throws is said in the journal and tried at the next period: it never
     * stops the watch.
     */
    fun follow(every: Duration, act: () -> Unit) {
        val began = clock.now()
        var next = began.plus(every)
        following.scheduleWithFixedDelay({
            runCatching {
                val now = clock.now()
                if (!closing && !now.isBefore(next)) {
                    next = began.plus(every.multipliedBy(Duration.between(began, now).dividedBy(every) + 1))
                    act()
                }
            }.onFailure { say("follow: ${it.message}") }
        }, LOOK_MILLIS, LOOK_MILLIS, TimeUnit.MILLISECONDS)
    }

    /**
     * A rehearsal's seat, started outside the rules — as an earlier part of the log would have left it: no `op` record,
     * and its binding is its [Seed]. Null when it started, else why not.
     */
    fun seed(seat: String): String? {
        val seed = seeds[seat] ?: return "seat $seat is not seeded"
        val bound = bind(seat, seed.role, seed.stage, null) as? Bound.Ok ?: return (bind(seat, seed.role, seed.stage, null) as Bound.Not).why
        return when (val opened = open(seat, bound.binding, session = null)) {
            is OperationResult.Ok -> null
            is OperationResult.Failed -> opened.reason
        }
    }

    /**
     * A rehearsal's crash of [seat] (S2.5): its process tree ended by force through the driver, with no grace and outside
     * any operation — its end is observed and reported as any other. False when it has no live process.
     */
    fun end(seat: String): Boolean {
        if (held[seat]?.takeIf { !it.gone } == null) return false
        crashing(seat)
        return blocking { driver.kill(SeatId(seat), Duration.ZERO) } is Outcome.Ok
    }

    /** What [seat]'s session is bound with — role, stage, model and effort — while it has one. */
    fun binding(seat: String): Binding? = held[seat]?.binding

    /** What the vendor last reported of each subscription's windows through any seat (contracts.md §4.4, Amendment 44). */
    fun reports(): List<kp.facts.VendorReport> = subscriptions.values.toList()

    /** The vendor said, through [seat]'s agent, how much of a window of the seat's subscription is used: it stands for every seat of it. */
    private fun reported(seat: String, report: kp.driver.SubscriptionReport) {
        val binding = held[seat]?.binding ?: return
        val subscription = subscription(binding)
        subscriptions[subscription to report.window] = kp.facts.VendorReport(subscription, report.window, report.fraction, report.resets, report.heard, seat)
        office?.takeUnless { closing }?.reports?.vendorReported()
    }

    /**
     * `seat.cost` as the driver told it (S4.12 T5): handed to the office's reports, which write it when it enters another whole
     * dollar and once at the session's end, about the seat's stage. A seat the daemon no longer holds is told of nothing.
     */
    private fun cost(fact: ObservedFact, ended: Boolean, first: Boolean) {
        val stage = held[fact.subject.value]?.binding?.stage
        val reports = office?.takeUnless { closing }?.reports ?: return
        reporter.execute { if (!closing) reports.cost(fact.subject.value, stage, fact.value, fact.evidence, ended, first) }
    }

    /**
     * [home] emptied and taken away, as a scheduled seat's last job left it (Amendment 119): a link in it is removed, never
     * followed.
     */
    private fun emptied(home: Path) {
        if (Files.isDirectory(home, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.list(home).use { it.toList() }.forEach(::emptied)
        Files.delete(home)
    }

    /** The session [seat] has now, or had last. */
    fun session(seat: String): String? = held[seat]?.session

    /** The SHA-256 of each session token minted here, never a token. */
    fun mintedDigests(): Set<String> = minted.toSet()

    /** The daemon stops: no more reports; the seats die with it — their panes closed — and the driver lets go of them. */
    override fun close() {
        closing = true
        later.shutdownNow()
        following.shutdownNow()
        held.keys.forEach(panes::close)
        driver.close()
        reporter.shutdown()
        reporter.awaitTermination(REPORTER_WAIT, TimeUnit.SECONDS)
        work.shutdownNow()
    }

    companion object {
        const val SEAT = "seat"
        private const val ROLE = "role"
        private const val SESSION = "session"
        private const val WINDOW = "window"
        private const val CANCEL_RESULT = "cancel"
        /** What `seat.cancel`'s result names when a turn was in flight (contracts.md §4.4). */
        private const val SENT = "sent"
        /** Bora, and his hands on a seat that the seats read (S4.30, Amendment 111). */
        private const val BORA = "bora"
        private const val TELL = "tell"
        private const val BREAK = "break"
        /** The kind `retire` (contracts.md §2.2): what a seat reads by its being carried out (S5.1 T2). */
        private const val RETIRE_KIND = "retire"
        private const val RESEAT_KIND = "reseat"
        private const val RETIRED = "retired"
        private const val READY = "ready"
        /**
         * What a seat reads first, before the mail's own lines, of each of Bora's hands that it reads (S4.30 T3, T5): a `tell` is
         * his word and outranks what the seat was doing; a `reseat` says once what happened; a `break`, read at a later wake, what
         * ended its turn.
         */
        private val HANDS = mapOf(
            TELL to "Bora's word to you (sudo kp tell): it outranks what you were doing — read it and act on it before anything else.",
            RESEAT_KIND to "Bora re-seated you (sudo kp reseat): your session was ended at his word and given back to you.",
            BREAK to "Bora broke your turn (sudo kp break): the turn you were in was cancelled at his word.",
        )
        private const val ZERO = "0s"
        private const val END_TURN = "end_turn"
        private const val CANCELLED = "cancelled"
        /** How a turn's end begins its record's evidence: what tells it from the watch's reports of a turn in flight. */
        const val TURN_ENDED = "turn ended: "
        /** The adapter's way to compact a session (S2.4's probe): its `compact` command, sent as a prompt. */
        const val COMPACT = "/compact"
        private const val START = "seat.start"
        private const val WAKE = "seat.wake"
        /** A request's phase on the log (contracts.md §2.2): what asked a job by a wake (S5.3 T6). */
        private const val REQUESTED_PHASE = "requested"
        private const val MODE = "mode"
        private const val RULE = "rule"
        private const val RESEAT = "seat.reseat"
        private const val CANCEL = "seat.cancel"
        private const val KILL = "seat.kill"
        private const val RETIRE = "seat.retire"
        private const val COMPACT_OP = "seat.compact"
        private val PERFORMED = setOf(START, RESEAT, CANCEL, KILL, RETIRE, COMPACT_OP)
        /** What brings a seat's session up: a robot's wake of it waits while one is in flight (Amendment 71). */
        private val SEATING = setOf(START, RESEAT)
        /** Under the seats' root: a mark for each seat with a turn in flight, by its name ([inTurn]). */
        private const val TURNS = "_turns"
        private const val STAGE_PARAM = "stage"
        private const val TOKEN_MINT = "token.mint"
        private const val MODEL_ALLOWED = "roster.model_allowed"
        /** A seat's process ended because the daemon's own did (contracts.md §4.4, Amendment 57): the daemon's start says so. */
        private const val ENDED_WITH_DAEMON = "seat.ended_with_daemon"
        /** A pin stage's coder (S4.5): the role, and the fact of its list that says the stage moves a pin. */
        private const val CODER = "coder"
        private const val MOVES_PIN = "list.moves_pin"
        /** The roles whose writes in the project Amendment 61 names, and what the TeamLead writes of each effort. */
        private const val REVIEWER = "reviewer"
        private const val TEAMLEAD = "teamlead"
        private const val PRINCIPAL = "principal"
        /** KP S5.9 T7: the phase machine, and an effort's plan. */
        private const val PHASE = "phase"
        private const val PLAN = "plan.md"
        private const val POOL = "pool"
        private const val QA = "qa"
        private const val RETRO = "retro"
        private const val REAPER = "reaper"
        /**
         * What a role keeps in each effort's folder besides an own file, by role (Amendments 61, 62, 93). S5.17 (D-480): the TeamLead
         * rolls STATUS itself, so its status logs, `STATUS-log-<yymmdd>.md`, are its files too.
         */
        private val OWN_GLOBS = mapOf(
            TEAMLEAD to listOf("STATUS.md", "STATUS-log-*.md", "tasks-overview.md", "tasks-p*-s*-*.md"),
            PRINCIPAL to listOf("tasks-p*-s*-*.md", "_closed/**"),
            QA to listOf("fixtures/**"),
            // S4.6 (Bora's ruling A, m-dsk-016128): a scheduled seat's report — the Retro's and the Reaper's — in each effort's folder.
            RETRO to listOf("retro-*.md"),
            REAPER to listOf("reaper-*.md"),
        )

        /**
         * What [role] may write in the [project] checkout besides an own file (contracts.md §2.2, Amendments 61, 62 and 93), as
         * absolute globs, of each effort's folder of [efforts] — each normalized, so that KP's folder `.` names
         * `<project>/fixtures/…`, never `<project>/./fixtures/…`: the TeamLead its `STATUS.md` and status logs, its `tasks-overview.md`
         * and its stages' lists; the Principal its stages' lists and its `_closed/` folder; QA its `fixtures` folder. None for another
         * role, and none on an office whose project names no effort.
         */
        /**
         * KP S5.9 T7: the `plan.md` of each effort of [efforts] (effort to folder) that has a phase handed over in [state] — one whose
         * last hand-over the state holds — as absolute paths of the [project] checkout.
         */
        internal fun plansHandedOver(state: kp.engine.State, project: Path, efforts: Map<String, String>): List<String> {
            val handedOver = state.machines[PHASE].orEmpty().keys.filter { kp.engine.handedOverOf(state, it) != null }.map { it.substringBefore('/') }.toSet()
            return efforts.filterKeys { it in handedOver }.values.map { project.resolve(it).normalize().resolve(PLAN).toString() }.distinct()
        }

        internal fun ownGlobs(role: String, project: Path, efforts: Collection<String>): List<String> = OWN_GLOBS[role].orEmpty().let { globs ->
            efforts.map { project.resolve(it).normalize() }.distinct().flatMap { folder -> globs.map { folder.resolve(it).toString() } }
        }
        private val REVIEW_RECORD = Regex("^review-([0-9]+)\\.md$")
        /** A review's record in an effort's folder (Amendment 63), as a glob. */
        private const val REVIEW_GLOB = "review-*.md"
        /** What the daemon writes in the project besides its log: the register (contracts.md §7, `register.rebuild`). */
        private const val REGISTER = "REGISTER.md"
        /**
         * The office's own files in each effort's folder (contracts.md §7, Amendment 73): each role's globs ([OWN_GLOBS]), the
         * reviewer's record and the register — what the project's push settles a conflict in for the office's lines.
         */
        private val OFFICE_GLOBS: List<String> = (OWN_GLOBS.values.flatten() + REVIEW_GLOB + REGISTER).distinct()

        /**
         * The office's own files of the project (contracts.md §7, Amendment 73) as globs relative to the project checkout, of
         * each effort folder of [efforts] — `.` the checkout itself: read from where the border reads a seat's own files.
         */
        fun officeFiles(efforts: Collection<String>): List<String> =
            efforts.map { Path.of(it).normalize() }.distinct().flatMap { folder -> OFFICE_GLOBS.map { folder.resolve(it).toString() } }
        /** Under the seats' root: each stage's record of its review, by the stage's worktree name ([record]). */
        private const val RECORDS = "_records"
        private const val SEAT_ROLE = "seat.role"
        private const val SEAT_MODEL = "seat.model"
        private const val SEAT_EFFORT = "seat.effort"
        private val BOUND = setOf(SEAT_ROLE, SEAT_MODEL, SEAT_EFFORT)
        /** What the watch reports of a seat with a turn in flight (contracts.md §4.4, Amendment 22). */
        private val WATCHED: List<Pair<String, UsageWindow?>> = listOf(
            SeatFacts.SILENT_FOR to null, SeatFacts.TOOL_CALL_OPEN_FOR to null, SeatFacts.CONTEXT_USED to null,
            SeatFacts.USAGE to UsageWindow.TURN, SeatFacts.USAGE to UsageWindow.SESSION,
        )
        private val STAGE_FORM = Regex("^([A-Z][A-Z0-9-]*)/P([0-9]+)/S([0-9]+\\.[0-9]+)$")
        /** How long the agent is given to end by itself when it is killed or retired, before its process tree is ended by force. */
        private val KILL_GRACE: Duration = Duration.ofSeconds(5)
        /** A seat's two ends the driver reports (contracts.md §4.4): each is reported as it happens. */
        private val ENDS = setOf(SeatFacts.PROCESS_GONE, SeatFacts.PROTOCOL_CLOSED)
        private const val SEND_WAIT_SECONDS = 60L
        /** How often the watch looks at the injected clock: when it reports is the clock's and `watch.every`'s. */
        private const val LOOK_MILLIS = 250L
        private const val REPORTER_WAIT = 10L

        /** A fact's value as the driver gives it, as the engine reads it: a boolean, a number, or text — a duration among them. */
        internal fun datum(value: JsonElement): Datum? {
            val primitive = value as? JsonPrimitive ?: return null
            return when {
                primitive.isString -> Datum.Text(primitive.content)
                primitive.booleanOrNull != null -> Datum.Bool(primitive.booleanOrNull!!)
                primitive.doubleOrNull != null -> Datum.of(primitive.content.toBigDecimal())
                else -> null
            }
        }

        /** A stage's worktree's name under the worktrees root: `<effort>-p<n>-s<n.m>`, lower case; null for no stage. */
        fun worktree(stage: String?): String? = stage?.let(STAGE_FORM::matchEntire)?.destructured?.let { (effort, phase, number) -> "${effort.lowercase()}-p$phase-s$number" }

        /** `~` as the office user's home. */
        internal fun home(path: String): Path = Path.of(path.replaceFirst(Regex("^~(?=/|$)"), System.getProperty("user.home")))

        /** The SHA-256 of [text], in hex. */
        fun sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** The four roots of an office (contracts.md §9), `~` expanded. */
data class Roots(val worktrees: Path, val scratch: Path, val seats: Path, val secrets: Path) {
    companion object {
        fun of(roots: Map<String, String>): Roots = Roots(
            Seats.home(roots.getValue("worktrees")), Seats.home(roots.getValue("scratch")), Seats.home(roots.getValue("seats")), Seats.home(roots.getValue("secrets")),
        )
    }
}

/** How a seat's agent is started: its command and the environment the caller builds for it (contracts.md §10: nothing inherited). */
interface Agent {
    fun command(seat: String, role: String): List<String>
    fun environment(seat: String): Map<String, String>
}
