package kp.daemon.seats

import kp.daemon.InForceRules
import kp.daemon.Journal
import kp.daemon.Office
import kp.engine.Datum
import kp.engine.FactRef
import kp.engine.MachineState
import kp.engine.State
import kp.facts.BudgetFacts
import kp.facts.Observation
import kp.facts.TurnEnded
import kp.driver.SeatFacts
import kp.driver.UsageWindow
import kp.model.Fact
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kp.mailroom.FactSource
import kp.model.Envelope
import java.time.Instant
import java.time.ZoneId
import kotlin.time.toJavaDuration
import kp.rules.duration

/**
 * The pool's facts and the budgets' (contracts.md §4.4, Amendment 44; S3.13): the nine facts the rules ask that nothing
 * else answers — and an office's standing seats' two (Amendment 56; S4.0): `pool.standing`, the pool's word, and
 * `pool.standing_missing`, the pool's word against the log — each answered when a judgement or a view asks, from the pool as in force at that ask and the folded
 * state, with a value and its evidence; and a seat's four — `seat.name`, `seat.role`, `seat.model`, `seat.effort` — of a
 * role in a stage or of a seat, from the log (Amendment 47; S3.14). A fact that is unknown is answered null; what was
 * missing goes to the journal when a judgement asked, and a view writes none (Amendment 34).
 */
class PoolFacts(private val office: String, private val say: (String) -> Unit = Journal::say) : FactSource {
    /**
     * What it reads: the rules in force, the fold, the log as it counts, the clock; and of the seats the daemon drives —
     * none for `just facts`, which runs no seat — the model and the effort each was started with ([bound]) and what the
     * vendor last reported of a subscription through them ([reports]).
     */
    class Reading(
        val rules: () -> InForceRules?,
        val state: () -> State,
        val lines: () -> List<Envelope>,
        val now: () -> Instant,
        val bound: (String) -> Pair<String, String>? = { null },
        val reports: () -> List<kp.facts.VendorReport> = { emptyList() },
        /** The message whose arrival is being judged, not yet on the log (Amendment 47): a `session-report` names a seat not yet started. */
        val arriving: () -> kp.model.Message? = { null },
        /** S4.6 (Amendment 119): what the seats hold of a seat now ([Session]); none for `just facts`, which runs no seat. */
        val session: (String) -> Session? = { null },
        /** S4.6 (Amendment 119): the office machine's zone, in which `clock.due` reads the day and the time — read at each ask. */
        val zone: () -> ZoneId = { ZoneId.systemDefault() },
    )

    /**
     * A seat as the daemon's seats hold it now (S4.6, Amendment 119): whether it is in a turn, since when it has been in none —
     * its session opened or its last turn ended; null when they hold no session of it — and how many robots' wakes they keep
     * for it, a job its session died in among them.
     */
    data class Session(val busy: Boolean, val since: Instant?, val kept: Int)

    @Volatile private var reading: Reading? = null

    /** Reads [office]'s rules, fold, log and clock from now on, and what [seats] know of the seats they drive. */
    fun reading(office: Office, seats: Seats? = null) = reading(Reading({ office.rules }, { office.state }, { office.counted() }, { office.clock.now() },
        bound = { seat -> seats?.binding(seat)?.let { it.model to it.effort } }, reports = { seats?.reports().orEmpty() }, arriving = office::arriving,
        session = { seat -> seats?.now(seat) }, zone = { seats?.zone ?: ZoneId.systemDefault() }))

    /** Reads what [reading] hands over from now on. */
    fun reading(reading: Reading) {
        this.reading = reading
    }

    /** A judgement's ask: what is unknown goes to the journal, each time. */
    override fun observe(fact: FactRef, stage: String?): Datum? = answer(fact, stage, journal = true).value

    /** KP S6.7 T1: the answer, and when it is unknown, why. */
    override fun read(fact: FactRef, stage: String?): kp.engine.FactAnswer = answer(fact, stage, journal = true)

    /** A view's ask: the same answer, and no journal line (Amendment 34). */
    val view: FactSource = FactSource { fact, stage -> answer(fact, stage, journal = false).value }

    /**
     * [fact]'s answer for an ask about [stage], with its evidence, and the fact as it was read — a parameter left out
     * taken as the ask's — what `just facts` prints; null when it is not the pool's. Nothing it reads throws out of it:
     * what cannot be read is unknown, with why.
     */
    fun observation(fact: FactRef, stage: String?): Pair<FactRef, Observation>? {
        if (fact.name !in ANSWERED) return null
        val read = reading ?: return fact to Observation.Unknown("the daemon has not folded its log yet")
        val rules = read.rules() ?: return fact to Observation.Unknown("the daemon has not read its rules yet")
        val asked = Asked(fact, stage, read, rules)
        return asked.fact to try {
            asked.answer()
        } catch (error: Exception) {
            Observation.Unknown(error.toString())
        }
    }

