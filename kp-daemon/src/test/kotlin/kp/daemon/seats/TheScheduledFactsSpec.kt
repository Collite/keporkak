package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kp.daemon.TestOffice
import kp.engine.Datum
import kp.engine.FactRef
import kp.engine.fold
import kp.facts.Observation
import kp.model.Envelope
import kp.model.parseLine
import java.time.Instant
import java.time.ZoneId

/**
 * KP/P4/S4.6 T3 — the four facts, as the vocabulary says them (contracts.md §4.4, §9 "For S4.6", Amendment 119): `pool.scheduled`,
 * `pool.scheduled_owed`, `seat.job_done`, `clock.due` — each answer a case, from the checkout's pool (dsk: `retro-1`,
 * `reaper-1`, `deputy-1` scheduled, a linger of 10m, `reaper-scan` at 06:30) and a log the case writes, at a time and in a
 * zone the case gives. None is unknown for a seat the pool names; for any other seat each is false.
 */
class TheScheduledFactsSpec : StringSpec({
    "pool.scheduled: true for a seat the pool names under scheduled, false for a standing seat and for one it does not name" {
        val asked = Asked()
        asked.ask("pool.scheduled", "seat" to "retro-1") shouldBe true
        asked.evidence("pool.scheduled", "seat" to "retro-1") shouldContain "as retro: pool/offices.yaml line"
        asked.ask("pool.scheduled", "seat" to "teamlead-1") shouldBe false
        asked.ask("pool.scheduled", "seat" to "retro-9") shouldBe false
    }

    "pool.scheduled_owed: false for a seat the pool does not name as scheduled as that role, whatever waits for it" {
        // A wake of the role asked waits for each: the TeamLead's is a standing seat, and retro-1 is the Retro's, not the Reaper's.
        val asked = Asked(Log().wake("teamlead", "TL-1", "propose").wake("reaper", "REAP-1", "scan"))
        asked.owed("teamlead-1", "teamlead") shouldBe false
        asked.owed("retro-1", "reaper") shouldBe false
        asked.owed("reaper-1", "reaper") shouldBe true
    }

    "pool.scheduled_owed: never started, true while a robot's wake of its role is kept or mail to it is unread; false with no work" {
        Asked().owed("retro-1", "retro") shouldBe false
        Asked().evidence("pool.scheduled_owed", "seat" to "retro-1", "role" to "retro") shouldContain "the log holds no record of it; no work waits for it"
        Asked(Log().wake("retro", "RET-1", "stage-retro")).owed("retro-1", "retro") shouldBe true
        Asked(Log().wake("retro", "RET-1", "stage-retro")).evidence("pool.scheduled_owed", "seat" to "retro-1", "role" to "retro") shouldContain
            "a wake of RET-1 (stage-retro) kept since"
        Asked(Log().tell("reaper-1")).owed("reaper-1", "reaper") shouldBe true
        // A wake of another role keeps nothing for it.
        Asked(Log().wake("deputy", "DEP-1", "shadow")).owed("retro-1", "retro") shouldBe false
    }

    "pool.scheduled_owed: a seat provisioned by a start in flight or ended ok is live; by a start that failed, or by Bora's word alone, it is not" {
        Asked(Log().wake("retro", "RET-1", "stage-retro").started("retro-1", "retro", result = null)).owed("retro-1", "retro") shouldBe false
        Asked(Log().wake("retro", "RET-1", "stage-retro").started("retro-1", "retro", result = "ok")).owed("retro-1", "retro") shouldBe false
        Asked(Log().wake("retro", "RET-1", "stage-retro").started("retro-1", "retro", result = "failed")).owed("retro-1", "retro") shouldBe true
        // Bora's tell to a seat never started moves it as the seat machine's first state: provisioned, with no start of it.
        Asked(Log().tell("reaper-1").moved("reaper-1", "provisioned", "provisioned", "SEAT-47")).owed("reaper-1", "reaper") shouldBe true
    }

    "pool.scheduled_owed: ready and gone are live; retired, it is owed again while work waits, and not while its retire is in flight" {
        val started = Log().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "ready", "SEAT-02")
        Asked(started.copy().wake("retro", "RET-1", "stage-retro")).owed("retro-1", "retro") shouldBe false
        Asked(started.copy().moved("retro-1", "ready", "gone", "SEAT-06").wake("retro", "RET-1", "stage-retro")).owed("retro-1", "retro") shouldBe false
        val retired = started.copy().moved("retro-1", "ready", "retired", "SEAT-44")
        Asked(retired.copy()).owed("retro-1", "retro") shouldBe false
        Asked(retired.copy().wake("retro", "RET-1", "stage-retro")).owed("retro-1", "retro") shouldBe true
        Asked(retired.copy().wake("retro", "RET-1", "stage-retro").op("seat.retire", "requested", "m-retire", mapOf("seat" to "retro-1"))).owed("retro-1", "retro") shouldBe false
    }

    "pool.scheduled_owed: a kept wake ends with an ok that names its role and rule, or with the seat's next ready; one a start recorded interrupted is still kept" {
        val woken = Log().wake("retro", "RET-1", "stage-retro", cause = "m-exit")
        Asked(woken.copy().op("seat.wake", "ok", "m-exit", result = mapOf("role" to "retro", "rule" to "RET-1", "mode" to "stage-retro"))).owed("retro-1", "retro") shouldBe false
        // An ok that names another role — another wake of the same message — ends none of the retro's (issue #30).
        Asked(woken.copy().op("seat.wake", "ok", "m-exit", result = mapOf("role" to "teamlead", "rule" to "TL-9", "mode" to "watch"))).owed("retro-1", "retro") shouldBe true
        Asked(woken.copy().op("seat.wake", "failed", "m-exit", reason = "interrupted")).owed("retro-1", "retro") shouldBe true
        Asked(woken.copy().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "ready", "SEAT-02").moved("retro-1", "ready", "retired", "SEAT-44"))
            .owed("retro-1", "retro") shouldBe false
    }

    "a scheduled seat moved provisioned by Bora's tell alone holds no slot; one with a start requested does (Amendment 44)" {
        val told = Log().tell("reaper-1")
        told.moved("reaper-1", "provisioned", "provisioned", "SEAT-47", cause = told.told!!)
        Asked(told.copy()).evidence("budget.slots_over", "dimension" to "office") shouldContain "in use 0 — none —"
        Asked(told.copy().started("reaper-1", "reaper", result = null)).evidence("budget.slots_over", "dimension" to "office") shouldContain "in use 1 — reaper-1 provisioned —"
    }

    // review-076 B1: master failed every wake of a role no seat held — dsk's log holds 28 of the Retro's.
    "pool.scheduled_owed: a wake that failed naming its role is not kept, and a restart finds none again; one interrupted, or failed by the daemon's stop, still is" {
        val failed = Log().wake("retro", "RET-1", "stage-retro", cause = "m-old-exit")
            .op("seat.wake", "failed", "m-old-exit", reason = "no standing seat of office dsk holds the role retro")
        Asked(failed.copy()).owed("retro-1", "retro") shouldBe false
        Asked(failed.copy()).evidence("pool.scheduled_owed", "seat" to "retro-1", "role" to "retro") shouldContain "no work waits for it"
        // What a start's refound reads: the wakes the log holds kept.
        ScheduledLog(failed.copy().envelopes, "retro-1", "retro").kept shouldBe emptyList()
        val stopped = Log().wake("retro", "RET-1", "stage-retro", cause = "m-exit").op("seat.wake", "failed", "m-exit", reason = "the daemon is stopping")
        ScheduledLog(stopped.envelopes, "retro-1", "retro").kept.map { it.cause } shouldBe listOf("m-exit")
        // A failure naming another role, of the same cause, ends none of the Retro's.
        val other = Log().wake("retro", "RET-1", "stage-retro", cause = "m-exit").wake("teamlead", "TL-9", "watch", cause = "m-exit")
            .op("seat.wake", "failed", "m-exit", reason = "no standing seat of office dsk holds the role teamlead")
        Asked(other).owed("retro-1", "retro") shouldBe true
    }

    "pool.scheduled_owed: a wake the seats keep for it is work that waits, though the log holds none" {
        Asked(session = mapOf("retro-1" to PoolFacts.Session(busy = false, since = null, kept = 1))).owed("retro-1", "retro") shouldBe true
    }

    "seat.job_done: gone is done; false for a seat the pool does not name as scheduled, and for any state but ready and gone" {
        val ready = Log().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "ready", "SEAT-02", at = "2026-12-20T09:00:00Z")
        Asked(ready.copy().moved("retro-1", "ready", "gone", "SEAT-06")).done("retro-1") shouldBe true
        Asked(Log().started("teamlead-1", "teamlead", "ok").moved("teamlead-1", "provisioned", "gone", "SEAT-06")).done("teamlead-1") shouldBe false
        Asked(Log().started("retro-1", "retro", "ok")).done("retro-1") shouldBe false
        Asked(ready.copy().moved("retro-1", "ready", "retired", "SEAT-44")).done("retro-1") shouldBe false
        Asked().done("retro-1") shouldBe false
    }

    "seat.job_done: ready, in no turn, no job open, for the linger since ready or its last turn's end — no sooner, and not with a session the seats do not hold" {
        val ready = Log().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "ready", "SEAT-02", at = "2026-12-20T09:00:00Z")
        fun at(now: String, session: PoolFacts.Session?, log: Log = ready.copy()) = Asked(log, now = now, session = session?.let { mapOf("retro-1" to it) } ?: emptyMap()).done("retro-1")
        val quiet = PoolFacts.Session(busy = false, since = Instant.parse("2026-12-20T09:00:00Z"), kept = 0)
        at("2026-12-20T09:09:59Z", quiet) shouldBe false
        at("2026-12-20T09:10:00Z", quiet) shouldBe true
        // Its last turn ended later than it was ready: the linger counts from there.
        at("2026-12-20T09:10:00Z", quiet.copy(since = Instant.parse("2026-12-20T09:05:00Z"))) shouldBe false
        at("2026-12-20T09:20:00Z", quiet.copy(busy = true)) shouldBe false
        at("2026-12-20T09:20:00Z", null) shouldBe false
        // S5.3 T7 (D-434): a job open holds it, past the linger; closed, the linger counts from the turn's end as before.
        at("2026-12-20T09:20:00Z", quiet, ready.copy().job("retro-1", "asked", "j-dsk-000001")) shouldBe false
        at("2026-12-20T09:20:00Z", quiet, ready.copy().job("retro-1", "asked", "j-dsk-000001").job("retro-1", "asked_again", "j-dsk-000001")) shouldBe false
        at("2026-12-20T09:20:00Z", quiet, ready.copy().job("retro-1", "asked", "j-dsk-000001").job("retro-1", "closed", "j-dsk-000001")) shouldBe true
        // A job of another seat holds it not.
        at("2026-12-20T09:20:00Z", quiet, ready.copy().job("reaper-1", "asked", "j-dsk-000001")) shouldBe true
    }

    // S5.3 T1 (e), T7 [seat.job_done reads the job record and nothing else: unread mail and a kept wake no longer count]
    "seat.job_done: unread mail and a kept wake with no job open do not hold the seat — Bora's tell, a robot's wake, POOL-24's retire" {
        val ready = Log().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "ready", "SEAT-02", at = "2026-12-20T09:00:00Z")
        val quiet = PoolFacts.Session(busy = false, since = Instant.parse("2026-12-20T09:00:00Z"), kept = 0)
        fun at(log: Log, session: PoolFacts.Session = quiet) = Asked(log, now = "2026-12-20T09:20:00Z", session = mapOf("retro-1" to session)).done("retro-1")
        at(ready.copy().tell("retro-1")) shouldBe true
        at(ready.copy().wake("retro", "RET-2", "stage-retro")) shouldBe true
        at(ready.copy().retire("retro-1")) shouldBe true
        at(ready.copy(), quiet.copy(kept = 1)) shouldBe true
        Asked(ready.copy().job("retro-1", "asked", "j-dsk-000001"), now = "2026-12-20T09:20:00Z", session = mapOf("retro-1" to quiet))
            .evidence("seat.job_done", "seat" to "retro-1") shouldContain "job j-dsk-000001 open"
    }

    // S5.3 T7 (triage m-dsk-025054) [gone is done whatever its jobs: the job stays open, and is work that waits]
    "seat.job_done: gone is done with a job open — the job stays open; pool.scheduled_owed then counts the open job as work that waits, once the seat is retired" {
        val ready = Log().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "ready", "SEAT-02").job("retro-1", "asked", "j-dsk-000001")
        Asked(ready.copy().moved("retro-1", "ready", "gone", "SEAT-06")).done("retro-1") shouldBe true
        Asked(ready.copy().moved("retro-1", "ready", "gone", "SEAT-06")).ask("job.open", "seat" to "retro-1") shouldBe true
        Asked(ready.copy().moved("retro-1", "ready", "gone", "SEAT-06")).owed("retro-1", "retro") shouldBe false
        val retired = ready.copy().moved("retro-1", "ready", "retired", "SEAT-46")
        Asked(retired.copy()).owed("retro-1", "retro") shouldBe true
        Asked(retired.copy()).evidence("pool.scheduled_owed", "seat" to "retro-1", "role" to "retro") shouldContain "job j-dsk-000001 open since"
        Asked(retired.copy().job("retro-1", "closed", "j-dsk-000001")).owed("retro-1", "retro") shouldBe false
    }

    // S5.3 T7 [job.open: an asked or asked_again with no closed after it]
    "job.open: true from asked or asked_again to closed, for its own seat only" {
        Asked().ask("job.open", "seat" to "reaper-1") shouldBe false
        Asked(Log().job("reaper-1", "asked", "j-dsk-000001")).ask("job.open", "seat" to "reaper-1") shouldBe true
        Asked(Log().job("reaper-1", "asked", "j-dsk-000001")).ask("job.open", "seat" to "retro-1") shouldBe false
        Asked(Log().job("reaper-1", "asked", "j-dsk-000001").job("reaper-1", "closed", "j-dsk-000001")).ask("job.open", "seat" to "reaper-1") shouldBe false
        Asked(Log().job("reaper-1", "asked", "j-dsk-000001").job("reaper-1", "closed", "j-dsk-000001").job("reaper-1", "asked", "j-dsk-000009"))
            .ask("job.open", "seat" to "reaper-1") shouldBe true
    }

    "a retire unread is no work owed (S4.33, review-078 B1)" {
        // Since S5.3 (D-434) seat.job_done reads the job record alone: a retire unread is no job, as the case above shows.
        Asked(Log().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "retired", "SEAT-44").retire("retro-1")).owed("retro-1", "retro") shouldBe false
    }

    // S5.17 T12 (#203's rest, Bora's yes m-dsk-031140): the kinds `engagement.yaml` reads with a retire ask no work of a retired seat.
    "a remove, kill or break that reaches a scheduled seat after its retire is no work owed; a tell still is" {
        val retired = Log().started("retro-1", "retro", "ok").moved("retro-1", "provisioned", "retired", "SEAT-44")
        listOf("remove", "kill", "break").forEach { kind ->
            Asked(retired.copy().mail("retro-1", kind)).owed("retro-1", "retro") shouldBe false
            Asked(retired.copy().mail("retro-1", kind)).evidence("pool.scheduled_owed", "seat" to "retro-1", "role" to "retro") shouldContain "no work waits for it"
        }
        Asked(retired.copy().mail("retro-1", "tell")).owed("retro-1", "retro") shouldBe true
    }

    "clock.due: false before the time, true at and after it by the office's own zone, false once the log holds today's report, true the next day" {
        fun due(now: String, zone: String = "Europe/Berlin", log: Log = Log()) = Asked(log, now = now, zone = ZoneId.of(zone)).ask("clock.due", "name" to "reaper-scan")
        due("2026-12-20T05:29:59Z") shouldBe false
        due("2026-12-20T05:30:00Z") shouldBe true
        due("2026-12-20T09:00:00Z") shouldBe true
        // The same instant is before 06:30 in New York: the office machine's zone says it.
        due("2026-12-20T09:00:00Z", zone = "America/New_York") shouldBe false
        val reported = Log().report("reaper-scan", at = "2026-12-20T05:30:10Z")
        due("2026-12-20T09:00:00Z", log = reported.copy()) shouldBe false
        // Midnight in Berlin is 23:00 UTC: the day after it has not reached 06:30 yet, and then it has, with no report of that day.
        due("2026-12-20T23:00:00Z", log = reported.copy()) shouldBe false
        due("2026-12-21T05:30:00Z", log = reported.copy()) shouldBe true
        Asked().ask("clock.due", "name" to "gardener-sweep") shouldBe false
    }
})

