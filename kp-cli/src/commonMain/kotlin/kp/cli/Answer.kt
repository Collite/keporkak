package kp.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * What one line of an answer asks: the lines to print, in order, and the exit code when it ends the answer. S5.7 T10: [older] — a
 * line of a kind this client does not know, which an office newer than it sends: the client says so and ends.
 */
data class Reply(val printed: List<String>, val code: Int? = null, val older: Boolean = false)

/** A line of an answer that is no JSON object: `scripts/kp` fails on it with exit 1, and so does this client. */
class BadLine(message: String) : Exception(message)

/**
 * One line of an answer (contracts.md §6, Amendment 126; KB's K-1), read as `scripts/kp` reads it: its `text` printed; its
 * `frame` printed as one line of JSON — the object under `frame`, compact, keys in the order received, nothing added; a
 * true `done` ends the answer with its `code` (0 when it has none). S5.7 T10: a line of none of these is a kind this client does not
 * know — [Reply.older].
 */
fun answer(line: String): Reply {
    val message = try {
        Json.parseToJsonElement(line)
    } catch (failure: IllegalArgumentException) {
        throw BadLine("the daemon sent a line that is no JSON: ${failure.message?.lineSequence()?.firstOrNull()}")
    }
    if (message !is JsonObject) throw BadLine("the daemon sent a line that is no JSON object")
    if (KINDS.none { it in message }) return Reply(emptyList(), older = true)
    val printed = buildList {
        message["text"]?.let { add(pythonStr(it)) }
        message["frame"]?.let { add(Json.encodeToString(JsonElement.serializer(), it)) }
    }
    val done = message["done"]?.let(::truthy) == true
    return Reply(printed, if (done) code(message["code"]) else null)
}

/** S5.7 T10: the kinds of line this client knows — a line with none of them is an office newer than it. */
private val KINDS = listOf("text", "frame", "done")

/** Python's `str()` of a decoded JSON value, for a `text` that is no string. */
private fun pythonStr(value: JsonElement): String = when {
    value is JsonNull -> "None"
    value is JsonPrimitive && value.isString -> value.content
    value is JsonPrimitive && value.booleanOrNull != null -> if (value.booleanOrNull == true) "True" else "False"
    else -> value.toString()
}

/** Python's truth of a decoded JSON value. */
private fun truthy(value: JsonElement): Boolean = when (value) {
    is JsonNull -> false
    is JsonObject -> value.isNotEmpty()
    is JsonArray -> value.isNotEmpty()
    is JsonPrimitive -> when {
        value.isString -> value.content.isNotEmpty()
        value.booleanOrNull != null -> value.booleanOrNull == true
        else -> value.doubleOrNull?.let { it != 0.0 } ?: true
    }
}

/** Python's `int(message.get("code", 0))`. */
private fun code(value: JsonElement?): Int {
    if (value == null) return 0
    if (value !is JsonPrimitive || value is JsonNull) throw BadLine("the daemon's code is no number: $value")
    value.booleanOrNull?.let { return if (it) 1 else 0 }
    if (value.isString) return value.content.trim().toIntOrNull() ?: throw BadLine("the daemon's code is no number: $value")
    return value.longOrNull?.toInt() ?: value.doubleOrNull?.toLong()?.toInt() ?: throw BadLine("the daemon's code is no number: $value")
}
