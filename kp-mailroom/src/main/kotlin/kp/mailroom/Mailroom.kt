package kp.mailroom

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.engine.Datum
import kp.engine.Decision
import kp.engine.Engine
import kp.engine.FactRef
import kp.engine.Gate
import kp.engine.InFlight
import kp.engine.Facts
import kp.engine.Need
import kp.engine.Outcome
import kp.engine.Reaction
import kp.engine.Requested
import kp.engine.Spent
import kp.engine.CLOCK_ZONE
import kp.engine.RobotHold
import kp.engine.State
import kp.engine.Trigger
import kp.engine.fold
import kp.engine.settled
import kp.log.Channels
import kp.log.LogLine
import kp.log.LogReader
import kp.log.passedOver
import kp.log.LogWriter
import kp.model.Delivered
import kp.model.Envelope
import kp.model.Expired
import kp.model.Fact
import kp.model.Judged
import kp.model.Message
import kp.model.OfficeId
import kp.model.Op
import kp.model.Party
import kp.model.StageId
import kp.model.Voided
import kp.model.plain
import kp.model.utc
import kp.rules.Destination
import kp.rules.managerOf
import kp.rules.roleOf
import kp.rules.MessageClass
import kp.rules.PARTIES
import kp.rules.duration
import kotlin.time.toJavaDuration
import kp.rules.Problem
import kp.rules.RuleSet
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Who a message is submitted in the name of: the mailroom sets `from`, `by` and `signed` from it, never from the input. */
sealed interface Sender {
    /** A seat, as its session token names it (contracts.md §5). */
    data class Seat(val name: String) : Sender
    /** Bora's command line; [signed] when it came over a root peer (contracts.md §6) — handed in by the caller. */
    data class Bora(val signed: Boolean) : Sender
    /**
     * A rehearsal on the office playing the walk [walk] for [role], a role with no seat (contracts.md §12, Amendment 46):
     * the message is from that role, `by: script:<walk>`, and judged like any sender's.
     */
    data class Script(val role: String, val walk: String) : Sender
    /**
     * S5.7 T4 (D-425): the Admin speaking for [role] — after his signed `as`, which carries his reason: the message is from that role,
     * `by: bora-cli`, signed, and judged as the role's own. Only its sender's right is his; every other guard reads the role.
     */
    data class As(val role: String) : Sender
}

/** The status of a submitted message (contracts.md §5). */
enum class Status { DELIVERED, HELD, REFUSED }

/** What the sender is answered once the message's lines are on disk (contracts.md §5's result). */
data class Answer(
    val status: Status,
    val id: String,
    val transition: String? = null,
    val rule: String? = null,
    val requirement: String? = null,
    val failed: Datum? = null,
    val refusalsToday: Long? = null,
    /** S5.17 T9: a refusal for no slot — what holds the slots now, and what frees one; null for any other. */
    val slots: String? = null,
    /** S5.4 T4 (D-350): whom the refused sender asks — its manager, when `engagement.yaml:refusals` says `ask: reports_to`; else null. */
    val ask: String? = null,
    /**
     * KP S6.7 T1, T2 (Amendment 138): a refusal whose failed requirement read a fact that could not be read — which fact, and why:
     * the file, the line and the words; whose it is to mend where the file says it. Null for any other.
     */
    val unreadable: String? = null,
    /** KP S6.7 T5: a `ruling-request` refused for a line to type the office does not know — the line and why; null for any other. */
    val unknownLine: String? = null,
)

/** A reload's outcome: the new set is in force from the next message, or nothing changed and these are the problems. */
sealed interface Reload {
    data class Accepted(val hash: String) : Reload
    data class Rejected(val problems: List<Problem>) : Reload
}

/** What a seat's inbox returns (contracts.md §5): its messages, and whether more are left. */
data class Inbox(val messages: List<Message>, val more: Boolean)

/** The stop gate's answer to the stop hook (contracts.md §11): block, with the rule's prose as [reason], or let the turn end. */
data class Stop(val block: Boolean, val reason: String)

/**
 * A kind a seat may send (contracts.md §5, `whoami`'s `allowed`): to whom, the kinds that answer it, its deadline as the
 * rules write it, its window, and how many firings are left in it — null when nothing counts it.
 */
data class Allowed(val kind: String, val to: String, val replies: List<String>, val deadline: String?, val window: String, val left: Long?)

/** The mailroom would not start: the log or the rules are not fit to work from. */
class MailroomRefusal(message: String) : RuntimeException(message)

/** Who a message is from, as the mailroom writes it (contracts.md §2.1): `from`, `by` and `signed`. */
private class Author(val from: String, val by: String, val signed: Boolean)

private fun Sender.author(): Author = when (this) {
    is Sender.Seat -> Author(name, "seat:$name", false)
    is Sender.Bora -> Author(BORA, BORA_CLI, signed)
    is Sender.Script -> Author(role, "script:$walk", false)
    is Sender.As -> Author(role, BORA_CLI, true)
}

/**
 * The loop (architecture.md §3): one message from receipt to the log and on to its addressees. It collects the facts
 * the engine names, asks the engine, writes the lines and only then acts — delivers, performs, answers. It decides
 * nothing; its state is a cache of the log. One message, result, expiry or fact is carried at a time, and what it
 * produces is one judgement (contracts.md §3, Amendment 23): its lines, the messages the rules and the robots send in
 * answer among them, reach the disk together, closed by a `judged` line — and the mailroom turns to the world only then.
 */
