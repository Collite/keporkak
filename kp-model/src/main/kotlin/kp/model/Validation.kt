package kp.model

import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.time.LocalDate

internal typealias Check = (JsonElement) -> Boolean
internal val text: Check = { it is JsonPrimitive && it.isString }
internal fun pattern(regex: String): Check = { text(it) && Regex(regex).matches(it.jsonPrimitive.content) }
internal fun integer(min: Int? = null): Check = { value ->
    value is JsonPrimitive && !value.isString && runCatching {
        val number = value.content.toBigDecimal().toBigIntegerExact()
        min == null || number >= min.toBigInteger()
    }.getOrDefault(false)
}
internal fun nullable(check: Check): Check = { it == JsonNull || check(it) }
internal fun array(check: Check, unique: Boolean = false, minItems: Int = 0): Check = {
    it is JsonArray && it.size >= minItems && it.all(check) && (!unique || it.distinct().size == it.size)
}
internal fun dictionary(check: Check): Check = { it is JsonObject && it.values.all(check) }
internal fun choice(vararg values: String): Check = { text(it) && it.jsonPrimitive.content in values }
internal val objectValue: Check = { it is JsonObject }
internal val pointer: Check = { text(it) && it.jsonPrimitive.content.let { s -> s.codePointCount(0, s.length) >= 3 } }
internal val messageId = pattern("^m-[a-z0-9]+-[0-9]{6,}$")
internal val party = pattern("^(bora|daemon|mailroom|ledger|board|[a-z]+(-[a-z0-9]+)*)$")
internal val stageId = pattern("^[A-Z][A-Z0-9-]*/P[0-9]+/S[0-9]+\\.[0-9]+$")
internal val timestamp: Check = { value ->
    if (!text(value)) false else {
        val match = Regex("^(\\d{4})-(0[1-9]|1[0-2])-(\\d{2})[Tt](?:[01]\\d|2[0-3]):[0-5]\\d:[0-5]\\d(?:\\.\\d+)?(?:[Zz]|[+-](?:[01]\\d|2[0-3]):[0-5]\\d)$").matchEntire(value.jsonPrimitive.content)
        match != null && runCatching {
            val (year, month, day) = match.destructured
            require(year.toInt() > 0)
            LocalDate.of(year.toInt(), month.toInt(), day.toInt())
        }.isSuccess
    }
}
private val common = mapOf<String, Check>(
    "v" to { integer()(it) && it.jsonPrimitive.content.toBigDecimal().compareTo(BigDecimal.ONE) == 0 },
    "seq" to integer(1), "at" to timestamp
)
private val messageFields = common + mapOf(
    "id" to messageId, "thread" to messageId, "re" to nullable(messageId),
    "from" to party, "to" to party, "cc" to array(party, unique = true),
    "kind" to pattern("^[a-z][a-z-]*$"), "stage" to nullable(stageId),
    "subject" to { value: JsonElement -> text(value) && value.jsonPrimitive.content.let { it.codePointCount(0, it.length) in 1..120 } },
    "body" to text,
    "pointers" to array(pointer),
    "args" to objectValue, "deadline" to nullable(timestamp), "created" to timestamp,
    "signed" to { it is JsonPrimitive && !it.isString && it.booleanOrNull != null },
    // KP S5.10 T5 (D-432; contracts.md §2.1 "For S5.10", Amendment 137): the delegation the Deputy's act for the Admin is under.
    "under" to pattern("^[a-z0-9][a-z0-9-]*$"),
    "by" to pattern("^(seat:[a-z][a-z0-9-]*|robot:[A-Z]+-[0-9]+|bora-cli|effect:[A-Z][A-Z_]*-[0-9]+|expiry:[a-z][a-z-]*|mailroom|hand:[a-z][a-z0-9-]*|script:[a-z][a-z0-9-]*)$")
)
/**
 * A message's envelope against contracts.md §2.1. [logged]: the line is read back from the log, where a later daemon may
 * have written a field this one does not know — it passes, and is kept as read (Amendment 122 §2.2, KP S5.2 T3). Not
 * logged — what a sender's input became, and every line the office's writer writes — a field of its own is refused.
 */
