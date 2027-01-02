package kp.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.math.BigInteger

interface Envelope {
    val json: JsonObject
    val seq: BigInteger get() = json.getValue("seq").jsonPrimitive.content.toBigDecimal().toBigIntegerExact()
    val at: Timestamp get() = Timestamp(json.string("at"))
}
internal fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
internal fun JsonObject.optionalString(key: String) = get(key)?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
internal fun JsonObject.strings(key: String) = get(key)?.jsonArray?.map { it.jsonPrimitive.content }
internal fun JsonObject.number(key: String) = get(key)?.takeUnless { it == JsonNull }?.jsonPrimitive?.content?.toBigDecimal()?.toBigIntegerExact()

/** A validated wire value; the tree preserves omitted fields separately from explicit nulls. No I/O. */
@Serializable(with = MessageSerializer::class)
class Message private constructor(override val json: JsonObject) : Envelope {
    val id get() = MessageId(json.string("id"))
    val thread get() = MessageId(json.string("thread"))
    val re get() = json.optionalString("re")?.let(::MessageId)
    val from get() = Party(json.string("from"))
    val to get() = Party(json.string("to"))
    val cc get() = json.strings("cc")?.map(::Party)
    val kind get() = json.string("kind")
    val stage get() = json.optionalString("stage")?.let(::StageId)
    val subject get() = json.string("subject")
    val body get() = json.optionalString("body")
    val pointers get() = json.strings("pointers")?.map(::Pointer)
    val args get() = json["args"]?.jsonObject
    /** `args` as standard-library values (see [plain]): what a reader with no JSON library reads — the engine. */
    val plainArgs: Map<String, Any?> get() = json["args"]?.let { plainValue(it) as Map<String, Any?> }.orEmpty()
    val deadline get() = json.optionalString("deadline")?.let(::Timestamp)
    /** Whether the line carries `deadline`, null included: a wait's deadline is the last one a line carries (§2.2). */
    val carriesDeadline get() = "deadline" in json
    val created get() = Timestamp(json.string("created"))
    /**
     * Set by the mailroom: the message came from `kp` over a root peer (§2.1, §6) — the Admin's signature on his own message. Absent is
     * false. S5.7 (review-093 B1): a role's message the Admin sent by `kp as` carries `signed: true` on its line, as the contract asks,
     * but it is the role's, judged as the role's own: it is no answer of his to a ticket, no queue of his, no sign of his presence. So
     * a message is read signed only when it is from `bora` — every reader of a signature reads it here.
     */
    val signed get() = (json["signed"]?.jsonPrimitive?.boolean ?: false) && from.value == BORA_PARTY
    val by get() = json.string("by")
    /**
     * KP S5.10 T5 (D-432): the delegation a message names — the Deputy's act for the Admin is "under" it; null on any other message.
     * The guard of `engagement.yaml:for_the_admin` judges it; the words of the message never do.
     */
    val under get() = json.optionalString("under")
    companion object {
        /**
         * A message as a sender's input made it, or as the office's writer writes it: a field §2.1 does not name is refused.
         * With [logged], a line read back from the log: such a field passes and is kept as read (KP S5.2 T3).
         */
        fun read(value: JsonObject, logged: Boolean = false): Message {
            val snapshot = freeze(value).jsonObject
            validateMessage(snapshot, logged)
            return Message(snapshot)
        }
    }
}

@Serializable(with = RecordSerializer::class)
sealed class Record protected constructor(value: JsonObject) : Envelope {
    final override val json = freeze(value).jsonObject
    init { validateRecord(json) }
    val event get() = json.string("event")
    companion object {
        fun read(value: JsonObject): Record = when (value["event"]?.jsonPrimitive?.content) {
            "delivered" -> Delivered(value)
            "refused" -> Refused(value)
            "held" -> Held(value)
            "released" -> Released(value)
            "expired" -> Expired(value)
            "transition" -> Transition(value)
            "fact" -> Fact(value)
            "op" -> Op(value)
            "rules" -> Rules(value)
            "read" -> Read(value)
            "judged" -> Judged(value)
            "voided" -> Voided(value)
            "job" -> Job(value)
            "budget" -> BudgetRecord(value)
            else -> UnknownEvent(value)
        }
    }
}
/**
 * A record of an event this reader does not know — one a later daemon wrote (Amendment 122 §2.2, KP S5.2 T2): its common
 * fields judged, the line kept as read. It folds into nothing: every reader of records passes it over, and a start counts
 * it in one line of its journal. The office's writer never writes one ([writtenEnvelope]).
 */