/** A log a case writes, line by line, each line its own judgement — at [at], unless a line says when. */
private class Log(private val lines: MutableList<JsonObject> = ArrayList(), private val at: String = "2026-12-20T08:00:00Z") {
    fun copy() = Log(ArrayList(lines), at)

    fun record(event: String, fields: Map<String, Any?>, at: String = this.at) = apply {
        lines += JsonObject(mapOf("v" to JsonPrimitive(1), "at" to JsonPrimitive(at), "event" to JsonPrimitive(event)) + fields.filterValues { it != null }.mapValues { (_, value) -> json(value) })
    }

    fun op(op: String, phase: String, cause: String, with: Map<String, String>? = null, result: Map<String, String>? = null, reason: String? = null) =
        record("op", mapOf("op" to op, "phase" to phase, "cause" to cause, "with" to with, "result" to result, "reason" to reason))

    /** A robot's wake of [role] by [rule] in [mode], requested and still in flight. */
    fun wake(role: String, rule: String, mode: String, cause: String = "m-$rule") = op("seat.wake", "requested", cause, mapOf("role" to role, "mode" to mode, "rule" to rule))

    fun moved(seat: String, from: String, to: String, rule: String, at: String = this.at, cause: String = "m-$rule") =
        record("transition", mapOf("machine" to "seat", "subject" to seat, "from" to from, "to" to to, "rule" to rule, "cause" to cause), at)