class Mailroom private constructor(
    private val office: OfficeId,
    private val facts: FactSource,
    private val operations: Operations,
    private val deliveries: Deliveries,
    private val clock: Clock,
    private val writer: LogWriter,
    private val texts: RuleTexts,
    private var inForce: InForce,
    /**
     * The robots host (contracts.md §8, architecture.md §1): each active robot hears what its rules trigger on, and
     * what it sends goes through the loop like any seat's message, `by: robot:<rule>`; what it keeps is held. Off,
     * the mailroom only carries messages.
     */
    private val robots: Boolean,
    /**
     * The daemon's journal: where an arrival that has no sender — a result, an expiry, a fact — says that it could not be
     * judged (contracts.md §3, Amendment 29). No caller hears of it.
     */
    private val journal: (String) -> Unit,
    /** Told each time a result has been judged, on the thread that gave it: what the daemon signals its watchers with. */
    private val resulted: () -> Unit,
    /**
     * Told after a judgement that moved a seat or a stage is on disk, in its turn among what the judgements handed to the
     * world (S3.4 T5): when the daemon looks at `budget.slots_over` (contracts.md §4.4, Amendment 45) — heard from the
     * judgement's own moves, with no second reading of the log.
     */
    private val moved: () -> Unit = {},
    /**
     * Told once, on the thread that judged it, when a judgement's lines could not all be written and the writer is spent
     * (S4.18 T4; contracts.md §3, Amendment 87): the `seq` of its first line and what failed. Whether the daemon ends is its
     * own to say — a stop's interrupt ends it already.
     */
    private val spent: (from: Long, error: Throwable) -> Unit = { _, _ -> },
    /**
     * Told after a judgement that closed a job is on disk (KP S5.3 T7; contracts.md §9 "For S5.3", Amendment 124): when the
     * daemon reads `seat.job_done` again.
     */
    private val jobClosed: () -> Unit = {},
    /** KP S5.5 T8: the company's time zone — the office machine's — what the fact `clock.zone` answers: the day a budget and a cap turn at. */
    private val machineZone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    /**
     * KP S5.8 T7 (D-422): told once a settings write's `ok` is on disk — the commit is the switch — to read the rules again at it: the
     * daemon's hot reload. Null: the mailroom reloads itself.
     */
    private val settingsWritten: (() -> Unit)? = null,
) : AutoCloseable {
    /** Where the texts in force were read, when they say it (KP S5.2 T7): what the `rules` record names. */
    private var readAt: ReadAt? = null

    /** The rule set every judgement reads: one per message, replaced only between two (architecture.md §3). */
    private val rules: RuleSet get() = inForce.ruleSet

    /**
     * KP S5.8 T12 (D-429): the company's time zone — its settings' `zone`, else the office machine's: what the fact `clock.zone`
     * answers, and the day a cap's window of a day, a budget's day and the fact `clock.today` turn at.
     */
    private val zone: java.time.ZoneId get() = rules.settings.company?.zone?.let { runCatching { java.time.ZoneId.of(it) }.getOrNull() } ?: machineZone
    private var folded = State()
    /** Every message on the log the state was folded from, by id: what a reply, an inbox and a record's file read. */
    private val messages = HashMap<String, Message>()
    /** Per seat, the messages delivered to it, in the order they were: what an inbox of read and unread mail returns. */
    private val addressed = HashMap<String, MutableList<String>>()
    /** The judgement being written (contracts.md §3): its lines reach the disk together, closed by a `judged` line. */
    private var judgement: LogWriter.Judgement? = null
    private var judging = false
    /**
     * S5.6 T7: what opened the judgement being written and who acted in it — the cause a `released` names (`by`) and who solved it
     * (`solved`): a message's id and sender; an operation's cause, a fact, an expiry, and `office`; Bora's signed command, `bora`.
     */
    private var solving: Pair<String, String>? = null
    /** Whether [spent] has been told: once, the writer taking no line after. */
    private var toldSpent = false
    /** Whether the judgement being written moved a seat or a stage: [moved] is told once it is on disk. */
    private var movedSeatOrStage = false
    /** Whether the judgement being written closed a job: [jobClosed] is told once it is on disk. */
    private var closedAJob = false
    /** What the judgement being written still carries: the messages the rules and the robots send in answer, the held messages let go. */
    private val carrying = ArrayDeque<() -> Unit>()
    /** What waits for a judgement's `judged` line to be on disk: the operations it requested, performed, and the seats it wakes. */
    private val world = ArrayDeque<() -> Unit>()
    /** What the judgement being written added to [messages] and [addressed]: what a judgement that cannot be finished takes back. */
    private val added = ArrayList<Pair<String?, String>>()
    /** Results that arrived, each to be judged in a judgement of its own: what it is, and its judgement. */
    private val arrivals = ArrayDeque<Pair<String, () -> Unit>>()
    private var draining = false
    @Volatile private var closed = false
    /** Where operations are performed: outside the lock, one after another per checkout and per seat (contracts.md §7, Amendment 36). */
    private val lanes = Lanes()

    /** The fold of the log as the mailroom works from it. */
    val state: State @Synchronized get() = folded

    /**
     * The message whose arrival is being judged, while the world is asked its facts — before its line is written, so the
     * fold does not hold it yet; null between judgements. What a fact of a seat a `session-report` asks to start reads:
     * what the report names (contracts.md §4.4, Amendment 47).
     */
    @Volatile var arriving: Message? = null
        private set

    /**
     * The mailroom's one way in (contracts.md §3, §5): carries one message submitted in [sender]'s name — a seat's tool,
     * Bora's command line, a rehearsal — where [input] holds what a sender supplies (§2.1). Input that is no message at
     * all — no kind, a kind, stage, subject, body, pointers, `args` or `re` outside its form — is answered
     * [Offer.Malformed], naming the field, and nothing is written: nothing is thrown at a sender. A message from Bora's
     * command line is a command of his: what it does to his presence comes first.
     */
    @Synchronized
    fun submit(sender: Sender, input: JsonObject): Offer {
        malformed(input)?.let { return it }
        if (sender is Sender.Bora) command(sender.signed)
        if (sender is Sender.As) command(true)
        return Offer.Answered(judged { arrive(sender.author(), input) }.also { drain() })
    }

    /**
     * Bora ran a command (contracts.md §6) — [signed] when it came over a root peer. Only a signed command counts as
     * acting: it is the fact `bora.acted`, which moves presence through its `on: fact` transitions (§4.1). An unsigned
     * command leaves presence where it was.
     */
    @Synchronized
    fun command(signed: Boolean) {
        if (signed) judged { fact(FactRef(BORA_ACTED), Datum.Bool(true), null, SIGNED_COMMAND) }
        drain()
    }

    /**
     * The world reports that [fact] changed (contracts.md §4.1 `on: fact`, §8): [value] is its value now, [stage] the
     * stage it concerns, when one, and [evidence] what shows it. What it triggers — a transition, a robot's rule — is
     * judged; when it triggers anything, a `fact` record says so first (§2.2). `bora.acted` is no fact the world
     * reports: only a signed command is one ([command]).
     */
    @Synchronized
    fun changed(fact: FactRef, value: Datum, stage: String? = null, evidence: String? = null) {
        require(fact.name != BORA_ACTED) { "$BORA_ACTED is a signed command: command(signed = true)" }
        unanswered("the fact ${fact.name} ${fact.params.values.joinToString(" ") { (it as? Datum.Text)?.value ?: it.json() }}".trimEnd()) { judged { fact(fact, value, stage, evidence) } }
        drain()
    }

    /**
     * The world reports [fact] and the log keeps it though it triggers nothing — a turn's end, `seat.usage` of the window
     * `turn` (contracts.md §4.4, Amendment 44): its `fact` record is written, then judged as any reported fact is.
     */
    @Synchronized
    fun recorded(fact: FactRef, value: Datum, stage: String? = null, evidence: String? = null) {
        unanswered("the fact ${fact.name} ${fact.params.values.joinToString(" ") { (it as? Datum.Text)?.value ?: it.json() }}".trimEnd()) {
            judged {
                fact(fact, value, stage, evidence, always = true)
                booked(fact, value, stage)
            }
        }
        drain()
    }

    /**
     * KP S5.5 T9 (D-417; architecture.md §10.3): a turn's end — the fact `seat.usage` of the window `turn` — is booked to the budget the
     * kind that woke the seat names, by `turns`: one unit, the turn, and its tokens as the fact counts them; none counted, the turn only.
     * The kind is the last wake this daemon requested for the seat — a restart forgets it, and the turn goes to the default. Tokens
     * refuse nothing.
     */
    private fun booked(fact: FactRef, value: Datum, stage: String?) {
        if (fact.name != SEAT_USAGE || (fact.params[WINDOW] as? Datum.Text)?.value != TURN) return
        val seat = (fact.params[SEAT] as? Datum.Text)?.value ?: return
        val role = rules.engagement.roleOf(seat)
        val kind = wokeBy[seat] ?: role?.let { wokeBy[ROLE_OF + it] }
        val engine = Engine(rules)
        val (budget, subject) = engine.booked(kind?.takeUnless { it == ROBOTS_WAKE }, seat, stage) ?: return
        val tokens = (value as? Datum.Number)?.value?.toLong()
        // KP S5.9 T5: a turn booked to a stage is booked to the stage's phase too, where the phase was handed over (the engine's to say).
        val turnOf = stage?.takeIf { engine.subject(budget, stage, seat) == stage }
        budgets(engine.spent(folded, listOf(kp.engine.BudgetAsk(budget, subject, 1L, kind ?: ROBOTS_WAKE, tokens = tokens)), now(), zone.id, turnOf), fact.toString(), now())
    }

    /** KP S5.5 T9: what woke each seat last — the kind of the message whose wake this daemon requested; a robot's wake, by role. */
    private val wokeBy = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * A seat's inbox (contracts.md §5): its unread messages — or, with [unread] false, every message delivered to it —
     * oldest first, at most [limit]. Returning a message marks it read for the seat: a `read` record names those it had
     * not read.
     */
    @Synchronized
    fun inbox(seat: String, unread: Boolean = true, limit: Int? = null): Inbox {
        val ids = if (unread) folded.unread(seat) else addressed[seat].orEmpty()
        val shown = limit?.let(ids::take) ?: ids
        val seen = shown.filter { it in folded.unread(seat) }
        // Turns to the world after its judgement, as every way in does: what a release in it asked for is done now (issue #39).
        if (seen.isNotEmpty()) judged { write(line(now(), EVENT to text("read"), SEAT to text(seat), IDS to texts(seen))) }.also { drain() }
        return Inbox(shown.map(messages::getValue), more = ids.size > shown.size)
    }

    /**
     * [seat]'s unread messages, oldest first, without marking them read (contracts.md §2.2): what a re-seat replays.
     */
    @Synchronized
    fun unread(seat: String): List<Message> = folded.unread(seat).map(messages::getValue)

    /**
     * Whether [seat] holds unread mail that is not a quiet copy (contracts.md §2.2, §4.4, Amendments 61 and 70): mail that
     * would wake it. A quiet copy waits, unread, for a wake that something else causes — a re-seat's among them.
     */
    @Synchronized
    fun waking(seat: String): Boolean {
        val engine = Engine(rules)
        return folded.unread(seat).any { id -> messages[id]?.let { !engine.quietCopy(it.kind, it.to.value, seat) } ?: true }
    }

    /**
     * [seat] has seen [ids] — a re-seat's prompt replayed them (contracts.md §4.4, Amendment 22): a `read` record names
     * those still unread, a judgement of its own.
     */
    @Synchronized
    fun read(seat: String, ids: List<String>) {
        val seen = ids.filter { it in folded.unread(seat) }
        if (seen.isNotEmpty()) judged { write(line(now(), EVENT to text("read"), SEAT to text(seat), IDS to texts(seen))) }
        drain()
    }

    /**
     * [seat]'s turn ended, or it has just come up (contracts.md §4.4, Amendment 22): when it is idle and has unread mail,
     * it is woken with the oldest.
     */
    @Synchronized
    fun idle(seat: String) {
        judged { wakeOldest(seat) }
        drain()
    }

    /**
     * [seat]'s turn ended with its agent's answer (S5.3 T4; §9 "For S5.3", Amendment 124): each job a `tell` of Bora's asked it
     * whose tell it has read — the turn's prompt, or its inbox — is closed, the tell its cause; a judgement of its own. A tell's
     * job names no report: the turn that read it is its end.
     */
    @Synchronized
    fun turnEnded(seat: String) {
        val read = folded.openJobs(seat).filter { job -> told(job) && job.cause !in folded.unread(seat) }
        if (read.isNotEmpty()) judged { read.forEach { job -> close(job, job.cause, now()) } }
        drain()
    }

    /**
     * A start asks again (S5.3 T5; §9 "For S5.3", Amendment 124): every open job whose seat is not in [live] — the seats this
     * start holds a session of — is `asked_again`, once, with the time it promises counted from now; one judgement. The ids
     * asked again, oldest first.
     */
    @Synchronized
    fun askAgain(live: Set<String>): List<String> {
        val again = folded.jobs.values.filter { it.seat != null && it.seat !in live }
        if (again.isNotEmpty()) judged {
            val now = now()
            again.forEach { job -> writeJob(job.id, ASKED_AGAIN, job.seat, START_CAUSE, promisedFrom(now, promise(job)), job.notes, now) }
        }
        drain()
        return again.map { it.id }
    }

    /**
     * The messages of the thread [id] (contracts.md §5), in the order they were delivered — shown only to a seat that
     * sent, received or was copied on one of them; null otherwise, as for a thread that is not on the log. Nothing is
     * marked read: only the inbox does that.
     */
    @Synchronized
    fun thread(seat: String, id: String): List<Message>? {
        val delivered = folded.delivered.values.filter { it.thread == id }
        val received = addressed[seat].orEmpty().toSet()
        return delivered.takeIf { all -> all.any { it.from == seat || it.id in received } }?.map { messages.getValue(it.id) }
    }

    /**
     * Each kind [seat] may send about [stage] (contracts.md §5, `whoami`): to whom, what answers it, its deadline, its
     * window and how many firings are left in it now — asked of the engine, which reads the rules and the state.
     */
    @Synchronized
    fun allowed(seat: String, stage: String?): List<Allowed> = Engine(rules).allowed(folded, seat, stage, now(), zone.id).map {
        Allowed(it.kind, it.to, it.replies, it.deadline, it.window, it.left)
    }

    /**
     * The threads with an open wait (contracts.md §2.2) that waits for [seat] — a message delivered to it — or that it
     * waits on — a message it sent; each once, in the order the waits opened. A stage that has ended has none (Amendment 57).
     */
    @Synchronized
    fun open(seat: String): List<String> {
        val received = addressed[seat].orEmpty().toSet()
        return Engine(rules).waits(folded).filter { (id, wait) -> wait.from == seat || id in received }.keys.mapNotNull { messages[it]?.thread?.value }.distinct()
    }

    /**
     * The stop gate (contracts.md §4.3, §11): [seat]'s turn is about to end after [blocks] consecutive blocks. The engine
     * says end, or block with the gate's rule. At the cap the turn ends and one `fact` record, `turn.blocked`, says
     * so — written whatever else the fact triggers (§2.2), and heard like any fact that changed.
     */
    @Synchronized
    fun stopGate(seat: String, blocks: Int): Stop {
        val engine = Engine(rules)
        val gate = engine.turnEnds(folded, seat, blocks, table(engine.turnNeeds(folded, seat), null, now()))
        if (gate is Gate.End && gate.capped) {
            judged { fact(FactRef(TURN_BLOCKED, mapOf(SEAT to Datum.Text(seat))), Datum.of(blocks), null, AT_THE_CAP, always = true) }
            drain()
        }
        return if (gate is Gate.Block) Stop(block = true, reason = gate.reason) else Stop(block = false, reason = "")
    }

    /**
     * Fires every deadline the clock has passed, earliest first (architecture.md §3: deadlines are timers on the clock).
     * The timers are the state's open waits — what the log says, so they are rebuilt by any start. Each wait is looked
     * at again before it fires: what an earlier expiry carried may have ended it or moved it. A wait about a stage that has
     * ended is no timer: when its deadline passes nothing is written and nothing is sent (contracts.md §2.2, Amendment 57).
     */
    @Synchronized
    fun tick() {
        val now = clock.now()
        val due = Engine(rules).waits(folded).filterValues { wait -> wait.deadline?.let { !instant(it).isAfter(now) } == true }
            .entries.sortedWith(compareBy({ instant(it.value.deadline!!) }, { it.key })).map { it.key }
        due.forEach { id ->
            val wait = Engine(rules).waits(folded)[id]?.deadline ?: return@forEach
            if (instant(wait).isAfter(now)) return@forEach
            unanswered("the expiry of $id") { judged { expire(id) } }
            drain()
        }
        // A job's promised time (S5.3 T8): one `expired` naming the job, a class-C ticket to Bora; the job stays open.
        folded.jobs.values.filter { job -> job.deadline?.let { !instant(it).isAfter(now) } == true }.sortedWith(compareBy({ instant(it.deadline!!) }, { it.id })).map { it.id }.forEach { id ->
            if (folded.jobs[id]?.deadline?.let { !instant(it).isAfter(now) } != true) return@forEach
            unanswered("the expiry of the job $id") { judged { expireJob(id) } }
            drain()
        }
    }

    /** The earliest deadline of an open wait — when [tick] has something to fire — for the process to set its timer. */
    @Synchronized
    fun nextDeadline(): Instant? = (Engine(rules).waits(folded).values.mapNotNull { it.deadline } + folded.jobs.values.mapNotNull { it.deadline }).minOfOrNull(::instant)

    /**
     * Reads the rule texts again and puts them through `kp-rules` (architecture.md §3, hot reload). A valid set is in
     * force from the next message and leaves a `rules` record. An invalid one leaves the old set in force, writes no
     * `rules` record and requests `notify.bora` with the cause `rules` and its problems in `with` (contracts.md §2.2);
     * the problems are also the answer. A message in flight finishes under the set it began with.
     */
    @Synchronized
    fun reload(): Reload {
        // KP S5.8 T2: the settings at the commits the log names — a reload between a settings write and its commit reads the last one.
        val read = texts.read(folded.settings)
        val (next, loaded) = InForce.load(read)
        if (next == null) {
            judged { request(NOTIFY_BORA, RULES, Datum.Fields(mapOf(PROBLEMS to Datum.Items(loaded.problems.map { Datum.Text("$it") }))), now()) }
            drain()
            return Reload.Rejected(loaded.problems)
        }
        inForce = next
        readAt = read as? ReadAt
        judged { recordRules() }
        drain()
        return Reload.Accepted(next.hash)
    }

    /**
     * KP S5.8 T2: the Admin is told of what the daemon found — a stray change of a settings file, with the line that undoes it: one
     * `notify.bora` with [cause] and [lines] in `with`, as an invalid reload tells him of its problems. It changes no judgement.
     */
    @Synchronized
    fun tell(cause: String, lines: List<String>) {
        judged { request(NOTIFY_BORA, cause, Datum.Fields(mapOf(PROBLEMS to Datum.Items(lines.map(Datum::Text)))), now()) }
        drain()
    }

    /**
     * The `rules` record (contracts.md §2.2): the set in force, at start and at every accepted reload — and, when the texts
     * say it ([ReadAt], KP S5.2 T7; Amendment 122 §2.2), the product checkout's `commit` they were read at, with `dirty: true`
     * when a rule file differed from it. Texts read from a folder that is no checkout name none, and the record has neither.
     */
    private fun recordRules() =
        write(line(now(), EVENT to text("rules"), HASH to text(inForce.hash), FILES to JsonObject(inForce.files.mapValues { JsonPrimitive(it.value) }),
            COMMIT to readAt?.commit?.let(::text), DIRTY to JsonPrimitive(true).takeIf { readAt?.commit != null && readAt?.dirty == true },
            // KP S5.8 T1: the commit each scope's settings were read at — what every judgement under this set saw in force.
            SETTINGS to readAt?.settings?.takeIf { it.isNotEmpty() }?.let { commits -> JsonObject(commits.toSortedMap().mapValues { JsonPrimitive(it.value) }) }))

    /**
     * Waits, at most [millis], until every operation handed to its performer has been performed — or waits for an answer
     * its performer gives later — and every result that arrived is judged: what a harness that plays its world step by
     * step waits for before its next step (S3.3). True when it did.
     */
    fun settle(millis: Long = SETTLE_MILLIS): Boolean = lanes.settle(millis)

    @Synchronized
    override fun close() {
        closed = true
        lanes.close()
        writer.close()
    }

    // ---- the loop

    /**
     * One message: composed from what the sender supplied and what the mailroom sets, judged, written — its line, then
     * the record that says what happened to it, then the transitions — and only then answered.
     */
    private fun arrive(author: Author, input: JsonObject): Answer {
        val now = now()
        return arrived(compose(author, input, now), now) { line -> write(line) }
    }

    /**
     * A message judged as it arrives; [first] writes its line — or, when a start carries it again, the `voided` record
     * that stands for the line already on the log (contracts.md §3).
     */
    private fun arrived(message: Message, now: String, first: (JsonObject) -> Unit): Answer {
        if (solving == null) solving = message.id.value to message.from.value
        val engine = Engine(rules)
        val trigger = Trigger.Arrival(message)
        val stage = message.stage?.value
        arriving = message
        val facts = try {
            table(engine.needs(folded, trigger) + hears(engine, trigger), stage, now)
        } finally {
            arriving = null
        }
        // A queue that has handed over a job reads its `next_when` about that job's stage, as its release does (S4.18 B1): a
        // request it lets go now is not held.
        val queued = engine.queued(folded, trigger)?.takeIf { robots }?.let { asked -> table(engine.hears(folded, asked), asked.job?.let(messages::get)?.stage?.value, now) }
        val reaction = if (robots) engine.react(folded, trigger, facts, queued) else null
        val decision = engine.judge(folded, trigger, facts)
        // A message QA's queue keeps waits for QA: it is judged now, and refused now when it would be. One the Deputy
        // keeps waits for Bora: only what holds for every kind is checked — its kind's own requirements may hold only
        // once he is back (the deadman of `merge`).
        reaction?.held?.let { held ->
            val refusal = if (held.ticket) engine.admit(folded, trigger, facts) else decision.takeIf { it.outcome == Outcome.REFUSE }
            first(JsonObject(message.json - "seq"))
            return keep(message, held, refusal, reaction, now)
        }
        if (decision.outcome == Outcome.HOLD) {
            first(JsonObject(message.json - "seq"))
            return keptBack(message, decision, now)
        }
        val deadline = decision.deadline.takeIf { decision.outcome == Outcome.DELIVER }
        first(JsonObject(message.json - "seq" + listOfNotNull(deadline?.let { DEADLINE to JsonPrimitive(it) })))
        return settle(message, decision, now, arrival = reaction)
    }

    /**
     * A message whose rule keeps it back — HOLD: every `require` held and a `wait:` failed (S5.4 T5; architecture.md §10.2), its line
     * written. S5.6 T2: a seat's message is refused, as one whose guard fails is, and nothing of it waits — never is a seat's message
     * tried again — though not counted against it: it did nothing wrong. Any other — Bora's, a robot's, the mailroom's — is held: one
     * `held` record, judged again at its release. A message a robot let go and its rule keeps back ends the robot's hold first.
     */
    private fun keptBack(message: Message, decision: Decision, now: String): Answer {
        val id = message.id.value
        folded.standingOn(id)?.takeIf { it.robotsMessage }?.let { robot ->
            write(line(now, EVENT to text(RELEASED), HOLD to JsonPrimitive(robot.key), ID to text(id), BY to text(decision.rule), SOLVED to text(robot.by)))
        }
        if (message.by.startsWith(SEAT_BY)) {
            val refusals = folded.refusalsOn(message.from.value, utc(now).toLocalDate().toString())
            write(line(now, EVENT to text("refused"), ID to text(id), RULE to text(decision.rule), REQUIREMENT to text(decision.requirement),
                FAILED to decision.failed?.element(), OBSERVED to fields(decision.observed), REFUSALS_TODAY to JsonPrimitive(refusals)))
            return Answer(Status.REFUSED, id, rule = decision.rule, requirement = decision.requirement, failed = decision.failed, refusalsToday = refusals)
        }
        writeHold(id, checkNotNull(decision.rule), decision, "${message.kind} from ${message.from.value}", rules.engagement.releaseOf(message.from.value),
            buildJsonObject { put(ON, JsonPrimitive(MESSAGE)); put(ID, JsonPrimitive(id)) }, now)
        return Answer(Status.HELD, id, rule = decision.rule, requirement = decision.requirement, failed = decision.failed)
    }

    /**
     * A robot keeps the arriving message instead of its addressee (contracts.md §2.2, §8) — unless what holds for every
     * kind refuses it ([refusal]): it is then written and refused like any other. Kept, its line carries no deadline —
     * holding suspends it — and its `held` record names the rule, what ends it, and, when it waits for Bora, its ticket
     * (`notify.bora` for class B). Then the robot's sends and wakes.
     */
    private fun keep(message: Message, held: RobotHold, refusal: Decision?, reaction: Reaction, now: String): Answer {
        if (refusal != null) return settle(message, refusal, now)
        val id = message.id.value
        writeHeld(id, held, now)
        carry(reaction, id, now, Trigger.Arrival(message))
        return Answer(Status.HELD, id, rule = held.by)
    }

    /**
     * S5.17 T9: whether [decision] refused for no fault of the sender — the requirement it failed reads a fact `engagement.yaml`'s
     * `refusals_not_counted` names (no slot open).
     */
    private fun noFault(decision: Decision): Boolean {
        val failed = decision.failed ?: return false
        // KP S6.7 T2: `unreadable` names every fact that could not be read — the refusal's cause is a file, not the seat's message.
        return rules.engagement.refusalsNotCounted.any { fact -> reads(failed, fact) || (fact == UNREADABLE && unreadable(decision) != null) }
    }

    /**
     * KP S6.7 T1, T2 (contracts.md §2.2, Amendment 138): the facts [decision]'s failed requirement read that could not be read, each
     * with its cause as its reader said it — "plan.predecessors_exited could not be read: project/KP/plan.md:41: …" — and whose it is
     * to mend where its file says so: the plan and the lists are the Planner's. It names; it compares nothing.
     */
    private fun unreadable(decision: Decision): String? {
        val failed = decision.failed ?: return null
        val causes = decision.observed.mapNotNull { (fact, value) -> kp.engine.causeOf(value)?.takeIf { reads(failed, fact.substringBefore('(')) }?.let { fact to it } }
        if (causes.isEmpty()) return null
        val planners = causes.any { (_, cause) -> PLANNERS_FILES.containsMatchIn(cause) }
        return causes.joinToString("; ") { (fact, cause) -> "$fact could not be read: $cause" } +
            if (planners) " — the Planner's to mend: the plan and the lists are the Planner's" else ""
    }

    /** Whether the requirement [form], in its file form, reads [fact] at any depth. */
    private fun reads(form: Datum, fact: String): Boolean = when (form) {
        is Datum.Fields -> (form.fields[FACT] as? Datum.Text)?.value == fact || form.fields.values.any { reads(it, fact) }
        is Datum.Items -> form.items.any { reads(it, fact) }
        else -> false
    }

    /**
     * S5.17 T9 (P5 retro items 4, 6): what a refusal for no slot tells its sender — for each limit its judgement read closed, the limit,
     * what holds it now as the log holds it, and what frees one. "six of six stages of KP in flight: …; a seat opens when one exits".
     * It names; it compares nothing: the fact said the limit is reached.
     */
    private fun slots(message: Message, decision: Decision): String? {
        val closed = decision.observed.filter { (fact, value) -> fact.startsWith("$SLOT_OPEN(") && value == Datum.Bool(false) }.keys
            .mapNotNull { Regex("dimension=([a-z]+)").find(it)?.groupValues?.get(1) }.distinct()
        if (closed.isEmpty()) return null
        val slots = rules.pool.budgets.slots
        val seats = folded.machines[SEAT_MACHINE].orEmpty().filter { it.value.state != RETIRED }.map { (seat, machine) -> "$seat ${machine.state}" }
        return closed.joinToString("; ") { dimension ->
            when (dimension) {
                "effort" -> {
                    val effort = message.stage?.value?.substringBefore('/') ?: "?"
                    val active = rules.lifecycle.activeStates
                    val stages = folded.machines[STAGE_MACHINE].orEmpty().filter { (stage, machine) -> stage.substringBefore('/') == effort && machine.state in active }
                        .map { (stage, machine) -> "$stage ${machine.state}" }
                    "${stages.size} of ${slots.stagesInFlightPerEffort} stages of $effort in flight (slots.stages_in_flight_per_effort): ${stages.joinToString(", ").ifEmpty { "none" }}; a seat opens when one exits"
                }
                "office" -> "${seats.size} of ${slots.perOffice[office.value] ?: "?"} seats of office ${office.value} in use (slots.per_office): ${seats.joinToString(", ").ifEmpty { "none" }}; a seat opens when one is retired"
                else -> "the seats of a subscription in use, against slots.per_subscription: ${seats.joinToString(", ").ifEmpty { "none" }}; a seat opens when one is retired"
            }
        }
    }

    /**
     * The `held` record (contracts.md §2.2): by the rule, until what ends it, its deadline suspended; one that waits for
     * Bora has a ticket — the one its item already has, else a new one, with `notify.bora` for class B.
     */
    private fun writeHeld(id: String, held: RobotHold, now: String) {
        val raised = folded.tickets.entries.firstOrNull { it.value.item == id }?.key
        val ticket = if (held.ticket) raised ?: (writer.last + 1) else null
        // S5.6 T3: what the mailroom keeps itself is a hold — the same record, of the source `kept`: what waits, whose the release is.
        val message = messages[id]
        write(line(now, EVENT to text("held"), ID to text(id), BY to text(held.by), UNTIL to text(held.until), TICKET to ticket?.let(::JsonPrimitive),
            DEADLINE to null, WHAT to text(message?.let { "${it.kind} from ${it.from.value} to ${it.to.value}" }), SOURCE to text(KEPT),
            RELEASE to text(rules.engagement.releaseOf(held.role.ifEmpty { null })), keepNull = setOf(DEADLINE)))
        if (raised == null && ticket != null && held.messageClass == MessageClass.B) notify(ticket, id, now)
    }

    /**
     * What a judgement of a written message decided, written — the refusal, or the delivery and its transitions — and
     * then acted on: effects, notification, wakes, what the robots hear. A message let go after a robot held it keeps
     * the ticket its hold raised, and its deadline is counted from now (contracts.md §2.2, Amendment 8).
     */
    private fun settle(message: Message, decision: Decision, now: String, arrival: Reaction? = null): Answer {
        val id = message.id.value
        // S5.4 T5, S5.6 T2: a message let go by a robot and kept back by its rule — written already.
        if (decision.outcome == Outcome.HOLD) return keptBack(message, decision, now)
        if (decision.outcome == Outcome.REFUSE) {
            // `refusals.today` is a seat's (contracts.md §4.4): Bora's, a robot's and the mailroom's refusals are not reported. S5.17 T9: nor
            // is one for no fault of the seat — its failed requirement reads a fact of `refusals_not_counted` (no slot open): the count
            // stays as it was, and is written so.
            val counted = !noFault(decision)
            val before = folded.refusalsOn(message.from.value, utc(now).toLocalDate().toString())
            val refusals = if (message.by.startsWith(SEAT_BY)) (if (counted) before + 1 else before) else null
            val slots = if (counted) null else slots(message, decision)
            val unreadable = unreadable(decision)
            // KP S6.7 T5: a ticket refused for a line the office does not know names the line, and why.
            val unknownLine = decision.failed?.takeIf { reads(it, LINES_UNKNOWN) }?.let {
                decision.observed.entries.firstOrNull { (fact, _) -> fact.substringBefore('(') == LINES_UNKNOWN }?.value as? Datum.Text
            }?.value?.takeIf { it.isNotEmpty() }
            // S5.4 T4 (D-350): a refusal names whom to ask — the sender's manager — only while the rules say `refusals: {ask: reports_to}`.
            val ask = rules.engagement.refusals?.let { rules.engagement.managerOf(message.from.value) }
            write(line(now, EVENT to text("refused"), ID to text(id), RULE to text(decision.rule), REQUIREMENT to text(decision.requirement),
                FAILED to decision.failed?.element(), OBSERVED to fields(decision.observed), REFUSALS_TODAY to refusals?.let(::JsonPrimitive), SLOTS to text(slots),
                ASK to text(ask), UNREADABLE_FIELD to text(unreadable), UNKNOWN_LINE to text(unknownLine), BUDGET_FIELD to decision.spentCap?.let { capped ->
                    // KP S5.5 T11 (D-460): the budget of the spent cap, and its owner; no hold is written for it.
                    buildJsonObject { put(BUDGET_FIELD, JsonPrimitive(capped.budget)); put(SUBJECT, JsonPrimitive(capped.subject)); put(OWNER, JsonPrimitive(capped.owner)) }
                }))
            // The one fact a robot triggers on that only the log changes (POOL-4): a seat's refusals today.
            refusals?.takeIf { counted }?.let { fact(FactRef(REFUSALS_TODAY_FACT, mapOf(SEAT to Datum.Text(message.from.value))), Datum.of(it), message.stage?.value, "refused $id") }
            return Answer(Status.REFUSED, id, rule = decision.rule, requirement = decision.requirement, failed = decision.failed, refusalsToday = refusals, slots = slots, ask = ask, unreadable = unreadable, unknownLine = unknownLine)
        }
        val deadline = decision.deadline.takeIf { decision.outcome == Outcome.DELIVER }
        val addressees = addressees(message)
        // A delivery to an idle seat wakes it (contracts.md §4.4, Amendment 22): the addressee's, and each seat it copies — but
        // not a seat its own judgement ends (Amendment 51): one it requests `seat.retire` or `seat.kill` for; nor one that gets
        // it only as a quiet copy (§2.2, Amendment 61): that is its unread mail, read at its next wake.
        val ended = decision.effects.filterIsInstance<Requested.Do>().filter { it.operation in ENDS_A_SEAT }.mapNotNull { (it.with[SEAT] as? Datum.Text)?.value }.toSet()
        val engine = Engine(rules)
        val woke = addressees.filter { it !in ended && !engine.quietCopy(message.kind, message.to.value, it) && awake(it) }
        // S5.6 T3: a wake the mailroom keeps for a seat that is not live — it waits for the seat's start.
        val asked = decision.effects.filterIsInstance<Requested.Do>().filter { it.operation == SEAT_WAKE }.mapNotNull { (it.with[SEAT] as? Datum.Text)?.value }.toSet()
        addressees.filter { it !in ended && it !in woke && it !in asked && !engine.quietCopy(message.kind, message.to.value, it) && wakeKept(it) }
            .forEach { seat -> keepWake(seat, "$seat's start", now) }
        val raised = folded.tickets.entries.firstOrNull { it.value.item == id }?.key
        val ticket = raised ?: (writer.last + 1).takeIf { decision.waitsForBora }
        write(line(now, EVENT to text("delivered"), ID to text(id), TO to texts(addressees), WOKE to woke.takeIf { it.isNotEmpty() }?.let(::texts),
            CLASS to text(decision.messageClass?.name), RULE to text(decision.rule), TICKET to ticket?.let(::JsonPrimitive),
            COUNTED to counted(decision.counted), OBSERVED to fields(decision.observed), ATTESTED to decision.attested.takeIf { it.isNotEmpty() }?.let(::texts),
            ANSWERS to text(decision.answers), DEADLINE to deadline?.let(::text)))
        // A list as it stood (contracts.md §2.2, Amendment 62): recorded with the delivery of a kind the rules compare it since.
        message.stage?.value?.takeIf { engine.recordsTheList(message.kind) }?.let { stage -> recordTheList(stage, id, now) }
        transitions(decision, id, now)
        budgets(decision.budgets, id, now)
        effects(decision, id, now)
        if (raised == null && ticket != null && decision.messageClass == MessageClass.B) notify(ticket, id, now)
        // What is told to Bora (contracts.md §2.2, Amendment 62): a message to him that is no ticket asks `notify.bora` too, its item
        // the message — its cause `#<id>`, as a ticket's is `#<ticket>`: the result of an operation caused by the message itself would
        // close the message's wait (§2.2, Amendment 8).
        // S5.7 T3: Bora's own message gets neither (§2.2) — his ruling on his own tell goes back to him, `to: {re: from}`: it is read by him
        // as it is delivered, and told to nobody.
        if (message.to.value == BORA && message.from.value == BORA) write(line(now, EVENT to text("read"), SEAT to text(BORA), IDS to texts(listOf(id))))
        else if (message.to.value == BORA && ticket == null) request(NOTIFY_BORA, "#$id", Datum.Fields(mapOf(ITEM to Datum.Text(id))), now)
        // A wake is an operation of its own (contracts.md §4.4, Amendment 22) — unless the rules' effects already ask it.
        woke.filterNot { seat -> decision.effects.any { it is Requested.Do && it.operation == SEAT_WAKE && (it.with[SEAT] as? Datum.Text)?.value == seat } }
            .forEach { seat -> request(SEAT_WAKE, id, Datum.Fields(mapOf(SEAT to Datum.Text(seat))), now) }
        // A job asked or closed by this delivery (S5.3 T4; §9 "For S5.3", Amendment 124): in its judgement, so that no restart falls
        // between — after its transitions and its operations, which every reader of a step's own lines takes straight after the
        // `delivered` (the player's state of a step, Script.kt `ownState`).
        jobsAt(message, addressees, deadline, now)
        arrival?.let { carry(it, id, now, Trigger.Arrival(message)) }
        hear(Trigger.Delivered(id), id, now, message.stage?.value)
        return Answer(Status.DELIVERED, id, transition = decision.rule)
    }

    /**
     * A held message is let go (contracts.md §2.2): judged now, under the state now, and delivered — or refused — like
     * an arrival whose line is already written. Let go by one robot, it may be another active robot's to keep (§8),
     * held again by it: a deploy the Deputy kept goes to QA's queue and is handed over in its turn; one QA's queue
     * kept, let go while Bora is away, goes to the Deputy — an arrival there, so the Deputy answers the asker and wakes
     * as it would have on arrival (review-015 B1). Refused when it is let go, its sender is told ([tell]).
     */
    private fun release(id: String) {
        val hold = folded.held[id] ?: return
        val message = messages.getValue(id)
        val now = now()
        val engine = Engine(rules)
        val trigger = Trigger.Arrival(message)
        val facts = table(engine.needs(folded, trigger) + hears(engine, trigger), message.stage?.value, now)
        val reaction = if (robots) engine.react(folded, trigger, facts) else null
        val other = reaction?.held?.takeIf { it.by != hold.by }
        if (reaction != null && other != null) {
            writeHeld(id, other, now)
            if (other.ticket) carry(reaction, id, now, trigger)
            return
        }
        // S5.6 T7: what the robot kept is let go — its hold released, by what the judgement being written did, who did it.
        folded.standingOn(id)?.takeIf { it.robotsMessage }?.let { released(it, now) }
        val answer = settle(message, engine.judge(folded, trigger, facts), now)
        if (answer.status == Status.REFUSED) tell(message, answer)
    }

    /**
     * Whether [seat] is to be woken now (contracts.md §4.4, Amendment 22): a seat, idle — a live session and no turn in
     * flight, as the seats say — and no wake of it in flight.
     */
    private fun awake(seat: String): Boolean =
        seat !in PARTIES && folded.operations.none { it.op == SEAT_WAKE && (it.with.fields[SEAT] as? Datum.Text)?.value == seat } && deliveries.idle(seat)

    /**
     * [seat], idle with unread mail, is woken with the oldest (contracts.md §4.4, Amendment 22): `seat.wake` requested. A
     * quiet copy wakes it for nothing (§2.2, Amendment 61): it waits, unread, for a wake that something else causes.
     */
    private fun wakeOldest(seat: String) {
        val engine = Engine(rules)
        val oldest = folded.unread(seat).firstOrNull { id -> messages[id]?.let { !engine.quietCopy(it.kind, it.to.value, seat) } ?: true } ?: return
        if (awake(seat)) request(SEAT_WAKE, oldest, Datum.Fields(mapOf(SEAT to Datum.Text(seat))), now())
    }

    /**
     * A refusal told later (contracts.md §5, §2.1): the sender of a held message refused when it was let go is sent a
     * `nudge` — in reply to it, with the rule and the guard that refused it, `by: mailroom`, the one message the mailroom
     * sends of itself — in place of the tool result it could not be given when it was answered `held`. It is carried
     * after the refusal's lines.
     */
    private fun tell(message: Message, refusal: Answer) {
        val input = buildJsonObject {
            put(KIND, JsonPrimitive(NUDGE))
            put(RE, JsonPrimitive(message.id.value))
            put(SUBJECT, JsonPrimitive("$NUDGE ($MAILROOM)"))
            put(POINTERS, texts(listOf("mail:${message.id.value}")))
            put(ARGS, buildJsonObject {
                put(RULE, JsonPrimitive(refusal.rule))
                put(FAILED_GUARD, JsonPrimitive(refusal.requirement))
                // S5.4 T4: whom to ask, where the refusal names one and the nudge's row declares the arg.
                refusal.ask?.takeIf { ASK in rules.kinds[NUDGE]?.args.orEmpty() }?.let { put(ASK, JsonPrimitive(it)) }
            })
        }
        carrying += { arrive(Author(MAILROOM, MAILROOM, false), input) }
    }

    // ---- the jobs (contracts.md §2.2, §9 "For S5.3", Amendment 124; D-434, D-435)

    /** The office's scheduled seats as the pool in force names them, each with its `job`. */
    private fun scheduled(): List<kp.rules.Standing> = rules.pool.offices[office.value]?.scheduled?.seats.orEmpty()

    /**
     * What [message]'s delivery does to jobs: a kind whose row `opens` one asks it of the addressed seat; Bora's `tell` to a
     * scheduled seat asks it one; and from a seat, a kind the oldest of its open jobs it fits `closes` closes that job.
     */
    private fun jobsAt(message: Message, addressees: List<String>, deadline: String?, now: String) {
        val id = message.id.value
        val kind = rules.kinds[message.kind]
        val addressee = addressees.firstOrNull()?.takeIf { it !in PARTIES }
        kind?.opens?.let { opens -> addressee?.let { seat -> ask(seat, id, deadline ?: promisedFrom(now, opens.promised), null, now) } }
        // S5.7 T1: the tell's deadline is how long the Admin waits for its answer; the job it asks of a scheduled seat promises the seat's time, as before.
        if (message.kind == TELL && message.from.value == BORA) scheduled().firstOrNull { it.seat == addressee }?.let { seat ->
            ask(seat.seat, id, promisedFrom(now, seat.job?.promised?.let(::duration)) ?: deadline, seat.job?.notes, now)
        }
        if (!message.by.startsWith(SEAT_BY)) return
        folded.openJobs(message.from.value).firstOrNull { job -> message.kind in closes(job) }?.let { job -> close(job, id, now) }
    }

    /** A job asked of [seat] by [cause], promising [deadline], with the seat's [notes]: its id is `j-<office>-<seq>`, the seq of its line. */
    private fun ask(seat: String, cause: String, deadline: String?, notes: String?, now: String) =
        writeJob(JOB_ID.format(office.value, writer.last + 1), ASKED, seat, cause, deadline, notes, now)

    private fun close(job: kp.engine.OpenJob, cause: String, now: String) {
        writeJob(job.id, CLOSED, job.seat, cause, null, job.notes, now)
        closedAJob = true
    }

    private fun writeJob(id: String, phase: String, seat: String?, cause: String, deadline: String?, notes: String?, now: String) =
        write(line(now, EVENT to text(JOB), JOB to text(id), PHASE to text(phase), SEAT to text(seat), CAUSE to text(cause),
            DEADLINE to text(deadline), NOTES to text(notes), keepNull = setOf(DEADLINE, NOTES)))

    /**
     * The time a job promises, from [now]: [promised]; none when it is not given. At a delivery the message's own deadline
     * comes first — the kind's `deadline`, counted from the delivery by the judgement — so the kind's is never asked here.
     */
    private fun promisedFrom(now: String, promised: kotlin.time.Duration?): String? =
        promised?.let { instant(now).plus(it.toJavaDuration()).toString() }

    /** Whether [job] was asked by Bora's `tell`. */
    private fun told(job: kp.engine.OpenJob): Boolean = messages[job.cause]?.let { it.kind == TELL && it.from.value == BORA } == true

    /**
     * The kinds whose delivery from its seat closes [job]: those its asking kind's `opens` names; a tell's none — the turn that
     * read it closes it; a wake's, those of its seat's `job` in the pool.
     */
    private fun closes(job: kp.engine.OpenJob): List<String> {
        if (told(job)) return emptyList()
        messages[job.cause]?.let { rules.kinds[it.kind]?.opens }?.let { return it.closes }
        return scheduled().firstOrNull { it.seat == job.seat }?.job?.closes.orEmpty()
    }

    /** The time [job] promises when asked again: its asking kind's deadline, else what that kind's `opens` or its seat's `job` promises. */
    private fun promise(job: kp.engine.OpenJob): kotlin.time.Duration? {
        val kind = messages[job.cause]?.let { rules.kinds[it.kind] }
        val seat = scheduled().firstOrNull { it.seat == job.seat }?.job?.promised?.let(::duration)
        return kind?.deadline ?: kind?.opens?.promised ?: seat
    }

    /**
     * A job's promised time passed with the job open (S5.3 T8; triage m-dsk-025015): one `expired` naming the job, and no deadline
     * after it. The job stays open: asked again at the next start, or closed by its report — which answers the ticket (S5.4 T10).
     * S5.4 T10 (D-483; first look, choice 3): it is told to the seat's manager, its role's `reports_to`. Where that is the Admin,
     * or the role reports to no one, the record is his inbox item as before — `report: bora`, a class-C ticket. Otherwise the
     * record raises no ticket, and the mailroom tells the manager in a `nudge` that names the job, its seat and since when.
     */
    private fun expireJob(id: String) {
        val now = now()
        val job = folded.jobs[id]
        val manager = job?.seat?.let(::managerOfSeat)?.takeIf { it != BORA }
        if (manager == null) {
            write(line(now, EVENT to text("expired"), ID to text(id), REPORT to text(BORA), CLASS to text(MessageClass.C.name), TICKET to JsonPrimitive(writer.last + 1),
                DEADLINE to null, keepNull = setOf(DEADLINE)))
            job?.seat?.let { seat -> late(seat, id) }
            return
        }
        write(line(now, EVENT to text("expired"), ID to text(id), DEADLINE to null, keepNull = setOf(DEADLINE)))
        val seat = checkNotNull(job.seat)
        val closes = closes(job).joinToString(" or ").ifEmpty { "its report" }
        val input = buildJsonObject {
            put(KIND, JsonPrimitive(NUDGE))
            put(TO, JsonPrimitive(manager))
            messages[job.cause]?.let { put(RE, JsonPrimitive(it.id.value)) }
            put(SUBJECT, JsonPrimitive("job $id of $seat: its promised time passed".take(SUBJECT_LIMIT)))
            put(BODY, JsonPrimitive("The job $id asked of $seat on ${job.since} is open past its promised time${job.deadline?.let { " ($it)" }.orEmpty()}. " +
                "It ends when $seat sends $closes."))
            put(ARGS, buildJsonObject {
                put(RULE, JsonPrimitive(id))
                put(FAILED_GUARD, JsonPrimitive("the job's promised time passed with the job open"))
                put(SEAT, JsonPrimitive(seat))
            })
        }
        carrying += { arrive(Author(MAILROOM, MAILROOM, false), input) }
        late(seat, id)
    }

    /**
     * S5.6 T5: the job [id] of [seat] is late — the fact `job.late(seat)`, true, in the judgement of its expiry: the rule that hears it
     * declares a hold on the seat (SEAT-68).
     */
    private fun late(seat: String, id: String) =
        fact(FactRef(JOB_LATE, mapOf(SEAT to Datum.Text(seat))), Datum.Bool(true), messages[folded.jobs[id]?.cause]?.stage?.value, "the job $id's promised time ran out")

    /** S5.4 T10: the manager of [seat] — its role's `reports_to`, the role the pool's scheduled seat names, else the one its name holds. */
    private fun managerOfSeat(seat: String): String? {
        val role = scheduled().firstOrNull { it.seat == seat }?.role ?: rules.engagement.roleOf(seat)
        return role?.let { rules.engagement.roles[it]?.reportsTo }
    }

    // ---- the holds (KP S5.6; contracts.md §2.2, §4 "For S5.6", Amendment 130; architecture.md §10.2)

    /**
     * S5.6 T2: a judgement of what the office itself carries — an operation's result, a fact, an expiry — came to HOLD: what its rule's
     * `wait:` kept back, an operation or a message the rules send, waits in one `held` record, its trigger kept to be judged again.
     */
    private fun hold(decision: Decision, trigger: Trigger?, cause: String, now: String) {
        val rule = checkNotNull(decision.rule)
        writeHold(cause, rule, decision, what(decision.kept, rule), rules.engagement.releaseOf(messages[cause]?.from?.value), trigger?.let(::triggerOf), now)
    }

    private fun writeHold(id: String, by: String, decision: Decision, what: String, release: String, trigger: JsonObject?, now: String) =
        writeHold(id, by, checkNotNull(decision.rule), decision.requirement.orEmpty(), decision.failed, decision.observed, what, release, trigger, now)

    private fun writeHold(id: String, by: String, wait: kp.engine.RobotWait, what: String, release: String, trigger: JsonObject?, now: String) =
        writeHold(id, by, wait.rule, wait.requirement, wait.failed, emptyMap(), what, release, trigger, now)

    /**
     * One `held` record of the source `wait` (contracts.md §2.2): what waits — [id], and in words [what] — kept by [by], by [rule] and its
     * [requirement], whose the [release] is, the facts read, and the [trigger] judged again at the release. A hold that stands on the same
     * thing by the same rule is not written twice: the trigger came again, and nothing more waits.
     */
    private fun writeHold(
        id: String, by: String, rule: String, requirement: String, failed: Datum?, observed: Map<String, Datum>, what: String, release: String, trigger: JsonObject?, now: String,
    ) {
        if (folded.holds.values.any { it.id == id && it.by == by && it.source == WAIT }) return
        write(line(now, EVENT to text("held"), ID to text(id), BY to text(by), UNTIL to text(requirement), WHAT to text(what), SOURCE to text(WAIT),
            RULE to text(rule), REQUIREMENT to text(requirement), FAILED to failed?.element(), OBSERVED to observed.takeIf { it.isNotEmpty() }?.let(::fields),
            RELEASE to text(release), TRIGGER to trigger))
    }

    /**
     * S5.6 T3 (architecture.md §10.2, source 2): a wake the mailroom keeps for [seat], which is not live — one `held` record of the source
     * `kept`, `by: mailroom`, until [until]; its release the manager of the seat's role. One hold a seat: a second wake kept joins it.
     */
    private fun keepWake(seat: String, until: String, now: String) {
        if (folded.holds.values.any { it.id == seat && it.source == KEPT && it.by == MAILROOM }) return
        write(line(now, EVENT to text("held"), ID to text(seat), BY to text(MAILROOM), UNTIL to text(until), WHAT to text("a wake of $seat"),
            SOURCE to text(KEPT), RELEASE to text(rules.engagement.releaseOf(seat))))
    }

    /**
     * S5.6 T3: whether a wake of [seat] is one the mailroom keeps — the log does not hold the seat live, the seats hold no idle
     * session of it, and no wake of it is in flight (one in flight is given when the seat is free).
     */
    private fun wakeKept(seat: String): Boolean =
        notLive(seat) && !deliveries.idle(seat) && folded.operations.none { it.op == SEAT_WAKE && (it.with.fields[SEAT] as? Datum.Text)?.value == seat }

    /**
     * Whether [seat] is a seat the log does not hold live: its machine in no live state (`ready`, `busy`, `idle`), and no start of
     * it ended `ok` after its last move (contracts.md §2.2, §4.4). A party is none.
     */
    private fun notLive(seat: String): Boolean {
        if (seat in PARTIES) return false
        val machine = folded.machine(SEAT_MACHINE, seat) ?: return false
        if (machine.state in LIVE_SEATS) return false
        val started = folded.sessions[seat] ?: return true
        return !instant(started).isAfter(instant(machine.since))
    }

    /**
     * S5.6 T4 (architecture.md §10.2, source 3): the performer of [request] answered that it waits [on] what — one `held` record of the
     * source `waiting`, by the operation, on its cause; the request stays in flight. A hold that stands on it already stands.
     */
    private fun waiting(request: OperationRequest, on: String, now: String) {
        if (folded.holds.values.any { it.source == WAITING && it.id == request.cause && it.by == request.operation }) return
        val what = request.operation + ((request.with.fields[STAGE] as? Datum.Text)?.value?.let { " for $it" }.orEmpty())
        val trigger = buildJsonObject { put(ON, JsonPrimitive(OP)); put(OP, JsonPrimitive(request.operation)); put(CAUSE, JsonPrimitive(request.cause)); put(WITH, request.with.element()) }
        write(line(now, EVENT to text("held"), ID to text(request.cause), BY to text(request.operation), UNTIL to text(on), WHAT to text(what),
            SOURCE to text(WAITING), RELEASE to text(rules.engagement.releaseOf(messages[request.cause]?.from?.value)), TRIGGER to trigger))
    }

    /**
     * S5.6 T7 (architecture.md §10.2): a release is a consequence. What a `wait:` kept back is judged again, in the order it was kept,
     * once the judgement being written has done all else: one whose rule now applies is let go — `released`, by what opened this
     * judgement and who acted in it — and done as its decision says, in this judgement: a message delivered or refused, an
     * operation's result, a fact or an expiry recorded; a robot's rule carried. One still kept stays; nothing is written of it. Never
     * a seat's message: none waits. True when it let one go and did it: what it did may free the next, so the judgement tries again
     * before it closes — every hold one judgement frees is released in it, by what opened it (review-090 B1).
     */
    private fun tryAgain(): Boolean {
        val engine = Engine(rules)
        // S5.6 T5: what a rule declared waits ends when its `until` holds — the job closed.
        for (standing in folded.holds.values.filter { it.source == EFFECT }) {
            val rule = standing.rule ?: continue
            val subject = Datum.Text(standing.id)
            val now = now()
            if (engine.ended(folded, rule, subject, table(engine.endNeeds(folded, rule, subject), messages[standing.cause]?.stage?.value, now)) == true) released(standing, now)
        }
        for (standing in folded.holds.values.filter { it.source == WAIT }) {
            val trigger = standing.trigger?.let(::triggerFrom) ?: continue
            val now = now()
            val stage = (trigger as? Trigger.Arrival)?.message?.stage?.value ?: messages[standing.id]?.stage?.value ?: (trigger as? Trigger.Changed)?.stage
            // S5.6 T7: a hold whose stage has ended since it was written can no longer come true: closed, with the reason, as a ticket is.
            ended(stage, standing.since)?.let { reason -> released(standing, now, solved = null, reason = reason); continue }
            if (standing.by.startsWith(ROBOT)) {
                val rule = standing.by.removePrefix(ROBOT)
                val reaction = engine.kept(folded, trigger, rule, table(engine.keptNeeds(folded, trigger, rule), stage, now)) ?: continue
                released(standing, now)
                reaction.wakes.filter { it.rule == rule }.forEach { wake ->
                    request(SEAT_WAKE, standing.id, Datum.Fields(mapOf(ROLE to Datum.Text(wake.role), MODE to Datum.Text(wake.mode), RULE to Datum.Text(wake.rule))), now)
                }
                reaction.sends.filter { it.rule == rule }.forEach { send -> carrying += { arrive(Author(send.role, ROBOT + send.rule, false), sendInput(send)) } }
                continue
            }
            val decision = engine.judge(folded, trigger, table(engine.needs(folded, trigger), stage, now))
            if (decision.outcome == Outcome.HOLD) continue
            released(standing, now)
            when (trigger) {
                is Trigger.Arrival -> settle(trigger.message, decision, now).also { if (it.status == Status.REFUSED) tell(trigger.message, it) }
                is Trigger.Result -> record(decision, trigger.request, now, trigger = trigger)
                is Trigger.Expiry -> record(decision, trigger.message, now, trigger = trigger)
                else -> record(decision, standing.id, now, trigger = trigger)
            }
            return true
        }
        return false
    }

    /** S5.6 T7: why what waits on [stage] can no longer come true — the stage moved into a terminal state after [since]; null while it can. */
    private fun ended(stage: String?, since: String): String? {
        val machine = stage?.let { folded.machine(STAGE_MACHINE, it) } ?: return null
        // When it entered that state: a move to the same state since (T-104 at an exit) ends nothing.
        if (rules.lifecycle.machines.values.firstOrNull { it.name == STAGE_MACHINE }?.states?.get(machine.state)?.terminal != true || !instant(machine.entered).isAfter(instant(since))) return null
        return "$stage ${machine.state}: what it waited for can no longer come true"
    }

    /** S5.6 T7: an operation whose performer answered `waiting`, performed once more: its answer — a result, or waiting again — comes as any. */
    private fun retry(waiting: kp.engine.OpenHold) {
        val trigger = waiting.trigger as? Datum.Fields ?: return
        val with = trigger.fields[WITH] as? Datum.Fields ?: Datum.Fields(emptyMap())
        if (folded.holds[waiting.key] == null) return
        perform(OperationRequest(waiting.by, waiting.id, with))
    }

    /**
     * S5.6 T7: the `released` record of [standing] (contracts.md §2.2): the `seq` of its `held`, what waited, by what — the cause of the
     * judgement being written — who solved it, or why it was closed.
     */
    private fun released(standing: kp.engine.OpenHold, now: String, solved: String? = solving?.second, reason: String? = null) {
        write(line(now, EVENT to text(RELEASED), HOLD to JsonPrimitive(standing.key), ID to text(standing.id), BY to text(solving?.first ?: standing.id),
            SOLVED to text(solved.takeIf { reason == null }), REASON to text(reason)))
    }

    /** A trigger as a `held` record kept it ([triggerOf]): null for one this mailroom does not judge again. */
    private fun triggerFrom(kept: Datum): Trigger? {
        val fields = (kept as? Datum.Fields)?.fields ?: return null
        fun text(key: String) = (fields[key] as? Datum.Text)?.value
        return when (text(ON)) {
            MESSAGE -> text(ID)?.let(messages::get)?.let(Trigger::Arrival)
            OP_RESULT -> Trigger.Result(text(CAUSE) ?: return null, text(OP) ?: return null, (fields[OK] as? Datum.Bool)?.value == true,
                fields[WITH] as? Datum.Fields ?: Datum.Fields(emptyMap()), fields[RESULT] as? Datum.Fields ?: Datum.Fields(emptyMap()))
            EXPIRY -> text(ID)?.let(Trigger::Expiry)
            FACT -> Trigger.Changed(text(FACT) ?: return null, (fields[PARAMS] as? Datum.Fields)?.fields.orEmpty(), text(STAGE))
            DELIVERED -> text(ID)?.let(Trigger::Delivered)
            PRESENCE -> text(STATE)?.let(Trigger::Presence)
            else -> null
        }
    }

    /**
     * S5.6 T5 (architecture.md §10.2, source 4): what a rule declares waits — one `held` record of the source `effect` on its subject,
     * by the rule, until its requirement, whose the release is: the role it names, or the manager of the subject's role for
     * `reports_to`, else the Admin. One that stands on the subject by the rule stands: nothing more is written.
     */
    private fun declared(waits: Requested.Waits, cause: String, now: String) {
        val subject = (waits.subject as? Datum.Text)?.value ?: waits.subject.json()
        if (folded.holds.values.any { it.id == subject && it.by == waits.rule && it.source == EFFECT }) return
        val owner = if (waits.owner == REPORTS_TO) rules.engagement.releaseOf(subject) else waits.owner
        // S5.6 T11: an ask for an act names the act — the first line Bora is to type — and its sender.
        val ask = messages[cause]?.takeIf { it.kind == RULING_REQUEST }
        val act = ask?.args?.get(TYPE_ARG)?.let { (it as? kotlinx.serialization.json.JsonArray)?.firstOrNull() ?: it }?.jsonPrimitive?.contentOrNull
        // S5.7 T3 (D-426): a tell of the Admin's with no answer by its deadline names the seat whose answer it waits for.
        val told = messages[cause]?.takeIf { it.kind == TELL && it.from.value == BORA }
        val what = folded.openJobs(subject).firstOrNull { it.late }?.let { job -> "the job ${job.id} of $subject, past its promised time" }
            ?: ask?.let { "an act ${it.from.value} asks of the Admin" + (act?.let { line -> ": $line" }.orEmpty()) }
            ?: told?.let { "the answer of ${it.args?.get(SEAT)?.jsonPrimitive?.contentOrNull ?: it.to.value} to the Admin's tell" } ?: subject
        // S5.6 T6: the chain — a seat whose wake the mailroom keeps cannot do its job: what waits on the seat stands behind that wake.
        val behind = folded.holds.values.firstOrNull { it.id == subject && it.source == KEPT && it.by == MAILROOM }?.key
        write(line(now, EVENT to text("held"), ID to text(subject), BY to text(waits.rule), UNTIL to text(waits.until), WHAT to text(what), SOURCE to text(EFFECT),
            RULE to text(waits.rule), REQUIREMENT to text(waits.until), FAILED to waits.form.element(), RELEASE to text(owner), BEHIND to behind?.let(::JsonPrimitive),
            CAUSE to text(cause)))
    }

    /** What a HOLD kept, in words: the operation and whom or what it is for; the message the rules would send; else what the rule does. */
    private fun what(kept: Requested?, rule: String): String = when (kept) {
        is Requested.Do -> kept.operation + listOfNotNull(
            (kept.with[STAGE] as? Datum.Text)?.value?.let { " for $it" }, (kept.with[SEAT] as? Datum.Text)?.value?.let { " of $it" }).joinToString("")
        is Requested.Emit -> "${kept.kind}${kept.to?.let { " to $it" }.orEmpty()}"
        is Requested.Report -> "a class ${kept.messageClass.name} item for ${kept.to}"
        is Requested.Waits -> "what ${kept.rule} declares waits"
        null -> "what $rule does"
    }

    /** A trigger as a `held` record keeps it (S5.6 T2): enough to judge it again at the release. */
    private fun triggerOf(trigger: Trigger): JsonObject = buildJsonObject {
        when (trigger) {
            is Trigger.Arrival -> { put(ON, JsonPrimitive(MESSAGE)); put(ID, JsonPrimitive(trigger.message.id.value)) }
            is Trigger.Result -> {
                put(ON, JsonPrimitive(OP_RESULT)); put(OP, JsonPrimitive(trigger.operation)); put(OK, JsonPrimitive(trigger.ok)); put(CAUSE, JsonPrimitive(trigger.request))
                put(WITH, trigger.with.element()); put(RESULT, trigger.result.element())
            }
            is Trigger.Expiry -> { put(ON, JsonPrimitive(EXPIRY)); put(ID, JsonPrimitive(trigger.message)) }
            is Trigger.Changed -> {
                put(ON, JsonPrimitive(FACT)); put(FACT, JsonPrimitive(trigger.fact)); put(PARAMS, fields(trigger.params)); trigger.stage?.let { put(STAGE, JsonPrimitive(it)) }
            }
            is Trigger.Delivered -> { put(ON, JsonPrimitive(DELIVERED)); put(ID, JsonPrimitive(trigger.message)) }
            is Trigger.Presence -> { put(ON, JsonPrimitive(PRESENCE)); put(STATE, JsonPrimitive(trigger.state)) }
            is Trigger.Release -> { put(ON, JsonPrimitive(RELEASE)); put(ROBOT_OF, JsonPrimitive(trigger.robot)); trigger.job?.let { put(JOB, JsonPrimitive(it)) } }
        }
    }

    // ---- the robots (contracts.md §8)

    /**
     * A fact that changed: the guard judges its `on: fact` transitions and the robots hear it. When it triggers
     * nothing, nothing is written; otherwise its `fact` record first — about whom its parameters name, else its stage,
     * else the party its name is about, else the office — then the transitions, effects, sends and wakes it caused.
     * [always]: the record is written though it triggers nothing — `turn.blocked` at the stop gate's cap (§2.2), a turn's end (§4.4).
     */
    private fun fact(fact: FactRef, value: Datum, stage: String?, evidence: String?, always: Boolean = false, first: ((JsonObject) -> Unit)? = null) {
        val now = now()
        if (solving == null) solving = fact.toString() to (if (fact.name == BORA_ACTED) BORA else OFFICE)
        val engine = Engine(rules)
        val trigger = Trigger.Changed(fact.name, fact.params, stage)
        val facts = table(engine.needs(folded, trigger) + hears(engine, trigger), stage, now, mapOf(fact to value))
        val decision = engine.judge(folded, trigger, facts)
        val reaction = if (robots) engine.react(folded, trigger, facts) else null
        val carried = first != null
        // S5.6 T2: a rule kept back by its `wait:` — the guard's or a robot's — is something too: its `held` record follows the fact's.
        val kept = decision.outcome == Outcome.HOLD || !reaction?.waits.isNullOrEmpty()
        // S5.6 T7: a fact a standing hold's requirement reads is judged though it triggers nothing: it may let the hold go.
        val awaited = folded.holds.values.any { it.source == WAIT && it.failed?.let { failed -> reads(failed, fact.name) } == true }
        if (!always && !carried && !kept && !awaited && decision.moves.isEmpty() && decision.effects.isEmpty() && reaction?.fired.isNullOrEmpty() && freed(fact to value, stage, now).isEmpty()) return
        val party = fact.name.substringBefore('.').takeIf { it in PARTIES }
        val subject = fact.params.values.joinToString(", ") { (it as? Datum.Text)?.value ?: it.json() }.ifEmpty { stage ?: party ?: office.value }
        // The record carries its parameters and its stage (contracts.md §2.2, Amendment 24): a start carries it again exactly.
        val line = line(now, EVENT to text("fact"), FACT to text(fact.name), SUBJECT to text(subject), VALUE to value.element(), EVIDENCE to text(evidence),
            PARAMS to JsonObject(fact.params.mapValues { it.value.element() }), STAGE to text(stage), keepNull = setOf(STAGE))
        if (first != null) first(line) else write(line, stage)
        val cause = fact.toString()
        record(decision, cause, now, trigger = trigger, stage = stage)
        reaction?.let { carry(it, cause, now, trigger) }
    }

    /**
     * The `fact` record of `list.sections` of [stage], its `cause` the message [id] whose delivery is being written
     * (contracts.md §2.2, Amendment 62) — in the judgement of that delivery, so that no edit of the list comes between the
     * two. An unknown list leaves no record — the journal says why — and what compares with it is unknown in its turn.
     */
    private fun recordTheList(stage: String, id: String, now: String) {
        val fact = FactRef(LIST_SECTIONS, mapOf(STAGE to Datum.Text(stage)))
        val value = facts.observe(fact, stage) ?: return
        write(line(now, EVENT to text("fact"), FACT to text(LIST_SECTIONS), SUBJECT to text(stage), VALUE to value.element(),
            EVIDENCE to text("the list as it stood at the delivery of $id"), PARAMS to JsonObject(fact.params.mapValues { it.value.element() }),
            STAGE to text(stage), CAUSE to text(id)), stage)
    }

    /** What the robots will read for [trigger], when the host is on. */
    private fun hears(engine: Engine, trigger: Trigger): List<Need> = if (robots) engine.hears(folded, trigger) else emptyList()

    /** The robots hear [trigger] — in [state], by default the state now — and what they do is carried, caused by [cause]. */
    private fun hear(trigger: Trigger, cause: String, now: String, stage: String?, state: State = folded) {
        if (!robots) return
        val engine = Engine(rules)
        carry(engine.react(state, trigger, table(engine.hears(state, trigger), stage, now)), cause, now, trigger)
    }

    /**
     * What a robot does (contracts.md §8): a wake is requested at once — `seat.wake` for its own seat, with its role,
     * mode and rule — and a send is carried after the lines being written, through the loop, from the robot's role,
     * `by: robot:<rule>`: in the same judgement, judged in turn.
     */
    private fun carry(reaction: Reaction, cause: String, now: String, trigger: Trigger? = null) {
        // S5.6 T2: a robot's rule kept back by its `wait:` — what it would send or wake waits, in one `held` record each.
        reaction.waits.forEach { wait ->
            writeHold(cause, ROBOT + wait.rule, wait, "what ${wait.rule} of the ${wait.role}'s robot does", rules.engagement.releaseOf(wait.role), trigger?.let(::triggerOf), now)
        }
        // KP S5.5 T3: what the rules that acted spend — a wake of the Retro, of the Reaper, of the TeamLead for a STUCK: line.
        if (reaction.spends.isNotEmpty()) budgets(Engine(rules).spent(folded, reaction.spends, now, zone.id), cause, now)
        reaction.wakes.forEach { wake ->
            request(SEAT_WAKE, cause, Datum.Fields(mapOf(ROLE to Datum.Text(wake.role), MODE to Datum.Text(wake.mode), RULE to Datum.Text(wake.rule))), now)
            // A robot's wake of a scheduled seat's role asks that seat a job (S5.3 T4), in the judgement that requests the wake.
            scheduled().firstOrNull { it.role == wake.role }?.let { seat ->
                ask(seat.seat, cause, promisedFrom(now, seat.job?.promised?.let(::duration)), seat.job?.notes, now)
                // S5.6 T3: the performer keeps the wake until the seat is started (S4.34): a hold the mailroom writes, in the same judgement.
                if (wakeKept(seat.seat)) keepWake(seat.seat, "${seat.seat}'s start (${wake.rule}, ${wake.mode})", now)
            }
        }
        reaction.sends.forEach { send -> carrying += { arrive(Author(send.role, ROBOT + send.rule, false), sendInput(send)) } }
    }

    /** A robot's send as the loop takes it in: its kind, addressee, reply and stage, a subject naming the rule, its args. */
    private fun sendInput(send: kp.engine.RobotSend): JsonObject = buildJsonObject {
        put(KIND, JsonPrimitive(send.kind))
        send.to?.let { put(TO, JsonPrimitive(it)) }
        send.re?.let { put(RE, JsonPrimitive(it)) }
        send.stage?.let { put(STAGE, JsonPrimitive(it)) }
        put(SUBJECT, JsonPrimitive("${send.kind} ($ROBOT${send.rule})"))
        put(ARGS, fields(send.args))
    }

    /**
     * What the robots keep that is let go now (contracts.md §2.2, §8): each robot that holds something is asked, with
     * the facts about the last request its queue handed over; what it lets go is delivered in order, after what the
     * judgement being written already carries — in it.
     */
    private fun letGo() = freed(null, null, now()).forEach { id -> carrying += { release(id) } }

    /** S5.6 T2: a message a robot let go that its rule's `wait:` keeps back is the rule's now — no robot lets it go again. */
    private fun keptByARule(id: String): Boolean = folded.holds.values.any { it.id == id && it.source == WAIT }

    /**
     * What the robots would let go now, in order — with [known], a fact just reported about [stage], read where the
     * robot asks about that stage.
     */
    private fun freed(known: Pair<FactRef, Datum>?, stage: String?, now: String): List<String> {
        if (!robots) return emptyList()
        val engine = Engine(rules)
        return engine.holders(folded).flatMap { asked ->
            val about = asked.job?.let(messages::get)?.stage?.value
            val facts = table(engine.hears(folded, asked), about, now, listOfNotNull(known?.takeIf { about == stage }).toMap())
            engine.react(folded, asked, facts).released.filterNot(::keptByARule)
        }
    }

    /** What the judgement requested, in its order: a declared emit is carried after the lines being written, in the same judgement. */
    private fun effects(decision: Decision, cause: String, now: String, failed: String? = null, stage: String? = null) = decision.effects.forEach { effect ->
        when (effect) {
            is Requested.Emit -> emit(effect, declaredBy(effect), cause, failed?.takeIf { effect.kind == NUDGE }?.let(::cut), stage)
            is Requested.Do -> request(effect.operation, cause, Datum.Fields(effect.with), now)
            is Requested.Report -> Unit
            is Requested.Waits -> declared(effect, cause, now)
        }
    }

    /**
     * What an emit is `by` (contracts.md §2.1): `expiry:<kind>` when a kind's expiry declares it — whether or not that
     * expiry fired a transition — and `effect:T-n` when a transition's effects declare it.
     */
    private fun declaredBy(effect: Requested.Emit): String =
        if (effect.rule in rules.kinds) "$EXPIRY_OF${effect.rule}" else "$EFFECT_OF${effect.rule}"

    /**
     * A deadline passed (contracts.md §4.2): the engine judges the expiry, and its `expired` record says what became of
     * the wait — a new deadline, or null when it is over — and, when the expiry reports to Bora, is that inbox item:
     * `report: bora`, its class, its ticket. Then the transitions it fired and its effects; `notify.bora` for class B.
     */
    private fun expire(id: String, standing: Expired? = null, first: ((JsonObject) -> Unit)? = null) {
        val now = now()
        if (solving == null) solving = id to OFFICE
        val engine = Engine(rules)
        val trigger = Trigger.Expiry(id)
        val decision = engine.judge(folded, trigger, table(engine, trigger, messages[id]?.stage?.value, now))
        val report = decision.effects.filterIsInstance<Requested.Report>().firstOrNull()
        // Carried again, the `expired` line on the log stands: its ticket is the one it raised.
        val ticket = if (standing != null) standing.ticket?.longValueExact() else (writer.last + 1).takeIf { decision.waitsForBora }
        val line = line(now, EVENT to text("expired"), ID to text(id), RULE to text(decision.rule), REPORT to text(report?.to),
            CLASS to text(report?.messageClass?.name), TICKET to ticket?.let(::JsonPrimitive), DEADLINE to text(decision.deadline), keepNull = setOf(DEADLINE))
        if (first != null) first(line) else write(line)
        record(decision, id, now, trigger = trigger)
        if (ticket != null && report?.messageClass == MessageClass.B) notify(ticket, id, now)
        hear(trigger, id, now, messages[id]?.stage?.value)
    }

    /**
     * What a judgement of a result or an expiry decided: its transitions and its effects, caused by [cause]. [failed]: the
     * reason of an operation's result `failed` that is being judged — what a `nudge` its arrows emit carries as its body.
     */
    private fun record(decision: Decision, cause: String, now: String, failed: String? = null, trigger: Trigger? = null, stage: String? = null) {
        // S5.6 T2 (architecture.md §10.2, source 1): kept back by a `wait:` — nothing of the rule is done, and one `held` record says what waits.
        if (decision.outcome == Outcome.HOLD) return hold(decision, trigger, cause, now)
        transitions(decision, cause, now)
        budgets(decision.budgets, cause, now)
        effects(decision, cause, now, failed, stage)
    }

    /**
     * A message the rules make the mailroom send (`engagement.yaml:mailroom_declared_effects`): from `mailroom`, [by]
     * the rule that declared it, in reply to the message that caused it — its stage, its thread — and judged like any
     * other, once the lines of the judgement that requested it are written. A `nudge` an arrow emits on an operation's result
     * `failed` carries that operation's reason as its [body] (S4.28 T4, contracts.md §2 "For S4.28", Amendment 108), cut as a
     * failure's lines are ([cut]): `T-102`'s seat reads why the revert failed.
     */
    private fun emit(effect: Requested.Emit, by: String, cause: String, body: String? = null, stage: String? = null) {
        // KP S6.7 T8: an arrow heard on a reported fact has no message to answer — its emit is about the fact's stage, a thread of its own.
        val answers = stage == null || messages[cause] != null
        val input = buildJsonObject {
            put(KIND, JsonPrimitive(effect.kind))
            effect.to?.let { put(TO, JsonPrimitive(it)) }
            if (answers) put(RE, JsonPrimitive(cause)) else put(STAGE, JsonPrimitive(stage))
            put(SUBJECT, JsonPrimitive("${effect.kind} ($by)"))
            body?.let { put(BODY, JsonPrimitive(it)) }
            if (answers) put(POINTERS, texts(listOf("mail:$cause")))
            put(ARGS, fields(effect.args))
        }
        carrying += { arrive(Author(MAILROOM, by, false), input) }
    }

    /**
     * Whom a message is delivered to: its addressee, then the kind's cc — a party as it is; a role or a seat as the
     * seat the world names for it in the message's stage (`seat.name`), or as written when none is named.
     */
    private fun addressees(message: Message): List<String> {
        fun seat(party: String): String = if (party in PARTIES) party
            else (facts.observe(FactRef(SEAT_NAME, mapOf(OF to Datum.Text(party))), message.stage?.value) as? Datum.Text)?.value ?: party
        return (listOf(message.to.value) + message.cc.orEmpty().map { it.value }).map(::seat).distinct()
    }

    /** `notify.bora` for a class-B item in Bora's inbox (contracts.md §4.4), requested for its ticket. */
    private fun notify(ticket: Long, item: String, now: String) =
        request(NOTIFY_BORA, "#$ticket", Datum.Fields(mapOf(TICKET to Datum.of(ticket), ITEM to Datum.Text(item))), now)

    // ---- operations (contracts.md §7)

    /** Writes the request, and performs it only once its judgement is on disk — closed by its `judged` line. */
    private fun request(operation: String, cause: String, with: Datum.Fields, now: String) {
        // KP S5.5 T9: a wake names what its turn is booked to — the kind of its cause; a robot's own seat woken, by its role.
        if (operation == SEAT_WAKE) {
            (with.fields[SEAT] as? Datum.Text)?.value?.let { seat -> messages[cause]?.kind?.let { wokeBy[seat] = it } }
            (with.fields[ROLE] as? Datum.Text)?.value?.takeIf { SEAT !in with.fields }?.let { role -> wokeBy[ROLE_OF + role] = ROBOTS_WAKE }
        }
        write(line(now, EVENT to text("op"), OP to text(operation), PHASE to text(REQUESTED), CAUSE to text(cause),
            WITH to with.takeIf { it.fields.isNotEmpty() }?.element()))
        world += { perform(OperationRequest(operation, cause, with)) }
    }

    /**
     * Hands the request to the performer once; a result it gives twice is taken once. A wake of a seat — `seat.wake`
     * with a `seat` — is the seats' to perform: the seat is prompted with the message that is its cause. A robot's own
     * seat woken in a mode is the performer's (S4.6).
     *
     * Outside the lock (contracts.md §7, Amendment 36): the operation begins once the judgement that requested it is on
     * disk — this runs only then — and the lock is free, on a lane of its own: its seat's, when it names one, else the
     * checkout the performer says it works on. The next operation of that lane begins once its result is judged. A
     * performer that throws has failed. A seat's re-seat has a lane of its own beside the seat's (S4.27 T4, Amendment 106): a
     * wake held — a prompt that waits to be sent — does not make it wait; the re-seat goes first. Every other operation of a
     * seat — its start, wakes, compaction, cancel, kill, retire — is on the seat's lane, in the order requested.
     */
    private fun perform(request: OperationRequest) {
        val seat = (request.with.fields[SEAT] as? Datum.Text)?.value
        val woken = seat?.takeIf { request.operation == SEAT_WAKE }
        val message = request.cause.let(messages::get)
        val lane = seat?.let { if (request.operation == SEAT_RESEAT) "$RESEAT_LANE $it" else "$SEAT $it" } ?: runCatching { operations.on(request) }.getOrNull()?.let { "$CHECKOUT $it" }
        lanes.hand(lane) { ended ->
            val answered = AtomicBoolean(false)
            val answer: (OperationResult) -> Unit = { result ->
                if (answered.compareAndSet(false, true)) lanes.answering {
                    try {
                        finished(request, result)
                    } finally {
                        ended()
                    }
                }
            }
            // It begins once the lock is free: the judgement that requested it, and the drain that handed it over, are done.
            synchronized(this) {}
            if (closed) return@hand
            try {
                if (woken != null && message != null) answer(deliveries.prompt(woken, message)) else operations.perform(request, answer)
            } catch (error: Exception) {
                answer(OperationResult.Failed("${request.operation} failed: ${error.message ?: error.javaClass.simpleName}"))
            }
        }
    }

    /** A result — now, from inside [perform], or later, from the performer's own thread — arrives: it is judged in its turn. */
    private fun finished(request: OperationRequest, result: OperationResult) {
        synchronized(this) {
            if (closed) return
            arrivals += "the result of ${request.operation} for ${request.cause}" to { complete(request, result) }
            drain()
        }
        resulted()
    }

    /**
     * The result's record, then the result as a trigger for the engine (contracts.md §4.1, `on: op-result`): what it fires
     * is recorded as caused by the request. An operation that starts or re-seats a seat names it in its result.
     */
    private fun complete(request: OperationRequest, result: OperationResult, first: (JsonObject) -> Unit = { write(it) }) {
        val now = now()
        // S5.6 T4: a performer that waits gives no result — the request stays in flight — and what waits is one `held` of the source `waiting`.
        if (result is OperationResult.Waiting) return waiting(request, result.on, now)
        if (solving == null) solving = request.cause to OFFICE
        // S5.6 T7: the result of an operation that waited lets its hold go, before the result is written.
        folded.holds.values.firstOrNull { it.source == WAITING && it.id == request.cause && it.by == request.operation }?.let { waited ->
            released(waited, now, solved = OFFICE)
        }
        // A wake's result names its seat as its request does (contracts.md §4.4, Amendment 28): two wakes of one message end apart.
        val wakes = (request.with.fields[SEAT] as? Datum.Text)?.takeIf { request.operation == SEAT_WAKE }?.let { Datum.Fields(mapOf(SEAT to it)).element() }
        first(when (result) {
            is OperationResult.Ok -> line(now, EVENT to text("op"), OP to text(request.operation), PHASE to text(OK), CAUSE to text(request.cause),
                WITH to wakes, RESULT to seated(request, result.result).takeIf { it.fields.isNotEmpty() }?.element())
            is OperationResult.Failed -> line(now, EVENT to text("op"), OP to text(request.operation), PHASE to text(FAILED), CAUSE to text(request.cause),
                WITH to wakes, REASON to text(result.reason))
        })
        // S5.17 T3: a failed operation's reason is what its result gives the rules, as `{trigger: reason}`.
        val returned = when (result) {
            is OperationResult.Ok -> seated(request, result.result)
            is OperationResult.Failed -> Datum.Fields(mapOf(REASON to Datum.Text(result.reason)))
        }
        // A seat woken with a message has seen it (contracts.md §2.2, `read`): its `read` record follows the wake's `ok`.
        val woken = (request.with.fields[SEAT] as? Datum.Text)?.value?.takeIf { request.operation == SEAT_WAKE && result is OperationResult.Ok }
        if (woken != null && request.cause in folded.unread(woken)) write(line(now, EVENT to text("read"), SEAT to text(woken), IDS to texts(listOf(request.cause))))
        val trigger = Trigger.Result(request.cause, request.operation, result is OperationResult.Ok, request.with, returned)
        val engine = Engine(rules)
        val stage = messages[request.cause]?.stage?.value
        record(engine.judge(folded, trigger, table(engine, trigger, stage, now)), request.cause, now, (result as? OperationResult.Failed)?.reason, trigger)
        hear(trigger, request.cause, now, stage)
        // S5.6 T7: a wake the mailroom kept for a seat is let go when the seat is started — who asked the start solved it — and closed
        // when it is retired or killed: what it waited for can no longer come true.
        (returned.fields[SEAT] as? Datum.Text)?.value?.takeIf { result is OperationResult.Ok }?.let { seat ->
            val kept = folded.holds.values.firstOrNull { it.id == seat && it.source == KEPT && it.by == MAILROOM }
            when {
                kept == null -> Unit
                request.operation in SEATING -> released(kept, now, solved = messages[request.cause]?.from?.value ?: OFFICE)
                request.operation in ENDS_A_SEAT -> released(kept, now, solved = null, reason = "$seat ended by ${request.operation}")
            }
        }
        // KP S5.8 T7 (D-422): a settings write's commit is the switch — once its `ok` is on disk, the rules are read again at it.
        if (request.operation == kp.engine.SETTINGS_WRITE && result is OperationResult.Ok) world += { settingsWritten?.invoke() ?: reload() }
        // A seat still idle after it was prompted — one whose turn ends at once — is woken with its next unread message.
        woken?.let(::wakeOldest)
        // A seat whose start ended `ok` with unread mail — delivered to it, or to its role, before it was started — is woken
        // with the oldest, as after a turn's end (contracts.md §4.4, Amendment 49): a start sends no prompt of its own.
        (returned.fields[SEAT] as? Datum.Text)?.value?.takeIf { request.operation == SEAT_START && result is OperationResult.Ok }?.let(::wakeOldest)
    }

    /**
     * At start, each operation the fold says is in flight — requested, with no result — is recorded `failed` with the
     * reason `interrupted` and judged as that result (contracts.md §4.4, §7). It is not performed again: a retry is
     * another firing of its kind. The one exception (Amendment 104): a result the performer tells from what the operation
     * left ([Operations.ended]) — `office.swap`'s — is recorded in its place, and judged as any result.
     */
    private fun interrupted(flights: List<InFlight>) = flights.forEach { flight ->
        val request = OperationRequest(flight.op, flight.cause, flight.with)
        // What it left on disk is said, and touched by nothing (contracts.md §7, Amendment 36).
        runCatching { operations.left(request) }.onFailure { journal("${flight.op} for ${flight.cause} was interrupted; what it left could not be read: ${it.message}") }
            .getOrNull()?.let { journal("${flight.op} for ${flight.cause} was interrupted: $it") }
        val ended = runCatching { operations.ended(request) }.onFailure { journal("${flight.op} for ${flight.cause}: its result could not be read: ${it.message}") }.getOrNull()
        ended?.let { journal("${flight.op} for ${flight.cause} ended while the daemon was gone: ${if (it is OperationResult.Failed) "failed — ${it.reason}" else "ok"}") }
        judged { complete(request, ended ?: OperationResult.Failed(INTERRUPTED)) }
    }

    // ---- a start (contracts.md §3, Amendments 23 and 24)

    /**
     * The start's `rules` record, and the judgement the log ends in that no `judged` line closes — what a stop in the
     * middle of writing it left. With none, the `rules` record is a judgement of its own. Otherwise that judgement gets
     * a `voided` record, from its first line to the last on disk: its other lines count for nothing. The `rules` record
     * follows it, in the judgement it opens, and its first line stands and is carried again there, as if it had just
     * arrived — a message, an operation's result, an expiry, a fact — judged under the rules that record names. A first
     * line that was lost, or one that is no arrival (a `rules` or `read` record, a request), has nothing more to carry.
     * Returns the operations in flight once the `voided` record is written — a standing request among them, a request
     * a standing result ended not — before the judgement it opens requests any: those the start records `failed`,
     * `interrupted` (contracts.md §7).
     */
    private fun unfinished(lines: List<LogLine>, first: Long): List<InFlight> {
        if (folded.opened == null) return folded.operations.also { judged { recordRules() } }
        val standing = folded.unjudged.firstOrNull()?.takeIf { folded.opened == first }
        val voided = line(now(), EVENT to text("voided"), FIRST to JsonPrimitive(first), LAST to JsonPrimitive(writer.last))
        // The `voided` record goes to its first line's file, and so does the `judged` that closes the judgement it opens.
        val stage = standing?.let { line -> lines.firstOrNull { it.entry === line }?.stage }
        var flights = emptyList<InFlight>()
        val stand: (JsonObject) -> Unit = {
            write(voided, stage)
            // Nothing may come before the `voided` record in the judgement it opens; the `rules` record comes before what it carries again.
            recordRules()
            flights = folded.operations
        }
        judged {
            when (standing) {
                is Message -> arrived(standing, now()) { stand(it) }
                is Op -> if (standing.phase == REQUESTED) stand(voided) else {
                    // Paired as the fold pairs it: by its seat, or — naming none — with a request that names none first.
                    val mine = folded.operations.filter { it.op == standing.op && it.cause == standing.cause }
                    val seat = standing.with?.get(SEAT)
                    val flight = if (seat != null) mine.firstOrNull { it.with.fields[SEAT]?.element() == seat } else mine.firstOrNull { SEAT !in it.with.fields } ?: mine.firstOrNull()
                    val with = flight?.with ?: Datum.Fields(emptyMap())
                    val returned = (Datum.of(standing.plain()[RESULT] ?: emptyMap<String, Any?>()) as? Datum.Fields) ?: Datum.Fields(emptyMap())
                    complete(OperationRequest(standing.op, standing.cause, with),
                        if (standing.phase == OK) OperationResult.Ok(returned) else OperationResult.Failed(standing.reason ?: INTERRUPTED)) { stand(it) }
                }
                is Expired -> expire(standing.id, standing) { stand(it) }
                is Fact -> {
                    val (ref, about) = carriedFact(standing, stage)
                    fact(ref, Datum.of(standing.plain()[VALUE]), about, standing.evidence) { stand(it) }
                }
                else -> stand(voided)
            }
        }
        return flights
    }

    /**
     * A `fact` record read back as the fact that changed: the parameters and the stage it carries (contracts.md §2.2,
     * Amendment 24) — a record written before them names neither, and is about the stage whose file it is in.
     */
    private fun carriedFact(record: Fact, file: String?): Pair<FactRef, String?> {
        val params = (record.plain()[PARAMS] as? Map<*, *>).orEmpty().entries.associate { (name, value) -> name as String to Datum.of(value) }
        return FactRef(record.fact, params) to (record.stage ?: file)
    }

    /** `seat.start` and `seat.reseat` are `ok(seat)` (contracts.md §4.4, Amendment 13): the result names the seat, the one it was asked for when the performer did not. */
    private fun seated(request: OperationRequest, result: Datum.Fields): Datum.Fields {
        val seat = request.with.fields[SEAT]
        return if (request.operation !in SEATING || seat == null || SEAT in result.fields) result else Datum.Fields(result.fields + (SEAT to seat))
    }

    /**
     * One judgement (contracts.md §3, Amendment 23): [arrival] writes its first line and what it decides; then what it
     * carries — the messages the rules and the robots send in answer, each judged in turn, and what the robots let go —
     * until nothing is left; then the `judged` line, and the lines reach the disk together. An arrival that writes
     * nothing makes no judgement.
     */
    private fun <T> judged(arrival: () -> T): T {
        check(!judging) { "a judgement is being written" }
        judging = true
        solving = null
        movedSeatOrStage = false
        closedAJob = false
        val before = folded
        val worldBefore = world.size
        added.clear()
        try {
            val result = arrival()
            if (judgement != null) {
                while (true) {
                    if (carrying.isEmpty()) letGo()
                    if (carrying.isEmpty() && tryAgain()) continue
                    if (carrying.isEmpty()) break
                    carrying.removeFirst()()
                }
                val judged = judgement!!.close(now())
                judgement = null
                take(listOf(judged))
                // S5.6 T7: an operation whose performer waits is tried once more after a judgement that wrote anything.
                folded.holds.values.filter { it.source == WAITING }.forEach { waiting -> world += { retry(waiting) } }
                if (movedSeatOrStage) world += moved
                if (closedAJob) world += jobClosed
            }
            return result
        } catch (error: Throwable) {
            // A judgement that cannot be finished writes no line (contracts.md §3, Amendment 25): its lines are dropped,
            // and with them all it added — to the state, which is the fold of what is on disk again, to what it carried
            // and to what it would have done. The next arrival begins a judgement of its own; the sender is answered
            // with the error, which the daemon's journal shows.
            judgement?.takeIf { it.isOpen }?.abandon()
            judgement = null
            writer.spentFrom?.takeIf { !toldSpent }?.let { from -> toldSpent = true; spent(from, error) }
            carrying.clear()
            while (world.size > worldBefore) world.removeLast()
            added.forEach { (seat, id) -> if (seat == null) messages.remove(id) else addressed[seat]?.let { ids -> ids.removeAt(ids.lastIndexOf(id)) } }
            folded = before
            throw error
        } finally {
            added.clear()
            judging = false
        }
    }

    /**
     * An arrival that has no sender — a result, an expiry, a fact — judged: when its judgement cannot be finished, it
     * goes to the journal and to no caller (contracts.md §3, Amendment 29). A sender is answered for its own message
     * only — not with the error of a result its message's drain judged.
     */
    private fun unanswered(what: String, judge: () -> Unit) = try {
        judge()
    } catch (error: Exception) {
        journal("$what could not be judged, and nothing of it was written: ${error.message ?: error.javaClass.simpleName}")
    }

    /**
     * Turns to the world once the judgements are on disk: performs what they requested and wakes whom they woke, in
     * order; then judges each result that arrived, a judgement of its own; until nothing is left.
     */
    private fun drain() {
        if (draining) return
        draining = true
        try {
            while (!closed) {
                when {
                    world.isNotEmpty() -> world.removeFirst()()
                    arrivals.isNotEmpty() -> arrivals.removeFirst().let { (what, arrival) -> unanswered(what) { judged(arrival) } }
                    else -> break
                }
            }
        } finally {
            draining = false
        }
    }

    /**
     * The message as the mailroom writes it (contracts.md §2.1): from the input only what a sender supplies — `kind`,
     * `to`, `stage`, `subject`, `body`, `pointers`, `args`, `re` and (KP S5.10) `under`; `id`, `thread`, `at`, `created`, `from`, `by` and
     * `signed` set here. A reply's thread, stage and addressee default to the message it answers'. An addressee that
     * cannot be resolved — a `to`, the sender's or a seat kind's `args.seat`, that is not a string naming a party; a
     * `{re: from}` kind with no known `re`; a seat kind with no seat — is written `to: mailroom`, and the judgement
     * refuses it: nothing is thrown at a sender (contracts.md §3).
     */
    private fun compose(author: Author, input: JsonObject, now: String): Message {
        fun field(name: String) = input[name]?.takeIf { it !is kotlinx.serialization.json.JsonNull }
        fun string(name: String) = field(name)?.jsonPrimitive?.contentOrNull
        val kind = requireNotNull(string(KIND)) { "a message names its kind" }
        val seq = writer.last + 1
        val id = "m-${office.value}-%06d".format(seq)
        val re = string(RE)?.let(messages::get)
        val args = field(ARGS)?.jsonObject
        val declared = rules.kinds[kind]
        val to = partyName(field(TO) ?: declared?.to?.let { destination ->
            when (destination) {
                is Destination.Parties -> JsonPrimitive(destination.names.first())
                is Destination.Reply -> re?.from?.value?.let(::JsonPrimitive)
                Destination.AnySeat -> args?.get(SEAT)
                Destination.Manager -> rules.engagement.managerOf(author.from)?.let(::JsonPrimitive)
            }
        }) ?: MAILROOM
        val subject = string(SUBJECT) ?: re?.subject?.let { "re: $it".take(SUBJECT_LIMIT) } ?: kind
        return Message.read(line(now,
            ID to text(id), THREAD to text(re?.thread?.value ?: id), RE to field(RE), FROM to text(author.from), TO to text(to),
            CC to declared?.cc?.takeIf { it.isNotEmpty() }?.let(::texts), KIND to text(kind), STAGE to (field(STAGE) ?: re?.stage?.value?.let(::text)),
            SUBJECT to text(subject), BODY to field(BODY), POINTERS to field(POINTERS)?.jsonArray, ARGS to args, CREATED to text(now),
            SIGNED to JsonPrimitive(true).takeIf { author.signed }, BY to text(author.by),
            // KP S5.10 T5 (D-432): the delegation a sender names — the Deputy's act for the Admin is under it; the judgement decides.
            UNDER to field(UNDER),
        ).let { JsonObject(it + (SEQ to JsonPrimitive(seq))) })
    }

    /** The facts the engine names for [trigger], collected — `now` from the clock, the others from the world. */
    private fun table(engine: Engine, trigger: Trigger, stage: String?, now: String): Facts = table(engine.needs(folded, trigger), stage, now)

    /** [needs] collected: what is [known] already, `now` from the clock, the others from the world about [stage]. */
    private fun table(needs: List<Need>, stage: String?, now: String, known: Map<FactRef, Datum> = emptyMap()): Facts =
        Facts.read(needs) { fact ->
            (known[fact] ?: reported(fact, known) ?: if (fact.name == NOW) Datum.Text(now) else if (fact.name == CLOCK_ZONE) Datum.Text(zone.id)
            // KP S5.8 T12: the company's local day of now, given as now is.
            else if (fact.name == CLOCK_TODAY) Datum.Text(Engine(rules).day(now, zone.id))
            // KP S6.7 T5: a ruling-request's lines to type, read against the office's commands and the rules in force.
            else if (fact.name == LINES_UNKNOWN) Datum.Text(TicketLines(rules, folded).unknown(
                (fact.params[LINES] as? Datum.Items)?.items.orEmpty().mapNotNull { (it as? Datum.Text)?.value },
                (fact.params[STAGE] as? Datum.Text)?.value ?: stage))
            else null)?.let { kp.engine.FactAnswer(it) }
                // KP S6.7 T1: the world's answer with its cause, when it could not read the fact.
                ?: if (unaskable(fact, stage)) kp.engine.FactAnswer(null) else facts.read(fact, stage)
        }

    /**
     * S4.27 T3 (contracts.md §7 "For S4.27", Amendment 106): [fact] asked about no stage, where a parameter the vocabulary
     * declares for it is one only a stage gives — `stage`, `phase`, `effort` (Amendment 32) — and the ask leaves it out. It
     * cannot be read: it is unknown, as the world would answer, and the world is not asked — nothing is journalled. S4.28 T5
     * (Amendment 108): the robots' needs are now collected only for the rules that hear the trigger ([Engine.hears]), so the
     * asks that made it — `stage.cut_at`, `plan.last_stage_exited` and `plan.proposable` at every start — are no longer made.
     * It stays: an active robot's `active_when`, a rule a rule edit adds that hears a report about no stage, and the guard's
     * own needs still reach here, and the world asked about no stage for a stage's fact answers unknown with a journal line.
     */
    private fun unaskable(fact: FactRef, stage: String?): Boolean =
        stage == null && declared(fact.name).any { it in FROM_A_STAGE && it !in fact.params }

    /** The parameters the vocabulary declares for [fact], as `rules/vocabulary.yaml` writes them ([declaredParameters], #154). */
    private fun declared(fact: String): List<String> = declaredParameters(rules.vocabulary.facts[fact]?.params.orEmpty())

    /**
     * A fact reported, asked again by a rule it triggers with parameters left out (S4.13, Amendment 70: `TL-1` asks
     * `plan.proposable` with no `effort`, and the report is about no stage to take it from): the reported value, when every
     * parameter the rule gives is the report's own.
     */
    private fun reported(fact: FactRef, known: Map<FactRef, Datum>): Datum? = known.entries.firstOrNull { (ref, _) ->
        ref.name == fact.name && fact.params.size < ref.params.size && fact.params.all { (name, value) -> ref.params[name] == value }
    }?.value

    /**
     * One `transition` record per machine the decision moves, caused by [cause]. A move of Bora's presence is heard by
     * the robots as they were before it (contracts.md §8 `{presence: …}`: the Deputy hears Bora's return).
     */
    private fun transitions(decision: Decision, cause: String, now: String) = decision.moves.forEach { move ->
        val before = folded
        write(line(now, EVENT to text("transition"), MACHINE to text(move.machine), SUBJECT to text(move.subject), FROM to text(move.from),
            TO to text(move.to), RULE to text(move.rule), CAUSE to text(cause), COUNTED to counted(move.counted)))
        if (move.machine == PRESENCE) hear(Trigger.Presence(move.to), cause, now, null, before)
        if (move.machine == STAGE || move.machine == SEAT) movedSeatOrStage = true
    }

    /**
     * KP S5.5 T2 (contracts.md §2.2 "For S5.5", Amendment 131): one `budget` record for each of [spent], caused by [cause] — what the
     * judgement spent, moved, started again or booked, with what it saw. They change no outcome.
     */
    private fun budgets(spent: List<Spent>, cause: String, now: String) = spent.forEach { entry ->
        write(line(now, EVENT to text(BUDGET_EVENT), BUDGET_FIELD to text(entry.budget), SUBJECT to text(entry.subject), OWNER to text(entry.owner),
            CEILING to entry.ceiling?.let(::JsonPrimitive), LEFT to entry.left?.let(::JsonPrimitive), LIGHT to JsonPrimitive(entry.light), DAY to text(entry.day),
            SPENT to entry.spent.takeIf { it != 0L }?.let(::JsonPrimitive), MOVED to entry.moved.takeIf { it != 0L }?.let(::JsonPrimitive),
            WITH to entry.with?.let { (budget, subject) -> buildJsonObject { put(BUDGET_FIELD, JsonPrimitive(budget)); put(SUBJECT, JsonPrimitive(subject)) } },
            RESET to JsonPrimitive(true).takeIf { entry.reset }, TOKENS to entry.tokens?.let(::JsonPrimitive), RULE to text(entry.rule), CAUSE to text(cause),
            keepNull = setOf(CEILING, LEFT)))
        if (entry.lit) lit(entry, cause)
        out(entry, cause)
    }

    /**
     * KP S5.9 T6 (architecture.md §10.12): a phase's budget that ran out in this judgement — some left before it, none after — or that
     * the Admin's units brought back above nothing: the fact `budget.out`, true or false, reported with the phase. The rules answer it:
     * the phase stops (PHASE-07), or opens again (PHASE-08). Any other budget reports nothing.
     */
    private fun out(entry: Spent, cause: String) {
        if (rules.engagement.budgets[entry.budget]?.per != kp.rules.BudgetScope.PHASE) return
        val after = entry.left ?: return
        val before = after + entry.spent - entry.moved
        val value = when {
            before > 0 && after <= 0 -> true
            before <= 0 && after > 0 -> false
            else -> return
        }
        val params = mapOf(BUDGET_FIELD to Datum.Text(entry.budget), SUBJECT to Datum.Text(entry.subject), PHASE_FIELD to Datum.Text(entry.subject),
            OWNER to Datum.Text(entry.owner))
        fact(FactRef(BUDGET_OUT, params), Datum.Bool(value), messages[cause]?.stage?.value,
            if (value) "${entry.budget} of ${entry.subject} ran out: ${entry.left} of ${entry.ceiling} left" else "${entry.budget} of ${entry.subject} is back: ${entry.left} of ${entry.ceiling} left",
            always = true)
    }

    /**
     * KP S5.5 T5 (D-416): a budget's light went on in this judgement — off before it, on after: the fact `budget.lit`, reported once, with
     * whose the budget is, what is left of what it may spend and the line that adds to it. The rules answer it (POOL-25); a judgement
     * after it, the light still on, reports nothing.
     */
    private fun lit(entry: Spent, cause: String) {
        val line = "sudo kp budget ${entry.budget} +1" + (entry.subject.takeIf { it != kp.engine.OFFICE_SUBJECT }?.let { " $it" } ?: "")
        val params = mapOf(BUDGET_FIELD to Datum.Text(entry.budget), SUBJECT to Datum.Text(entry.subject), OWNER to Datum.Text(entry.owner),
            LEFT to Datum.Number(java.math.BigDecimal.valueOf(entry.left ?: 0L)), CEILING to Datum.Number(java.math.BigDecimal.valueOf(entry.ceiling ?: 0L)),
            LINE_TO_TYPE to Datum.Text(line))
        fact(FactRef(BUDGET_LIT, params), Datum.Bool(true), messages[cause]?.stage?.value,
            "the light of ${entry.budget} for ${entry.subject} went on: ${entry.left} of ${entry.ceiling} left", always = true)
    }

    // ---- the log

    /**
     * Adds one line to the judgement being written — for the file of the stage it is about, a message to its own, or
     * the office's file when it is about no stage, or its stage's file is closed (contracts.md §3: the writer's to
     * place); then folds it. Closing a file takes nothing out of the state. The line reaches the disk with its
     * judgement's `judged` line, and nothing is acted on before.
     */
    private fun write(draft: JsonObject, about: String? = if (draft[KIND] != null) null else about(draft)): Envelope {
        check(judging) { "a line is written in a judgement" }
        val expected = writer.last + 1
        val stage = about?.let(::StageId)
        val written = (judgement ?: writer.judgement().also { judgement = it }).add(draft, stage)
        check(written.seq.longValueExact() == expected) { "the log gave seq ${written.seq}, not $expected" }
        take(listOf(written))
        return written
    }

    /** The stage a record is about (contracts.md §3): its message's, its subject's for a stage-like machine; none for seats, phases, presence, rules, reads. */
    private fun about(record: JsonObject): String? {
        fun field(name: String) = record[name]?.jsonPrimitive?.contentOrNull
        fun stageOf(id: String?) = id?.let(messages::get)?.stage?.value
        return when (field(EVENT)) {
            "delivered", "refused", "held", "expired" -> stageOf(field(ID))
            "op", "budget" -> stageOf(field(CAUSE))
            "transition" -> when (field(MACHINE)) {
                "stage" -> field(SUBJECT)
                "found" -> field(SUBJECT)?.substringBefore('#')
                "flag" -> stageOf(field(SUBJECT))
                else -> null
            }
            else -> null
        }
    }

    /**
     * Folds [lines] into the state and keeps their messages, and to whom each was delivered. The mailroom's own lines
     * count as it writes them ([asWritten]): its next decision in the judgement reads them. The log read at a start-up
     * is folded as any reader folds it — whole judgements only — and what it leaves open is the start's to settle.
     */
    private fun take(lines: List<Envelope>, asWritten: Boolean = true, counts: (Envelope) -> Boolean = { true }) {
        lines.forEach { line ->
            if (line is Message && messages.put(line.id.value, line) == null && judging) added += null to line.id.value
            if (line is Delivered && counts(line)) line.to.forEach { seat ->
                addressed.getOrPut(seat, ::ArrayList) += line.id
                if (judging) added += seat to line.id
            }
        }
        folded = fold(lines, folded).let { if (asWritten) it.settled() else it }
    }

    private fun now(): String = clock.now().truncatedTo(ChronoUnit.SECONDS).toString()

    companion object {
        /**
         * Opens the log, folds it, puts the rules in force and records what start-up records (contracts.md §2.2, §4.4).
         * The writer reaches the disk through [disk]. [whenFolded] is told the mailroom once the log is folded and the rules
         * are in force, before the start carries anything again: what reads the fold reads it from then on (contracts.md
         * §4.4, Amendment 34). [resulted] is told each time an operation's result has been judged: it arrives from the
         * operation's own thread (Amendment 36), not through a way in whose caller signals. [moved] is told after each
         * judgement that moved a seat or a stage (Amendment 45). [spent] is told once when a judgement's lines could not all be
         * written (S4.18 T4, Amendment 87).
         */
        fun start(
            project: Path, office: OfficeId, rules: RuleTexts, facts: FactSource, operations: Operations, deliveries: Deliveries, clock: Clock,
            robots: Boolean = false, disk: Channels = Channels.files, journal: (String) -> Unit = { System.err.println(it) },
            resulted: () -> Unit = {}, moved: () -> Unit = {}, spent: (from: Long, error: Throwable) -> Unit = { _, _ -> },
            jobClosed: () -> Unit = {}, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), settingsWritten: (() -> Unit)? = null,
            whenFolded: (Mailroom) -> Unit = {},
        ): Mailroom {
            val writer = LogWriter.open(project, office, disk)
            try {
                val read = LogReader(project, office).read()
                if (read.problems.isNotEmpty()) throw MailroomRefusal("the log has problems:\n" + read.problems.joinToString("\n"))
                // One line at every start, also when nothing was passed over (KP S5.2 T2): a known record mistaken for an unknown
                // one by a later stage's typo is counted for nothing in every cap and budget, and this line is its only alarm.
                journal("the log at the start: ${read.passedOver}")
                // KP S5.8 T2: the settings at the commits the log names, before the start folds it.
                val texts = rules.read(kp.engine.settingsWritten(read.lines.map { it.entry }))
                val (inForce, loaded) = InForce.load(texts)
                if (inForce == null) throw MailroomRefusal("the rules are not valid:\n" + loaded.problems.joinToString("\n"))
                // Under the mailroom's lock, as every other step: a performer that answers from its own thread while the
                // start is carrying its queue waits for it (issue #21).
                return Mailroom(office, facts, operations, deliveries, clock, writer, rules, inForce, robots, journal, resulted, moved, spent, jobClosed, zone, settingsWritten).apply {
                    synchronized(this) {
                        readAt = texts as? ReadAt
                        val entries = read.lines.map { it.entry }
                        // The judgement the log ends in begins after the last `judged` line — at the `voided` record after it, when
                        // a start that carried a first line again was stopped too. What counts for nothing: the lines a `voided`
                        // record lets go, and those of the judgement this start voids but its first.
                        val lastJudged = entries.filterIsInstance<Judged>().maxOfOrNull { it.seq.longValueExact() } ?: 0L
                        val first = entries.filterIsInstance<Voided>().lastOrNull { it.seq.longValueExact() > lastJudged }?.seq?.longValueExact() ?: (lastJudged + 1)
                        val voided = entries.filterIsInstance<Voided>().map { (it.first + 1)..it.last } + listOf((first + 1)..writer.last)
                        take(entries, asWritten = false) { line -> voided.none { line.seq.longValueExact() in it } }
                        whenFolded(this)
                        val flights = unfinished(read.lines, first)
                        interrupted(flights.filter { flight -> folded.operations.any { it === flight } })
                        drain()
                        // A start wakes no one again (contracts.md §4.4); a live seat idle with unread mail is woken with the oldest.
                        deliveries.live().sorted().forEach { seat -> idle(seat) }
                    }
                }
            } catch (error: Throwable) {
                writer.close()
                throw error
            }
        }
    }
}