class UnknownEvent internal constructor(value: JsonObject) : Record(value)

@Serializable(with = DeliveredSerializer::class)
class Delivered internal constructor(value: JsonObject) : Record(value) {
    val id get() = json.string("id")
    val to get() = json.strings("to")!!
    val woke get() = json.strings("woke")
    val deliveryClass get() = json.string("class")
    val rule get() = json.optionalString("rule")
    val ticket get() = json.number("ticket")
    val counted get() = json["counted"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content.toBigDecimal().toBigIntegerExact() }
    val observed get() = json["observed"]?.jsonObject
    val attested get() = json.strings("attested")
    /** The waiting message this delivery answers: it closes that wait and its ticket (Amendment 8). */
    val answers get() = json.optionalString("answers")
    /** The deadline that applies from this delivery — a held message's, counted from its release (Amendment 8). */
    val deadline get() = json.optionalString("deadline")?.let(::Timestamp)
    val carriesDeadline get() = "deadline" in json
}
@Serializable(with = RefusedSerializer::class)
class Refused internal constructor(value: JsonObject) : Record(value) {
    val id get() = json.string("id")
    val rule get() = json.string("rule")
    /** The rule's guard in the rules' own prose. */
    val requirement get() = json.string("requirement")
    /** The first requirement that failed, in its file form (Amendment 12). */
    val failed get() = json["failed"]?.jsonObject
    val observed get() = json["observed"]?.jsonObject
    val refusalsToday get() = json.number("refusals_today")
    /** KP S6.7 T1: the fact its failed requirement read that could not be read, and why; absent for any other refusal. */
    val unreadable get() = json.optionalString("unreadable")
}
@Serializable(with = HeldSerializer::class)
class Held internal constructor(value: JsonObject) : Record(value) {
    val id get() = json.string("id")
    val by get() = json.string("by")
    val until get() = json.string("until")
    val ticket get() = json.number("ticket")
    /** Null while held: holding a message suspends its deadline (Amendment 8). */
    val deadline get() = json.optionalString("deadline")?.let(::Timestamp)
    val carriesDeadline get() = "deadline" in json
    /** KP S5.6 T1: what waits, in words — absent on a robot's hold written before S5.6, whose message [id] is what waits. */
    val what get() = json.optionalString("what")
    /** KP S5.6 T1: which of the four sources of architecture.md §10.2 — `wait`, `kept`, `waiting`, `effect`; absent: a robot's or a queue's (`kept`). */
    val source get() = json.optionalString("source")
    val rule get() = json.optionalString("rule")
    val requirement get() = json.optionalString("requirement")
    /** The requirement that keeps it, in its file form, as a refusal's `failed` (contracts.md §2.2). */
    val failed get() = json["failed"]?.jsonObject
    /** Whose the release is — the field `release`: a role, or `bora`; absent on a hold written before S5.6. */
    val owner get() = json.optionalString("release")
    /** The `seq` of the `held` record of the hold this one stands behind: the chain. */
    val behind get() = json.number("behind")?.longValueExact()
    /** What the office kept, when it is not [id] itself: the operation's or the trigger's cause, to be tried again at the release. */
    val cause get() = json.optionalString("cause")
    /** KP S5.6 T2: what was judged when the rule kept it back — `{on: op-result | fact | expiry | message | …}` — judged again at the release. */
    val trigger get() = json["trigger"]?.jsonObject
}
/**
 * KP S5.6 T1 (contracts.md §2.2 "For S5.6", Amendment 130): a hold ended. [hold] is the `seq` of its `held` record; [by] what made its
 * requirement true — the cause of that judgement; [solved] who solved it; [reason] why it was closed when what it waited for can no
 * longer come true.
 */
