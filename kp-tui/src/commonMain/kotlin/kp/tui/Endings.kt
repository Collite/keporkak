package kp.tui

import kotlinx.serialization.json.JsonObject
import kp.cli.FrameJson

/** The exit of `ssh` when it is ssh itself that failed; what it ran on the office gives its own. */
internal const val UNREACHED = 255

/** A line as one says it: ssh ends its own with a carriage return too. Null for one with nothing on it. */
fun said(line: String): String? = line.trimEnd('\r', ' ').ifEmpty { null }

/**
 * Why a feed ended with the exit [code], in the words of whoever ended it: [printed] is the last line on its output, [errors] on its
 * error stream. At 255 that is ssh, whose words are on the error stream; at any other exit it is `kp`, which prints a refusal on its
 * output, and what is on the error stream may be a notice of ssh's. A frame is never a reason.
 */
fun reason(code: Int, printed: String?, errors: String?): String? {
    val words = printed?.takeIf { runCatching { FrameJson.parseToJsonElement(it) }.getOrNull() !is JsonObject }
    return if (code == UNREACHED) errors ?: words else words ?: errors
}

/** What a read that ended with [code] shows: what was [printed], and where it failed what is on its error stream too. */
fun shownOf(code: Int, printed: List<String>, errors: List<String>): List<String> = if (code == 0) printed else printed + errors.mapNotNull(::said)