    /** The id of the last tell written. */
    var told: String? = null

    /** A start of [seat] as SEAT-01 asks it: provisioned, `seat.start` requested, and its [result] — none, in flight. */
    fun started(seat: String, role: String, result: String?) = apply {
        val cause = "m-start-${lines.size}"
        moved(seat, "provisioned", "provisioned", "SEAT-01")
        op("seat.start", "requested", cause, mapOf("seat" to seat, "role" to role))
        when (result) {
            "ok" -> op("seat.start", "ok", cause, result = mapOf("seat" to seat, "session" to "s-$seat"))
            "failed" -> op("seat.start", "failed", cause, reason = "the adapter did not start")
        }
    }

    /** Bora's `tell` to [seat], delivered and unread. */
    fun tell(seat: String) = apply {
        val id = "m-dsk-0${"%05d".format(lines.size + 1)}".also { told = it }
        lines += JsonObject(mapOf("v" to 1, "at" to at, "id" to id, "thread" to id, "from" to "bora", "to" to seat, "kind" to "tell", "subject" to "tell",
            "created" to at, "by" to "bora-cli", "args" to mapOf("text" to "scan now")).mapValues { (_, value) -> json(value) })
        record("delivered", mapOf("id" to id, "to" to listOf(seat), "class" to "A"))
    }

