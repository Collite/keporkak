package kp.daemon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kp.engine.Datum
import kp.engine.FactRef
import kp.engine.settled
import kp.log.LogReader
import kp.log.LogWriter
import kp.log.counted
import kp.mailroom.Clock
import kp.mailroom.Deliveries
import kp.mailroom.Offer
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.mailroom.Sender
import kp.model.Delivered
import kp.model.Envelope
import kp.model.Held
import kp.model.Message
import kp.model.OfficeId
import kp.model.Op
import kp.model.Refused
import kp.rules.RobotTrigger
import java.nio.file.Path
import java.time.temporal.ChronoUnit

/**
 * The harness (S1.6 T2): a walk of `rules/walks/` played through the daemon's real entry points — what `just rehearse`
 * plays and what the hero specs drive. Its seats are scripted: each sends its step's kind with the step's args, as a
 * seat's tool hands the mailroom what it was given. Bora's steps are his commands ([Bora]). A fact the walk reports
 * (`event: {fact: …}`) is reported to the mailroom as an observer would; Bora's `bora.acted` is a signed command of
 * his. Each operation the walk names ends as its `operation:` step says, when the walk reaches that step; one the walk
 * does not name ends `ok` at once. The robots are the daemon's: a step a robot sends (`by: robot:…`) or the mailroom
 * sends (`who: mailroom`) is looked for on the log, not played. After each step its `expect:` is read from the log and
 * the state; a step that does not meet it ends the play with a [WalkFailure] naming the step, what was expected, what
 * was found, and the refusal if there was one.
 */
class Script(
    val walk: Walk,
    val effort: String = EFFORT,
    /**
     * A rehearsal on the office (contracts.md §12, Amendment 46): the walk is played on the office's own log, its facts read
     * and its operations performed as the service does. A step of a role with no seat is sent `by: script:<walk>`, and an
     * operation is never given a result: its step waits for the one the service's performer gives.
     */
    val onTheOffice: Boolean = false,
) {
    /** Each stage the walk names, by the stage id it is played as. */
    val stages: Map<String, String> = ids(walk, effort)
    val facts = WalkFacts(walk, stages)
    val operations = Performer()

    /**
     * The walk's seats, scripted, on the office [office] of [project]: a seat the office's log has retired is not live at a
     * start, as a seat the daemon drives is not once its `seat.retire` ended its session (Amendment 51, S3.16).
     */
    fun seatsOn(project: Path, office: String): Deliveries = ScriptedSeats(walk.seats.keys) {
        if (!project.resolve(MAIL).toFile().isDirectory) emptySet()
        else kp.engine.fold(LogReader(project, OfficeId(office)).read().lines.counted().map { it.entry }).machines[SEAT].orEmpty().filterValues { it.state == RETIRED }.keys
    }
    /**
     * The walk's seats as processes, when they are (S2.4: `--seats fake`): the seat operations are theirs to perform —
     * a step that names one waits for its result — and a step that reports a seat's death ends its process.
     */
    @Volatile var live: LiveSeats? = null
    /**
     * On the office, the `seq` of the last line the office's log held when this run of the rehearsal began: an operation
     * of this run is one whose lines come after it (Amendment 50, S3.16).
     */
    @Volatile var since: Long = 0L

    fun stageId(name: String): String = stages.getValue(name)

    /** KP S5.9 T3: a phase as the walk writes it, `P<n>`, as it is played — `<effort>/P<n>`; a whole id is played as itself. */
    fun phaseId(name: String): String = if ('/' in name) name else "$effort/$name"

    /**
     * S4.34 (Amendment 121): `office.work_in_flight` is the engine's, read from the stage machine, not from a table. Where the
     * walk's table — or a stage's — gives it true, the player's own office holds a second stage in flight, this one, `building`
     * from the seed on ([seed]); where it gives false or nothing, none. Never on the office: there the stages are the office's.
     */
    val inFlight: String? = if (onTheOffice || walk.stageNames.none { facts.table(it)[WORK_IN_FLIGHT] == Datum.Bool(true) }) null
        else generateSequence(1) { it + 1 }.map { "$effort/P99/S99.$it" }.first { it !in stages.values }

    /**
     * What the walk starts from, written before the daemon starts — what an earlier part of the log would have left:
     * its seats `ready`, or where its `seats_start:` says; each stage that starts elsewhere than `planned` in its state; a stage's seat in the state its
     * `machines:` gives. One judgement, closed (contracts.md §3, Amendment 23), so a start has nothing to void.
     */
    fun seed(project: Path, office: String, clock: Clock) = LogWriter.open(project, OfficeId(office)).use { log ->
        val at = clock.now().truncatedTo(ChronoUnit.SECONDS).toString()
        val judgement = log.judgement()
        var moved = false
        fun move(machine: String, subject: String, from: String, to: String) =
            judgement.add(Json.parseToJsonElement("""{"v":1,"at":"$at","event":"transition","machine":"$machine","subject":"$subject","from":"$from","to":"$to","cause":"rehearsal"}""").jsonObject,
                if (machine == STAGE) kp.model.StageId(subject) else null).also { moved = true }
        // A walk's seats start where its `seats_start:` says, `ready` by default (S4.17 T4): `provisioned` is a seat the log
        // does not hold yet — nothing is seeded, as the walker's `seat_default` reads it.
        if (walk.seatsStart != PROVISIONED) walk.seats.keys.forEach { seat -> move(SEAT, seat, PROVISIONED, walk.seatsStart) }
        walk.stageNames.forEach { name ->
            val initial = walk.initialOf(name)
            if (initial != Walk.PLANNED) move(STAGE, stageId(name), Walk.PLANNED, initial)
            walk.stages[name]?.machines.orEmpty().forEach { (machine, state) ->
                require(machine == SEAT) { "the walk sets the $machine machine of $name: the harness seeds only a stage's seat" }
                val seat = (facts.table(name).observe(FactRef(SEAT_NAME, mapOf(OF to Datum.Text(CODER))), stageId(name)) as? Datum.Text)?.value
                    ?: error("the walk sets the seat of $name but names no coder's seat there")
                if (state != READY) move(SEAT, seat, READY, state)
            }
        }
        inFlight?.let { move(STAGE, it, Walk.PLANNED, BUILDING) }
        // KP S5.9 T3: each phase the walk's `phases:` starts elsewhere than `open`, by the phase id it is played as.
        walk.phases.forEach { (phase, state) -> if (state != OPEN_PHASE) move(PHASE, phaseId(phase), OPEN_PHASE, state) }
        if (moved) judgement.close(at)
    }

    /**
     * The world as it stands once the walk's steps up to [index] (from 0, inclusive) have begun: each step's facts set in
     * order, the walk at that step's stage — what a daemon started again in the middle of the walk observes.
     */
    fun worldThrough(index: Int) {
        var stage = walk.stage
        walk.steps.take(index + 1).forEach { step ->
            stage = step.text(STAGE) ?: stage
            facts.table(stage).set(step.facts)
        }
        facts.current = stage
    }

    /**
     * A player of this walk on [office]; Bora's steps go to [bora], and [out] hears each step as it is played. [refuse] is
     * what a refusal the player sends in a seat's name goes through — the office's own submission; a fixture may answer
     * it otherwise, to show the player's bound on those refusals (S4.17 T6, #109).
     */
    fun player(office: Office, bora: Bora, out: (String) -> Unit = {}, refuse: (Sender, JsonObject) -> Offer = office::submit): Player =
        Player(this, office, bora, out, refuse).also { operations.attach(it) }

    /**
     * The walk's operations: a request the walk names in a step still to come — the operation, and a request step whose
     * kind and sender are the requesting message's — waits for that step; any other ends `ok` at once. A request made
     * before a player is attached — by the judgement a start carries again — waits until the player says which.
     */
    inner class Performer : Operations {
        @Volatile var player: Player? = null
            private set
        private val waiting = ArrayList<Pair<OperationRequest, (OperationResult) -> Unit>>()

        override fun perform(request: OperationRequest, done: (OperationResult) -> Unit) {
            if (player?.awaits(request) != false) synchronized(waiting) { waiting += request to done } else done(OperationResult.Ok())
        }

        /** What an operation works on, as the office's performers say it (contracts.md §7, Amendment 36); a rehearsal holds no repository. */
        override fun on(request: OperationRequest): String? = OfficeOperations.checkout(request, player?.office?.state?.delivered?.get(request.cause)?.stage, null)

        /** [player] plays the walk from now on: what waits and no step of it still to come names ends `ok`. */
        fun attach(player: Player) {
            this.player = player
            val free = synchronized(waiting) { waiting.filterNot { player.awaits(it.first) }.also { waiting.removeAll(it) } }
            free.forEach { (_, done) -> done(OperationResult.Ok()) }
        }

        /** The request of [operation] for the message [cause] that waits for its step, taken. */
        fun take(operation: String, cause: String): ((OperationResult) -> Unit)? = synchronized(waiting) {
            val at = waiting.indexOfFirst { (request, _) -> request.operation == operation && request.cause == cause }
            if (at < 0) null else waiting.removeAt(at).second
        }

        /** What still waits: operation and cause. */
        fun waiting(): List<Pair<String, String>> = synchronized(waiting) { waiting.map { it.first.operation to it.first.cause } }
    }

    /**
     * The walk's seats: scripted, so each is idle — its turn ends at once — and takes what wakes it; each is live at a start
     * but those [retired] names, which have no session.
     */
    private class ScriptedSeats(private val seats: Set<String>, private val retired: () -> Set<String>) : Deliveries {
        override fun idle(seat: String) = seat in seats
        override fun wake(seat: String, message: Message) = seat in seats
        override fun live(): Set<String> = seats - retired()
    }

    companion object {
        /** The effort a rehearsal's stage belongs to: none of the plan's. */
        const val EFFORT = "REHEARSAL"
        /** S4.34: the engine's fact of a stage in flight, which the player's office holds by a stage ([inFlight]). */
        const val WORK_IN_FLIGHT = "office.work_in_flight"
        private const val BUILDING = "building"
        private const val STAGE = "stage"
        private const val SEAT = "seat"
        /** KP S5.9 T3: the phase machine, and the state a phase no record moved is in. */
        private const val PHASE = "phase"
        private const val OPEN_PHASE = "open"
        private const val SEAT_NAME = "seat.name"
        private const val OF = "of"
        private const val CODER = "coder"
        private const val PROVISIONED = "provisioned"
        private const val READY = "ready"
        private const val RETIRED = "retired"
        private const val MAIL = "mail"
        private val NUMBERED = Regex("S([0-9]+)\\.([0-9]+)")
        /** A stage's whole id (contracts.md §1): `<effort>/P<n>/S<n.m>`. */
        val STAGE_ID = Regex("^[A-Z][A-Z0-9-]*/P[0-9]+/S[0-9]+\\.[0-9]+$")
        /** A seat's two ends, as a walk reports one and the driver observes it (contracts.md §4.4). */
        val DEATHS_OF_A_SEAT = setOf("seat.process_gone", "seat.protocol_closed")

        /**
         * A stage id for each stage the walk names: `S2.1` is `<effort>/P2/S2.1`; a name of another form (`tail`,
         * `S3.2-rollback`) takes the stage its number names when no other stage has it, else the next free one of its phase.
         */
        fun ids(walk: Walk, effort: String): Map<String, String> {
            // A stage the walk names by its whole id — a stage of the plan, as a walk on the office names it — is played as itself.
            if (walk.stageNames.all { STAGE_ID.matches(it) }) return walk.stageNames.associateWith { it }
            val taken = LinkedHashMap<String, String>()
            fun free(phase: Int, minor: Int): String = generateSequence(minor) { it + 1 }.map { "$effort/P$phase/S$phase.$it" }.first { it !in taken.values }
            walk.stageNames.sortedBy { if (NUMBERED.matches(it)) 0 else 1 }.forEach { name ->
                val numbered = NUMBERED.matchEntire(name) ?: NUMBERED.find(name)?.takeIf { it.range.first == 0 }
                taken[name] = numbered?.let { free(it.groupValues[1].toInt(), it.groupValues[2].toInt()) } ?: free(0, 1)
            }
            return walk.stageNames.associateWith(taken::getValue)
        }
    }
}