internal fun validateMessage(value: JsonObject, logged: Boolean = false) = validateObject(
    value, setOf("v", "seq", "at", "id", "thread", "from", "to", "kind", "subject", "created", "by"), messageFields, logged
)
private data class Shape(val required: Set<String>, val fields: Map<String, Check>)
private fun shape(required: String, vararg fields: Pair<String, Check>) = Shape(required.split(' ').toSet(), fields.toMap())
private val recordShapes = mapOf(
    "delivered" to shape("id to class", "id" to text, "to" to array(text), "woke" to array(text), "class" to choice("A", "B", "C"), "rule" to text, "ticket" to nullable(integer()), "counted" to dictionary(integer()), "observed" to objectValue, "attested" to array(text), "answers" to text, "deadline" to nullable(timestamp)),
    // KP S5.5 T11 (D-460): a refusal at a spent cap names the budget it is, and that budget's owner.
    "refused" to shape("id rule requirement", "id" to text, "rule" to text, "requirement" to text, "failed" to objectValue, "observed" to objectValue, "refusals_today" to integer(), "ask" to text,
        "budget" to objectValue),
    // KP S5.6 T1 (contracts.md §2.2 "For S5.6", Amendment 130; architecture.md §10.2): a hold — what waits ([id], and in words [what]), kept
    // [by] whom or by which rule, [until] what ends it; its [source] of the four of §10.2, the [rule] and the [requirement] that keep it
    // (`failed` its file form), whose the [release] is, and the hold it stands [behind] (that `held` record's seq). Since when: its `at`.
    // A judgement that came to HOLD writes the facts it read, `observed`, as a refusal does: the log's check re-judges it.
    // A message a robot or a queue holds is the same record, written before these fields with none of them.
    "held" to shape("id by until", "id" to text, "by" to text, "until" to text, "ticket" to nullable(integer()), "deadline" to nullable(timestamp),
        "what" to text, "source" to choice("wait", "kept", "waiting", "effect"), "rule" to text, "requirement" to text, "failed" to objectValue,
        "release" to text, "behind" to integer(1), "cause" to text, "observed" to objectValue, "trigger" to objectValue),
    // KP S5.6 T1: a hold ends — [hold] the seq of its `held` record, [by] what ended it (the cause of the judgement that made its
    // requirement true), [solved] who solved it; [reason], when what it waited for can no longer come true and it is closed with it.
    "released" to shape("hold by", "hold" to integer(1), "id" to text, "by" to text, "solved" to text, "reason" to text),
    "expired" to shape("id", "id" to text, "rule" to text, "report" to choice("bora"), "class" to choice("B", "C"), "ticket" to nullable(integer()), "deadline" to nullable(timestamp)),
    "transition" to shape("machine subject from to cause", "machine" to choice("stage", "found", "flag", "seat", "phase", "presence"), "subject" to text, "from" to text, "to" to text, "rule" to text, "cause" to text, "counted" to dictionary(integer())),
    "fact" to shape("fact subject value", "fact" to text, "subject" to text, "value" to { true }, "evidence" to text, "params" to objectValue, "stage" to nullable(text), "cause" to text),
    "op" to shape("op phase cause", "op" to text, "phase" to choice("requested", "ok", "failed"), "cause" to text, "with" to objectValue, "result" to objectValue, "reason" to text, "attempt" to integer(1)),
    // `commit` and `dirty` (KP S5.2 T7, Amendment 122 §2.2): the product checkout's commit the files were read at, and whether one differed from it.
    "rules" to shape("hash files", "hash" to text, "files" to dictionary(text), "commit" to text, "dirty" to { it is JsonPrimitive && !it.isString && it.booleanOrNull != null }),
    "read" to shape("seat ids", "seat" to text, "ids" to array(text, minItems = 1)),
    "judged" to shape("first", "first" to integer(1)),
    "voided" to shape("first last", "first" to integer(1), "last" to integer(1)),
    // KP S5.3 T2 (contracts.md §2.2, §9 "For S5.3", Amendment 124; D-434): a seat's job, asked, asked again at a start, closed by its report.
    // KP S5.5 T2 (contracts.md §2.2 "For S5.5", Amendment 131): units of a budget spent, moved, its day started again, or a turn's tokens
    // booked to it — with what the judgement saw: the ceiling in force, what is left, the light, the company's local day.
    "budget" to shape("budget subject day cause", "budget" to text, "subject" to text, "owner" to text, "ceiling" to nullable(integer(0)), "left" to nullable(integer()),
        "light" to { it is JsonPrimitive && !it.isString && it.booleanOrNull != null }, "day" to pattern("^\\d{4}-\\d{2}-\\d{2}$"), "spent" to integer(0), "moved" to integer(),
        "with" to { it is JsonObject && text(it["budget"] ?: JsonNull) && text(it["subject"] ?: JsonNull) }, "reset" to { it is JsonPrimitive && !it.isString && it.booleanOrNull != null },
        "tokens" to integer(0), "rule" to text, "cause" to text),
    "job" to shape("job phase cause", "job" to text, "phase" to choice("asked", "asked_again", "closed"), "seat" to text, "role" to text, "cause" to text,
        "deadline" to nullable(timestamp), "notes" to nullable(text))
)
private val envelope = setOf("v", "seq", "at", "event")

/**
 * A record against its shape (contracts.md §2.2); a field beside the shape's passes and is kept. A record of an event no
 * shape names is one a later daemon wrote (Amendment 122 §2.2, KP S5.2 T2): only the common fields are judged — `v`,
 * `seq`, `at` and `event` stay required — and it is read as [UnknownEvent]. Whether a writer may write it is
 * [writtenEnvelope]'s to say: it may not.
 */
internal fun validateRecord(value: JsonObject) {
    val event = value["event"]
    require(event != null && text(event)) { "record event must be a string" }
    val shape = recordShapes[event.jsonPrimitive.content] ?: Shape(emptySet(), emptyMap())
    validateObject(value, shape.required + envelope, common + shape.fields, true)
}

/** Whether a record of [event] has a shape this reader knows (contracts.md §2.2). */
internal fun knownEvent(event: String): Boolean = event in recordShapes

/**
 * The fields of the line this reader does not know, as read (Amendment 122 §2.2): of a message, those §2.1 does not name;
 * of a known record, those beside its shape. A record of an unknown event has none: the whole line is passed over.
 */
fun Envelope.unknownFields(): List<String> = when (this) {
    is Message -> json.keys.filterNot { it in messageFields }
    is UnknownEvent -> emptyList()
    is Record -> recordShapes.getValue(event).let { shape -> json.keys.filterNot { it in envelope || it in shape.fields } }
    else -> emptyList()
}
private fun validateObject(value: JsonObject, required: Set<String>, fields: Map<String, Check>, extra: Boolean) {
    require(value.keys.containsAll(required)) { "missing required fields: ${required - value.keys}" }
    value.forEach { (name, item) ->
        val check = fields[name]
        require(check != null || extra) { "unknown field: $name" }
        require(check == null || check(item)) { "invalid field: $name" }
    }
}
// Retain field presence, numeric spelling, and record extensions without retaining caller-owned mutable maps.
internal fun freeze(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.mapValues { freeze(it.value) })
    is JsonArray -> JsonArray(value.map(::freeze))
    else -> value
}
