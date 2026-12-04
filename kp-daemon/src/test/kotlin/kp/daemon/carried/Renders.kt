@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package kp.daemon.carried

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kp.daemon.checkout
import kp.model.Message
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readLines

/**
 * What a seat's render names (S4.9 T3; D-141, the retro's candidate 10): its role's table "Messages you may send" in
 * `renders/<role>.md` — the kinds it may send and, in the column "must carry in args", each argument with the values it
 * allows. The renders are made again, by `scripts/render-agents.py`, from the rules, robots, pool and personas of the
 * office at [root] — a copy, so the checkout's `renders/` is neither read nor written: a render not regenerated would let
 * a fake pass for the wrong reason.
 *
 * A message passes when its kind is in its role's table and each of its arguments is one the column holds: an argument
 * the column names, with a value among those it names, if it names any; `attest` only where the column names it. The
 * column says what a kind must carry, not all it may: an argument it does not name, other than `attest`, passes when the
 * kind's `args` in the office's rules declare it — `session-request`'s seat, role and level, `triage`'s `since`, a
 * verdict's blockers (S4.9 `choice:`). An argument missing is the mailroom's to refuse, not this check's.
 */
class Renders(private val root: Path) {
    private val tables: Map<String, Map<String, String>> by lazy { made() }
    private val declared: Map<String, Set<String>> by lazy {
        kp.daemon.InForceRules.of(kp.daemon.RuleFiles(root).read()).first!!.ruleSet.kinds.mapValues { it.value.args.keys }
    }

    /** Why [seat]'s message of [kind] with [args] is one its render does not name — the role, the kind and the argument — or null. */
    fun refusal(seat: String, kind: String, args: JsonObject?): String? {
        val role = roleOf(seat)
        val render = "renders/$role.md"
        val table = tables[role] ?: return "$role ($seat) sent $kind, and the office has no $render"
        val cell = table[kind] ?: return "$role ($seat) sent $kind, which $render does not name"
        val column = column(cell)
        args.orEmpty().forEach { (name, value) ->
            val said = "$role ($seat) sent $kind with $name"
            val values = when {
                name in column -> column.getValue(name)
                name == ATTEST || name !in declared[kind].orEmpty() -> return "$said, which $render's column does not hold: $cell"
                else -> null
            }
            values?.let { allowed -> texts(value).firstOrNull { it !in allowed }?.let { return "$said $it, which $render's column does not hold: $cell" } }
        }
        return null
    }

    /** Each message of [messages] a seat sent (`by: seat:<seat>`) that its render does not name, as [refusal] says it. */
    fun refusals(messages: List<Message>): List<String> =
        messages.filter { it.by.startsWith(SEAT) }.mapNotNull { refusal(it.by.removePrefix(SEAT), it.kind, it.args) }

    /** The renders made from the office's rules in a copy of its folders: each role's table, kind by kind, its column's cell. */
    private fun made(): Map<String, Map<String, String>> {
        val copy = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "renders-")
        FOLDERS.map { root.resolve(it) }.filter { it.exists() }.forEach { folder ->
            folder.toRealPath().copyToRecursively(copy.resolve(folder.fileName.toString()), followLinks = true, overwrite = false)
        }
        val process = ProcessBuilder(checkout.resolve("build/python/bin/python").toString(), copy.resolve("scripts/render-agents.py").toString())
            .redirectErrorStream(true).start()
        val said = process.inputStream.bufferedReader().readText()
        check(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0) { "the renders of $root could not be made:\n$said" }
        return copy.resolve("renders").listDirectoryEntries("*.md").associate { it.nameWithoutExtension to table(it) }
    }

    private companion object {
        const val SEAT = "seat:"
        const val ATTEST = "attest"
        const val HEADING = "## Messages you may send (generated from rules/message-kinds.yaml)"
        const val CARRY = "must carry in args"
        val FOLDERS = listOf("scripts", "rules", "robots", "pool", "agents", "docs", "skills")
        /** The standing seats' roles by seat; any other seat is `<role>-<n>`. */
        val ROLES = STANDING.toMap()

        fun roleOf(seat: String): String = ROLES[seat] ?: seat.substringBeforeLast('-')

        /** A render's table of the kinds its role may send: each kind's cell of the column "must carry in args". */
        fun table(render: Path): Map<String, String> {
            val lines = render.readLines()
            val start = lines.indexOf(HEADING).takeIf { it >= 0 } ?: return emptyMap()
            val rows = lines.drop(start + 1).dropWhile { !it.startsWith("|") }.takeWhile { it.startsWith("|") }
            fun cells(row: String) = row.trim().removePrefix("|").removeSuffix("|").split(" | ").map { it.trim() }
            val header = cells(rows.first())
            val at = header.indexOf(CARRY).also { check(it >= 0) { "$render: its table has no column '$CARRY'" } }
            return rows.drop(2).map(::cells).associate { it[0].trim('`') to it[at] }
        }

        /**
         * A cell of the column, argument by argument: `verdict: PASS, PASS-FU or FIX FIRST · sha · blockers (a list)` — each
         * with the values it names, or null when it names none. `nothing` names none.
         */
        fun column(cell: String): Map<String, Set<String>?> = if (cell == "nothing" || cell == "-") emptyMap() else cell.split(" · ").associate { item ->
            val name = item.substringBefore(":").substringBefore(" (").trim()
            val values = item.substringAfter(":", "").substringBefore(", when").trim().takeIf { it.isNotEmpty() }
                ?.split(", ", " or ")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
            name to values
        }

        /** An argument's value as texts: a text, or each text of a list. */
        fun texts(value: kotlinx.serialization.json.JsonElement): List<String> = when (value) {
            is JsonPrimitive -> listOf(value.content)
            is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.content }
            else -> emptyList()
        }
    }
}

/**
 * [count] free ports of this machine, each a listening socket's [open] gives — all of them open when their ports are read,
 * and closed only then (S4.9 T5): no port is handed twice, as one closed before the next is opened could be.
 */
fun freePorts(count: Int, open: () -> ServerSocket = { ServerSocket(0) }): List<Int> {
    val sockets = ArrayList<ServerSocket>()
    try {
        repeat(count) { sockets += open() }
        return sockets.map { it.localPort }
    } finally {
        sockets.forEach { runCatching { it.close() } }
    }
}
