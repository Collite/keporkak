package kp.daemon

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kp.engine.State

/**
 * A row of a view (KP/P5/S5.16 T2; kb/contracts.md §4, Amendment 127): [key] — what the row is, the same from frame to frame, or
 * none for a line of the office's between rows — and [line], the row as `kp` prints it, made by the one function that prints it
 * for `kp`; where Enter leads, the `kp` words `d` prints, and the seat whose transcript `l` follows. [under] is what `kp inbox`
 * prints under an item: `kp`'s, never part of a frame. No `hands` in this stage (Amendment 127: after S5.12).
 */
internal data class Row(
    val key: String?,
    val line: String,
    val enter: List<String>? = null,
    val prints: List<String>? = null,
    val transcript: String? = null,
    val under: List<String> = emptyList(),
)

/**
 * A view (kb/contracts.md §4): its [name] — with the words after it for one `kp view` asks — the [seq] it was built at, its [title]
 * with its count, the one line [empty] shown when it has no row, its [rows], and for a page its [lines]; [shown] — how many rows of
 * how many — when not all are shown.
 */
internal data class ViewOf(
    val name: String,
    val seq: Long,
    val title: String,
    val empty: String,
    val rows: List<Row> = emptyList(),
    val lines: List<String>? = null,
    val shown: Pair<Long, Long>? = null,
) {
    /**
     * The view as `kp` prints it, by §4's one rule: the title, then each row's line, or [empty]; a page's [lines] first. What
     * `kp seats`, `kp messages` and `kp plan` print, and what T11's spec holds every printer of a view to.
     */
    fun text(): List<String> = listOf(title) + lines.orEmpty() + if (rows.isEmpty()) listOf(empty) else rows.map { it.line }

    /** The view as the feed and `kp view` write it: the object under a frame's `view` (kb/contracts.md §4; kp-cli `View`). */
    fun frame(): JsonObject = JsonObject(buildMap {
        put("name", JsonPrimitive(name))
        put("seq", JsonPrimitive(seq))
        put("title", JsonPrimitive(title))
        put("empty", JsonPrimitive(empty))
        shown?.let { (of, all) -> put("shown", JsonArray(listOf(JsonPrimitive(of), JsonPrimitive(all)))) }
        lines?.let { put("lines", texts(it)) }
        if (lines == null || rows.isNotEmpty()) put("rows", JsonArray(rows.map(::row)))
    })

    /** The view's content as one connection compares it: all but its `seq`. */
    fun content(): JsonObject = JsonObject(frame() - "seq")

    private fun row(row: Row): JsonObject = JsonObject(buildMap<String, JsonElement> {
        row.key?.let { put("key", JsonPrimitive(it)) }
        put("line", JsonPrimitive(row.line))
        row.enter?.let { put("enter", texts(it)) }
        row.prints?.let { put("prints", texts(it)) }
        row.transcript?.let { put("transcript", JsonPrimitive(it)) }
    })
}

internal fun texts(words: List<String>): JsonArray = JsonArray(words.map(::JsonPrimitive))

/**
 * The table of views (S5.16 T2; contracts.md §13 "For S5.16", Amendment 127): for each kind one function from a point of the log —
 * a fold of it — to its view. A view is built once for a fold and shared by every reader of it until the log moves: the fold is the
 * point, as for the office's reading of the log (T1). `kp` prints a view as text, the feed and `kp view` write it as a frame.
 */
internal class ViewTable(private val office: Office, private val views: Views) {
    private class Built(val state: State) {
        val views = java.util.concurrent.ConcurrentHashMap<String, ViewOf>()
        @Volatile var status: Pair<String, String>? = null
    }

    private fun at(state: State): Built = built?.takeIf { it.state === state } ?: Built(state).also { built = it }

    /** The two lines `kp status` begins with at [state] — the office's line and Bora's presence: what a feed's `head` carries. */
    fun status(state: State = office.state): Pair<String, String> = at(state).let { at ->
        at.status ?: views.status(null, Views.Reach.Live, state).let { it[0] to it[1] }.also { at.status = it }
    }

    @Volatile private var built: Built? = null

    /** The kinds, in the office's order: what `hello.kinds` names (Amendment 127: five; S5.6, Amendment 130: six). */
    val kinds: List<String> = KINDS.keys.toList()

    /** The view of [kind] at [state] — the office's fold now, by default; null for no such kind. */
    fun view(kind: String, state: State = office.state): ViewOf? {
        val make = KINDS[kind] ?: return null
        return at(state).views.getOrPut(kind) { make(views, state) }
    }

    companion object {
        /** The kinds of this stage and the function of each, in the office's order (Amendment 127). */
        private val KINDS: Map<String, (Views, State) -> ViewOf> = linkedMapOf(
            Views.INBOX to { views, state -> views.inboxView(state) },
            Views.STAGES to { views, state -> views.stagesView(state) },
            Views.SEATS to { views, state -> views.seatsView(state) },
            Views.MESSAGES to { views, state -> views.messagesView(state)!! },
            Views.PLAN to { views, state -> views.planView(state) },
            // S5.6 T8 (Amendment 130): the sixth kind.
            Views.HOLDS to { views, state -> views.holdsView(state) },
            // KP S5.5 T10 (Amendment 131): the seventh kind.
            Views.BUDGETS to { views, state -> views.budgetsView(state) },
            // KP S5.8 T13 (Amendment 132): the eighth kind.
            Views.SETTINGS to { views, state -> views.settingsView(state) },
        )
    }
}

/**
 * A plan's stage rows as `kp-facts` reads them (`Plan`, Amendment 32): in a table of `plan.md`, a row whose first cell begins with
 * the bold id `**S<n.m>` and a space; its phase, its id and its title — the rest of the bold text. The daemon reads them itself:
 * `kp-facts`'s reader is internal to it (S5.16 T5, a Found line).
 */
internal object PlanRows {
    private val STAGE_ROW = Regex("^\\*\\*S([0-9]+)\\.([0-9]+) ([^*]*)\\*\\*")

    /** (phase, `S<n.m>`, title) of each stage row of [lines], in their order; a stage twice is read once. */
    fun of(lines: List<String>): List<Triple<String, String, String>> = lines.map { it.trim() }.filter { it.startsWith("|") }.mapNotNull { line ->
        val first = line.removePrefix("|").split(Regex("(?<!\\\\)\\|")).firstOrNull()?.trim() ?: return@mapNotNull null
        STAGE_ROW.find(first)?.destructured?.let { (n, m, title) -> Triple(n, "S$n.$m", title.trim()) }
    }.distinctBy { it.second }

    /** Whether [overview] ticks [local] — a line that begins, after its indent, `- [x] S<n.m>` or `- [x] **S<n.m>**` (kp-facts `Waves`). */
    fun ticked(overview: List<String>, local: String): Boolean {
        val id = Regex.escape(local)
        val tick = Regex("^- \\[x\\] (\\*\\*$id\\*\\*|$id(?![0-9]))")
        return overview.any { tick.containsMatchIn(it.trimStart()) }
    }
}
