package kp.cli

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The shapes of a frame (contracts.md §6, Amendment 126; KB's K-1), as `kb/contracts.md` §3 and §4 draw them on
 * 2026-12-27. Public API of this module: `kp-tui` reads its frames with them. They are KB's draft and will gain fields,
 * so each is a plain data class whose every field that may be absent is nullable with the default null — a field more is
 * no break — and [FrameJson] passes over a field it does not know (S5.2's rule for a reader): never a failure.
 */

/** How frames are read and written: unknown fields passed over; an absent field stays absent when written again. */
val FrameJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * The object under a line's `frame`: one of its kinds. A frame of a kind this module does not know decodes with all three
 * null — the client prints it all the same, as received.
 */
@Serializable
data class Frame(val hello: Hello? = null, val head: Head? = null, val view: View? = null)

/** The feed's first frame, once (`kb/contracts.md` §3): the views `:` can go to and the bands of the first screen, in order. */
@Serializable
data class Hello(
    val feed: Int,
    val office: String,
    val beat: String,
    val kinds: List<String>,
    val first: List<String>,
    /** S5.16 (kb/contracts.md §3, RV N-3): where `:` and a kind's word lead when it is not that view's own screen — `first`. */
    val goes: Map<String, String>? = null,
)

/** At every beat and with every change (`kb/contracts.md` §3); `at` is the office's clock. No `sitting`: read as it gives one. */
@Serializable
data class Head(
    val seq: Long,
    val at: String,
    val line: String,
    val presence: String,
    val counts: String,
    val sitting: Sitting? = null,
)

/**
 * Whether this office gives a sitting now, and the office's reason when it does not; S5.16 (kb/contracts.md §3, RV): the red points
 * the Admin has accepted for this office ([accepted]).
 */
@Serializable
data class Sitting(val gives: Boolean, val reason: String? = null, val accepted: List<String>? = null)

/** A view, written whole (`kb/contracts.md` §4): `rows`, or `lines`, or both — lines first. */
@Serializable
data class View(
    val name: String,
    val seq: Long,
    val title: String,
    val empty: String,
    /** How many rows of how many; absent when all are shown. */
    val shown: List<Long>? = null,
    val lines: List<String>? = null,
    val rows: List<Row>? = null,
    val typed: List<String>? = null,
)

/** A row of a view. No `key`: a line of the office's between rows, which the cursor passes over. */
@Serializable
data class Row(
    val key: String? = null,
    val line: String,
    /** `["view", <name>, <word>…]`, `["run", <kp words>…]` or `["transcript", <seat>]`; absent: Enter does nothing here. */
    val enter: List<String>? = null,
    val prints: List<String>? = null,
    val transcript: String? = null,
    val hands: List<Hand>? = null,
    val typed: List<String>? = null,
)

/**
 * A hand: the command is [words], then the first [first] words Bora types, then [tail], then the rest of what he types when
 * [text] is true. [reaches], or for a hand that sends no message the office's [note] in its place.
 */
@Serializable
data class Hand(
    val key: String,
    val name: String,
    val words: List<String>,
    val first: Int,
    val tail: List<String>,
    val text: Boolean,
    @SerialName("default") val default: String? = null,
    val reaches: String? = null,
    val note: String? = null,
    val signed: String? = null,
)