    /** One ask: [given] about [stage], read from [read] with [rules] — the pool as in force at the ask. */
    private inner class Asked(given: FactRef, private val stage: String?, private val read: Reading, private val rules: InForceRules) {
        private val pool = rules.ruleSet.pool
        private val roster = pool.roster
        private val levels = Levels(roster, rules.texts)
        private val state by lazy { read.state() }
        private val log by lazy { SeatLog(read.lines()) }

        /** The fact as it is read: `office.computer_use` with no office asks for this one's. */
        val fact: FactRef = if (given.name == COMPUTER_USE && OFFICE !in given.params) FactRef(given.name, given.params + (OFFICE to Datum.Text(office))) else given

        private fun param(name: String): String? = (fact.params[name] as? Datum.Text)?.value

        fun answer(): Observation = when (fact.name) {
            RANK -> seat { seat, line -> Observation.Value(line.index, "$seat runs ${line.value.model} at ${line.value.effort}: ${where(ROSTER, "$ORDER.${line.index}")}") }
            MODEL_RANK -> seat { seat, line ->
                val first = firstOf(line.value.model)!!
                Observation.Value(first.index, "$seat runs ${line.value.model}, whose first line is ${where(ROSTER, "$ORDER.${first.index}")}")
            }
            FLOOR_RANK -> firstOf(roster.reviewFloor)?.let { first ->
                Observation.Value(first.index, "review.floor ${roster.reviewFloor} (${where(ROSTER, "review.floor")}), whose first line is ${where(ROSTER, "$ORDER.${first.index}")}")
            } ?: Observation.Unknown("the review floor ${roster.reviewFloor} is in no line of $ROSTER's order")
            SEAT_AVAILABLE -> available()
            STANDING -> standing { seat, entry -> Observation.Value(entry != null, if (entry != null) "$seat is a standing seat of office $office, as ${entry.role}: ${standingAt()}" else "${standingAt()} names no standing seat $seat") }
            MISSING -> standing { seat, entry -> missing(seat, entry) }
            COMPUTER_USE -> computerUse()
            SLOT_OPEN -> rooms { rooms -> Observation.Value(slotOpen(rooms), rooms.joinToString("; ") { it.told }) }
            SLOTS_OVER -> rooms { rooms -> Observation.Value(slotsOver(rooms), rooms.joinToString("; ") { it.told }) }
            CONSUMPTION -> subscription { subscription ->
                val window = param(WINDOW) ?: return@subscription Observation.Unknown("no parameter window")
                BudgetFacts.consumption(read.reports(), subscription, window, read.now())
            }
            SEAT_NAME -> named { seat, how -> Observation.Value(seat, how) }
            SEAT_ROLE -> named { seat, how ->
                ((if (read.bound(seat) == null) reported(seat)?.role else null) ?: log.known[seat]?.role)?.let { Observation.Value(it, "$how; its role $it") }
                    ?: Observation.Unknown("the log names no role $seat was started for")
            }
            SEAT_MODEL, SEAT_EFFORT -> named { seat, how ->
                when (val line = lineOf(seat)) {
                    is Lined.Of -> Observation.Value(if (fact.name == SEAT_MODEL) line.line.value.model else line.line.value.effort,
                        "$how; it runs ${line.line.value.model} at ${line.line.value.effort}: ${where(ROSTER, "$ORDER.${line.line.index}")}")
                    is Lined.Not -> Observation.Unknown(line.why)
                }
            }
            VS_DAILY_MEDIAN -> subscription { subscription ->
                val (span, least) = pool.budgets.usage.median
                val leastAt = pool.lines[BUDGETS]?.get(LEAST)?.let { "$BUDGETS line $it, $LEAST" } ?: "$BUDGETS, $LEAST"
                BudgetFacts.vsDailyMedian(read.lines().filterIsInstance<Fact>().mapNotNull(::turnEnded), subscription, read.now(), span, least, leastAt)
            }
            SCHEDULED -> scheduledSeat { seat, entry -> Observation.Value(entry != null, if (entry != null) "$seat is a scheduled seat of office $office, as ${entry.role}: ${scheduledAt()}" else "${scheduledAt()} names no scheduled seat $seat") }
            OWED -> scheduledSeat { seat, entry -> owed(seat, entry) }
            JOB_DONE -> scheduledSeat { seat, entry -> jobDone(seat, entry) }
            JOB_OPEN -> jobOpen()
            CLOCK_DUE -> clockDue()
            else -> Observation.Unknown("not answered yet")
        }

        // ---- the scheduled seats and the clock (contracts.md §4.4, §9 "For S4.6", Amendment 119)

        /** The seat the fact names, and its entry under this office's `scheduled` — null when the pool names it not so. */
        private fun scheduledSeat(answer: (String, kp.rules.Standing?) -> Observation): Observation {
            val seat = param(SEAT) ?: return Observation.Unknown("no parameter seat")
            val entry = pool.offices[office] ?: return Observation.Unknown("$OFFICES names no office $office")
            return answer(seat, entry.scheduled?.seats.orEmpty().firstOrNull { it.seat == seat })
        }

        /** Where this office's scheduled seats stand in the pool. */
        private fun scheduledAt(): String = where(OFFICES, "offices.$office.scheduled")

        /**
         * `pool.scheduled_owed` (seat, role): the pool names the seat as scheduled, as that role; the log holds it not live —
         * never started, `retired`, or `provisioned` with no start of it since it was retired ([ScheduledLog.starting]) — and
         * not being retired; and work waits for it: a robot's wake of its role kept, on the log or by the seats, or mail to it
         * unread that is no quiet copy. A seat `provisioned` by a start in flight or ended `ok`, `ready` or `gone` is live:
         * one job asks one start, and a seat that died is retired first (POOL-24).
         */
        private fun owed(seat: String, entry: kp.rules.Standing?): Observation {
            val role = param(ROLE) ?: return Observation.Unknown("no parameter role")
            if (entry == null || entry.role != role) return Observation.Value(false, "${scheduledAt()} names no scheduled seat $seat as $role")
            val held = state.machine(SEAT_MACHINE, seat)?.state
            val log = ScheduledLog(read.lines(), seat, role)
            val retiring = state.operations.any { it.op == SEAT_RETIRE && (it.with.fields[SEAT] as? Datum.Text)?.value == seat }
            val live = when {
                retiring -> "a retire of it is in flight"
                held == null || held == RETIRED -> null
                held == PROVISIONED -> if (log.starting) "the log holds it $PROVISIONED, a start of it in flight or ended ok" else null
                else -> "the log holds it $held"
            }
            if (live != null) return Observation.Value(false, "$seat is a scheduled seat of office $office, as $role (${scheduledAt()}); it is live: $live")
            val waits = waiting(seat, log, unread(seat)) + jobs(seat)
            val how = held?.let { if (it == PROVISIONED) "the log holds it $PROVISIONED with no start of it since it was retired" else "the log holds it $it" } ?: "the log holds no record of it"
            return Observation.Value(waits.isNotEmpty(), "$seat is a scheduled seat of office $office, as $role (${scheduledAt()}); $how; " +
                (waits.joinToString("; ").ifEmpty { "no work waits for it" }))
        }

        /**
         * What waits for [seat]: each robot's wake kept for it on [log], those the seats keep, and each message of [mail] — what
         * `pool.scheduled_owed` reads ([unread], no `retire`: Amendment 120). Its open jobs are [jobs].
         */
        private fun waiting(seat: String, log: ScheduledLog, mail: List<Pair<String, String>>): List<String> {
            val kept = log.kept.map { "a wake of ${it.rule} (${it.mode}) kept since ${it.at}" }
            val held = List(read.session(seat)?.kept ?: 0) { "a wake the seats keep for it" }
            return kept + held + mail.map { (id, kind) -> "$kind $id to it unread" }
        }

        /**
         * Mail to [seat] unread that is no quiet copy (contracts.md §2.2, Amendment 61), and no `retire` (§9 "For S4.33",
         * Amendment 120): a retire ends a seat, the seat it retired will not read it, and it asks no work — read as work, the one
         * that retired `reaper-1` on 21 December started it again, twelve times (D-330, D-331). Its id and kind.
         */
        private fun unread(seat: String): List<Pair<String, String>> = waitingMail(rules.ruleSet, state, seat)

        /** [seat]'s open jobs, oldest first, as the log's `job` records hold them (S5.3, Amendment 124): what `job.open` reads. */
        private fun jobs(seat: String): List<String> = state.openJobs(seat).map { job ->
            "job ${job.id} open since ${job.since}" + (job.deadline?.let { ", promised by $it" } ?: ", its promised time passed or none given")
        }

        /**
         * `seat.job_done` (seat; S5.3 T7, contracts.md §9 "For S5.3", Amendment 124; D-434): read from the log's `job` records and
         * nothing else — unread mail and a kept wake no longer count. A scheduled seat that is `gone` — its session ended, and no
         * arrow re-seats it — whatever its jobs: an open one stays open, and is work that waits (`pool.scheduled_owed`; the
         * triage m-dsk-025054); or one `ready`, in no turn as the seats hold it, with no job open, for the office's
         * `scheduled.linger` since it was last moved to `ready` or its last turn ended, whichever is later. False for a seat the
         * pool does not name as scheduled, and for one in any other state.
         */
        private fun jobDone(seat: String, entry: kp.rules.Standing?): Observation {
            if (entry == null) return Observation.Value(false, "${scheduledAt()} names no scheduled seat $seat")
            val held = state.machine(SEAT_MACHINE, seat)?.state
            val named = "$seat is a scheduled seat of office $office (${scheduledAt()})"
            val open = jobs(seat)
            if (held == GONE) return Observation.Value(true, "$named; the log holds it $GONE: its session ended, and no arrow re-seats it" +
                (if (open.isEmpty()) "" else "; its open job stays open: ${open.joinToString("; ")}"))
            if (held != READY) return Observation.Value(false, "$named; the log holds it ${held ?: "in no state"}")
            val session = read.session(seat)
            val opened = session?.since ?: return Observation.Value(false, "$named; the log holds it $READY, and the daemon's seats hold no session of it")
            if (session.busy) return Observation.Value(false, "$named; it is in a turn")
            if (open.isNotEmpty()) return Observation.Value(false, "$named; ${open.joinToString("; ")}")
            val log = ScheduledLog(read.lines(), seat, entry.role)
            val linger = pool.offices[office]?.scheduled?.linger?.let(::duration)?.toJavaDuration()
                ?: return Observation.Unknown("${where(OFFICES, "offices.$office.scheduled.linger")} is no duration")
            val since = listOfNotNull(opened, log.readySince?.let(::instant)).max()
            val quiet = java.time.Duration.between(since, read.now())
            // The line as build-support/decides-nothing.yaml holds it (S4.6): since S5.3 what it says is "no job open" (a Found line).
            return Observation.Value(quiet >= linger, "$named; $READY, in no turn, nothing unread and no wake kept for ${quiet.seconds}s since $since, " +
                "of a linger of ${linger.seconds}s (${where(OFFICES, "offices.$office.scheduled.linger")})")
        }

        /** `job.open` (seat; S5.3 T7, Amendment 124): the log holds a job of the seat `asked` or `asked_again` with no `closed` after it. */
        private fun jobOpen(): Observation {
            val seat = param(SEAT) ?: return Observation.Unknown("no parameter seat")
            val open = jobs(seat)
            return Observation.Value(open.isNotEmpty(), if (open.isEmpty()) "the log holds no job of $seat open" else open.joinToString("; "))
        }

        /**
         * `clock.due` (name): the office's `schedule` gives [name] a time of day, that time has passed today by the office's clock
         * — the day and the time in the office machine's zone, read at this ask — and the log holds no report of it, `true`, of
         * today. False for a name the schedule does not give.
         */
        private fun clockDue(): Observation {
            val name = param(NAME) ?: return Observation.Unknown("no parameter name")
            val entry = pool.offices[office] ?: return Observation.Unknown("$OFFICES names no office $office")
            val at = where(OFFICES, "offices.$office.schedule.$name")
            val time = entry.schedule[name]?.let(java.time.LocalTime::parse) ?: return Observation.Value(false, "${where(OFFICES, "offices.$office.schedule")} gives no time to $name")
            val zone = read.zone()
            val now = read.now().atZone(zone)
            val today = now.toLocalDate()
            val clock = "it is ${now.toLocalTime().withNano(0)} on $today by the office's clock ($zone)"
            if (now.toLocalTime() < time) return Observation.Value(false, "$name is due at $time ($at); $clock")
            val reported = read.lines().filterIsInstance<Fact>().lastOrNull { fact ->
                fact.fact == CLOCK_DUE && (fact.params?.get(NAME) as? JsonPrimitive)?.contentOrNull == name && fact.value == JsonPrimitive(true) &&
                    instant(fact.at.value).atZone(zone).toLocalDate() == today
            }
            return Observation.Value(reported == null, "$name is due at $time ($at); $clock; " +
                (reported?.let { "the log holds its report of today, seq ${it.seq}" } ?: "the log holds no report of it of today"))
        }

        /** A time the log writes, as an instant. */
        private fun instant(at: String): Instant = kp.model.utc(at).toInstant(java.time.ZoneOffset.UTC)

        // ---- the budgets (Amendment 44: what the vendor itself says, and the turns' own records)

        /** The subscription the fact names: one of the roster's vendors. */
        private fun subscription(answer: (String) -> Observation): Observation {
            val subscription = param(SUBSCRIPTION) ?: return Observation.Unknown("no parameter subscription")
            if (subscription !in roster.vendors) return Observation.Unknown("$ROSTER names no subscription $subscription")
            return answer(subscription)
        }

        /**
         * A turn's end, as its record says it (Seats): `seat.usage` of the window `turn` whose evidence begins as a turn's end
         * does — its weighted count, when it ended, its seat's subscription. The watch's reports of a turn in flight are none.
         */
        private fun turnEnded(fact: Fact): TurnEnded? {
            if (fact.fact != SeatFacts.USAGE || (fact.params?.get(WINDOW) as? JsonPrimitive)?.contentOrNull != UsageWindow.TURN.word) return null
            val evidence = fact.evidence?.takeIf { it.startsWith(Seats.TURN_ENDED) } ?: return null
            val count = (fact.value as? JsonPrimitive)?.longOrNull ?: return null
            return TurnEnded(evidence.substringAfterLast(SUBSCRIBED), Instant.parse(fact.at.value), count)
        }

        // ---- the slots (Amendment 44: a seat is in use from the judgement that requests its start until it is retired)

        /** `budget.slot_open`: every limit read has room — fewer in use than it allows. A count held against a limit of the pool by its definition (Amendment 44). */
        private fun slotOpen(rooms: List<Room>): Boolean = rooms.all { it.used < it.limit }

        /** `budget.slots_over`: the number in use above the limit, zero at or under it; of several limits read, the largest (Amendment 44). */
        private fun slotsOver(rooms: List<Room>): Int = rooms.map { it.used - it.limit }.plus(0).max()

        /** The limits the asked dimension reads, each with what is counted against it; unknown with why when one cannot be read. */
        private fun rooms(answer: (List<Room>) -> Observation): Observation {
            val dimension = param(DIMENSION) ?: return Observation.Unknown("no parameter dimension")
            val counted = when (dimension) {
                OFFICE -> officeRooms()
                SUBSCRIPTION -> subscriptionRooms()
                EFFORT -> effortRooms()
                else -> Counted.Not("no dimension $dimension: office, subscription or effort")
            }
            return when (counted) {
                is Counted.Of -> answer(counted.rooms)
                is Counted.Not -> Observation.Unknown(counted.why)
            }
        }

        /** The seats in use ([PoolFacts.inUse]), each with its state. */
        private val inUse: List<Pair<String, String>> by lazy { inUse(state).map { (seat, machine) -> seat to machine.state } }

        private fun told(seats: List<Pair<String, String>>): String = "in use ${seats.size} — ${seats.joinToString(", ") { (seat, at) -> "$seat $at" }.ifEmpty { "none" }} —"

        /** `office`: the seats in use, against `slots.per_office` of this office. */
        private fun officeRooms(): Counted {
            val limit = pool.budgets.slots.perOffice[office] ?: return Counted.Not("$BUDGETS gives the office $office no limit")
            return Counted.Of(listOf(Room(inUse.size, limit, "office $office: ${told(inUse)} of ${limitAt("slots.per_office.$office", limit)}")))
        }

        /**
         * `subscription`: the seats in use of a subscription — the vendor of its line — against `slots.per_subscription` of
         * the subscription the rule passes, else of every subscription the pool names.
         */
        private fun subscriptionRooms(): Counted {
            val vendors = inUse.associate { (seat, _) ->
                when (val line = lineOf(seat)) {
                    is Lined.Of -> seat to line.line.value.vendor
                    is Lined.Not -> return Counted.Not("the subscription of $seat is not known: ${line.why}")
                }
            }
            val subscriptions = param(SUBSCRIPTION)?.let(::listOf) ?: pool.budgets.slots.perSubscription.keys.toList()
            return Counted.Of(subscriptions.map { subscription ->
                val limit = pool.budgets.slots.perSubscription[subscription] ?: return Counted.Not("$BUDGETS gives the subscription $subscription no limit")
                val counted = inUse.filter { (seat, _) -> vendors[seat] == subscription }
                Room(counted.size, limit, "subscription $subscription: ${told(counted)} of ${limitAt("slots.per_subscription.$subscription", limit)}")
            })
        }

        /**
         * `effort`: the stages of an effort in an active state (§4.1) against `slots.stages_in_flight_per_effort` — the
         * effort the rule passes, else the asked stage's, else every effort of the office's project.
         */
        private fun effortRooms(): Counted {
            val known = pool.offices[office]?.project?.efforts ?: return Counted.Not("$OFFICES names no office $office")
            val efforts = param(EFFORT)?.let(::listOf) ?: stage?.substringBefore('/')?.let(::listOf) ?: known.keys.toList()
            efforts.firstOrNull { it !in known }?.let { return Counted.Not("the project of office $office names no effort $it") }
            val active = rules.ruleSet.lifecycle.activeStates
            val limit = pool.budgets.slots.stagesInFlightPerEffort
            return Counted.Of(efforts.map { effort ->
                val stages = state.machines[STAGE_MACHINE].orEmpty().filter { (id, machine) -> id.substringBefore('/') == effort && machine.state in active }.map { (id, machine) -> id to machine.state }
                Room(stages.size, limit, "effort $effort: ${told(stages).replace("in use", "in flight")} of ${limitAt("slots.stages_in_flight_per_effort", limit)}")
            })
        }

        /** A limit of `pool/budgets.yaml`: its line, its path and its value. */
        private fun limitAt(path: String, limit: Int): String = pool.lines[BUDGETS]?.get(path)?.let { "$BUDGETS line $it ($path: $limit)" } ?: "$BUDGETS ($path: $limit)"

        // ---- the roster (Amendment 44: a seat's line is the order line of the model and effort it was started with)

        /** The seat the fact names — by `of` or `seat`: a seat, or a role in the asked stage, as `seat.name` names one — and its line. */
        private fun seat(answer: (String, IndexedValue<kp.rules.Line>) -> Observation): Observation {
            val named = param(OF) ?: param(SEAT) ?: return Observation.Unknown("no parameter of or seat names a seat")
            val seat = if (isRole(named)) {
                val at = stage ?: return Observation.Unknown("no stage to find the role $named in")
                boundTo(named, at) ?: return Observation.Unknown("no seat is bound to the role $named in $at")
            } else named
            return when (val line = lineOf(seat)) {
                is Lined.Of -> answer(seat, line.line)
                is Lined.Not -> Observation.Unknown(line.why)
            }
        }

        /**
         * The seat a seat's fact names (Amendment 47) — by `of` or `seat`: a role in the asked stage, whose seat is the last
         * the log started for it there and not retired — else, and for an ask about no stage, the office's standing seat of
         * the role, which the log started and holds not retired (S4.0); else a seat the log started or the seats hold,
         * itself — with how it was found. Unknown with the role and the stage when the role has no such seat.
         */
        private fun named(answer: (String, String) -> Observation): Observation {
            val named = param(OF) ?: param(SEAT) ?: return Observation.Unknown("no parameter of or seat names a seat")
            if (isRole(named)) {
                val at = stage ?: return standingOf(named)?.let { seat -> answer(seat, "$seat: the office's standing seat for $named (${standingAt()}), started and not retired") }
                    ?: Observation.Unknown("no stage to find the role $named in, and no standing seat of the office holds it")
                stageBound(named, at)?.let { seat -> return answer(seat, "$seat: the last seat started for $named in $at and not retired") }
                val seat = standingOf(named) ?: return Observation.Unknown("no seat is bound to the role $named in $at")
                return answer(seat, "$seat: no seat started for $named in $at; the office's standing seat for $named (${standingAt()}), started and not retired")
            }
            val how = when {
                read.bound(named) != null -> "the seats hold"
                reported(named) != null -> "a session-report being judged asks to start"
                named in log.known -> "the log started"
                else -> return Observation.Unknown("no seat $named is known to the log or to the seats")
            }
            return answer(named, "$named: a seat $how")
        }

        /** The `session-report` being judged that asks to start [seat] (Amendment 47): its role, stage and request; null when none does. */
        private fun reported(seat: String): Reported? = reported(read.arriving(), seat)

        /** Whether [name] is a role: a persona declares it (`agents/<role>/AGENT.md`). */
        private fun isRole(name: String): Boolean = "agents/$name/AGENT.md" in rules.texts

        /**
         * The seat bound to [role] in [stage]: the last the log started for it there that is not retired; else the office's
         * standing seat of the role, which serves every stage (S4.0).
         */
        private fun boundTo(role: String, stage: String?): String? = stageBound(role, stage) ?: standingOf(role)

        /** The last seat the log started for [role] in [stage] that is not retired. */
        private fun stageBound(role: String, stage: String?): String? =
            log.known.entries.lastOrNull { (seat, known) -> known.role == role && known.stage == stage && state.machine(SEAT_MACHINE, seat)?.state != RETIRED }?.key

        /**
         * The office's standing seat of [role] (contracts.md §9, Amendment 56), once the log has started it — from the request of
         * its start, as any seat's (Amendment 49) — and while it is not retired; null when there is none.
         */
        private fun standingOf(role: String): String? = pool.offices[office]?.standing.orEmpty()
            .firstOrNull { it.role == role && it.seat in log.known && state.machine(SEAT_MACHINE, it.seat)?.state != RETIRED }?.seat

        /**
         * [seat]'s line: the model and the effort the daemon's seats hold it was started with; else, for a seat a
         * `session-report` being judged asks to start, the line a start would give the role it names — the level of the
         * request it answers (Amendment 47); else, for a seat the log started, the line a start gives its role there — the
         * reading a start uses (Levels).
         */
        private fun lineOf(seat: String): Lined {
            read.bound(seat)?.let { (model, effort) ->
                return roster.order.withIndex().firstOrNull { it.value.model == model && it.value.effort == effort }?.let(Lined::Of)
                    ?: Lined.Not("$seat runs $model at $effort, which no line of $ROSTER's order holds")
            }
            val known = reported(seat)?.let { report -> SeatLog.Known(report.role, report.stage, null, report.request) }
                ?: log.known[seat] ?: return Lined.Not("no seat $seat is known to the log or to the seats")
            val role = known.role ?: return Lined.Not("the log names no role $seat was started for")
            return when (val seated = levels.line(role, Levels.asked(role, known.stage, known.cause, state.delivered)) { other -> lineOn(other, known.stage) }) {
                is Levels.Result.Seated -> roster.order.withIndex().firstOrNull { it.value == seated.line }?.let(Lined::Of)
                    ?: Lined.Not("$seat would be seated on a line no line of $ROSTER's order holds")
                is Levels.Result.Unseated -> Lined.Not("$seat cannot be seated as $role: ${seated.why}")
            }
        }

        /** [role]'s line on [stage]: its seat's, when one is bound there; else the line the roster gives the role there. */
        private fun lineOn(role: String, stage: String?): kp.rules.Line? =
            boundTo(role, stage)?.let { (lineOf(it) as? Lined.Of)?.line?.value }
                ?: (levels.line(role, Levels.asked(role, stage, null, state.delivered)) { null } as? Levels.Result.Seated)?.line

        /** The first line of [model] in the order, with its index. */
        private fun firstOf(model: String): IndexedValue<kp.rules.Line>? = roster.order.withIndex().firstOrNull { it.value.model == model }

        /**
         * `pool.seat_available` (role, level): true when a `seat.start` for the role at the level would be seated — the
         * roster gives a line by the reading a start uses, and its model is not reserved for another role. No slot is
         * counted here: `budget.slot_open` is asked beside it.
         */
        private fun available(): Observation {
            val role = param(ROLE) ?: return Observation.Unknown("no parameter role")
            if (!isRole(role)) return Observation.Unknown("no persona declares the role $role")
            val level = param(LEVEL)
            if (level != null && !levels.knows(level)) return Observation.Unknown("$ROSTER has no level $level")
            val asked = "$role${level?.let { " at $it" } ?: ""}"
            return when (val seated = levels.line(role, level) { other -> lineOn(other, stage) }) {
                is Levels.Result.Unseated -> Observation.Value(false, "a start of $asked would not be seated: ${seated.why}")
                is Levels.Result.Seated -> {
                    val line = seated.line
                    val at = roster.order.withIndex().firstOrNull { it.value == line }?.let { where(ROSTER, "$ORDER.${it.index}") } ?: ROSTER
                    val reserved = roster.reserved[line.model]
                    val free = reserved?.let { role in it } ?: true
                    Observation.Value(free, "$asked is seated on ${line.model} ${line.effort} ($at); " +
                        (reserved?.let { "the model is reserved for ${it.joinToString(", ")} (${where(ROSTER, "reserved.${line.model}")})" } ?: "the model is reserved for no role"))
                }
            }
        }

        // ---- the standing seats (Amendment 56: the pool names them; the log says whether each is live)

        /** The standing seat the fact names, and its entry in this office's pool — null when the pool names it not. */
        private fun standing(answer: (String, kp.rules.Standing?) -> Observation): Observation {
            val seat = param(SEAT) ?: return Observation.Unknown("no parameter seat")
            val entry = pool.offices[office] ?: return Observation.Unknown("$OFFICES names no office $office")
            return answer(seat, entry.standing.firstOrNull { it.seat == seat })
        }

        /**
         * `pool.standing_missing` (seat, role): the pool names the seat as standing, as that role, and the log has no record of
         * it, or holds it `provisioned` with no start of it in flight — a start that failed is asked again (Amendment 58). Live,
         * `gone` — a death is a re-seat — or `retired`, from which no arrow leads, it is not missing; nor is a seat the pool
         * does not name so.
         */
        private fun missing(seat: String, entry: kp.rules.Standing?): Observation {
            val role = param(ROLE) ?: return Observation.Unknown("no parameter role")
            if (entry == null || entry.role != role) return Observation.Value(false, "${standingAt()} names no standing seat $seat as $role")
            val held = state.machine(SEAT_MACHINE, seat)?.state
            val starting = state.operations.any { it.op == SEAT_START && (it.with.fields[SEAT] as? Datum.Text)?.value == seat }
            val how = when {
                held == null -> "the log holds no record of it"
                held == PROVISIONED -> "the log holds it $PROVISIONED, ${if (starting) "a start of it in flight" else "no start of it in flight"}"
                else -> "the log holds it $held"
            }
            return Observation.Value(held == null || (held == PROVISIONED && !starting), "$seat is a standing seat of office $office, as $role (${standingAt()}); $how")
        }

        /** Where this office's standing seats stand in the pool. */
        private fun standingAt(): String = where(OFFICES, "offices.$office.standing")

        /** `office.computer_use` (office): the office's `computer_use`, this office's when none is named. */
        private fun computerUse(): Observation {
            val name = param(OFFICE)!!
            val entry = pool.offices[name] ?: return Observation.Unknown("$OFFICES names no office $name")
            return Observation.Value(entry.computerUse, where(OFFICES, "offices.$name.computer_use"))
        }

        /** Where a value of a pool file stands: the file, its line, and the value's path in it. */
        private fun where(file: String, path: String): String = pool.lines[file]?.get(path)?.let { "$file line $it ($path)" } ?: "$file ($path)"
    }