    /** POOL-24's `retire` to [seat], delivered and unread (S4.33, review-078 B1). */
    fun retire(seat: String) = apply {
        val id = "m-dsk-0${"%05d".format(lines.size + 1)}"
        lines += JsonObject(mapOf("v" to 1, "at" to at, "id" to id, "thread" to id, "from" to "pool", "to" to seat, "kind" to "retire", "subject" to "retire",
            "created" to at, "by" to "robot:POOL-24", "args" to mapOf("seat" to seat)).mapValues { (_, value) -> json(value) })
        record("delivered", mapOf("id" to id, "to" to listOf(seat), "class" to "A"))
    }

    /** Bora's message of [kind] to [seat], delivered and unread (S5.17, #203). */
    fun mail(seat: String, kind: String) = apply {
        val id = "m-dsk-0${"%05d".format(lines.size + 1)}"
        lines += JsonObject(mapOf("v" to 1, "at" to at, "id" to id, "thread" to id, "from" to "bora", "to" to seat, "kind" to kind, "subject" to kind,
            "created" to at, "by" to "bora-cli", "args" to mapOf("seat" to seat, "text" to "stop")).mapValues { (_, value) -> json(value) })
        record("delivered", mapOf("id" to id, "to" to listOf(seat), "class" to "A"))
    }