@Serializable(with = ReleasedSerializer::class)
class Released internal constructor(value: JsonObject) : Record(value) {
    /** The field `hold`: the `seq` of the `held` record of the hold that ended. */
    val held get() = json.number("hold")!!.longValueExact()
    /** What waited, as the `held` record names it: for a reader that does not hold that record (a log read from its middle). */
    val id get() = json.optionalString("id")
    val by get() = json.string("by")
    val solved get() = json.optionalString("solved")
    val reason get() = json.optionalString("reason")
}
@Serializable(with = ExpiredSerializer::class)
class Expired internal constructor(value: JsonObject) : Record(value) {
    val id get() = json.string("id")
    val rule get() = json.optionalString("rule")
    /** `bora` when the kind's expiry reports to Bora; the record is then the inbox item. */
    val report get() = json.optionalString("report")
    val deliveryClass get() = json.optionalString("class")
    val ticket get() = json.number("ticket")
    /** When the wait starts again; null when it is over (Amendment 6). */
    val deadline get() = json.optionalString("deadline")?.let(::Timestamp)
}
@Serializable(with = TransitionSerializer::class)
class Transition internal constructor(value: JsonObject) : Record(value) {
    val machine get() = json.string("machine")
    val subject get() = json.string("subject")
    val from get() = json.string("from")
    val to get() = json.string("to")
    val rule get() = json.optionalString("rule")
    val cause get() = json.string("cause")
    /** The new values of the counters this transition moved, whatever fired it (Amendment 6). */
    val counted get() = json["counted"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content.toBigDecimal().toBigIntegerExact() }
}
@Serializable(with = FactSerializer::class)
class Fact internal constructor(value: JsonObject) : Record(value) {
    val fact get() = json.string("fact")
    val subject get() = json.string("subject")
    val value get() = json.getValue("value")
    val evidence get() = json.optionalString("evidence")
    /** The fact's parameters by name, whose values its subject joins (Amendment 24); null on a record written before it. */
    val params get() = json["params"]?.jsonObject
    /** The stage the fact was reported about (Amendment 24); null when none, or on a record written before it. */
    val stage get() = json.optionalString("stage")
    /** The message whose delivery the record was written with — a list as it stood (Amendment 62); null for any other. */
    val cause get() = json.optionalString("cause")
}
@Serializable(with = OpSerializer::class)
class Op internal constructor(value: JsonObject) : Record(value) {
    val op get() = json.string("op")
    val phase get() = json.string("phase")
    val cause get() = json.string("cause")
    val with get() = json["with"]?.jsonObject
    val result get() = json["result"]?.jsonObject
    val reason get() = json.optionalString("reason")
    val attempt get() = json.number("attempt")
}
@Serializable(with = RulesSerializer::class)
class Rules internal constructor(value: JsonObject) : Record(value) {
    val hash get() = json.string("hash")
    /** KP S5.8 T1: scope → the commit its settings were read at; empty on a record that names none. */
    val settings: Map<String, String> get() = json["settings"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
    val files get() = json.getValue("files").jsonObject.mapValues { it.value.jsonPrimitive.content }
    /** The product checkout's commit the files were read at (KP S5.2 T7); null on a record written before, or from no checkout. */
    val commit get() = json.optionalString("commit")
    /** Whether a rule file differed from [commit] when it was read. Absent is false. */
    val dirty get() = json["dirty"]?.jsonPrimitive?.boolean ?: false
}
/** A seat has seen these messages: its `inbox` returned them, or it was woken with one (Amendment 5). */
@Serializable(with = ReadSerializer::class)
class Read internal constructor(value: JsonObject) : Record(value) {
    val seat get() = json.string("seat")
    val ids get() = json.strings("ids")!!
}
/**
 * A seat's job (contracts.md §2.2, §9 "For S5.3", Amendment 124; D-434, D-435): [phase] `asked` when the message, the wake or
 * the tell that gives the seat a job is delivered or requested; `asked_again` at a start, while the job is open and its seat
 * not live; `closed` by the delivery of the seat's report, or by the end of the turn that read a tell. [cause] is what asked
 * or closed it; [deadline] the time it promises, on `asked` and `asked_again`; [notes] the path of the seat's own notes in
 * the project checkout. A job with no `closed` record is open.
 */
@Serializable(with = JobSerializer::class)
class Job internal constructor(value: JsonObject) : Record(value) {
    val job get() = json.string("job")
    val phase get() = json.string("phase")
    val seat get() = json.optionalString("seat")
    val role get() = json.optionalString("role")
    val cause get() = json.string("cause")
    val deadline get() = json.optionalString("deadline")?.let(::Timestamp)
    val notes get() = json.optionalString("notes")
}
/**
 * KP S5.5 T2 (contracts.md §2.2 "For S5.5", Amendment 131; architecture.md §10.3): a judgement spent units of a budget, moved
 * them, started its day again, or booked a turn's tokens to it. [budget] its name and [subject] what it is kept for — a stage, a
 * seat, `office`; [owner] whose it is; what the judgement saw: [ceiling] the most it may spend now, [left] what is left after it,
 * [light] whether its light is on, [day] the company's local day. [spent] units spent; [moved] units moved in (above zero) or out
 * (below), [with] the other budget of the move — absent when the Admin added them; [reset] its day started again; [tokens] a turn's
 * tokens booked to it. [rule] the rule and [cause] the message or the operation of the judgement. Null [ceiling] and [left]: a
 * budget only counted. What is left is read from these records alone: no setting and no clock.
 */
@Serializable(with = BudgetRecordSerializer::class)
class BudgetRecord internal constructor(value: JsonObject) : Record(value) {
    val budget get() = json.string("budget")
    val subject get() = json.string("subject")
    val owner get() = json.optionalString("owner")
    val ceiling get() = json.number("ceiling")?.longValueExact()
    val left get() = json.number("left")?.longValueExact()
    val light get() = json["light"]?.jsonPrimitive?.boolean ?: false
    val day get() = json.string("day")
    val spent get() = json.number("spent")?.longValueExact() ?: 0L
    val moved get() = json.number("moved")?.longValueExact() ?: 0L
    /** The other side of a move — `{budget, subject}`; null when none, or when the Admin added the units. */
    val with get() = json["with"]?.takeUnless { it == JsonNull }?.jsonObject?.let { it.string("budget") to it.string("subject") }
    val reset get() = json["reset"]?.jsonPrimitive?.boolean ?: false
    val tokens get() = json.number("tokens")?.longValueExact()
    val rule get() = json.optionalString("rule")
    val cause get() = json.string("cause")
}
/**
 * Closes a judgement (contracts.md §2.2, §3, Amendment 23): everything one arrival produced, from the line [first] to
 * this one. A fold applies a judgement when it reads this line.
 */
@Serializable(with = JudgedSerializer::class)
class Judged internal constructor(value: JsonObject) : Record(value) {
    val first get() = json.number("first")!!.longValueExact()
}
/**
 * Written at a start-up (contracts.md §2.2, §3, Amendment 23): the judgement from [first] to [last] was not finished.
 * Its first line stands and is carried again in the judgement this record opens; its other lines count for nothing.
 */
@Serializable(with = VoidedSerializer::class)
class Voided internal constructor(value: JsonObject) : Record(value) {
    val first get() = json.number("first")!!.longValueExact()
    val last get() = json.number("last")!!.longValueExact()
}

/** The Admin, as a message names its sender (contracts.md §2.1): whose signature `signed` is. */
private const val BORA_PARTY = "bora"
