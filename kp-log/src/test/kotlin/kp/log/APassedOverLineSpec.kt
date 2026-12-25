package kp.log

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonObject
import kp.engine.State
import kp.engine.fold
import kp.model.Envelope
import kp.model.Message
import kp.model.OfficeId
import kp.model.Record
import kp.model.parseLine
import kp.model.toLine
import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.copyToRecursively
import kotlin.io.path.readLines

private val PANDA = OfficeId("panda")
private const val FILE = "mail/_office/panda-2026-12.jsonl"

/** The events master's daemon writes (contracts.md §2.2 before Amendment 122): any other is one a later daemon wrote. */
private val KNOWN = setOf("delivered", "refused", "held", "expired", "transition", "fact", "op", "rules", "read", "judged", "voided")

/** A copy of the fixture project [name] under `fixtures/passed-over/`, so a spec never changes the fixture itself. */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
private fun passedOver(name: String): Path = throwawayProject().also {
    root.resolve("kp-log/src/test/resources/fixtures/passed-over/$name").toPath().copyToRecursively(it, followLinks = false, overwrite = false)
}

private fun read(project: Path): LogRead = LogReader(project, PANDA).read()

/** The fold of a whole log; every judgement of the fixtures is closed. */
private fun folded(entries: List<Envelope>): State = fold(entries)

/** [entry] without the field [name], read again: the line as master's daemon would have written it. */
private fun without(entry: Envelope, name: String): Envelope = parseLine(JsonObject(entry.json - name).toString())

/**
 * KP/P5/S5.2 T1 — a reader passes over what it does not know (Amendment 122 §2.2, the part marked ◦). The fixtures are
 * master's lines with, among them, what a later daemon writes: an unknown event, an unknown field of a known record, an
 * unknown field of a message's envelope, a message of a kind master's rules do not declare.
 */
class APassedOverLineSpec : StringSpec({
    "(a) a record of an unknown event is read, kept as read, and folds into nothing — alone in a judgement, or inside one with a line the fold keeps" {
        val project = passedOver("a-unknown-event")
        val texts = project.resolve(FILE).readLines()

        val read = read(project)

        read.problems.shouldBeEmpty()
        val unknown = read.lines.filter { val entry = it.entry; entry is Record && entry.event !in KNOWN }
        unknown.map { (it.entry as Record).event to it.entry.seq.toLong() } shouldBe listOf("service" to 16L, "budget" to 20L)
        unknown.forEach { it.entry.toLine() shouldBe texts[it.number - 1] }
        folded(read.lines.map { it.entry }) shouldBe folded(read.lines.map { it.entry } - unknown.map { it.entry }.toSet())
        // The judgement that holds `budget` (seq 18-21) holds before it a seat's transition, which the fold keeps, so a reader that
        // dropped the judgement with its unknown line would fold to another state (review-081 B2).
        val kept = read.lines.single { it.entry.seq.toLong() == 19L }.entry
        folded(read.lines.map { it.entry }) shouldNotBe folded(read.lines.map { it.entry } - kept)
    }

    "(b) a known record with an unknown field folds as if the field were absent, and keeps the field as read" {
        val project = passedOver("b-unknown-record-field")
        val texts = project.resolve(FILE).readLines()

        val read = read(project)

        read.problems.shouldBeEmpty()
        val entries = read.lines.map { it.entry }
        entries.forEach { it.toLine() shouldBe texts[it.seq.toInt() - 1] }
        val bare = entries.map { entry -> listOf("settings", "day").fold(entry) { line, name -> if (name in line.json) without(line, name) else line } }
        bare.zip(entries).count { (line, read) -> line.json != read.json } shouldBe 2
        folded(entries) shouldBe folded(bare)
    }

    "(c) a message with an unknown field of its envelope folds as if the field were absent, and keeps the field as read" {
        val project = passedOver("c-unknown-message-field")
        val texts = project.resolve(FILE).readLines()

        val read = read(project)

        read.problems.shouldBeEmpty()
        val entries = read.lines.map { it.entry }
        val message = entries.filterIsInstance<Message>().single()
        message.toLine() shouldBe texts[5]
        message.json["phase"].toString() shouldBe "\"KP/P5\""
        folded(entries) shouldBe folded(entries.map { if (it === message) without(it, "phase") else it })
    }

    "(d) a message of a kind the rules do not declare, delivered, is read and folded as any message: the reader judges no kind" {
        val project = passedOver("d-unknown-kind")

        val read = read(project)

        read.problems.shouldBeEmpty()
        val state = folded(read.lines.map { it.entry })
        state.delivered.getValue("m-panda-000016").kind shouldBe "stuck"
        state.deadlines.getValue("m-panda-000016").deadline shouldBe "2026-12-02T12:00:00Z"
        state.unread("teamlead-1") shouldBe listOf("m-panda-000016")
    }

    "what the office writes is judged as it was: the writer refuses a message with a field of its own and a record of an unknown event" {
        val project = throwawayProject()
        val message = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"v":1,"at":"2026-12-02T11:00:00Z","id":"m-panda-000001","thread":"m-panda-000001","from":"coder-1","to":"teamlead","kind":"started","subject":"started","created":"2026-12-02T11:00:00Z","by":"seat:coder-1","phase":"KP/P5"}""",
        ) as JsonObject
        val record = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"v":1,"at":"2026-12-02T11:00:00Z","event":"budget","budget":"wake.retro","subject":"KP/P5","move":"spent","units":1,"cause":"m-panda-000001","left":2,"light":false}""",
        ) as JsonObject

        LogWriter.open(project, PANDA).use { log ->
            io.kotest.assertions.throwables.shouldThrow<LogRefusal> { log.append(message) }.message shouldBe "not a line of contracts.md §2: unknown field: phase"
            io.kotest.assertions.throwables.shouldThrow<LogRefusal> { log.append(record) }.message shouldBe "not a line of contracts.md §2: unknown record event"
            log.last shouldBe 0L
        }
    }

    "a line that is not JSON, or has no seq, at or event, still fails as it did — an unknown event does not loosen the common fields" {
        val bad = listOf(
            "not json at all",
            """{"v":1,"at":"2026-12-02T11:00:00Z","event":"budget","budget":"wake.retro"}""",
            """{"v":1,"seq":19,"event":"budget","budget":"wake.retro"}""",
            """{"v":1,"seq":19,"at":"2026-12-02T11:00:00Z","budget":"wake.retro"}""",
            """{"v":1,"seq":19,"at":"yesterday","event":"budget"}""",
            """{"v":2,"seq":19,"at":"2026-12-02T11:00:00Z","event":"budget"}""",
        )
        bad.forEach { line ->
            val project = passedOver("d-unknown-kind")
            project.resolve(FILE).appendText(line + "\n")

            val read = read(project)

            read.lines.size shouldBe 18
            "${read.problems.single()}" shouldContain "panda-2026-12.jsonl:19: not a message or record of contracts.md §2"
        }
    }
})
