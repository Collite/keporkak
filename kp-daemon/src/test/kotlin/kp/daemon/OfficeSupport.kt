package kp.daemon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kp.mailroom.Answer
import kp.mailroom.Clock
import kp.mailroom.Deliveries
import kp.mailroom.Offer
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.mailroom.Sender
import kp.model.Message
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.copyTo
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * An office on a throwaway project without a socket — for the slices below the T1 specs: master's rules (or a copy of
 * them, [root]), the facts of `h1-prime.yaml`'s table, operations that end `ok` at once (or [operations]), no seat, a clock the spec moves.
 */
class TestOffice(
    val root: Path = checkout,
    private val project: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "office-"),
    /** S4.19: what performs the operations — by default each ends `ok` at once. */
    private val operations: Operations = Operations { _, done -> done(OperationResult.Ok()) },
) : AutoCloseable {
    val walk = Walk.read(checkout.resolve("rules/walks/h1-prime.yaml"))
    val facts = TableFacts(walk.facts)
    @Volatile var now: Instant = Instant.parse("2026-11-17T09:00:00Z")
    var office = start()
        private set
    var commands = KpCommands(office, facts)
        private set

    private fun start() = Office.start("panda", project, root, facts, operations, NoSeats, Clock { now })

    fun restart() {
        office.close()
        office = start()
        commands = KpCommands(office, facts)
    }

    fun send(seat: String, input: String): Answer = office.submit(Sender.Seat(seat), json(input)).answered()

    /** Runs a `kp` command as [peer] and collects what it prints. */
    fun kp(vararg args: String, peer: Peer = Peer("bora")): Ran {
        val lines = ArrayList<String>()
        val code = commands.run(Request(args.first(), args.drop(1), tty = false), peer) { lines += it }
        return Ran(code, lines.joinToString("") { "$it\n" })
    }

    fun messages(): List<Message> = office.lines().map { it.entry }.filterIsInstance<Message>()

    /** The id of the [nth] message of [kind] (S3.0 T5). */
    fun id(kind: String, nth: Int = 0): String = idOf(office.lines().map { it.entry }, kind, nth)

    /** The ticket the message [id] opened: the `seq` of the line that opens it (S3.0 T5). */
    fun ticket(id: String): Long = ticketOf(office.lines().map { it.entry }, id)

    override fun close() {
        office.close()
        Judgements.check(project)
    }

    companion object {
        /** A copy of the checkout's rule files — rules, robots, pool, personas — that a spec may edit. */
        fun copyOfTheRules(): Path {
            val copy = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "rules-")
            for (folder in listOf("rules", "robots", "pool")) {
                checkout.resolve(folder).listDirectoryEntries("*.yaml").forEach { it.copyTo(copy.resolve(folder).createDirectories().resolve(it.name)) }
            }
            checkout.resolve("agents").listDirectoryEntries().filter { it.isDirectory() && it.resolve("AGENT.md").isRegularFile() }
                .forEach { it.resolve("AGENT.md").copyTo(copy.resolve("agents/${it.name}").createDirectories().resolve("AGENT.md")) }
            return copy
        }
    }
}

object NoSeats : Deliveries {
    override fun idle(seat: String) = false
    override fun wake(seat: String, message: Message) = false
}

fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

/**
 * S5.16 T4: how an inbox line begins — its message's date and time in the office's zone, `12-28 07:41 · ` — which the specs of
 * what an item says pass over with [undated]; `TheViewsSpec` holds the time itself, in a zone of its own.
 */
val DATED = Regex("(?m)^[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2} · ")

/** [text] — `kp inbox`'s, a line or many — with no line's time ([DATED]). */
fun undated(text: String): String = DATED.replace(text, "")

fun undated(lines: List<String>): List<String> = lines.map(::undated)

/**
 * A project whose daemon was killed after line [cut] (S1.10): an office on a throwaway project carries [what], and every
 * line after [cut] is taken off its files again — what a kill there leaves on disk. A [TestOffice] started on it voids
 * the judgement it ends in and carries that judgement's first line again.
 */
fun killedAfter(cut: Long, what: (TestOffice) -> Unit): Path {
    val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "killed-")
    TestOffice(project = project).use(what)
    return project.also { keepLines(it) { seq -> seq <= cut } }
}

/** A copy of [project] whose log has no line of [seqs]. */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
fun copyWithout(project: Path, seqs: Set<Long>): Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "without-").also { copy ->
    project.resolve("mail").copyToRecursively(copy.resolve("mail"), followLinks = false, overwrite = false)
    keepLines(copy) { it !in seqs }
}

/** Keeps, in [project]'s log files, only the lines whose `seq` [keep] holds: what a kill leaves when it keeps those before a cut. */
fun keepLines(project: Path, keep: (Long) -> Boolean) = project.resolve("mail").toFile().walk().filter { it.isFile && it.name.endsWith(".jsonl") }.forEach { file ->
    file.writeText(file.readLines().filter { keep(Json.parseToJsonElement(it).jsonObject.getValue("seq").toString().toLong()) }.joinToString("") { "$it\n" })
}

/** The TeamLead's proposal of `h1-prime.yaml`, for [stage]. */
fun proposal(stage: String = "KP/P2/S2.1") =
    """{"kind": "assignment-proposal", "stage": "$stage", "subject": "coder-1 for $stage", "args": {"role": "coder", "level": "senior", "seat": "coder-1"}}"""

/** The answer to a submission that is a message; a spec that submits one fails here when it is not. */
fun Offer.answered(): Answer = (this as? Offer.Answered)?.answer ?: error("the input is no message: $this")