    /** A limit of the pool and the count held against it — of one office, subscription or effort — with what was counted. */
    private class Room(val used: Int, val limit: Int, val told: String)

    /** The limits a dimension reads, or why one cannot be read. */
    private sealed interface Counted {
        class Of(val rooms: List<Room>) : Counted
        class Not(val why: String) : Counted
    }

    /** A seat's line of the order, or why it has none. */
    private sealed interface Lined {
        class Of(val line: IndexedValue<kp.rules.Line>) : Lined
        class Not(val why: String) : Lined
    }

    private fun answer(fact: FactRef, stage: String?, journal: Boolean): kp.engine.FactAnswer = when (val answer = observation(fact, stage)?.second) {
        null -> kp.engine.FactAnswer(null)
        is Observation.Value -> kp.engine.FactAnswer(Datum.of(answer.value))
        is Observation.Unknown -> {
            if (journal && firstTime(fact)) say("facts: $fact for ${stage ?: "no stage"} is unknown — ${answer.missing}")
            kp.engine.FactAnswer(null, answer.missing)
        }
    }

    /** The roles whose unknown `seat.name` the journal has said since the daemon started (Amendment 66). */
    private val unnamed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Whether the journal says [fact]'s unknown this time (contracts.md §2.2 "For S4.9", Amendment 66): `seat.name` of a role
     * — a persona declares it — once for that role and this start of the daemon, whatever stage asks; every other unknown
     * fact each time, as before (Amendment 34). A start of the daemon is a new [PoolFacts]: it says each role again.
     */
    private fun firstTime(fact: FactRef): Boolean {
        if (fact.name != SEAT_NAME) return true
        val named = (fact.params[OF] ?: fact.params[SEAT]) as? Datum.Text ?: return true
        val rules = reading?.rules() ?: return true
        if ("agents/${named.value}/AGENT.md" !in rules.texts) return true
        return unnamed.add(named.value)
    }

