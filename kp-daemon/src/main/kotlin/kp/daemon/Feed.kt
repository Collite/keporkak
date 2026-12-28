package kp.daemon

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kp.engine.State

/**
 * `kp feed [<view>…]` (KP/P5/S5.16 T9; kb/contracts.md §3, Amendment 127): `hello` once, then a `head`, then each asked view whole;
 * then a `head` at every [beat] and with every change of the log, and a view again when its content is not what this connection
 * last wrote of it — looked at on every change and every beat, at most once a [pace]. A view is built from the fold its `head` was
 * written for, so none carries a `seq` above the last head's. Unsigned: it writes nothing and moves no presence. It waits where
 * `kp inbox --follow` waits ([Changes.await]) and ends when the office closes or `kp` is gone ([Out.open]).
 */
internal class Feed(
    private val office: Office,
    private val table: ViewTable,
    private val out: Out,
    private val beat: java.time.Duration = BEAT,
    private val pace: java.time.Duration = PACE,
) {
    /** Feeds [asked] — every kind of the table when it names none — until the end. */
    fun run(asked: List<String>) {
        val kinds = asked.ifEmpty { table.kinds }
        out.frame(JsonObject(mapOf(HELLO to hello())))
        var state = office.state
        var version = office.changes.version()
        head(state)
        var headAt = System.nanoTime()
        val written = HashMap<String, JsonObject>()
        val wroteAt = HashMap<String, Long>()
        fun views(state: State) {
            val now = System.nanoTime()
            for (kind in kinds) {
                if (wroteAt[kind]?.let { now - it < pace.toNanos() } == true) continue
                val view = table.view(kind, state) ?: continue
                val content = view.content()
                if (written[kind] == content) continue
                out.frame(JsonObject(mapOf(VIEW to view.frame())))
                written[kind] = content
                wroteAt[kind] = now
            }
        }
        views(state)
        while (out.open && !office.closed) {
            val left = (beat.toNanos() - (System.nanoTime() - headAt)) / 1_000_000
            version = try {
                office.changes.await(version, left.coerceIn(1L, pace.toMillis()))
            } catch (_: InterruptedException) {
                return
            }
            if (!out.open || office.closed) return
            val now = office.state
            if (now !== state || System.nanoTime() - headAt >= beat.toNanos()) {
                state = now
                head(state)
                headAt = System.nanoTime()
            }
            views(state)
        }
    }

    /** The first frame (kb/contracts.md §3): the office, the beat, its kinds in its order, the first screen's bands and where `:` goes. */
    private fun hello(): JsonObject = JsonObject(mapOf(
        "feed" to JsonPrimitive(VERSION),
        "office" to JsonPrimitive(office.name),
        "beat" to JsonPrimitive("${beat.seconds}s"),
        "kinds" to texts(table.kinds),
        "first" to texts(FIRST),
        "goes" to JsonObject(FIRST.associateWith { JsonPrimitive(FIRST_SCREEN) }),
    ))

    /** A head of [state]: its `seq`, the office's clock, what `kp status` begins with, the counts, and that no sitting is given. */
    private fun head(state: State) {
        val inbox = table.view(Views.INBOX, state)!!
        val tickets = inbox.rows.count { it.key?.startsWith("#") == true }
        val stages = table.view(Views.STAGES, state)!!.rows.size
        val seats = table.view(Views.SEATS, state)!!.rows.size
        val status = table.status(state)
        out.frame(JsonObject(mapOf(HEAD to JsonObject(mapOf(
            "seq" to JsonPrimitive(state.seq),
            "at" to JsonPrimitive(office.clock.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()),
            "line" to JsonPrimitive(status.first),
            "presence" to JsonPrimitive(status.second),
            "counts" to JsonPrimitive(listOf(count(tickets, "ticket"), "${inbox.rows.size - tickets} told", count(stages, "stage"), count(seats, "seat")).joinToString(" · ")),
            "sitting" to JsonObject(mapOf("gives" to JsonPrimitive(false), "reason" to JsonPrimitive(NO_SITTING))),
        )))))
    }

    /** [n] and [what], one or many as English says it — `1 ticket`, `2 tickets` — by the JDK's choice format. */
    private fun count(n: Int, what: String): String = java.text.MessageFormat.format(COUNTED, n, what)

    companion object {
        /** The feed's version, `hello.feed`. */
        const val VERSION = 1
        /** A count and its noun, singular for one: `{0}` the number, `{1}` the noun. */
        private const val COUNTED = "{0} {1}{0,choice,0#s|1#|1<s}"
        val BEAT: java.time.Duration = java.time.Duration.ofSeconds(5)
        /** At most one view of a kind a second (kb/contracts.md §3). */
        val PACE: java.time.Duration = java.time.Duration.ofSeconds(1)
        const val HELLO = "hello"
        const val HEAD = "head"
        const val VIEW = "view"
        /** The bands of the first screen, in order: the holds join with S5.6 (Amendment 127). */
        val FIRST = listOf(Views.INBOX, Views.STAGES)
        const val FIRST_SCREEN = "first"
        /** Every head's `sitting.reason` until the hands come, after S5.12 (Amendment 127). */
        const val NO_SITTING = "this office gives no sitting yet"
    }
}
