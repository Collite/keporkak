package kp.daemon.seats

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kp.daemon.KpCommands
import kp.daemon.Out
import kp.daemon.Peer
import kp.daemon.Request
import kp.daemon.checkout
import java.time.Duration
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.readText

/**
 * KP/P5/S5.16 T3 — the shapes, shared (kb/contracts.md §3, §4; Amendment 127). The daemon builds its frames' JSON itself: `kp-daemon`
 * depends on no module of `kp-cli`, whose build file allows none, and the daemon's own build file is no file of this stage's fence.
 * So every frame the daemon writes is read here against [SHAPES], a copy of the field names of `kp-cli`'s `Frames.kt` — each
 * object's fields among its shape's, its shape's required fields all there — and a second case reads `Frames.kt` and holds the copy
 * level with it: a field added there and not here, or renamed, is red.
 */
class TheFramesSpec : StringSpec({
    "the copy of the shapes is level with kp-cli's Frames.kt: each data class, each field, required or not" {
        shapesOf(checkout.resolve("kp-cli/src/commonMain/kotlin/kp/cli/Frames.kt").readText()) shouldBe SHAPES
    }

    "every frame the daemon writes — hello, heads, each view of the feed, kp view's pages — has only fields Frames.kt knows, and every one it requires" {
        ServiceOffice(mapOf("KP/P3/S3.1" to "building"), seats = listOf(SeatAt("coder-1", "coder", "KP/P3/S3.1", "junior", "idle"))).use { office ->
            val commands = KpCommands(office.office, office.world.view, zone = ZoneOffset.UTC, beat = Duration.ofMillis(200), pace = Duration.ofMillis(50))
            val asked = office.send("teamlead", "ruling-request", """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": "D-1"}""", "KP/P3/S3.1")
            val told = office.send("teamlead", "status-report", """{"doing_now": "a", "bora_now": "b", "after_approval": "c"}""", null)
            val ticket = kp.daemon.ticketOf(office.lines(), asked.id)
            val frames = CopyOnWriteArrayList<JsonObject>()
            val out = object : Out {
                @Volatile var gone = false
                override fun line(text: String) = Unit
                override fun frame(frame: JsonObject) {
                    frames += frame
                }
                override val open: Boolean get() = !gone
            }
            val feed = Thread.ofVirtual().start { commands.run(Request("feed", emptyList(), tty = false), Peer("bora"), out) }
            val end = System.nanoTime() + 30_000_000_000
            while (frames.size < 9 && System.nanoTime() < end) Thread.sleep(20)
            out.gone = true
            feed.join(10_000)
            for (words in listOf(listOf("item", "#$ticket"), listOf("message", told.id), listOf("messages", "--match", "teamlead"))) {
                commands.run(Request("view", words, tty = false), Peer("bora"), out)
            }
            frames.size shouldBeGreaterThanOrEqual 12
            frames.flatMap { problems("Frame", it) }.shouldBeEmpty()
        }
    }
})

/** A shape: its fields, each required or not; and which fields are of another shape, a list of one, or a map. */
private data class Shape(val required: Set<String>, val optional: Set<String>, val nested: Map<String, String> = emptyMap())

/** The copy of `Frames.kt`'s shapes (S5.16): what the daemon's frames are read against. */
private val SHAPES: Map<String, Shape> = mapOf(
    "Frame" to Shape(emptySet(), setOf("hello", "head", "view"), mapOf("hello" to "Hello", "head" to "Head", "view" to "View")),
    "Hello" to Shape(setOf("feed", "office", "beat", "kinds", "first"), setOf("goes")),
    "Head" to Shape(setOf("seq", "at", "line", "presence", "counts"), setOf("sitting"), mapOf("sitting" to "Sitting")),
    "Sitting" to Shape(setOf("gives"), setOf("reason", "accepted")),
    "View" to Shape(setOf("name", "seq", "title", "empty"), setOf("shown", "lines", "rows", "typed"), mapOf("rows" to "Row")),
    "Row" to Shape(setOf("line"), setOf("key", "enter", "prints", "transcript", "hands", "typed"), mapOf("hands" to "Hand")),
    "Hand" to Shape(setOf("key", "name", "words", "first", "tail", "text"), setOf("default", "reaches", "note", "signed")),
)

/** What in [value], read as [shape], Frames.kt would not take: a field it does not name, or one it requires missing. */
private fun problems(shape: String, value: JsonElement, at: String = shape): List<String> {
    val known = SHAPES.getValue(shape)
    val fields = (value as? JsonObject) ?: return listOf("$at is no object")
    return (fields.keys - known.required - known.optional).map { "$at.$it is no field of $shape" } +
        (known.required - fields.keys).map { "$at has no $it, which $shape requires" } +
        known.nested.flatMap { (field, inner) ->
            when (val nested = fields[field]) {
                null -> emptyList()
                is JsonArray -> nested.flatMapIndexed { index, item -> problems(inner, item, "$at.$field[$index]") }
                else -> problems(inner, nested, "$at.$field")
            }
        }
}

/**
 * The shapes [text] — `Frames.kt` — declares: each `data class`'s fields by their serial names, a field with a default value
 * optional, one without required; a field whose type is another shape, or a list of one, nested.
 */
private fun shapesOf(text: String): Map<String, Shape> {
    // A class's parameters run to the `)` that ends its line — a one-line class's, or the one alone on the line after the last field.
    val code = text.lines().filterNot { it.trimStart().let { line -> line.startsWith("/**") || line.startsWith("*") || line.startsWith("//") } }.joinToString("\n")
    val classes = Regex("""data class (\w+)\((.*?)\)\s*\n""", RegexOption.DOT_MATCHES_ALL).findAll(code).toList()
    val names = classes.map { it.groupValues[1] }.toSet()
    return classes.associate { found ->
        val parameters = found.groupValues[2]
        val starts = Regex("""(?:@SerialName\("(\w+)"\)\s*)?\bval (\w+):""").findAll(parameters).toList()
        val fields = starts.mapIndexed { index, start ->
            val (serial, name) = start.destructured
            val rest = parameters.substring(start.range.last + 1, starts.getOrNull(index + 1)?.range?.first ?: parameters.length)
            Triple(serial.ifEmpty { name }, rest.substringBefore("=").trim().removeSuffix(","), "=" in rest)
        }
        val nested = fields.mapNotNull { (name, type, _) ->
            val inner = type.removeSuffix("?").removePrefix("List<").removeSuffix(">")
            if (inner in names) name to inner else null
        }.toMap()
        found.groupValues[1] to Shape(fields.filter { !it.third }.map { it.first }.toSet(), fields.filter { it.third }.map { it.first }.toSet(), nested)
    }.also { withClue("Frames.kt's classes") { it.keys shouldBe SHAPES.keys } }
}