    /** A `job` record (S5.3, Amendment 124) of [seat]: [phase] of the job [id], its cause the job's own. */
    fun job(seat: String, phase: String, id: String) = record("job", mapOf("job" to id, "phase" to phase, "seat" to seat, "cause" to "m-$id",
        "deadline" to (if (phase == "closed") null else "2026-12-20T10:00:00Z"), "notes" to "notes/$seat.md"))

    /** The daemon's report of `clock.due` for [name], true, at [at]. */
    fun report(name: String, at: String) =
        record("fact", mapOf("fact" to "clock.due", "subject" to name, "value" to true, "evidence" to "due", "params" to mapOf("name" to name), "stage" to null), at)

    val envelopes: List<Envelope> get() = buildList {
        lines.forEach { line ->
            val first = size + 1
            add(parseLine(JsonObject(line + ("seq" to JsonPrimitive(size + 1))).toString()))
            add(parseLine(JsonObject(mapOf("v" to JsonPrimitive(1), "at" to line.getValue("at"), "event" to JsonPrimitive("judged"), "first" to JsonPrimitive(first), "seq" to JsonPrimitive(size + 1))).toString()))
        }
    }
}

private fun json(value: Any?): JsonElement = when (value) {
    null -> kotlinx.serialization.json.JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is List<*> -> kotlinx.serialization.json.JsonArray(value.map(::json))
    is Map<*, *> -> JsonObject(value.entries.associate { (key, item) -> key as String to json(item) })
    else -> error("not a JSON value: $value")
}