    companion object {
        /**
         * The mail that waits for a scheduled seat [seat] (contracts.md §9 "For S4.33", Amendment 120): each message to it unread
         * that is no quiet copy (§2.2, Amendment 61) and no `retire` — a retire is never mail that waits. Its id and kind, oldest
         * first. What `pool.scheduled_owed` reads, and what `kp status` shows waiting; `seat.job_done` reads the jobs alone (S5.3).
         * S5.17 (#203): nor any kind the rules read with a retire (`engagement.yaml` `read_with_a_retire`) — a `remove`, `kill` or
         * `break` that reaches a seat after its retire ends it as the retire did, and asks no work of it.
         */
        fun waitingMail(rules: kp.rules.RuleSet, state: State, seat: String): List<Pair<String, String>> {
            val ending = rules.engagement.readWithARetire.toSet() + RETIRE
            return unreadMail(rules, state, seat).filter { (_, kind) -> kind !in ending }
        }

        /** Each message to [seat] unread that is no quiet copy (§2.2, Amendment 61), oldest first: its id and kind. */
        fun unreadMail(rules: kp.rules.RuleSet, state: State, seat: String): List<Pair<String, String>> {
            val engine = kp.engine.Engine(rules)
            return state.unread(seat).mapNotNull { id -> state.delivered[id]?.let { id to it } }
                .filter { (_, delivered) -> !engine.quietCopy(delivered.kind, delivered.to, seat) }.map { (id, delivered) -> id to delivered.kind }
        }

        /**
         * The seats in use (Amendment 44): every seat the fold holds in a state but `retired` — `gone` too, whose re-seat comes
         * back into the same slot. The slots count them; `kp status` shows them (Amendment 81).
         */
        fun inUse(state: State): Map<String, MachineState> = state.machines[SEAT_MACHINE].orEmpty().filter { (seat, machine) ->
            machine.state != RETIRED && !byHandAlone(state, seat, machine)
        }

        /**
         * S4.6 (Amendment 44 read for Amendment 119): a seat the seat machine holds `provisioned` only because Bora's hand moved
         * it — a `tell`, `break` or `reseat` to a scheduled seat the log has never started, whose machine starts there — with no
         * start of it requested: none in flight and none that ended `ok`. It holds no slot: a seat is in use from the judgement
         * that requests its start.
         */
        private fun byHandAlone(state: State, seat: String, machine: MachineState): Boolean =
            machine.state == PROVISIONED && seat !in state.sessions && state.delivered[machine.cause]?.let { it.kind in HANDS && it.from == BORA } == true &&
                state.operations.none { it.op == SEAT_START && (it.with.fields[SEAT] as? Datum.Text)?.value == seat }

        private const val RANK = "roster.rank"
        private const val MODEL_RANK = "roster.model_rank"
        private const val FLOOR_RANK = "roster.floor_rank"
        private const val SEAT_AVAILABLE = "pool.seat_available"
        private const val COMPUTER_USE = "office.computer_use"
        private const val SLOT_OPEN = "budget.slot_open"
        private const val SLOTS_OVER = "budget.slots_over"
        private const val CONSUMPTION = "budget.consumption"
        private const val VS_DAILY_MEDIAN = "budget.vs_daily_median"
        private const val SEAT_NAME = "seat.name"
        private const val SEAT_ROLE = "seat.role"
        private const val SEAT_MODEL = "seat.model"
        private const val SEAT_EFFORT = "seat.effort"
        const val STANDING = "pool.standing"
        const val MISSING = "pool.standing_missing"
        /** S4.6 (Amendment 119): the scheduled seats' three, and the office's clock. */
        const val SCHEDULED = "pool.scheduled"
        const val OWED = "pool.scheduled_owed"
        const val JOB_DONE = "seat.job_done"
        const val CLOCK_DUE = "clock.due"
        /** S5.3 (Amendment 124): whether a seat's job is open, as the log's `job` records hold it. */
        const val JOB_OPEN = "job.open"

        /**
         * The nine (Amendment 44), a seat's four the service answers from the log (Amendment 47), the standing seats' two
         * (Amendment 56), and the scheduled seats' three and the clock's one (Amendment 119).
         */
        val ANSWERED: Set<String> = setOf(RANK, MODEL_RANK, FLOOR_RANK, SEAT_AVAILABLE, COMPUTER_USE, SLOT_OPEN, SLOTS_OVER, CONSUMPTION, VS_DAILY_MEDIAN,
            SEAT_NAME, SEAT_ROLE, SEAT_MODEL, SEAT_EFFORT, STANDING, MISSING, SCHEDULED, OWED, JOB_DONE, CLOCK_DUE, JOB_OPEN)

        private const val ROSTER = "pool/roster.yaml"
        private const val OFFICES = "pool/offices.yaml"
        private const val BUDGETS = "pool/budgets.yaml"
        private const val DIMENSION = "dimension"
        private const val SUBSCRIPTION = "subscription"
        private const val EFFORT = "effort"
        private const val STAGE_MACHINE = "stage"
        private const val WINDOW = "window"
        private const val LEAST = "usage.median.least"
        /** How a turn's end names its seat's subscription, last in its evidence (Seats). */
        private const val SUBSCRIBED = " · subscription "
        private const val ORDER = "order"
        private const val OF = "of"
        private const val SEAT = "seat"
        private const val ROLE = "role"
        private const val LEVEL = "level"
        private const val OFFICE = "office"
        private const val SEAT_MACHINE = "seat"
        private const val RETIRED = "retired"
        private const val PROVISIONED = "provisioned"
        private const val READY = "ready"
        private const val GONE = "gone"
        private const val NAME = "name"
        private const val SEAT_START = "seat.start"
        private const val SEAT_RETIRE = "seat.retire"
        /** The kind that ends a seat: never mail that waits for a scheduled seat (Amendment 120). */
        private const val RETIRE = "retire"
        /** Bora's hands on a seat that its machine takes in any state (Amendment 111): what may move a seat never started. */
        private val HANDS = setOf("tell", "break", "reseat")
        private const val BORA = "bora"
    }
}