/** Bora, for a walk: his messages — `kp`'s commands, signed or not — and his acting, which is any signed command. */
interface Bora {
    /** Sends Bora's message the step asks for; returns once it is on the log. */
    fun send(ask: Ask)

    /** Bora runs a signed command — any `sudo kp …`: he acts (contracts.md §6). */
    fun acts()

    /**
     * What a step asks of Bora: [kind] about [stage], in reply to the message [re] (its id) when the step names one, with
     * [args] — stage names already played as stage ids — signed when [signed]. [ticket] is the open ticket of the item
     * it answers, when there is one.
     */
    class Ask(val number: Int, val step: Walk.Step, val kind: String, val stage: String, val re: String?, val args: Datum.Fields, val signed: Boolean, val ticket: Long?)
}

/** A walk's seats as processes (S2.4): what they perform, and a death as a walk plays one. */
interface LiveSeats {
    /** Whether [operation] is the seats' to perform: the walk waits for its result rather than giving it. */
    fun performs(operation: String): Boolean

    /** [seat]'s process ends from outside; false when it has none. */
    fun die(seat: String): Boolean

    /** The walk's Claude seats, which play their own steps (S2.5): null unless the walk names them (`claude_seats:`). */
    val own: OwnSteps? get() = null
}

/** A step that did not do what the walk expected of it. */
class WalkFailure(message: String) : AssertionError(message)

/** One played step: its number, the message it is about (sent, or found), its outcome, and the lines it wrote. */
class Played(val number: Int, val step: Walk.Step, val stage: String, val message: String?, val outcome: String?, val first: Long, val last: Long)

/**
 * Plays a [Script]'s walk on an office, step by step; what a step names by its `id` is the message it sent or found. A
 * player is used by one thread.
 */