/** A time the log writes (`at`, `deadline`), as an instant. */
private fun instant(at: String): Instant = utc(at).toInstant(ZoneOffset.UTC)

/** [element] as a message's `to` writes it (contracts.md §2.1) — a string naming a party; null when it is no such string. */
private fun partyName(element: JsonElement?): String? =
    (element as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content?.takeIf { runCatching { Party(it) }.isSuccess }

private const val BORA = "bora"
private const val MAILROOM = "mailroom"
/** How long [Mailroom.settle] waits by default. */
private const val SETTLE_MILLIS = 60_000L
/** The lane of an operation on a checkout, beside a seat's (contracts.md §7, Amendment 36). */
private const val CHECKOUT = "checkout"
/** The parameters a message's stage gives a fact its rule leaves them out of (contracts.md §4.4, Amendment 32). */
private val FROM_A_STAGE = setOf("stage", "phase", "effort")
/** A parameter's name as the vocabulary declares it. */
/** An item of a fact's `params` that declares a parameter: its name — after `optional`, if so — and what describes it, in parentheses. */
private val PARAMETER = Regex("^(?:optional )?([a-z_]+)(?: \\(.*\\))?$")

/**
 * The parameters a fact's `params` declares, as `rules/vocabulary.yaml` writes them (S4.28 T5, #154): its items, split at the
 * commas and semicolons that are not inside parentheses; an item is a name — after `optional`, if so — and, in parentheses,
 * what describes it, which declares nothing; an item of prose (`or a list of stages`, `seat or role-in-stage`, `—`) declares
 * none. `log.count`'s are `kind`, `scope`, `where`, `window` and `since` — not the `phase` its scope's words name.
 */
internal fun declaredParameters(params: String): List<String> {
    val items = mutableListOf<String>()
    val item = StringBuilder()
    var depth = 0
    for (c in params) {
        when {
            c == '(' -> depth++
            c == ')' -> depth = (depth - 1).coerceAtLeast(0)
        }
        if ((c == ',' || c == ';') && depth == 0) items += item.toString().also { item.clear() } else item.append(c)
    }
    items += item.toString()
    return items.mapNotNull { PARAMETER.matchEntire(it.trim().replace(Regex("\\s+"), " "))?.groupValues?.get(1) }
}
/** The lane of a seat's re-seat, beside the seat's own (S4.27 T4): a wake held on the seat's lane does not hold it. */
private const val RESEAT_LANE = "reseat"
private const val SEAT_RESEAT = "seat.reseat"
/** The kind that tells a sender of a refusal, and the guard it names (`message-kinds.yaml`: `nudge`). */
private const val NUDGE = "nudge"

/**
 * A failed operation's reason as a nudge carries it (S4.28 T4, Amendment 108), cut as a failure's lines are: its last
 * [FAILURE_LINES] lines that are not blank, each with its trailing blanks cut and at most [FAILURE_LINE] characters — a
 * recipe's reason already holds its own twelve last lines of 300, joined on one line, and passes whole.
 */
internal fun cut(reason: String): String =
    reason.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(FAILURE_LINES).joinToString("\n") { it.take(FAILURE_LINE) }

private const val FAILURE_LINES = 12
private const val FAILURE_LINE = 4000
private const val FAILED_GUARD = "failed_guard"
/** A signed command: the one way Bora acts (contracts.md §6). */
private const val BORA_ACTED = "bora.acted"
private const val SIGNED_COMMAND = "signed command"
private const val REFUSALS_TODAY_FACT = "refusals.today"
/** The `by` of a seat's own message (contracts.md §2.1): `seat:<name>`. */
private const val SEAT_BY = "seat:"
// S5.6: the fields of `held` and `released` (contracts.md §2.2, Amendment 130), and of the trigger a hold keeps.
private const val RELEASED = "released"
private const val HOLD = "hold"
private const val SOLVED = "solved"
private const val WHAT = "what"
private const val SOURCE = "source"
private const val WAIT = "wait"
private const val KEPT = "kept"
private const val EFFECT = "effect"
private const val BEHIND = "behind"
private const val REPORTS_TO = "reports_to"
private const val JOB_LATE = "job.late"
private const val RULING_REQUEST = "ruling-request"
private const val TYPE_ARG = "type"
private const val WAITING = "waiting"
/** S5.6 T7: who solved what the office's own doing let go — an operation's result, a fact reported, an expiry. */
private const val OFFICE = "office"
/** The states of the seat machine in which a seat is live (contracts.md §4.4). */
private val LIVE_SEATS = setOf("ready", "busy", "idle")
private const val RELEASE = "release"
private const val TRIGGER = "trigger"
private const val ON = "on"
private const val MESSAGE = "message"
private const val OP_RESULT = "op-result"
private const val EXPIRY = "expiry"
private const val DELIVERED = "delivered"
private const val STATE = "state"
private const val ROBOT_OF = "robot"
private const val PRESENCE = "presence"
private const val SEAT_WAKE = "seat.wake"
/** The operations that end a seat: a delivery whose judgement requests one for a seat does not wake it (Amendment 51). */
private val ENDS_A_SEAT = setOf("seat.retire", "seat.kill")
private const val SEAT_START = "seat.start"
private const val ROBOT = "robot:"
private const val ROLE = "role"
private const val MODE = "mode"
private const val UNTIL = "until"
private const val FACT = "fact"
private const val VALUE = "value"
private const val EVIDENCE = "evidence"
private const val SEAT_NAME = "seat.name"
/** A list as it stood, recorded with the deliveries the rules compare it since (contracts.md §2.2, Amendment 62). */
private const val LIST_SECTIONS = "list.sections"
/** The fact the stop gate's cap writes (contracts.md §2.2, §4.4, §11, Amendment 20) — the seat API's, not the driver's — and what shows it. */
private const val TURN_BLOCKED = "turn.blocked"
private const val AT_THE_CAP = "engagement.yaml:stop_gate — at its cap the turn ended"
private const val NOTIFY_BORA = "notify.bora"
private const val REQUESTED = "requested"
private const val OK = "ok"
private const val OF = "of"
private const val ITEM = "item"
private const val INTERRUPTED = "interrupted"
private const val FIRST = "first"
private const val LAST = "last"
/** A `fact` record's parameters (contracts.md §2.2, Amendment 24). */
private const val PARAMS = "params"
/** The cause of the `notify.bora` an invalid reload requests, and where its problems go (contracts.md §2.2). */
private const val RULES = "rules"
private const val PROBLEMS = "problems"
/** The operations whose `ok` names a seat (contracts.md §4.4). */
private val SEATING = setOf(SEAT_START, "seat.reseat")
private const val BORA_CLI = "bora-cli"
/** The `by` of an emit a kind's expiry declares, and of one a transition's effects declare (contracts.md §2.1). */
private const val EXPIRY_OF = "expiry:"
private const val EFFECT_OF = "effect:"
private const val NOW = "now"
/** KP S5.8 T12 (D-429): the fact of the company's local day of now. */
private const val CLOCK_TODAY = "clock.today"
/** KP S6.7 T5: the first line to type of a ruling-request the office does not know, and why — and its parameter, the lines. */
private const val LINES_UNKNOWN = "request.lines_unknown"
private const val LINES = "lines"
/** KP S6.7 T5: the `refused` record's field that names that line. */
private const val UNKNOWN_LINE = "unknown_line"
private const val SUBJECT_LIMIT = 120

private const val SEQ = "seq"
private const val EVENT = "event"
private const val ID = "id"
private const val THREAD = "thread"
private const val RE = "re"
private const val FROM = "from"
private const val TO = "to"
private const val CC = "cc"
private const val KIND = "kind"
private const val STAGE = "stage"
/** S5.17 T9: what a slot refusal reads and names. */
private const val SLOT_OPEN = "budget.slot_open"
private const val SEAT_MACHINE = "seat"
private const val STAGE_MACHINE = "stage"
private const val RETIRED = "retired"
private const val SLOTS = "slots"
/** KP S6.7 T1: the `refused` record's field that names a fact that could not be read and why. */
private const val UNREADABLE_FIELD = "unreadable"
/** KP S6.7 T2: the word of `refusals_not_counted` that names every fact that could not be read. */
private const val UNREADABLE = "unreadable"
/** KP S6.7 T2: a cause in a file of the Planner's — an effort's plan, or a stage's list. */
private val PLANNERS_FILES = Regex("""(^|/)(plan\.md|tasks-[^/\s:]*\.md)\b""")
private const val ASK = "ask"
private const val SUBJECT = "subject"
private const val BODY = "body"
private const val POINTERS = "pointers"
/** KP S5.10 T5: the delegation a message names. */
private const val UNDER = "under"
private const val ARGS = "args"
private const val CREATED = "created"
private const val SIGNED = "signed"
private const val BY = "by"
private const val DEADLINE = "deadline"
private const val CLASS = "class"
private const val RULE = "rule"
private const val REQUIREMENT = "requirement"
private const val FAILED = "failed"
private const val OBSERVED = "observed"
private const val REFUSALS_TODAY = "refusals_today"
private const val COUNTED = "counted"
private const val ATTESTED = "attested"
private const val ANSWERS = "answers"
private const val MACHINE = "machine"
private const val CAUSE = "cause"
private const val SEAT = "seat"
private const val HASH = "hash"
private const val FILES = "files"
private const val COMMIT = "commit"
private const val DIRTY = "dirty"
/** KP S5.8 T1: the field of the `rules` record that names the settings' commits. */
private const val SETTINGS = "settings"

/**
 * Rule texts that say where they were read (KP S5.2 T7; Amendment 122 §2.2): the product checkout's HEAD — null when the
 * folder is no checkout of its own (a spec's or a walk's temp folder) — and whether a rule file differed from it. What
 * [RuleTexts.read] returns may be one; the `rules` record then names the commit.
 */
interface ReadAt {
    val commit: String?
    val dirty: Boolean
    /** KP S5.8 T1: scope → the commit its settings were read at; empty when none was read. */
    val settings: Map<String, String> get() = emptyMap()
}
private const val REPORT = "report"
private const val IDS = "ids"
private const val WOKE = "woke"
private const val TICKET = "ticket"
private const val OP = "op"
private const val PHASE = "phase"
/** The record of a seat's job (S5.3, Amendment 124), its phases, and its id: `j-<office>-<seq>`. */
private const val JOB = "job"
private const val ASKED = "asked"
private const val ASKED_AGAIN = "asked_again"
private const val CLOSED = "closed"
private const val NOTES = "notes"
private const val JOB_ID = "j-%s-%06d"
/** What asks a job again (S5.3 T5): the daemon's start. */
private const val START_CAUSE = "start"
private const val TELL = "tell"
private const val WITH = "with"
private const val RESULT = "result"
private const val REASON = "reason"

/** KP S5.5 T2: the `budget` record's event and fields (contracts.md §2.2 "For S5.5", Amendment 131). */
private const val BUDGET_EVENT = "budget"
private const val BUDGET_FIELD = "budget"
private const val OWNER = "owner"
private const val CEILING = "ceiling"
private const val LEFT = "left"
private const val LIGHT = "light"
private const val DAY = "day"
private const val SPENT = "spent"
private const val MOVED = "moved"
private const val RESET = "reset"
private const val TOKENS = "tokens"
/** KP S5.5 T5: the fact of a light that went on, and the line it carries for its owner to type. */
private const val BUDGET_LIT = "budget.lit"
/** KP S5.9 T6: a phase's budget ran out, or came back; the phase it is kept for. */
private const val BUDGET_OUT = "budget.out"
private const val PHASE_FIELD = "phase"
private const val LINE_TO_TYPE = "type"
/** KP S5.5 T9: the fact of a turn's end, its window, and how a robot's wake of its own seat is named where a kind would be. */
private const val SEAT_USAGE = "seat.usage"
private const val WINDOW = "window"
private const val TURN = "turn"
private const val ROLE_OF = "role:"
private const val ROBOTS_WAKE = "wake"
