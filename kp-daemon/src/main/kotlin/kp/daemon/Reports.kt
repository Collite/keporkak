package kp.daemon

import kp.daemon.seats.PoolFacts
import kp.engine.Datum
import kp.engine.FactRef
import kp.facts.BudgetFacts
import kp.facts.Observation

/**
 * The four facts the daemon reports when they change (contracts.md §4.4, Amendment 45; S3.4 T5): `git.stray_changes`
 * for each stage in an active state, `budget.slots_over` for each dimension, `budget.consumption` and
 * `budget.vs_daily_median` for each subscription. And, at a start and when the pool is read again, the office's standing
 * seats the log does not hold live — `pool.standing_missing` (Amendment 56; S4.0). Since S4.13 (Amendment 70) two more:
 * `plan.proposable` for each effort of the office's project, and `stage.quiet_for` for each stage in an active state, each
 * ten minutes it enters. Since S5.17 (Bora's yes, m-dsk-031140) two more at the watch: `list.found_stuck` for each stage in
 * an active state, when its lines change (`TL-2`), and `plan.unproposed_for` for each effort, each ten minutes it enters
 * (`TL-3`, `TL-4`). A robot's rule `on: {fact: …}` waits for such a report. This is the
 * one place that holds what was last reported of each; a report is a `fact` record, written through
 * [Office.recorded], with the value and the evidence an ask would answer.
 *
 * When it reports is Amendment 45's, and nothing else: a value is compared with the one last reported of it — the same
 * number of stray paths or slots over, the same tenth of the vendor's fraction ([BudgetFacts.tenth]), the same whole
 * part of the day against the median ([BudgetFacts.whole]) — and with no threshold; what a value means is the robots'.
 * What reads the facts is S3.13's and S3.1's: [project] and [pool] as the service reads them. Each is read outside
 * the lock that guards what was last reported, and written outside it too: a judgement that moved a seat tells this
 * from inside the mailroom's turn, while the watch tells it from its own thread — no lock of this may be held while
 * the mailroom judges a report (contracts.md §7, Amendment 36).
 *
 * What is decided first is written first (S3.15 T4): a report decided is queued under that lock, in the order decided,
 * and one caller at a time writes the queue, outside it. A caller that finds another writing leaves its reports to that
 * one and returns, and waits for nothing — the writer may itself be waiting for the mailroom whose turn told this. [write]
 * is where a report goes: [Office.recorded]. A report whose write fails is said in the daemon's [journal], and the reports
 * decided after it are written as ever (S3.16, Collite/keporkak#81); it counts as not reported, so the next ask decides it
 * again (S4.0, Collite/keporkak#83).
 *
 * **When each fact is read is said in one place, [WHEN]** (S4.27, Amendment 106): a row a fact, naming the moments — a call of
 * this class's — at which it is read, and at which it is reported whatever it reads. A fact is read at no other: the moments'
 * calls read the table and nothing else. One moment is no call: [Moment.RESULT], an operation's result judged — for
 * `office.install_owed`, after a `git.merge`, an `office.build` or an `office.swap` has a result; told from the judgement
 * that moved the stage, as every result of those three does ([moved]), and from the watch ([watched]).
 */