/** The pool's facts as dsk's daemon asks them: the checkout's rules, [log] folded, at [now] in [zone]; [session] what the seats hold. */
private class Asked(log: Log = Log(), now: String = "2026-12-20T12:00:00Z", zone: ZoneId = ZoneId.of("Europe/Berlin"), session: Map<String, PoolFacts.Session> = emptyMap()) {
    private val lines = log.envelopes
    private val state = fold(lines)
    private val rules = inForce(TestOffice.copyOfTheRules())
    private val facts = PoolFacts("dsk") { }.also { facts ->
        facts.reading(PoolFacts.Reading({ rules }, { state }, { lines }, { Instant.parse(now) }, session = { session[it] }, zone = { zone }))
    }

    private fun ref(name: String, params: Array<out Pair<String, String>>) = FactRef(name, params.associate { (key, value) -> key to Datum.Text(value) })

    fun ask(name: String, vararg params: Pair<String, String>): Any? = plain(facts.observe(ref(name, params), null))

    fun evidence(name: String, vararg params: Pair<String, String>): String = (facts.observation(ref(name, params), null)!!.second as Observation.Value).evidence

    fun owed(seat: String, role: String) = ask("pool.scheduled_owed", "seat" to seat, "role" to role)

    fun done(seat: String) = ask("seat.job_done", "seat" to seat)
}