class Player internal constructor(
    private val script: Script, val office: Office, private val bora: Bora, private val out: (String) -> Unit,
    private val refuse: (Sender, JsonObject) -> Offer = office::submit,
) {
    private val walk = script.walk
    /** The walk's name, and the stage id its stage is played as. */
    val walkName: String get() = walk.name
    val stageId: String get() = script.stageId(walk.stage)
    /** The Claude seat whose own step is waited for now, if any (S2.5). */
    @Volatile var awaiting: String? = null
        private set
    /** The own step waited for now — its number and the step — while [awaiting] names its seat (S4.0 T7). */
    @Volatile private var awaited: Pair<Int, Walk.Step>? = null
    /** Per Claude seat, the `seq` of the last of its messages a step of its own has taken (S2.5). */
    private val taken = HashMap<String, Long>()
    /** The walk's Claude seats, when the seats are processes and the walk names them: their steps are their own. */
    private val own: OwnSteps? get() = script.live?.own
    /** A step's id → the id of the message it is about. */
    val ids = HashMap<String, String>()
    /** The messages robot and mailroom steps have found, so that each is found once. */
    private val found = HashSet<String>()
    val played = ArrayList<Played>()
    /** The ids of the messages sent in a seat's name for the refusals a walk's table gives it (S4.12): no step's own. */
    val counted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** The index of the next step to play. */
    var next = 0
        private set
    /** The stage the walk is at, by its name in the walk. */
    var stage: String = walk.stage
        private set

    val done: Boolean get() = next >= walk.steps.size

    /** The steps whose own line was on the log a daemon started again on: by index, the message each is about and its outcome. */
    private val kept = HashMap<Int, Pair<String?, String?>>()
    /** Steps before this index are caught up — on the log already — and not checked again. */
    private var caughtUp = 0
    /** The unordered step whose events are being played (S3.6 T3), and the first line its first event wrote. */
    private var group: String? = null
    private var groupFirst = 0L

    /**
     * Takes up a walk on a daemon started again on a log a player of it wrote: each step in [kept] (by index) already
     * has its own line there — a message, an operation's result, a fact — and the start carried what that line began.
     * Those steps are played again without being sent; a robot's or the mailroom's message is looked for as always.
     */
    fun resume(kept: Map<Int, Pair<String?, String?>>) {
        require(next == 0) { "a player resumes only before it has played" }
        this.kept += kept
        caughtUp = (kept.keys.maxOrNull() ?: -1) + 1
    }

    /** Plays the next step and checks what it expects. */
    fun step(): Played {
        val index = next++
        val step = walk.steps[index]
        own?.failure()?.let { throw WalkFailure(at(index + 1, step) + ": " + it) }
        failedOperation()?.let { throw WalkFailure(it) }
        stage = step.text(STAGE) ?: stage
        script.facts.current = stage
        // The stage in flight is seeded from the walk's tables (S4.34): a step that says otherwise cannot move it, and is not played.
        step.facts[Script.WORK_IN_FLIGHT]?.let { said ->
            if ((said == Datum.Bool(true)) != (script.inFlight != null)) throw WalkFailure(at(index + 1, step) + ": gives ${Script.WORK_IN_FLIGHT} $said — the player's office holds a stage in flight from the walk's tables only, the engine reading it from the stage machine")
        }
        script.facts.table(stage).set(step.facts)
        val first = last() + 1
        val inGroup = step.text(Walk.UNORDERED_IN)
        if (inGroup != group) {
            group = inGroup
            groupFirst = first
        }
        val (message, outcome) = when {
            index in kept -> kept.getValue(index)
            step.operation != null -> operation(index + 1, step)
            step.fields.containsKey(EVENT) -> fact(index + 1, step)
            step.who == MAILROOM || step.text(BY)?.startsWith(ROBOT) == true -> find(index + 1, step)
            step.who == BORA && step.kind != null -> bora(index + 1, step, step.kind!!)
            step.who != null && step.kind != null && own?.seats?.contains(step.who) == true -> await(index + 1, step, step.who!!, own!!)
            step.who != null && step.kind != null -> send(index + 1, step, step.who!!)
            else -> null to null
        }
        step.id?.let { id -> message?.let { ids[id] = it } }
        // KP S6.7 T8: an observation's step names what its arrows asked by its id — their cause is the fact as reported.
        if (step.fields.containsKey(EVENT) && index !in kept) step.id?.let { id -> (step.fields(EVENT)[FACT] as? Datum.Text)?.value?.let { ids[id] = FactRef(it, step.fields(TRIGGER)).toString() } }
        if (index in kept && message != null && step.operation == null) {
            // A step the log held, taken up again (S3.5 T4): a robot's message it found is found once, and a seat's own is taken.
            found += message
            if (own?.seats?.contains(step.who) == true) lines().firstOrNull { it is Message && it.id.value == message }?.let { taken[step.who!!] = it.seq.toLong() }
        }
        // What the step asked for that ends at once has ended, its result judged, before the step is checked and the next
        // one played: the walk names an operation that ends later (contracts.md §7, Amendment 36).
        office.settle()
        office.changes.signal()
        if (inGroup != null && walk.steps.getOrNull(next)?.text(Walk.UNORDERED_IN) != inGroup) named(inGroup)
        return Played(index + 1, step, script.stageId(stage), message, outcome, first, last()).also { played ->
            this.played += played
            out(describe(played))
            failedOperation()?.let { throw WalkFailure(it) }
            // An unordered step's events expect nothing: what they do is read at the walk's end (S3.6 T3).
            if (index >= caughtUp && inGroup == null) check(played)
        }
    }

    /**
     * What an unordered step's events made the robots and the mailroom send, named as the walker names it (S3.6 T3):
     * `<the step's id>/<kind>`, then `/2`, `/3` for the next of a kind, in the order they reached the log. A later step names
     * one so — the request of the operation it ends — and no robot step finds it again.
     */
    private fun named(group: String) {
        val counted = HashMap<String, Int>()
        lines().filterIsInstance<Message>().filter { it.seq.toLong() >= groupFirst && (it.by.startsWith(ROBOT) || it.from.value == MAILROOM) }.forEach { message ->
            val count = counted.merge(message.kind, 1, Int::plus)!!
            ids["$group/${message.kind}" + if (count > 1) "/$count" else ""] = message.id.value
            found += message.id.value
        }
    }

    /** Plays the steps up to and including the one whose id is [id]. */
    fun through(id: String): List<Played> {
        require(walk.steps.drop(next).any { it.id == id }) { "no step $id is left to play in ${walk.name}" }
        return buildList { while (true) { val played = step(); add(played); if (played.step.id == id) break } }
    }

    /** Plays the steps up to and including the [number]th (from 1). */
    fun throughStep(number: Int): List<Played> = buildList { while (next < number) add(step()) }

    /**
     * Plays every step left, then checks how the walk ends: its `final` states and its `expected_counts`. With Claude seats
     * (S2.5) the play ends once each of them the last message woke has ended the turn it was woken for — on the office, once
     * no seat of the walk has a turn in flight (Amendment 51) — and its evidence is written then — passed or failed — and
     * named ([evidence]).
     */
    fun rest(): List<Played> {
        val own = own ?: return buildList { while (!done) add(step()) }.also { finish() }
        try {
            val played = buildList { while (!done) add(step()) }
            turnsOfTheEnd(own)
            // The turns of the walk's end are held to the walk's tokens as every other (review-024, B1).
            own.failure()?.let { failure -> this.played.last().let { last -> throw WalkFailure(at(last.number, last.step) + ", at the walk's end: " + failure) } }
            failedOperation()?.let { throw WalkFailure(it) }
            finish()
            evidence = own.ended(this, null).evidence
            return played
        } catch (failure: Throwable) {
            // However the play ends, its evidence and its record are written (S3.6 T5): a failed step, the time or the tokens
            // run out, the rehearsal closed under it. The failure then points at the record, not into the throwaway project;
            // a record that cannot be written is said beside the play's own failure, after it, never in its place
            // (Amendment 38, S3.10 T6).
            val said = failure.message ?: failure.toString()
            val written = recordOf(failure, said) { own.ended(this, said) }
            evidence = written.evidence
            throw if (failure is WalkFailure) WalkFailure(written.pointed(said)).apply { initCause(failure) } else failure
        }
    }

    /** The evidence file of a play with Claude seats, once [rest] has ended (S2.5). */
    @Volatile var evidence: Path? = null
        private set

    /** The walk's end: each stage in the state `final` gives, and as many deliveries of each counted kind as it says. */
    fun finish() {
        val states = when (val final = walk.final) {
            is Datum.Text -> mapOf(walk.stage to final.value)
            is Datum.Fields -> final.fields.mapValues { (it.value as Datum.Text).value }
            else -> emptyMap()
        }
        states.forEach { (name, expected) ->
            val actual = state(script.stageId(name))
            if (actual != expected) throw WalkFailure("walk ${walk.name} ends with $name $actual, not $expected")
        }
        val lines = lines()
        walk.expectedCounts.forEach { (kind, expected) ->
            val actual = lines.filterIsInstance<Delivered>().count { messageOf(lines, it.id)?.kind == kind }
            if (actual != expected) throw WalkFailure("walk ${walk.name} delivers $kind $actual times, not $expected")
        }
        val waiting = script.operations.waiting()
        if (waiting.isNotEmpty()) throw WalkFailure("walk ${walk.name} ends with operations waiting for their results: $waiting")
    }

    /**
     * Whether a request waits for a step still to come: an operation step that names the operation, whose request step
     * has the requesting message's kind and sender — the very message, once that step has been played.
     */
    internal fun awaits(request: OperationRequest): Boolean {
        // KP S6.7 T8: a request an observation's arrow made waits for the step that names that observation's step by its id.
        if (walk.steps.drop(next).any { step ->
                step.operation == request.operation && step.text(REQUEST)?.let { asked -> walk.steps.firstOrNull { it.id == asked } }?.let { by ->
                    (by.fields(EVENT)[FACT] as? Datum.Text)?.value?.let { FactRef(it, by.fields(TRIGGER)).toString() } == request.cause
                } == true
            }) return true
        val cause = office.state.let { it.delivered[request.cause]?.let { d -> Triple(d.kind, d.from, d.by) } ?: it.pending[request.cause]?.let { p -> Triple(p.kind, p.from, p.by) } }
            ?: return false
        return walk.steps.drop(next).any { step ->
            if (step.operation != request.operation) return@any false
            val asked = step.text(REQUEST) ?: return@any false
            ids[asked]?.let { return@any it == request.cause }
            // A message an unordered step's events made a robot or the mailroom send (S3.6 T3): by its kind.
            SENT_IN_A_GROUP.matchEntire(asked)?.let { sent ->
                if (walk.steps.any { it.text(Walk.UNORDERED_IN) == sent.groupValues[1] })
                    return@any cause.first == sent.groupValues[2] && (cause.third.startsWith(ROBOT) || cause.second == MAILROOM)
            }
            val by = walk.steps.firstOrNull { it.id == asked } ?: return@any false
            by.kind == cause.first && (by.text(BY)?.let { it == cause.third } ?: (by.who == cause.second || cause.second.startsWith("${by.who}-")))
        }
    }

    // ---- the kinds of step

    /**
     * A seat's message: the step's kind, args, `re`, `to` and body, as a seat's tool hands them on. Input that is no
     * message is answered as the mailroom answers it, nothing is written, and the walk stops at the step (contracts.md §3).
     */
    private fun send(number: Int, step: Walk.Step, who: String): Pair<String?, String?> {
        // On the office a seat is removed between its turns (contracts.md §12, Amendment 51): the step waits until it has none in flight.
        removed(step)?.let { seat -> own?.takeIf { script.onTheOffice && seat in it.seats }?.let { betweenTurns(number, step, seat, it) } }
        // On the office a scripted merge or stage-exit waits for the Principal's triage (contracts.md §12, Amendment 54).
        if (script.onTheOffice && step.kind in TRIAGED) own?.let { triaged(number, step, it) }
        writes(number, step)
        val sender = if (script.onTheOffice) Sender.Script(who, walk.name) else Sender.Seat(who)
        val answer = when (val offer = office.submit(sender, input(number, step))) {
            is Offer.Answered -> offer.answer
            is Offer.Malformed -> throw WalkFailure(at(number, step) + ": its input is no message — $offer; nothing was written")
        }
        return answer.id to answer.status.name.lowercase()
    }

    /**
     * A Claude seat's own step (S2.5; contracts.md §12, Amendment 27): not sent, waited for. A seat's messages are taken in
     * order, each by its next step of its own: one of the step's kind is the step's — judged like any other message, as
     * it came — and one of another kind ends the play. So does nothing within the walk's `wait`, by the office's clock, and
     * the seats having used more tokens than the walk allows. Each names the step, the seat and its transcript.
     *
     * On the office (Amendment 54, S3.17) a seat that has ended its turn without its step, with nothing left that could
     * give it another, ends the play at once ([endedItsTurn]): nothing is judged — no message of the seat's is left to come.
     */
    private fun await(number: Int, step: Walk.Step, seat: String, own: OwnSteps): Pair<String?, String?> {
        fun next() = lines().filterIsInstance<Message>().firstOrNull { it.from.value == seat && it.by == "$SEAT_BY$seat" && it.seq.toLong() > (taken[seat] ?: 0L) }
        val message = try {
            withinTheWalksWait(own, { throw WalkFailure(at(number, step) + ": " + it) }, { "$seat sent nothing in ${shown(own.wait)} — its transcript: ${own.transcript(seat)}" },
                waiting = { awaited = number to step; awaiting = seat }, what = "${at(number, step)}: waiting for $seat's ${step.kind}") {
                // A seat's message is on the log before its turn ends: read again once the turn is seen ended, it is not missed.
                // A turn that ended past the walk's tokens is said as that bound, which was heard first.
                next() ?: if (script.onTheOffice && endedItsTurn(seat, own)) next() ?: throw WalkFailure(at(number, step) + ": " +
                    (own.failure() ?: "$seat ended its turn without ${step.kind} — its transcript: ${own.transcript(seat)}")) else null
            }
        } finally {
            awaiting = null
            awaited = null
        }
        taken[seat] = message.seq.toLong()
        if (message.kind != step.kind) throw WalkFailure(at(number, step) + ": $seat sent ${message.kind}, not ${step.kind} — its transcript: ${own.transcript(seat)}")
        val id = message.id.value
        val outcome = waitFor(number, step, "the judgement of $id", failing = false) { outcome(lines(), id).takeIf { it != WRITTEN } }
        return id to outcome
    }

    /**
     * The end of a play with Claude seats (S2.5): each of them that the walk's last message woke — its addressee, and a seat
     * it copies — has ended the turn it was woken for, within the walk's `wait`, by the office's clock. On the office
     * (Amendment 51): no seat of the walk has a turn in flight.
     */
    private fun turnsOfTheEnd(own: OwnSteps) {
        val last = played.lastOrNull { it.message != null } ?: return
        // On the office the play ends when no seat of the walk has a turn in flight (Amendment 51): a retired seat has none.
        if (script.onTheOffice) return withinTheWalksWait(own, { throw WalkFailure(at(last.number, last.step) + ", at the walk's end: " + it) }, {
            own.seats.filter { inFlight(it, own) }.joinToString("; ") { "the turn $it has in flight did not end in ${shown(own.wait)} — its transcript: ${own.transcript(it)}" }
        }) { if (own.seats.none { inFlight(it, own) }) Unit else null }
        val id = last.message!!
        val woke = lines().filterIsInstance<Delivered>().lastOrNull { it.id == id }?.woke.orEmpty().filter { it in own.seats }
        // A message a play before this one delivered (S3.5 T4): the turn it woke a seat for ended then, or died with that play —
        // the seat is done once no turn of it is in flight.
        val before = (last.number - 1) in kept
        fun ended(seat: String) = own.turnEnded(seat, id) || (before && !own.busy(seat))
        withinTheWalksWait(own, { throw WalkFailure(at(last.number, last.step) + ", at the walk's end: " + it) }, {
            woke.filterNot(::ended).joinToString("; ") { "the turn $it was woken for did not end in ${shown(own.wait)} — its transcript: ${own.transcript(it)}" }
        }) { if (woke.all(::ended)) Unit else null }
    }

    /**
     * Waits on the office's changes until [done] answers, at most the walk's `wait` on the office's clock (S2.5): [failed]
     * ends the play when the seats have used more tokens than the walk allows, with [late] when the time is up, and when
     * the rehearsal is closed. [waiting] hears that the wait has begun, its time taken.
     */
    private fun <T : Any> withinTheWalksWait(own: OwnSteps, failed: (String) -> Nothing, late: () -> String, waiting: () -> Unit = {}, what: String? = null, done: () -> T?): T {
        val since = office.clock.now()
        var version = office.changes.version()
        waiting()
        val saying = what?.let(::Saying)
        while (true) {
            done()?.let { return it }
            saying?.now()
            if (office.closed) failed("the rehearsal was closed")
            own.failure()?.let(failed)
            failedOperation()?.let { throw WalkFailure(it) }
            if (!office.clock.now().isBefore(since.plus(own.wait))) failed(late())
            version = office.changes.await(version, POLL_MILLIS)
        }
    }

    /**
     * What a rehearsal says while it waits (S4.16): [text], once, when the wait has lasted [SAY_AFTER_MILLIS] — a step that
     * ends at once says nothing of it.
     */
    private inner class Saying(private val text: String) {
        private val since = System.nanoTime()
        private var said = false

        fun now() {
            if (said || System.nanoTime() - since < SAY_AFTER_MILLIS * 1_000_000) return
            said = true
            out(text)
        }
    }

    private fun shown(duration: java.time.Duration): String = if (duration.seconds % 60 == 0L) "${duration.toMinutes()}m" else "${duration.seconds}s"

    /**
     * A step's `writes:` (contracts.md §12, Amendment 46): its `line` appended to its `file` of the project checkout before
     * the step's message is sent — the TeamLead's STATUS entry; `{date}` in it is the office's day, UTC. A line that already
     * ends the file — on any day: its `{date}` read as any date — is not appended again: a play stopped between the line and
     * its message, and started again on another day, writes it once (S3.16, Collite/keporkak#80).
     */
    private fun writes(number: Int, step: Walk.Step) {
        val writes = step.fields(WRITES).takeIf { it.isNotEmpty() } ?: return
        val file = (writes[FILE] as? Datum.Text)?.value ?: throw WalkFailure(at(number, step) + ": its writes: names no file")
        val given = (writes[LINE] as? Datum.Text)?.value ?: throw WalkFailure(at(number, step) + ": its writes: gives no line")
        val line = given.replace(DATE, office.clock.now().atOffset(java.time.ZoneOffset.UTC).toLocalDate().toString())
        val written = Regex(given.split(DATE).joinToString(ANY_DATE) { Regex.escape(it) })
        val target = office.project.resolve(file).normalize()
        if (!target.startsWith(office.project) || !java.nio.file.Files.isRegularFile(target)) throw WalkFailure(at(number, step) + ": its writes: names $file, which is no file of the project checkout")
        if ('\n' in line) throw WalkFailure(at(number, step) + ": its writes: gives more than one line")
        val text = java.nio.file.Files.readString(target)
        if (written.matches(text.trimEnd('\n').substringAfterLast('\n'))) return
        java.nio.file.Files.writeString(target, text + (if (text.isEmpty() || text.endsWith("\n")) "" else "\n") + line + "\n")
    }

    private fun input(number: Int, step: Walk.Step): JsonObject = JsonObject(listOfNotNull(
        KIND to JsonPrimitive(step.kind),
        STAGE to JsonPrimitive(script.stageId(stage)),
        SUBJECT to JsonPrimitive("${step.kind} (${walk.name} step $number)"),
        ARGS to Json.parseToJsonElement(args(step).json()),
        step.text(RE)?.let { RE to JsonPrimitive(ids[it] ?: it) },
        step.text(TO)?.let { TO to JsonPrimitive(it) },
        step.text(BODY)?.let { BODY to JsonPrimitive(it.replace(PROJECT, office.project.toString())) },
    ).toMap())

    /** The step's args, a value that names one of the walk's stages read as the stage id it is played as. */
    private fun args(step: Walk.Step): Datum.Fields {
        fun played(value: Datum): Datum = when (value) {
            is Datum.Text -> script.stages[value.value]?.let(Datum::Text) ?: value
            is Datum.Items -> Datum.Items(value.items.map(::played))
            is Datum.Fields -> Datum.Fields(value.fields.mapValues { played(it.value) })
            else -> value
        }
        // KP S5.9 T3: a phase the step names in `args.phase` as the walk writes it, `P<n>`, is played as its phase id.
        val named = step.fields(ARGS).let { args -> (args[PHASE_ARG] as? Datum.Text)?.value?.takeIf { PHASE_WORD.matches(it) }?.let { args + (PHASE_ARG to Datum.Text(script.phaseId(it))) } ?: args }
        return played(Datum.Fields(named)) as Datum.Fields
    }

    /** Bora's message: asked of [bora]; the step is about the message from him of its kind that is then on the log. */
    private fun bora(number: Int, step: Walk.Step, kind: String): Pair<String?, String?> {
        val before = last()
        val re = step.text(RE)?.let { ids[it] ?: it }
        val stageId = script.stageId(stage)
        val state = office.state
        val ticket = state.openTickets().entries.filter { (_, ticket) ->
            if (re != null) ticket.item == re else (state.delivered[ticket.item]?.stage ?: state.pending[ticket.item]?.stage) == stageId
        }.maxOfOrNull { it.key }
        bora.send(Bora.Ask(number, step, kind, stageId, re, args(step), step.text(SIGNED) == BORA, ticket))
        // Bora may have been refused on the way — an unsigned try: the step is about the message of his that went through.
        val lines = lines()
        val sent = lines.filterIsInstance<Message>().filter { it.seq.toLong() > before && it.from.value == BORA && it.kind == kind }.map { it.id.value }
        val message = sent.lastOrNull { outcome(lines, it) != REFUSED } ?: sent.lastOrNull() ?: throw WalkFailure(at(number, step) + ": Bora's $kind is not on the log")
        return message to outcome(lines, message)
    }

    /**
     * A message a robot or the mailroom sent of itself, looked for on the log: the first of the step's kind `by` the
     * step's rule (or from the mailroom) not found by an earlier step — in reply to the message the step's `re` names,
     * to the party its `to` names, when it names them.
     */
    private fun find(number: Int, step: Walk.Step): Pair<String?, String?> {
        val by = step.text(BY)
        val re = step.text(RE)?.let { ids[it] ?: it }
        val lines = lines()
        val named = if (script.onTheOffice) Json.parseToJsonElement(args(step).json()).jsonObject else null
        // On the office, a message written since the last step that did something — a robot answers what came before it, not
        // what a play before this one left (S3.5).
        val since = if (!script.onTheOffice) null
            else played.lastOrNull { it.step.operation == null && !(it.step.who == MAILROOM || it.step.text(BY)?.startsWith(ROBOT) == true) }?.first
        val start = since?.let { seq -> lines.withIndex().firstOrNull { it.value.seq.toLong() == seq }?.index } ?: 0
        val message = lines.subList(start, lines.size).filterIsInstance<Message>().firstOrNull { message ->
            message.id.value !in found && message.kind == step.kind && (if (by != null) message.by == by || twins(by, message.by) else message.from.value == MAILROOM) &&
                (re == null || message.re?.value == re) && (step.text(TO)?.let { to -> message.to.value == to } ?: true) &&
                // On the office the robots' messages are many — a seat that died with a play is re-seated as any — and the step names its own by its args (S3.5).
                (named == null || named.all { (key, value) -> (message.json[ARGS] as? JsonObject)?.get(key) == value })
        } ?: throw WalkFailure(at(number, step) + ": ${by ?: MAILROOM} sent no ${step.kind}" + (re?.let { " in reply to $it" } ?: "") + " — " +
            lines.filterIsInstance<Message>().filter { if (by != null) it.by.startsWith(ROBOT) else it.from.value == MAILROOM }.map { "${it.kind} ${it.by}" }
                .let { sent -> if (sent.isEmpty()) "${if (by != null) "the robots have" else "the mailroom has"} sent nothing yet" else "sent so far: ${sent.joinToString()}" })
        found += message.id.value
        return message.id.value to outcome(lines, message.id.value)
    }

    /**
     * An operation the walk ends: the request the step names, given the step's result — or, when the walk's seats are
     * processes and the operation is theirs, its result as they gave it, waited for.
     */
    private fun operation(number: Int, step: Walk.Step): Pair<String?, String?> {
        val operation = step.operation!!
        val asked = step.text(REQUEST) ?: throw WalkFailure(at(number, step) + ": names no request")
        val cause = ids[asked] ?: throw WalkFailure(at(number, step) + ": its request $asked has not been played")
        // A seat woken with a message is woken by the seats, scripted or live (S2.4): the walk waits for that result too.
        val seatsWake = operation == SEAT_WAKE && lines().filterIsInstance<Op>().any { it.op == SEAT_WAKE && it.cause == cause && it.with?.containsKey(SEAT) == true }
        // On the office every operation is the service's performer's (Amendment 46): the step waits for its result, never gives one.
        if (script.onTheOffice || script.live?.performs(operation) == true || seatsWake) {
            val result = waitFor(number, step, "$operation's result for $cause") {
                lines().filterIsInstance<Op>().lastOrNull { it.op == operation && it.cause == cause && it.phase != REQUESTED }
            }
            return cause to result.phase
        }
        val done = script.operations.take(operation, cause)
            ?: throw WalkFailure(at(number, step) + ": no $operation request of $cause waits for its result — requested: " +
                lines().filterIsInstance<Op>().filter { it.cause == cause }.joinToString { "${it.op} ${it.phase}" })
        val failed = step.text(RESULT) == FAILED
        done(if (failed) OperationResult.Failed(step.text(REASON) ?: pushed(operation, step, PUSH_CONFLICT)?.let { "conflict: $it" } ?: "failed in the walk")
            else OperationResult.Ok(Datum.Fields(pushed(operation, step, PUSH_SETTLED)?.let { mapOf(kp.ops.ProjectPush.SETTLED to Datum.Text(it)) }.orEmpty() + conformed(operation))))
        return cause to (if (failed) FAILED else OK)
    }

    /**
     * `stage.probes_failed` (contracts.md §7 "For S4.5", Amendment 118) is the engine's, read from the record of the stage's
     * last `office.conformance`, not from a table: a step that gives the conformance `ok` gives the record its `probes` as
     * the stage's table says the fact — the walk's, or the step's own. Never on the office: there the result is the performer's.
     */
    private fun conformed(operation: String): Map<String, Datum> =
        if (operation != CONFORMANCE) emptyMap()
        else mapOf(PROBES to Datum.Text(if (script.facts.table(stage)[PROBES_FAILED] == Datum.Bool(true)) FAILED else PASSED))

    /**
     * The push's two facts (contracts.md §4.4, Amendment 73) are the engine's, read from the record of the stage's last
     * `project.commit_push`, not from a table: a step that gives the push its result with [fact] true in its `facts:` gives
     * the record that says so — failed on a conflict, or ok with a file settled. What it names: the walk's, no file.
     */
    private fun pushed(operation: String, step: Walk.Step, fact: String): String? =
        "(the walk's)".takeIf { operation == COMMIT_PUSH && step.facts[fact] == Datum.Bool(true) }

    /** A fact the walk reports: `bora.acted` is Bora acting; any other fact is reported as its table now gives it. */
    private fun fact(number: Int, step: Walk.Step): Pair<String?, String?> {
        val name = (step.fields(EVENT)[FACT] as? Datum.Text)?.value ?: throw WalkFailure(at(number, step) + ": reports an event that is no fact")
        if (name == BORA_ACTED) {
            bora.acts()
            return null to null
        }
        val ref = FactRef(name, step.fields(TRIGGER))
        val seat = (ref.params[SEAT] as? Datum.Text)?.value
        val live = script.live
        if (live != null && name in DEATHS && seat != null) {
            // A Claude seat's process ends between its turns (S2.5): the one in flight has ended first, its transcript whole —
            // or, where the step says `in_its_turn` (S3.5), while a turn is in flight: that turn never ends and reports no usage.
            own?.takeIf { seat in it.seats }?.let { own -> if (step.fields[IN_ITS_TURN] == Datum.Bool(true)) busy(number, step, seat, own) else idle(number, step, seat, own) }
            // The seat's process ends; the driver reports it, and the walk waits until the mailroom has judged it.
            val before = last()
            if (!live.die(seat)) throw WalkFailure(at(number, step) + ": $seat has no process to end")
            waitFor(number, step, "the report that $seat is gone") {
                lines().filterIsInstance<kp.model.Fact>().firstOrNull { it.seq.toLong() > before && it.fact in DEATHS && it.subject == seat }
            }
            return null to null
        }
        val value = TableFacts.lookup(script.facts.table(stage)[name], ref) ?: throw WalkFailure(at(number, step) + ": its table has no value for $ref")
        if (name == REFUSALS_TODAY && seat != null && !script.onTheOffice && refused(number, step, seat, value)) return null to null
        office.changed(ref, value, script.stageId(stage))
        return null to null
    }

    /**
     * A seat's refusals today as the walk's table gives them (S4.12, the triage of its SC-10): the engine reads
     * `refusals.today` from the log alone — a `refused` line of a seat's own message — so the player sends, in the seat's
     * name, as many messages as its count lacks, each of one of Bora's own kinds, which the mailroom refuses by its `from`.
     * The mailroom writes each with its `refused` line and reports the fact itself, as it does for any seat's refusal: the
     * player reports nothing more. True when it sent one; false — the fact reported as the table gives it — when the
     * count is there already. Never on the office: there the office's log is the fact, and a refusal made up on it would
     * count against a real seat.
     */
    private fun refused(number: Int, step: Walk.Step, seat: String, value: Datum): Boolean {
        val wanted = (value as? Datum.Number)?.value?.toLong() ?: throw WalkFailure(at(number, step) + ": $REFUSALS_TODAY of $seat is no number: ${value.json()}")
        val kind = office.rules.ruleSet.kinds.values.firstOrNull { it.from.singleOrNull() == BORA }?.name
            ?: throw WalkFailure(at(number, step) + ": the rules hold no kind only Bora sends, to refuse in $seat's name")
        val day = office.clock.now().atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()
        var counted = office.state.refusalsOn(seat, day)
        if (counted >= wanted) return false
        // Bounded (S4.16 T8, Collite/keporkak#104): each refusal must grow the seat's count towards the table's; one that does
        // not fails the step, rather than sending again in the seat's name without end.
        while (true) {
            val input = JsonObject(mapOf(KIND to JsonPrimitive(kind), STAGE to JsonPrimitive(script.stageId(stage)),
                SUBJECT to JsonPrimitive("a refusal $REFUSALS_TODAY counts (${walk.name} step $number)"), ARGS to JsonObject(emptyMap())))
            val answer = when (val offer = refuse(Sender.Seat(seat), input)) {
                is Offer.Answered -> offer.answer
                is Offer.Malformed -> throw WalkFailure(at(number, step) + ": the refusal sent in $seat's name is no message — $offer")
            }
            this.counted += answer.id
            val today = answer.refusalsToday?.toLong() ?: throw WalkFailure(at(number, step) + ": the message sent in $seat's name was not refused: ${answer.status}")
            if (today <= counted) throw WalkFailure(at(number, step) + ": a refusal in $seat's name left its $REFUSALS_TODAY at $today, not past $counted — the table's $wanted cannot be reached")
            counted = today
            if (today >= wanted) return true
        }
    }

    /** Waits until a Claude seat has a turn in flight — [seat] is busy — at most the walk's `wait`, by the office's clock. */
    private fun busy(number: Int, step: Walk.Step, seat: String, own: OwnSteps) {
        withinTheWalksWait(own, { throw WalkFailure(at(number, step) + ": " + it) }, { "$seat had no turn in flight in ${shown(own.wait)} — its transcript: ${own.transcript(seat)}" }) {
            if (own.busy(seat)) Unit else null
        }
    }

    /** Waits until a Claude seat's turn in flight has ended — [seat] is idle — at most the walk's `wait`, by the office's clock. */
    private fun idle(number: Int, step: Walk.Step, seat: String, own: OwnSteps) {
        withinTheWalksWait(own, { throw WalkFailure(at(number, step) + ": " + it) }, { "$seat's turn did not end in ${shown(own.wait)} — its transcript: ${own.transcript(seat)}" }) {
            if (own.idle(seat)) Unit else null
        }
    }

    /**
     * Waits until [found] finds something on the log, at most [WAIT_MILLIS]: what the step waits for, as [what] says. With
     * Claude seats, the seats having used more tokens than the walk allows ends it too, unless not [failing].
     */
    private fun <T : Any> waitFor(number: Int, step: Walk.Step, what: String, failing: Boolean = true, found: () -> T?): T {
        val end = System.nanoTime() + WAIT_MILLIS * 1_000_000
        var version = office.changes.version()
        val saying = Saying("${at(number, step)}: waiting for $what")
        while (true) {
            found()?.let { return it }
            saying.now()
            if (failing) own?.failure()?.let { throw WalkFailure(at(number, step) + ": " + it) }
            if (failing) failedOperation()?.let { throw WalkFailure(it) }
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0 || office.closed) throw WalkFailure(at(number, step) + ": waited ${WAIT_MILLIS / 1000}s for $what")
            version = office.changes.await(version, minOf(left, POLL_MILLIS))
        }
    }

    /** The seat a step asks to remove — the TeamLead's `session-request` with `action: remove` — or null. */
    private fun removed(step: Walk.Step): String? =
        if (step.kind == SESSION_REQUEST && step.fields(ARGS)[ACTION] == Datum.Text(REMOVE)) (step.fields(ARGS)[SEAT] as? Datum.Text)?.value else null

    /**
     * Waits until [seat] has no turn in flight, at most the walk's `wait` by the office's clock (Amendment 51): what a
     * TeamLead would wait for before it asks to remove a seat, so that the turn ends and reports its usage.
     */
    private fun betweenTurns(number: Int, step: Walk.Step, seat: String, own: OwnSteps) {
        withinTheWalksWait(own, { throw WalkFailure(at(number, step) + ": " + it) }, { "the turn $seat has in flight did not end in ${shown(own.wait)} — its transcript: ${own.transcript(seat)}" }) {
            if (inFlight(seat, own)) null else Unit
        }
    }

    /**
     * Waits until the stage's list holds no Found line left to triage, at most the walk's `wait` by the office's clock
     * (contracts.md §12, Amendment 54): what a TeamLead would wait for before a `merge` or a `stage-exit`, which require
     * `list.found_untriaged` = 0, while no seat holds the Principal (before P4). The fact is read as the service reads it;
     * the wait is printed as it begins — again only if what it waits for changes — and nothing is sent while it lasts. The
     * lines are triaged by hand in the office's project checkout.
     */
    private fun triaged(number: Int, step: Walk.Step, own: OwnSteps) {
        var waiting: String? = null
        withinTheWalksWait<Unit>(own, { throw WalkFailure(at(number, step) + ": " + it) }, { "the Principal's triage did not come in ${shown(own.wait)}: $waiting" }) {
            val left = untriaged() ?: return@withinTheWalksWait Unit
            if (left != waiting) out("waiting for the Principal's triage: $left")
            waiting = left
            null
        }
    }

    /**
     * The stage's Found lines left to triage, as the service reads `list.found_untriaged` now: `<n> Found lines in <the
     * list>`, the list by its path in the project checkout; null when the fact reads 0.
     */
    private fun untriaged(): String? {
        val stageId = script.stageId(stage)
        return when (val read = StageFacts.observed(office.rules, office.name, office.project, stageId, listOf(FOUND_UNTRIAGED)).getValue(FOUND_UNTRIAGED)) {
            is kp.facts.Observation.Value -> (read.value as? Number)?.toLong()?.takeUnless { it == 0L }?.let { "$it Found lines in ${read.evidence.substringBefore('#')}" }
            is kp.facts.Observation.Unknown -> "$FOUND_UNTRIAGED of $stageId is unknown — ${read.missing}"
        }
    }

    /** Whether [seat] has a turn in flight: one of its turns has begun and not ended, or a wake of it is on its way to begin one. */
    private fun inFlight(seat: String, own: OwnSteps): Boolean =
        own.busy(seat) || office.state.operations.any { it.op == SEAT_WAKE && (it.with.fields[SEAT] as? Datum.Text)?.value == seat }

    /**
     * Whether [seat] has ended its turn and nothing is left that could give it another (contracts.md §12, Amendment 54): it
     * has a live session and no turn in flight (Amendment 53), no operation of its own on its way — a start, a re-seat, a
     * wake — and no unread mail but quiet copies, which wake no seat (contracts.md §2.2, Amendment 61). A seat whose process is
     * gone and not yet re-seated has no live session: it is waited for, as the robots' re-seat is about to be on its way. A
     * wait of the rules still open on the stage holds nothing here.
     */
    private fun endedItsTurn(seat: String, own: OwnSteps): Boolean {
        val engine = kp.engine.Engine(office.rules.ruleSet)
        return own.idle(seat) && !inFlight(seat, own) &&
            office.state.operations.none { it.op in SEAT_OPERATIONS && (it.with.fields[SEAT] as? Datum.Text)?.value == seat } &&
            office.unread(seat).all { engine.quietCopy(it.kind, it.to.value, seat) }
    }

    /**
     * On the office (contracts.md §12, Amendment 50; S3.16): the first operation of this run that ended `failed` where no
     * step of the walk expects it to fail (`expect: {result: failed}` on the step that names it) — said with its step: the
     * one that names the operation, else the one about the message that set it going — a seat's own message not taken yet
     * is the step waited for (S4.0 T7) — else the last step played. Null when there is none, and off the office.
     */
    private fun failedOperation(): String? {
        if (!script.onTheOffice) return null
        val failed = lines().filterIsInstance<Op>().firstOrNull { op ->
            op.seq.toLong() > script.since && op.phase == FAILED && walk.steps.none { it.operation == op.op && it.text(REQUEST)?.let(ids::get) == op.cause && it.expect[RESULT] == Datum.Text(FAILED) }
        } ?: return null
        val named = walk.steps.withIndex().firstOrNull { (_, step) -> step.operation == failed.op && step.text(REQUEST)?.let(ids::get) == failed.cause }?.let { (index, step) -> index + 1 to step }
        val about = played.lastOrNull { it.message == failed.cause && it.step.operation == null }?.let { it.number to it.step }
        // A seat's own message not taken yet (S4.0 T7): its step is the one waited for, whichever the player read first — the
        // message, or the failure its judgement set going.
        val waited = awaited?.takeIf { awaiting?.let { seat -> ownNotTaken(seat, failed.cause) } == true }
        val (number, step) = named ?: about ?: waited ?: played.lastOrNull()?.let { it.number to it.step } ?: return null
        return at(number, step) + ": ${failed.op} for ${failed.cause} ended failed — ${failed.reason ?: "no reason given"}"
    }

    /** [id] is a message of [seat]'s own, by the seat, that no own step of it has taken yet. */
    private fun ownNotTaken(seat: String, id: String): Boolean =
        lines().filterIsInstance<Message>().any { it.id.value == id && it.from.value == seat && it.by == "$SEAT_BY$seat" && it.seq.toLong() > (taken[seat] ?: 0L) }

    // ---- what a step expects

    private fun check(played: Played) {
        val step = played.step
        val expect = step.expect
        val refused = played.outcome == REFUSED
        if (refused && expect[REFUSED_KEY] != Datum.Bool(true)) fail(played, "delivered", REFUSED)
        if (played.outcome == HELD && expect.isNotEmpty() && expect[HELD] != Datum.Bool(true)) fail(played, "delivered", HELD)
        expect.forEach { (key, value) ->
            val actual: Datum = when (key) {
                STATE_KEY -> Datum.Text(ownState(played).stage(played.stage) ?: Walk.PLANNED)
                STATES_KEY -> Datum.Fields((value as Datum.Fields).fields.keys.associateWith { machine -> Datum.Text(machineState(machine, played) ?: "-") })
                // The transitions the step's own judgement fired, by their rules, as the walker lists them (S3.6 T4): its message's —
                // a robot's was judged before the step found it — or its operation result's, among the lines the step wrote.
                // KP S6.7 T8: an observation's — caused by no message — among the lines its step wrote, as [observed] reads them.
                TRANSITIONS -> Datum.Items(lines().let { all ->
                    val messages = all.filterIsInstance<Message>().map { it.id.value }.toSet()
                    all.filterIsInstance<kp.model.Transition>().filter {
                        if (played.message == null && step.operation == null && step.fields.containsKey(EVENT)) it.seq.toLong() in played.first..played.last && it.cause !in messages
                        else it.cause == played.message && (step.operation == null || it.seq.toLong() in played.first..played.last)
                    }
                }.mapNotNull { it.rule }.map(Datum::Text))
                // Each seat the step names, its state (S3.6 T2).
                SEATS_KEY -> Datum.Fields((value as Datum.Fields).fields.keys.associateWith { seat -> Datum.Text(ownState(played).machine(SEAT, seat)?.state ?: PROVISIONED) })
                SENDS -> Datum.Items(sends(played).map { Datum.Text(it.kind) })
                WAKES -> Datum.Items(wakes(played).map { Datum.Text(it.second) })
                RULES -> Datum.Items((sends(played).map { it.by.removePrefix(ROBOT) } + wakes(played).map { it.first }).distinct().map(Datum::Text)).let { fired ->
                    if (liveEnd(played)) heardAsTheWalkSays(fired, value) else fired
                }
                HELD -> Datum.Bool(played.outcome == HELD)
                // The class the step's message went under, as its `delivered` record says (KP S5.2 T6): the walker judges it too.
                CLASS_KEY -> Datum.Text(played.message?.let { id -> lines().filterIsInstance<kp.model.Delivered>().lastOrNull { it.id == id }?.deliveryClass } ?: "-")
                // An operation's result, as its step ended it (S3.16): on the office a step expects a failure so, never gives one.
                RESULT -> Datum.Text(played.outcome?.takeIf { step.operation != null } ?: "-")
                REFUSED_KEY -> Datum.Bool(refused)
                // The refusal in the walker's words ("no arrow from …", "body line cap exhausted"), as the walker says it of
                // the engine's `refused` record; the walk names a part of them (KP S5.2 review-081 B1).
                REFUSAL_CONTAINS -> refusalWords(played).let { words -> if (words != null && (value as? Datum.Text)?.value?.let(words::contains) == true) value else Datum.Text(words ?: "-") }
                // The rule that refuses the step: the walker, the engine's walk harness and here a rehearsal and a hero hold
                // the step to it — another rule refusing it fails the step (S2.8; S2.9 T6).
                REFUSED_BY -> Datum.Text(refusal(played)?.rule ?: "-")
                // Never reached: a key no player judges fails the walk's loading (Expectations, KP S5.2 T6).
                else -> throw WalkFailure(at(played.number, step) + ": expects '$key', which the harness does not read")
            }
            if (actual != value) fail(played, value.shown(), actual.shown(), key)
        }
    }

    /** A step that ends a live seat's process: its end is the driver's to report (S2.4), the walk's fact or not. */
    private fun liveEnd(played: Played): Boolean =
        script.live != null && (played.step.fields(EVENT)[FACT] as? Datum.Text)?.value in DEATHS

    /**
     * The rules a live seat's end fired, read as the walk names them (S2.9 T3): the driver reports the process gone and the
     * protocol closed each as it happens, in either order, and the first is the one event — heard by the rule on that
     * fact, the walk's or its twin on the seat's other end. A rule on the other end stands for the walk's at its place;
     * what it sends is checked as `sends`.
     */
    private fun heardAsTheWalkSays(fired: Datum.Items, named: Datum): Datum {
        val walk = (named as? Datum.Items)?.items.orEmpty().map { (it as? Datum.Text)?.value }
        val heard = fired.items.map { (it as? Datum.Text)?.value }
        val same = walk.size == heard.size && walk.zip(heard).all { (want, got) -> want == got || twins(ROBOT + want, ROBOT + got) }
        return if (same) named else fired
    }

    /**
     * A robot's rule on one of a seat's ends and its twin on the other — the same `if` and `then`, the other end's fact —
     * with live seats: either may be the one that heard it first (S2.9 T3). No other rule stands for it: past the cap a
     * death is heard by POOL-11 or POOL-13, under it by POOL-1 or POOL-12, and one is not the other (S3.4 T4, review-023).
     */
    private fun twins(by: String, other: String): Boolean {
        if (script.live == null) return false
        val rules = office.rules.ruleSet.robots.values.flatMap { it.rules }.associateBy { ROBOT + it.id }
        val one = rules[by] ?: return false
        val two = rules[other] ?: return false
        fun end(rule: kp.rules.RobotRule) = (rule.on as? RobotTrigger.Fact)?.name
        return end(one) in DEATHS && end(two) in DEATHS && end(one) != end(two) && one.condition == two.condition && one.then == two.then
    }

    private fun fail(played: Played, expected: String, actual: String, key: String = "outcome"): Nothing {
        val refusal = refusal(played)?.let { " — refused ${it.id} by ${it.rule}: ${it.requirement}" + (it.failed?.let { failed -> " (failed: $failed)" } ?: "") } ?: ""
        throw WalkFailure("${at(played.number, played.step)}: expected $key $expected, found $actual$refusal")
    }

    private fun refusal(played: Played): Refused? = played.message?.let { id -> lines().filterIsInstance<Refused>().lastOrNull { it.id == id } }

    /**
     * The step's refusal as the walker words it (`scripts/check-rules.py`, `Refusal`), read from the engine's `refused`
     * record: refused by a transition — no arrow of the step's kind left the stage's state; by the kind, for the body's
     * line cap, for its `max_fires`, or for a requirement, the rules' own words then. Null: the step was not refused.
     */
    private fun refusalWords(played: Played): String? {
        val refused = refusal(played) ?: return null
        val kind = played.step.kind ?: "-"
        val requirement = refused.requirement.orEmpty()
        val arrows = office.rules.ruleSet.lifecycle.machines.values.flatMap { machine -> machine.transitions.map { it.id } }
        return when {
            refused.rule in arrows -> "no arrow from ${ownState(played).stage(played.stage) ?: Walk.PLANNED} for $kind"
            requirement.startsWith("caps.body_lines") -> "body line cap exhausted"
            requirement.startsWith("max_fires") || requirement.startsWith("caps.max_fires_default") -> "kind $kind cap exhausted"
            else -> "kind $kind requirement failed: $requirement"
        }
    }

    /**
     * The state the step's own judgement left: the log folded through the record of its message — or its operation's
     * result, or its fact — and the moves and requests written with it, before anything that judgement made the
     * mailroom or a robot send. What a robot sends in answer is a step of its own in a walk (`by: robot:…`). That cut
     * falls inside the judgement, so its lines are applied as written (`settled`, Amendment 23).
     */
    private fun ownState(played: Played): kp.engine.State {
        val lines = lines()
        val window = lines.filter { it.seq.toLong() in played.first..played.last }
        val anchor = when {
            played.step.operation != null -> window.lastOrNull { it is Op && it.op == played.step.operation && it.cause == played.message && it.phase != REQUESTED }
            played.message != null -> lines.lastOrNull { (it is Delivered && it.id == played.message) || (it is Held && it.id == played.message) || (it is Refused && it.id == played.message) }
                ?: lines.firstOrNull { it is Message && it.id.value == played.message }
            else -> window.firstOrNull { it is kp.model.Fact } ?: window.firstOrNull()
        } ?: return kp.engine.fold(lines.filter { it.seq.toLong() < played.first }).settled()
        val after = lines.dropWhile { it.seq < anchor.seq }.drop(1)
        val own = after.takeWhile { it is kp.model.Transition || (it is Op && it.phase == REQUESTED) || it is kp.model.Read || it is kp.model.Rules }
        val end = (own.lastOrNull() ?: anchor).seq
        return kp.engine.fold(lines.filter { it.seq <= end }).settled()
    }

    /** The state of [machine] the step speaks of: a seat — the one its args or trigger name, else its stage's coder; Bora's presence; its message's thread. */
    private fun machineState(machine: String, played: Played): String? {
        val state = ownState(played)
        return when (machine) {
            SEAT -> {
                val seat = (played.step.fields(ARGS)[SEAT] ?: played.step.fields(TRIGGER)[SEAT] as? Datum.Text)?.let { (it as? Datum.Text)?.value }
                    ?: (script.facts.table(stage).observe(FactRef(SEAT_NAME, mapOf(OF to Datum.Text(CODER))), played.stage) as? Datum.Text)?.value
                seat?.let { state.machine(SEAT, it)?.state ?: PROVISIONED }
            }
            PRESENCE -> state.presence(BORA) ?: PRESENT
            FLAG_THREAD -> played.message?.let { id -> (state.delivered[id]?.thread ?: state.pending[id]?.thread) }?.let { state.machine(FLAG, it)?.state ?: ASKED }
            else -> throw WalkFailure(at(played.number, played.step) + ": expects the state of '$machine', which the harness does not read")
        }
    }

    /**
     * What the robots sent on this step: in reply to its message — or, for an operation, to the message that requested
     * it, among the lines the step wrote; for a reported fact, the sends with no `re` the step wrote.
     */
    /**
     * What [played] did as the walker's `TRACE` names it after a step (S4.16): among the lines the step wrote — read whenever
     * asked, so what a later result of its operations did is that step's — the transitions its own judgement fired, its
     * message's or result's, or an observation's, caused by no message; and the kinds the robots sent and the modes they woke
     * on it, each in the order written.
     */
    fun observed(played: Played): Triple<List<String>, List<String>, List<String>> {
        val all = lines()
        // A message's step is its own judgement — a robot's was judged before the step found it — from its line to its `judged`;
        // an operation's result or an observation, the lines the step wrote.
        val own = played.message?.takeIf { played.step.operation == null }?.let { id -> all.firstOrNull { it is Message && it.id.value == id } }
        val window = own?.let { line ->
            line.seq.toLong()..(all.firstOrNull { it is kp.model.Judged && it.seq.toLong() > line.seq.toLong() }?.seq?.toLong() ?: Long.MAX_VALUE)
        } ?: played.first..played.last
        val lines = all.filter { it.seq.toLong() in window }
        val messages = all.filterIsInstance<Message>().map { it.id.value }.toSet()
        // A held message let go in an arrival's judgement fires its arrows there: the walker counts them with that arrival's step
        // — not a robot's send judged with it, which is a step of its own — and none with the held message's step. An operation's
        // result is its request's. An unordered event's step counts what the robots' sends judged with it fired, as the walker
        // plays each event with what it sends (`happen`).
        val held = all.filterIsInstance<kp.model.Held>().map { it.id }.toSet()
        val event = played.step.fields.containsKey(Walk.UNORDERED_IN)
        val robots = played.step.text(BY)?.startsWith(ROBOT) == true
        val transitions = lines.filterIsInstance<kp.model.Transition>().filter { transition ->
            val cause = transition.cause
            when {
                played.step.operation != null -> cause == played.message
                cause in held -> cause != played.message && !robots
                event -> true
                played.message == null -> cause !in messages
                else -> cause == played.message
            }
        }.mapNotNull { it.rule }
        return Triple(transitions, sends(played).filter { it.seq.toLong() in window }.map { it.kind }, wakes(played, window).map { it.second })
    }

    private fun sends(played: Played): List<Message> = lines().filterIsInstance<Message>().filter { message ->
        message.by.startsWith(ROBOT) && when {
            played.step.operation != null -> message.re?.value == played.message && message.seq.toLong() in played.first..played.last
            played.message == null -> message.re == null && message.seq.toLong() in played.first..played.last
            else -> message.re?.value == played.message
        }
    }

    /**
     * The robots' own seats woken on this step: (rule, mode) of each `seat.wake` requested for it in a mode — not a seat
     * woken with a message it was sent (S2.4).
     */
    private fun wakes(played: Played, window: LongRange? = null): List<Pair<String, String>> = lines().filterIsInstance<Op>().filter { op ->
        op.op == SEAT_WAKE && op.phase == REQUESTED && op.with?.containsKey(MODE) == true && (window == null || op.seq.toLong() in window) && when {
            played.step.operation != null || played.message == null -> op.seq.toLong() in played.first..played.last && (played.message == null || op.cause == played.message)
            else -> op.cause == played.message
        }
    }.map { op -> ((op.with?.get(RULE) as? JsonPrimitive)?.content ?: "?") to ((op.with?.get(MODE) as? JsonPrimitive)?.content ?: "?") }

    // ---- the log

    /** The log as it counts: a voided judgement's lines but its first are left out (Amendment 23). */
    private fun lines(): List<Envelope> = office.lines().counted().map { it.entry }

    private fun last(): Long = lines().lastOrNull()?.seq?.toLong() ?: 0L

    private fun state(stageId: String): String = office.state.stage(stageId) ?: Walk.PLANNED

    private fun messageOf(lines: List<Envelope>, id: String): Message? = lines.filterIsInstance<Message>().firstOrNull { it.id.value == id }

    /** What happened to message [id]: its last record — delivered, held or refused — or `written` when none says yet. */
    private fun outcome(lines: List<Envelope>, id: String): String = lines.lastOrNull { line ->
        (line is Delivered && line.id == id) || (line is Held && line.id == id) || (line is Refused && line.id == id)
    }.let { line ->
        when (line) {
            is Delivered -> DELIVERED
            is Held -> HELD
            is Refused -> REFUSED
            else -> WRITTEN
        }
    }

    private fun at(number: Int, step: Walk.Step): String =
        "walk ${walk.name} step $number (" + listOfNotNull(step.id, step.who ?: step.text(BY), step.kind ?: step.operation ?: step.fields(EVENT)[FACT]?.let { (it as? Datum.Text)?.value }).joinToString(" · ") + ")"

    private fun describe(played: Played): String {
        val step = played.step
        val what = step.kind ?: step.operation ?: (step.fields(EVENT)[FACT] as? Datum.Text)?.value ?: "facts"
        val who = step.text(BY) ?: step.who ?: ""
        return "${played.number} · $who $what: ${played.outcome ?: "done"}" + (played.message?.let { " $it" } ?: "") + " · ${played.stage} is ${state(played.stage)}"
    }

    private fun Datum.shown(): String = when (this) {
        is Datum.Text -> value
        else -> json()
    }

    private companion object {
        const val STAGE = "stage"
        /** KP S5.9 T3: the arg that names a phase, and a phase as a walk writes it. */
        const val PHASE_ARG = "phase"
        val PHASE_WORD = Regex("^P[0-9]+$")
        const val KIND = "kind"
        const val SUBJECT = "subject"
        const val ARGS = "args"
        const val RE = "re"
        const val TO = "to"
        const val BY = "by"
        const val BODY = "body"
        const val EVENT = "event"
        const val FACT = "fact"
        const val TRIGGER = "trigger"
        const val SIGNED = "signed"
        const val REQUEST = "request"
        const val RESULT = "result"
        private const val COMMIT_PUSH = "project.commit_push"
        private const val PUSH_CONFLICT = "project.push_conflict"
        private const val PUSH_SETTLED = "project.push_settled"
        private const val CONFORMANCE = "office.conformance"
        private const val PROBES_FAILED = "stage.probes_failed"
        private const val PROBES = "probes"
        private const val PASSED = "passed"
        const val SESSION_REQUEST = "session-request"
        /** The kinds a TeamLead sends only once the Principal has triaged every Found line: `merge`, `stage-exit` (Amendment 54). */
        val TRIAGED = setOf("merge", "stage-exit")
        /** The count of a stage's Found lines not yet triaged (contracts.md §4.4). */
        const val FOUND_UNTRIAGED = "list.found_untriaged"
        const val ACTION = "action"
        const val REMOVE = "remove"
        const val REASON = "reason"
        const val MAILROOM = "mailroom"
        const val BORA = "bora"
        const val ROBOT = "robot:"
        /** How long a wait lasts before the rehearsal says what it waits for (S4.16). */
        const val SAY_AFTER_MILLIS = 2_000L
        const val BORA_ACTED = "bora.acted"
        /** A seat's refusals today (contracts.md §4.4), read from the log alone: the player writes what the table gives (S4.12). */
        const val REFUSALS_TODAY = "refusals.today"
        const val SEAT = "seat"
        const val SEAT_NAME = "seat.name"
        const val SEAT_WAKE = "seat.wake"
        /** A seat's own operations that give it a turn, or a session to have one in (contracts.md §4.4): a start, a re-seat, a wake. */
        val SEAT_OPERATIONS = setOf("seat.start", "seat.reseat", SEAT_WAKE)
        const val OF = "of"
        const val CODER = "coder"
        const val PROVISIONED = "provisioned"
        const val PRESENCE = "presence"
        const val PRESENT = "present"
        const val FLAG_THREAD = "flag_thread"
        const val FLAG = "flag"
        const val ASKED = "asked"
        const val RULE = "rule"
        const val MODE = "mode"
        const val REQUESTED = "requested"
        const val OK = "ok"
        const val FAILED = "failed"
        const val DELIVERED = "delivered"
        const val HELD = "held"
        const val REFUSED = "refused"
        const val STATE_KEY = "state"
        const val STATES_KEY = "states"
        const val CLASS_KEY = "class"
        const val SEATS_KEY = "seats"
        const val TRANSITIONS = "transitions"
        /** `<an unordered step's id>/<kind>`, or `…/<kind>/<n>`: a message its events made a robot or the mailroom send. */
        val SENT_IN_A_GROUP = Regex("^(.+)/([a-z][a-z-]*)(?:/[0-9]+)?$")
        const val SENDS = "sends"
        const val WAKES = "wakes"
        const val RULES = "rules"
        const val REFUSED_KEY = "refused"
        const val REFUSAL_CONTAINS = "refusal_contains"
        const val WRITTEN = "written"
        const val SEAT_BY = "seat:"
        /** In a step's body, the throwaway project's path: where a seat finds its list and STATUS (S2.5). */
        const val PROJECT = "{project}"
        const val REFUSED_BY = "refused_by"
        const val WRITES = "writes"
        /** On a step that reports a Claude seat's death: its process ends while a turn of it is in flight (S3.5). */
        const val IN_ITS_TURN = "in_its_turn"
        const val FILE = "file"
        const val LINE = "line"
        /** In a step's `writes:` line, the office's day (UTC). */
        const val DATE = "{date}"
        /** What `{date}` of a line already written reads as: any day. */
        const val ANY_DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}"
        /** A seat's death, as a walk reports it. */
        val DEATHS = Script.DEATHS_OF_A_SEAT
        const val WAIT_MILLIS = 120_000L
        const val POLL_MILLIS = 1_000L
    }
}

/**
 * The record of a play that failed with [failure] — [said] — as [write] writes it; one that cannot be written, whatever
 * stops it — an `Error` too — is said beside the play's failure, after it, never in its place (Amendment 38; S3.11 T8,
 * Collite/keporkak#67, 5).
 */
internal fun <T> recordOf(failure: Throwable, said: String, write: () -> T): T = try {
    write()
} catch (unwritten: Throwable) {
    throw WalkFailure("$said — and its record could not be written: $unwritten").apply { initCause(failure) }
}