class Reports(
    private val office: Office,
    private val project: ProjectWorld?,
    private val pool: PoolFacts,
    private val write: (FactRef, Datum, String?, String?) -> Unit = office::recorded,
    private val journal: (String) -> Unit = Journal::say,
    /** `stage.quiet_for` of a stage as the daemon reads it now, with its evidence (Amendment 70): the seats'. */
    private val quiet: (String) -> Pair<java.time.Duration, String>? = { null },
    /** A fact of the project's world as it reads now, for a stage or none: the project's; a spec counts the reads. */
    private val ask: (FactRef, String?) -> Pair<FactRef, Observation>? = { fact, stage -> project?.observation(fact, stage) },
    /** KP S5.11: a fact of GitHub's as it reads now — a run the office dispatched, master's whole check; none — nothing is watched. */
    private val github: (FactRef, String?) -> Observation? = { _, _ -> null },
) {
    /** What was last reported, by the fact as read and the stage it was reported for. */
    private val last = HashMap<Pair<FactRef, String?>, Any>()
    /** Under [last]'s lock: the reports decided and not yet written, in the order decided; whether a caller is writing them. */
    private val unwritten = ArrayDeque<Reading>()
    private var writing = false
    /** Under [last]'s lock: the operations in flight whose result is a [Moment.RESULT], as last seen, and the `seq` they were seen at. */
    private val inFlight = HashSet<Pair<String, String>>()
    private var seenAt = -1L

    /**
     * A start (Amendment 45): each of the four once, as it reads now; one that is unknown is left out. Then the office's
     * standing seats the log does not hold live (Amendment 56).
     */
    fun started() {
        report(at(Moment.START), always = true)
        standing()
    }

    /**
     * The seats have started (Amendment 70): `plan.proposable` of each effort, once, as it reads now. Reported after the
     * standing seats were reported missing and the seats the log holds live were reported gone, so that the start or the
     * re-seat of the seat a robot's rule wakes on it is in flight, and the wake is kept for it (Amendment 71). Once: a
     * judgement of the start that moved a seat may have reported it already, and nothing was reported before the start.
     */
    fun seated() {
        // What a result waits for is seen from here: an operation in flight now ends after the reading below.
        results()
        report(at(Moment.SEATED))
        // S4.26 (Amendment 104): `office.install_owed`, at a start whatever it reads — after the seats are up, as
        // `plan.proposable` is, so that the start or re-seat of the TeamLead is in flight when TL-1 reads it.
        report(at(Moment.SEATED, only = ALWAYS_SEATED), always = true)
    }

    /** The watch, every `watch.every` (§9): `git.stray_changes` for each stage in an active state, when it changed for it. */
    fun watched() {
        val active = activeStages()
        synchronized(last) { last.keys.removeAll { (fact, stage) -> fact.name in BY_STAGE && stage !in active } }
        report(at(Moment.WATCH, active))
        resulted(results())
    }

    /**
     * A judgement moved a seat or a stage: `budget.slots_over` for each dimension, and `plan.proposable` for each effort
     * (Amendment 70) — each when it changed. And what an operation's result it judged can have changed ([Moment.RESULT]).
     */
    fun moved() {
        report(at(Moment.MOVE))
        resulted(results())
    }

    /**
     * The operations a [Moment.RESULT] waits for that have ended since they were last seen in flight — read from the fold
     * outside [last]'s lock (its getter takes the mailroom's, which a judgement holds while it tells [moved]), and
     * compared under it; a fold older than the one last compared is not compared again.
     */
    private fun results(): Set<String> {
        val state = office.state
        val now = state.operations.filter { it.op in RESULTS_READ }.map { it.op to it.cause }.toSet()
        return synchronized(last) {
            if (state.seq < seenAt) return emptySet()
            seenAt = state.seq
            (inFlight - now).map { it.first }.toSet().also { inFlight.clear(); inFlight += now }
        }
    }

    /**
     * [Moment.RESULT]: each fact whose row waits for one of the operations [ended], read. `office.install_owed`, when it
     * changed; and when it has ended, `plan.proposable` of each effort reported again, whatever it reads — so that `TL-1`
     * wakes the TeamLead to propose the wake it held while the install was owed (Amendment 106): swapped, build failed,
     * swap failed.
     */
    private fun resulted(ended: Set<String>) {
        if (ended.isEmpty()) return
        val facts = WHEN.filter { (_, row) -> Moment.RESULT in row.at && row.after.any { it in ended } }.keys
        if (INSTALL_OWED !in facts) return
        val owed = readings(INSTALL_OWED, emptyList())
        val over = synchronized(last) { owed.any { last[it.fact to it.stage] == true && it.value.value == false } }
        report(owed)
        if (over) report(readings(PROPOSABLE, emptyList()), always = true)
    }

    /**
     * A judgement closed a job (S5.3 T7; contracts.md §9 "For S5.3", Amendment 124): `seat.job_done` of each scheduled seat, when it
     * became true — a seat that is `gone` with its last job closed; a `ready` one waits for its linger, read at the watch.
     */
    fun jobClosed() = report(at(Moment.CLOSED))

    /** The pool was reloaded: `budget.slots_over` for each dimension, when it changed; then the standing seats the log does not hold live. */
    fun reloaded() {
        report(at(Moment.RELOAD))
        standing()
    }

    /**
     * The office's standing seats the log holds neither live nor being started (contracts.md §9, Amendment 56; S4.0 T3): at
     * a start and when the pool is read again, `pool.standing_missing` of each standing seat of the office's pool, once,
     * about no stage — reported where it reads true, with the evidence an ask answers, and nowhere else. It is not a value
     * that changes: nothing of it is kept. It decides nothing — POOL-17 answers the report.
     */
    private fun standing() {
        val entry = office.rules.ruleSet.pool.offices[office.name] ?: return
        val missing = entry.standing.mapNotNull { (seat, role) ->
            val (asked, read) = pool.observation(FactRef(MISSING, mapOf(SEAT to Datum.Text(seat), ROLE to Datum.Text(role))), null) ?: return@mapNotNull null
            (read as? Observation.Value)?.takeIf { it.value == true }?.let { Reading(asked, null, it, null, same = { _, _ -> false }) }
        }
        synchronized(last) { missing.forEach(unwritten::addLast) }
        say()
    }

    /** The vendor reported a window through a seat: `budget.consumption` of each subscription, when its fraction is in another tenth. */
    fun vendorReported() = report(at(Moment.VENDOR))

    /** S4.6 (Amendment 119): the seats kept a robot's wake for a scheduled seat that is not live — `pool.scheduled_owed`, when it changed. */
    fun kept() = report(at(Moment.KEPT))

    /** A turn's end was recorded: `budget.vs_daily_median` of each subscription, when its whole part changed. */
    fun turnEnded() = report(at(Moment.TURN))

    /**
     * A seat's agent reported its session's cost (S4.12 T5, D-167; S4.16, Amendment 79): `seat.cost` of [seat], written — about
     * [stage], with the driver's [evidence] — when it is the [first] the agent reported since its session was started or loaded,
     * whatever it is; then when it enters another whole dollar than the one last written of it; and, [ended], once at the
     * session's end, whatever it is. So the log holds a figure at each end of a stage, and a stage's share is their difference
     * (`just times`), right within a dollar at each end. Written as kept, triggering nothing: no rule reads it, and nothing
     * here compares it with a limit. A figure is its session's whole life: it does not start again at a load (Amendment 78).
     */
    fun cost(seat: String, stage: String?, value: kotlinx.serialization.json.JsonElement, evidence: String, ended: Boolean, first: Boolean = false) {
        val amount = (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBigDecimalOrNull() ?: return
        val reading = Reading(FactRef(COST, mapOf(SEAT to Datum.Text(seat))), stage, Observation.Value(amount, evidence), java.math.BigDecimal.ZERO, ::sameDollar)
        decided(listOf(reading), always = ended || first)
        if (ended) synchronized(last) { last.remove(reading.fact to stage) }
        say()
    }

    /**
     * What is read at [moment] ([WHEN]): each fact its row names there, in the table's order — [only] those, when given;
     * [active] the stages in an active state, for the facts read for each.
     */
    private fun at(moment: Moment, active: List<String> = if (moment == Moment.START || moment == Moment.WATCH) activeStages() else emptyList(), only: Set<String>? = null): List<Reading> =
        WHEN.filter { (fact, row) -> moment in row.at && (only?.contains(fact) ?: (moment != Moment.SEATED || fact !in ALWAYS_SEATED)) }
            .keys.flatMap { fact -> readings(fact, active, moment) }

    /** [fact] as it reads now: each reading of it there is. [MISSING] is no reading kept ([standing]), and reads none here. */
    private fun readings(fact: String, active: List<String>, moment: Moment? = null): List<Reading> = when (fact) {
        STRAY -> strays(active)
        SLOTS_OVER -> slots()
        CONSUMPTION -> consumptions()
        VS_DAILY_MEDIAN -> medians()
        PROPOSABLE -> proposable()
        QUIET_FOR -> quiets(active)
        INSTALL_OWED -> owed()
        FOUND_STUCK -> stuckLines(active)
        UNPROPOSED -> unproposed()
        OWED -> scheduled(OWED, moment in ALWAYS_WHEN_TRUE.getValue(OWED)) { seat, role -> mapOf(SEAT to Datum.Text(seat), ROLE to Datum.Text(role)) }
        JOB_DONE -> scheduled(JOB_DONE, false) { seat, _ -> mapOf(SEAT to Datum.Text(seat)) }
        CLOCK_DUE -> office.rules.ruleSet.pool.offices[office.name]?.schedule.orEmpty().keys.mapNotNull { name ->
            read(FactRef(CLOCK_DUE, mapOf(NAME to Datum.Text(name))), ::equal)?.whenTrue(false)
        }
        GATE_RUN, NIGHTLY_RUN, TAKEN_OUT -> runs(fact)
        WHOLE_RUN -> wholeRuns()
        MASTER_CHECK -> masters()
        else -> emptyList()
    }

    /**
     * [fact] of each scheduled seat of the office's pool (Amendment 119), its parameters by [params] — a value written only when
     * true: when it became true, or with [always] whenever it reads true. A false is kept as the last value, and not written.
     */
    private fun scheduled(fact: String, always: Boolean, params: (String, String) -> Map<String, Datum>): List<Reading> =
        office.rules.ruleSet.pool.offices[office.name]?.scheduled?.seats.orEmpty().mapNotNull { (seat, role) ->
            read(FactRef(fact, params(seat, role)), ::equal)?.whenTrue(always)
        }

    /**
     * One reading: the fact as read, the stage it is for, its value and evidence, and what tells a change of it. S4.6: [onlyTrue],
     * a value written only when it is true — a false is kept as the last, unwritten — and with [alwaysTrue] whenever it is.
     */
    private class Reading(val fact: FactRef, val stage: String?, val value: Observation.Value, val unread: Any?, val same: (Any?, Any?) -> Boolean,
        val onlyTrue: Boolean = false, val alwaysTrue: Boolean = false) {
        fun whenTrue(always: Boolean) = Reading(fact, stage, value, unread, same, onlyTrue = true, alwaysTrue = always)
    }

    /** [readings] decided ([decided]), then what is decided and not yet written, written ([say]). */
    private fun report(readings: List<Reading>, always: Boolean = false) {
        decided(readings, always)
        say()
    }

    /**
     * Of [readings], those to report — with [always] each, at a start; else each whose value is not the same as the one last
     * reported of it (for a stage's stray paths, none reported reads as no path) — queued to be written, and what was last
     * reported, updated.
     */
    private fun decided(readings: List<Reading>, always: Boolean = false) = synchronized(last) {
        readings.forEach { reading ->
            val key = reading.fact to reading.stage
            val before = last[key] ?: reading.unread
            if (reading.onlyTrue && reading.value.value != true) {
                last[key] = reading.value.value
                return@forEach
            }
            if (always || reading.alwaysTrue || !reading.same(reading.value.value, before)) {
                last[key] = reading.value.value
                unwritten.addLast(reading)
            }
        }
    }

    /**
     * Writes the reports decided and not yet written, oldest first, holding no lock while each is written — unless another
     * caller is writing them: that one writes these too. A write that fails is said in the journal, and the next is written:
     * one report that cannot be written holds none decided after it.
     */
    private fun say() {
        synchronized(last) { if (writing) return else writing = true }
        try {
            while (true) {
                val reading = next() ?: return
                try {
                    write(reading.fact, Datum.of(reading.value.value), reading.stage, reading.value.evidence)
                } catch (error: Exception) {
                    journal("a report: ${reading.fact} = ${reading.value.value}${reading.stage?.let { " for $it" } ?: ""} was not written: $error")
                    // Not written, it was not reported: the next ask decides it again, though its value is the same (S4.0 T8,
                    // Collite/keporkak#83 item 4) — unless a later report of it was decided meanwhile.
                    synchronized(last) { if (last[reading.fact to reading.stage] == reading.value.value) last.remove(reading.fact to reading.stage) }
                }
            }
        } catch (error: Throwable) {
            // What is left stays queued, for the next caller to write.
            synchronized(last) { writing = false }
            throw error
        }
    }

    /** The oldest report decided and not yet written; none — and the caller writing them is done, under the same lock. */
    private fun next(): Reading? = synchronized(last) { unwritten.removeFirstOrNull().also { if (it == null) writing = false } }

    /** `git.stray_changes`, read once, for each stage of [stages]: none with no stage in an active state. */
    private fun strays(stages: List<String>): List<Reading> {
        if (project == null || stages.isEmpty()) return emptyList()
        val (fact, read) = ask(FactRef(STRAY), stages.first()) ?: return emptyList()
        val value = read as? Observation.Value ?: return emptyList()
        return stages.map { stage -> Reading(fact, stage, value, NO_PATH, ::equal) }
    }

    /**
     * `plan.proposable` of each effort of the office's project (Amendment 70), as the project reads it now: the checkout
     * changes it as much as a message does, so the watch reads it too. One that is unknown is left out.
     */
    private fun proposable(): List<Reading> {
        if (project == null) return emptyList()
        val efforts = office.rules.ruleSet.pool.offices[office.name]?.project?.efforts?.keys.orEmpty()
        return efforts.mapNotNull { effort ->
            val (asked, value) = ask(FactRef(PROPOSABLE, mapOf(EFFORT to Datum.Text(effort))), null) ?: return@mapNotNull null
            (value as? Observation.Value)?.let { Reading(asked, null, it, null, ::equal) }
        }
    }

    /**
     * `office.install_owed` (S4.26, Amendment 104), as the project reads it now: reported when it changes — a merge makes it
     * true, the start on the commit merged or a failed build or swap makes it false — and at a start ([seated]); read only
     * then ([WHEN]). Unknown is left out.
     */
    private fun owed(): List<Reading> {
        if (project == null) return emptyList()
        val (asked, value) = ask(FactRef(INSTALL_OWED), null) ?: return emptyList()
        return listOfNotNull((value as? Observation.Value)?.let { Reading(asked, null, it, null, ::equal) })
    }

    /**
     * `stage.quiet_for` of each stage of [stages] (Amendment 70), reported when it enters another ten minutes — a stage that
     * becomes active is reported once it is quiet ten — and compared with no threshold: POOL-18 does that.
     */
    private fun quiets(stages: List<String>): List<Reading> = stages.mapNotNull { stage ->
        val (duration, evidence) = quiet(stage) ?: return@mapNotNull null
        val value = Observation.Value(kp.daemon.seats.StageQuiet.written(duration), evidence)
        Reading(FactRef(QUIET_FOR, mapOf(STAGE to Datum.Text(stage))), stage, value, kp.daemon.seats.StageQuiet.written(java.time.Duration.ZERO), ::sameTen)
    }

    /**
     * `list.found_stuck` of each stage of [stages] (S5.17 T5), as the project reads it now: reported when its lines change — a
     * stage with none is not reported until it has one. One that is unknown is left out.
     */
    private fun stuckLines(stages: List<String>): List<Reading> {
        if (project == null) return emptyList()
        return stages.mapNotNull { stage ->
            val (asked, read) = ask(FactRef(FOUND_STUCK, mapOf(STAGE to Datum.Text(stage))), stage) ?: return@mapNotNull null
            (read as? Observation.Value)?.let { Reading(asked, stage, it, NO_LINES, ::equal) }
        }
    }

    /**
     * `plan.unproposed_for` of each effort of the office's project (S5.17 T8), read by `kp-facts` from the log's lines as they
     * count, on the office's clock: reported when it enters another ten minutes, and when it is back at zero.
     */
    private fun unproposed(): List<Reading> {
        val efforts = office.rules.ruleSet.pool.offices[office.name]?.project?.efforts?.keys.orEmpty()
        if (efforts.isEmpty()) return emptyList()
        val lines = office.counted()
        val now = office.clock.now()
        return efforts.map { effort ->
            Reading(FactRef(UNPROPOSED, mapOf(EFFORT to Datum.Text(effort))), null, kp.facts.unproposedFor(effort, lines, now), kp.daemon.seats.StageQuiet.written(java.time.Duration.ZERO), ::sameTen)
        }
    }

    /**
     * KP S5.11 T4, T5, T8 (contracts.md §7 "For S5.11", Amendment 133): the runs the office dispatched — each `workflow.dispatch`
     * that ended `ok` in the log, its run named there — whose conclusion the log holds no report of: [fact] of each, as GitHub
     * reads it now, reported once it has ended, `green` or `red`, with the stage the gate's run was for. A run still running is
     * not reported; a run reported is never asked again, **a start included — the log says it, not a memory of this daemon's**: a
     * daemon restarted with a run in flight reports that run once. The gate's run is `gate.run`, the nightly's `nightly.run`, and
     * each spec taken out, run apart by the same dispatch, `nightly.taken_out` with the issue its mark names.
     */
    private fun runs(fact: String): List<Reading> {
        val counted = office.counted()
        val reported = counted.filterIsInstance<kp.model.Fact>().filter { it.fact == fact && it.value in ENDED }
            .mapNotNull { record -> (record.params?.get(RUN) as? kotlinx.serialization.json.JsonPrimitive)?.content }.toSet()
        return counted.filterIsInstance<kp.model.Op>().filter { it.op == DISPATCH && it.phase == OK }.flatMap<kp.model.Op, Triple<Map<String, Datum>, String?, String>> { op ->
            fun result(key: String) = (op.result?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.content
            val repo = result(REPO) ?: return@flatMap emptyList()
            when (result(PURPOSE)) {
                GATE -> if (fact != GATE_RUN) emptyList() else listOfNotNull(result(RUN)?.let { run ->
                    Triple(mapOf(STAGE to Datum.Text(result(STAGE) ?: ""), REPO to Datum.Text(repo), RUN to Datum.Text(run)), result(STAGE), run)
                })
                NIGHTLY -> if (fact == NIGHTLY_RUN) listOfNotNull(result(RUN)?.let { run -> Triple(mapOf(REPO to Datum.Text(repo), RUN to Datum.Text(run)), null, run) })
                    else if (fact != TAKEN_OUT) emptyList() else result(RUNS).orEmpty().split(' ').filter { it.isNotBlank() }
                    .zip(result(SPECS).orEmpty().split(' ').filter { it.isNotBlank() }).map { (run, spec) ->
                        Triple(mapOf(REPO to Datum.Text(repo), RUN to Datum.Text(run), SPEC to Datum.Text(spec.substringBefore('#')), ISSUE to Datum.Text(spec.substringAfter('#', ""))), null, run)
                    }
                else -> emptyList()
            }
        }.filter { (_, _, run) -> run !in reported }.mapNotNull { (params, stage, _) ->
            val asked = FactRef(fact, params)
            (github(asked, stage) as? Observation.Value)?.takeIf { it.value in ENDED_VALUES }?.let { Reading(asked, stage, it, null, ::equal) }
        }
    }

    /**
     * KP S6.7 T6, T8 (Amendment 138): `whole.run` — the whole check the office started beside a review, by the stage it was started
     * for. A run is watched from the `ok` of its start until the log holds its end reported, and again from each `ok` of a run of its
     * failed jobs (`workflow.rerun`) until the log holds that attempt's end: reported once each, as GitHub reads it. A start that
     * failed is `not_started`, with run '', reported once for each — read from the log, not asked of GitHub. Within this daemon a
     * value equal to the one last reported of a run is reported again only for an attempt or a failed start it had not seen
     * ([wholeSeen]); after a restart, the log alone says what is owed.
     */
    private fun wholeRuns(): List<Reading> {
        val counted = office.counted()
        val log = OfficeLog().also { it.office = office }
        class Watched(val stage: String, val repo: String, val attempts: Int)
        val watched = LinkedHashMap<String, Watched>()
        val asked = HashMap<String, String>()
        val failed = LinkedHashMap<String, Int>()
        val told = HashMap<String, Int>()
        fun text(json: kotlinx.serialization.json.JsonObject?, key: String) = (json?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.content
        counted.forEach { record ->
            when (record) {
                is kp.model.Op -> when {
                    record.op == DISPATCH && record.phase == REQUESTED && text(record.with, PURPOSE) == WHOLE -> text(record.with, STAGE)?.let { asked[record.cause] = it }
                    record.op == DISPATCH && record.phase == OK && text(record.result, PURPOSE) == WHOLE -> {
                        asked.remove(record.cause)
                        val run = text(record.result, RUN) ?: return@forEach
                        watched[run] = Watched(text(record.result, STAGE) ?: "", text(record.result, REPO) ?: return@forEach, 1)
                    }
                    record.op == DISPATCH && record.phase == FAILED -> asked.remove(record.cause)?.let { stage -> failed[stage] = (failed[stage] ?: 0) + 1 }
                    record.op == RERUN && record.phase == OK && text(record.result, PURPOSE) == WHOLE -> {
                        val run = text(record.result, RUN) ?: return@forEach
                        val before = watched[run]
                        watched[run] = Watched(text(record.result, STAGE) ?: before?.stage ?: "", text(record.result, REPO) ?: before?.repo ?: return@forEach, (before?.attempts ?: 1) + 1)
                    }
                }
                is kp.model.Fact -> if (record.fact == WHOLE_RUN) {
                    val run = (record.params?.get(RUN) as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (run.isNullOrEmpty()) record.stage?.takeIf { (record.value as? kotlinx.serialization.json.JsonPrimitive)?.content == NOT_STARTED_VALUE }?.let { told[it] = (told[it] ?: 0) + 1 }
                    else if (record.value in ENDED) watched.remove(run)
                }
                else -> {}
            }
        }
        val runs = watched.mapNotNull { (run, at) ->
            val asked = FactRef(WHOLE_RUN, mapOf(STAGE to Datum.Text(at.stage), REPO to Datum.Text(at.repo), RUN to Datum.Text(run)))
            anew(asked, at.stage, at.attempts)
            (github(asked, at.stage.ifEmpty { null }) as? Observation.Value)?.takeIf { it.value in ENDED_VALUES }?.let { Reading(asked, at.stage.ifEmpty { null }, it, null, ::equal) }
        }
        val unstarted = failed.filter { (stage, starts) -> starts > (told[stage] ?: 0) }.mapNotNull { (stage, starts) ->
            val repo = runCatching { log.worktree(stage)?.repository }.getOrNull() ?: return@mapNotNull null
            val asked = FactRef(WHOLE_RUN, mapOf(STAGE to Datum.Text(stage), REPO to Datum.Text(repo), RUN to Datum.Text("")))
            anew(asked, stage, starts)
            Reading(asked, stage, Observation.Value(NOT_STARTED_VALUE, "the office asked GitHub to start the whole check of $stage, and the start failed (${starts - (told[stage] ?: 0)} not reported)"), null, ::equal)
        }
        return runs + unstarted
    }

    /** What [wholeRuns] last saw of each whole run, or of a stage's failed starts: a count that grew makes its next end a report anew. */
    private val wholeSeen = HashMap<FactRef, Int>()

    private fun anew(fact: FactRef, stage: String?, count: Int) = synchronized(last) {
        val seen = wholeSeen[fact]
        if (seen != null && count > seen) last.remove(fact to stage?.ifEmpty { null })
        wholeSeen[fact] = count
    }

    /**
     * KP S5.11 T10: `master.check` of each repository of the office a carried stage was merged into — the log's `git.merge` that
     * ended `ok` — as GitHub reads it now, reported when it is `green` or `red` and not what was last reported of it, about the
     * stage whose merge was last: a red one after a merge is the hold `T-124` opens, a green one later what releases it.
     */
    private fun masters(): List<Reading> {
        val log = OfficeLog().also { it.office = office }
        val merged = LinkedHashMap<String, String>()
        val counted = office.counted()
        // The stage a merge is of: its request's `with.stage`, else its cause's — as `worktreeOf` reads a worktree's.
        val about = HashMap<String, String>()
        counted.filterIsInstance<kp.model.Message>().forEach { message -> message.stage?.let { about[message.id.value] = it.value } }
        counted.filterIsInstance<kp.model.Op>().filter { it.op == MERGE }.forEach { op ->
            if (op.phase == REQUESTED) (op.with?.get(STAGE) as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { about[op.cause] = it }
            if (op.phase != OK) return@forEach
            val stage = about[op.cause] ?: return@forEach
            val repo = runCatching { log.worktree(stage)?.repository }.getOrNull() ?: return@forEach
            merged.remove(repo)
            merged[repo] = stage
        }
        return merged.mapNotNull { (repo, stage) ->
            val asked = FactRef(MASTER_CHECK, mapOf(REPO to Datum.Text(repo)))
            (github(asked, stage) as? Observation.Value)?.takeIf { it.value in ENDED_VALUES }?.let { Reading(asked, stage, it, null, ::equal) }
        }
    }

    private fun slots(): List<Reading> = DIMENSIONS.mapNotNull { dimension -> read(FactRef(SLOTS_OVER, mapOf(DIMENSION to Datum.Text(dimension))), ::equal) }

    private fun consumptions(): List<Reading> = subscriptions().mapNotNull { subscription ->
        read(FactRef(CONSUMPTION, mapOf(SUBSCRIPTION to Datum.Text(subscription), WINDOW to Datum.Text(BudgetFacts.FULLEST)))) { now, before -> BudgetFacts.tenth(now) == BudgetFacts.tenth(before) }
    }

    private fun medians(): List<Reading> = subscriptions().mapNotNull { subscription ->
        read(FactRef(VS_DAILY_MEDIAN, mapOf(SUBSCRIPTION to Datum.Text(subscription)))) { now, before -> BudgetFacts.whole(now) == BudgetFacts.whole(before) }
    }

    /** A pool's fact, as it reads now about no stage; null when it is unknown — unknown is never reported. */
    private fun read(fact: FactRef, same: (Any?, Any?) -> Boolean): Reading? {
        val (asked, read) = pool.observation(fact, null) ?: return null
        return (read as? Observation.Value)?.let { Reading(asked, null, it, null, same) }
    }

    private fun subscriptions(): List<String> = office.rules.ruleSet.pool.roster.vendors.keys.toList()

    /** The stages in an active state (§4.1), as the fold holds them. */
    private fun activeStages(): List<String> {
        val active = office.rules.ruleSet.lifecycle.activeStates.toSet()
        return office.state.machines[STAGE].orEmpty().filterValues { it.state in active }.keys.toList()
    }

    /** A moment at which the daemon reads facts ([WHEN]): each a call of this class's, but [RESULT]. */
    private enum class Moment { START, SEATED, WATCH, MOVE, RELOAD, VENDOR, TURN, RESULT, KEPT, CLOSED }

    /** A fact's row in [WHEN]: the moments it is read at, and for [Moment.RESULT] the operations whose result it waits for. */
    private class When(val at: Set<Moment>, val after: Set<String> = emptySet())

    private companion object {
        const val STRAY = "git.stray_changes"
        const val SLOTS_OVER = "budget.slots_over"
        const val CONSUMPTION = "budget.consumption"
        const val VS_DAILY_MEDIAN = "budget.vs_daily_median"
        const val MISSING = "pool.standing_missing"
        const val PROPOSABLE = "plan.proposable"
        const val INSTALL_OWED = "office.install_owed"
        const val QUIET_FOR = "stage.quiet_for"
        /** S5.17 T5, T8: a coder's `STUCK:` lines, and a wake to propose that nothing followed. */
        const val FOUND_STUCK = "list.found_stuck"
        const val UNPROPOSED = "plan.unproposed_for"
        const val COST = "seat.cost"
        /** S4.6 (Amendment 119): the scheduled seats' two the daemon reports, and the office's clock. */
        const val OWED = "pool.scheduled_owed"
        const val JOB_DONE = "seat.job_done"
        const val CLOCK_DUE = "clock.due"
        const val NAME = "name"
        /** KP S5.11: the runs the office dispatched, by their purpose, and master's whole check. */
        const val GATE_RUN = "gate.run"
        /** KP S6.7 T6, T8: the whole check the office started on the repository that builds it. */
        const val WHOLE_RUN = "whole.run"
        const val WHOLE = "whole"
        const val NIGHTLY_RUN = "nightly.run"
        const val TAKEN_OUT = "nightly.taken_out"
        const val MASTER_CHECK = "master.check"
        const val DISPATCH = "workflow.dispatch"
        /** KP S6.7 T8: a whole check's failed jobs run again, and the end of a start that failed. */
        const val RERUN = "workflow.rerun"
        const val FAILED = "failed"
        const val NOT_STARTED_VALUE = "not_started"
        const val MERGE = "git.merge"
        const val OK = "ok"
        const val REQUESTED = "requested"
        const val REPO = "repo"
        const val RUN = "run"
        const val RUNS = "runs"
        const val SPEC = "spec"
        const val SPECS = "specs"
        const val ISSUE = "issue"
        const val PURPOSE = "purpose"
        const val GATE = "gate"
        const val NIGHTLY = "nightly"
        /** A run's conclusion once it ended, as the log holds it and as a reading reads it. */
        // KP S6.7 T8: GitHub cancels a run too — the whole check's end that is neither; the gate's and the nightly's say red for it.
        val ENDED = setOf(kotlinx.serialization.json.JsonPrimitive("green"), kotlinx.serialization.json.JsonPrimitive("red"), kotlinx.serialization.json.JsonPrimitive("cancelled"))
        val ENDED_VALUES = setOf("green", "red", "cancelled")
        const val EFFORT = "effort"
        /** The facts reported for each stage in an active state: forgotten for a stage that is no longer one. */
        val BY_STAGE = setOf(STRAY, QUIET_FOR, FOUND_STUCK)

        /**
         * When each fact is read (contracts.md §4.4, Amendments 45, 56, 70, 104, 106) — the one place that says it, in the order
         * a moment reads its facts. At a start ([Moment.START]) each is reported whatever it reads; at [Moment.SEATED], those
         * of [ALWAYS_SEATED]; else each when it changed. `office.install_owed` is read when what it reads can have changed:
         * at a start and after a merge's, a build's or a swap's result — not at a move of a seat or a stage.
         */
        val WHEN: Map<String, When> = linkedMapOf(
            STRAY to When(setOf(Moment.START, Moment.WATCH)),
            SLOTS_OVER to When(setOf(Moment.START, Moment.MOVE, Moment.RELOAD)),
            CONSUMPTION to When(setOf(Moment.START, Moment.VENDOR)),
            VS_DAILY_MEDIAN to When(setOf(Moment.START, Moment.TURN)),
            MISSING to When(setOf(Moment.START, Moment.RELOAD)),
            PROPOSABLE to When(setOf(Moment.SEATED, Moment.WATCH, Moment.MOVE)),
            QUIET_FOR to When(setOf(Moment.WATCH)),
            INSTALL_OWED to When(setOf(Moment.SEATED, Moment.RESULT), after = setOf("git.merge", "office.build", "office.swap")),
            // S4.6 (Amendment 119): each written only when true. `pool.scheduled_owed` when it becomes true — a seat moved, a wake
            // kept, the pool read again — and at a start once the seats are up and at each watch whenever it is; `seat.job_done`
            // when it becomes true, a seat moved to `gone`, the linger passed at a watch, or a job closed (S5.3 T7); `clock.due` once a
            // day, when its time passes at a watch, or at a start after it — the log says whether it was today ([PoolFacts]).
            OWED to When(setOf(Moment.SEATED, Moment.WATCH, Moment.MOVE, Moment.RELOAD, Moment.KEPT)),
            JOB_DONE to When(setOf(Moment.WATCH, Moment.MOVE, Moment.CLOSED)),
            CLOCK_DUE to When(setOf(Moment.SEATED, Moment.WATCH)),
            // S5.17: read at each watch — the list changes in the checkout, and the time since a wake passes on the clock.
            FOUND_STUCK to When(setOf(Moment.WATCH)),
            UNPROPOSED to When(setOf(Moment.WATCH)),
            // KP S5.11: the runs the office dispatched, at a start once the seats are up and at each watch — each reported once, when it
            // ended; master's whole check, at the same moments, when it changed.
            GATE_RUN to When(setOf(Moment.SEATED, Moment.WATCH)),
            WHOLE_RUN to When(setOf(Moment.SEATED, Moment.WATCH)),
            NIGHTLY_RUN to When(setOf(Moment.SEATED, Moment.WATCH)),
            TAKEN_OUT to When(setOf(Moment.SEATED, Moment.WATCH)),
            MASTER_CHECK to When(setOf(Moment.SEATED, Moment.WATCH)),
        )
        /** The facts reported, at these moments, whenever they read true (Amendment 119): `pool.scheduled_owed` while work waits. */
        val ALWAYS_WHEN_TRUE: Map<String, Set<Moment>> = mapOf(OWED to setOf(Moment.SEATED, Moment.WATCH))
        /** The facts reported at [Moment.SEATED] whatever they read. */
        val ALWAYS_SEATED = setOf(INSTALL_OWED)
        /** The operations whose result is a [Moment.RESULT]. */
        val RESULTS_READ: Set<String> = WHEN.values.flatMap { it.after }.toSet()
        const val SEAT = "seat"
        const val ROLE = "role"
        const val STAGE = "stage"
        const val DIMENSION = "dimension"
        const val SUBSCRIPTION = "subscription"
        const val WINDOW = "window"
        /** The three dimensions of a slot (contracts.md §4.4, Amendment 44). */
        val DIMENSIONS = listOf("office", "subscription", "effort")
        /** What a stage's stray paths read as before any is reported for it: a stage that becomes active is reported while above it. */
        const val NO_PATH = 0
        /** What a stage's `STUCK:` lines read as before any is reported for it: none. */
        val NO_LINES = emptyList<String>()

        fun equal(now: Any?, before: Any?): Boolean = now == before

        /** Two costs in the same whole dollar: what is written is each dollar entered (S4.12 T5). */
        fun sameDollar(now: Any?, before: Any?): Boolean = dollars(now) == dollars(before)

        private fun dollars(value: Any?): java.math.BigDecimal? = (value as? java.math.BigDecimal)?.setScale(0, java.math.RoundingMode.FLOOR)

        /** Two quiets in the same ten minutes: what is reported is each ten entered (Amendment 70). */
        fun sameTen(now: Any?, before: Any?): Boolean = tens(now) == tens(before)

        private fun tens(written: Any?): Long? = (written as? String)?.let { text ->
            val number = text.dropLast(1).toLongOrNull() ?: return null
            when (text.last()) { 'h' -> number * 60; 'm' -> number; 's' -> number / 60; else -> null }
        }?.div(10)
    }
}
