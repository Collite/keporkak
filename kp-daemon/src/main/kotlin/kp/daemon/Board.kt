package kp.daemon

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.board.Budgets
import kp.board.Effort
import kp.board.Known
import kp.board.Mail
import kp.board.Outcome
import kp.board.Page
import kp.board.Pages
import kp.board.Reading
import kp.board.Seat
import kp.board.Stage
import kp.daemon.seats.PoolFacts
import kp.daemon.seats.SeatLog
import kp.engine.Datum
import kp.engine.FactRef
import kp.engine.State
import kp.facts.Observation
import kp.log.LogLine
import kp.log.counted
import kp.model.Delivered
import kp.model.Envelope
import kp.model.Expired
import kp.model.Fact
import kp.model.Held
import kp.model.Message
import kp.model.Refused
import kp.model.parseLine
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.TreeMap
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * The board's runs (KP/P4/S4.4 T1, T6; contracts.md §13 "For S4.4", Amendment 117): after a record, on a thread of its own —
 * never the one that delivers — one run at a time and at most one owed: the office's [Changes] are waited on, and a run
 * reads them all at once. A run takes one fold, the office's, and what `kp status --full` makes of it ([Views.reading]),
 * hands the reading to `kp-board` and writes the files it gives back beside the old, each swapped in by a rename. A run that
 * fails keeps the old pages, says one line in the journal and is tried at the next record. **It writes no record**: a
 * record of a run would ask for the next. A page that would be written as it stands is not written again, and a page of a
 * stage that has ended, once written, is not made again.
 *
 * [folder] is where the pages are; [transcripts] the seats' transcripts' folder; [world] what a view asks (the lines of a
 * stage list among it); [bound] and [reports] what the seats the daemon drives know of themselves. [running] is told on
 * the board's thread as a run begins: a spec holds a run there.
 */
internal class Board(
    private val office: Office,
    val folder: Path,
    private val world: kp.mailroom.FactSource,
    private val transcripts: Path? = null,
    private val say: (String) -> Unit = Journal::say,
    private val bound: (String) -> Pair<String, String>? = { null },
    private val reports: () -> List<kp.facts.VendorReport> = { emptyList() },
    private val running: () -> Unit = {},
) : AutoCloseable {
    private val tail = LogTail(office.project, office.name)
    /** path → the hash of the body last written there: a page the same as it is on disk is not written again. */
    private val written = HashMap<String, String>()
    private val thread = Thread.ofPlatform().name(THREAD).daemon(true).unstarted(::loop)
    @Volatile private var closed = false

    /** The runs so far, and the files the last run wrote: what a spec and the journal count. */
    @Volatile var runs = 0L
        private set
    @Volatile var wroteLast: List<String> = emptyList()
        private set
    /** Whether the board's thread waits with no run owed: what a spec waits on, never on a clock (D-303). */
    @Volatile var idle = false
        private set
    /** The log's `seq` the pages show, once a run has written them. */
    @Volatile var shows: Long? = null
        private set

    /** Starts the board's thread: a first run now, then one after each change, coalesced. */
    fun start(): Board = apply { thread.start() }

    override fun close() {
        closed = true
        thread.interrupt()
        office.changes.signal()
        thread.join(JOIN_MILLIS)
    }

    private fun loop() {
        var seen = office.changes.version()
        var tried: Long? = null
        while (!closed && !office.closed) {
            val seq = office.state.seq
            // Only a record moves the board: a change that wrote no line — a read, a signal — runs nothing (T6).
            if (seq != tried) {
                tried = seq
                runCatching { run() }.onFailure { error ->
                    if (error is InterruptedException || closed) return
                    say("board: a run failed, the pages of seq ${shows ?: "none"} stay; tried again at the next record — ${error.javaClass.simpleName}: ${error.message ?: "no message"}")
                }
            }
            seen = try {
                idle = office.changes.version() == seen
                office.changes.await(seen, WAIT_MILLIS).also { idle = false; if (closed) return }
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /** One run: read, make, write. */
    internal fun run() {
        running()
        val began = System.nanoTime()
        val reading = reading()
        val pages = Pages.of(reading)
        val wrote = ArrayList<String>()
        Files.createDirectories(folder)
        for (page in pages) {
            val target = folder.resolve(page.path)
            // A stage that has ended: its pages are written once and not made again (T4).
            if (page.final && page.path in written) continue
            if (page.final && target.isRegularFile()) {
                written[page.path] = FINAL
                continue
            }
            val body = page.body()
            val hash = hash(body)
            if (written[page.path] == hash && target.isRegularFile()) continue
            write(target, page, body, reading)
            written[page.path] = if (page.final) FINAL else hash
            wrote += page.path
        }
        runs++
        wroteLast = wrote
        shows = reading.seq
        lastTook = (System.nanoTime() - began) / 1_000_000
    }

    /** How long the last run took, in milliseconds: what the spec of a long log prints. */
    @Volatile var lastTook = 0L
        private set

    /** [page] written beside [target] and swapped in by a rename: a reader never gets half a page (T6). */
    private fun write(target: Path, page: Page, body: String, reading: Reading) {
        Files.createDirectories(target.parent)
        val beside = target.resolveSibling(".${target.name}.next")
        Files.writeString(beside, if (page.path.endsWith(".html")) page.document(body, reading) else body)
        Files.move(beside, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** The reading of this run: one fold — the office's now — and what `kp status --full` and `kp inbox` make of it (T1). */
    internal fun reading(): Reading {
        val state = office.state
        val lines = tail.read(state.seq)
        val counted = lines.counted().map { it.entry }
        val views = Views(office, world, transcripts) { lines }
        val status = checkNotNull(views.reading(null, Views.Reach.Full, state))
        val seatLog = SeatLog(counted)
        val facts = PoolFacts(office.name) { }.also { pool ->
            pool.reading(PoolFacts.Reading({ office.rules }, { state }, { counted }, { office.clock.now() }, bound = bound, reports = reports))
        }
        val ended = status.stages.filter { it.ended }.map { it.name }.toSet()
        val factRecords = counted.filterIsInstance<Fact>()
        val observed = observedPullRequests(counted)
        return Reading(
            office = office.name,
            seq = state.seq,
            written = office.clock.now().toString(),
            status = status,
            inbox = views.inbox(all = false, state),
            register = text(office.project.resolve(REGISTER)),
            efforts = efforts(status, seatLog, observed),
            seats = status.seats.map { seat(it, seatLog, facts, factRecords) },
            budgets = budgets(state, seatLog, facts, factRecords),
            messages = mails(counted),
            ended = ended,
        )
    }

    // ---- the Board page's sources: the project's STATUS, register and plans, as the daemon reads them already (kp-facts)

    private fun efforts(status: kp.board.Status, seats: SeatLog, observed: Map<String, Pair<String, Map<String, String>>>): List<Effort> {
        val folders = office.rules.ruleSet.pool.offices[office.name]?.project?.efforts.orEmpty()
        return folders.toSortedMap().map { (effort, relative) ->
            val folder = office.project.resolve(relative).normalize()
            val statusText = text(folder.resolve(STATUS))
            val head = (statusText as? Known.Is)?.text?.let(::frontMatter)
            fun field(name: String): Known = when (statusText) {
                is Known.Unknown -> statusText
                is Known.Is -> head?.get(name)?.let { Known.Is(it) } ?: Known.Unknown("${relative.trimEnd('/')}/$STATUS has no '$name' in its head")
            }
            val stages = status.stages.filter { it.name.startsWith("$effort/") }
                .sortedWith(compareBy<kp.board.Position> { it.ended }.thenByDescending { it.since })
                .map { position ->
                    Stage(position, seats.known.filterValues { it.stage == position.name }.keys.sorted(), pullRequest(position.name, folder, observed))
                }
            Effort(effort, field("state"), field("phase"), field("next"), newest(statusText, relative), chart(folder.resolve(PLAN), relative), stages)
        }
    }

    /** The newest dated entry of STATUS: its first line that begins `- **<yyyy-mm-dd>`, and the lines under it. */
    private fun newest(status: Known, relative: String): Known {
        if (status !is Known.Is) return status
        val lines = status.text.lines()
        val first = lines.indexOfFirst { ENTRY.containsMatchIn(it) }.takeIf { it >= 0 } ?: return Known.Unknown("$relative/$STATUS: no dated entry")
        val under = lines.drop(first + 1).takeWhile { it.startsWith("  ") }
        return Known.Is((listOf(lines[first]) + under).joinToString("\n"))
    }

    /** The plan's dependency chart as its text: the first fenced `mermaid` block under the heading that begins `## 3` (as `plan.chart_fresh` reads it). */
    private fun chart(plan: Path, relative: String): Known {
        val text = text(plan) as? Known.Is ?: return text(plan)
        val lines = text.text.lines()
        val heading = lines.indexOfFirst { it.startsWith("## 3") }.takeIf { it >= 0 } ?: return Known.Unknown("$relative/$PLAN has no heading that begins '## 3'")
        val open = (heading + 1 until lines.size).firstOrNull { lines[it].trim() == "```mermaid" } ?: return Known.Unknown("$relative/$PLAN has no fenced mermaid block under '## 3'")
        val close = (open + 1 until lines.size).firstOrNull { lines[it].trim() == "```" } ?: return Known.Unknown("$relative/$PLAN: its mermaid block is not closed")
        return Known.Is(lines.subList(open + 1, close).joinToString("\n"))
    }

    /**
     * A stage's pull request: the branch its list's title names — `(PR: <branch>)` ([listTitle]) — and the `pr.*` values the mailroom last
     * observed in a judgement about the stage, as its record keeps them. The board asks GitHub nothing.
     */
    private fun pullRequest(stage: String, folder: Path, observed: Map<String, Pair<String, Map<String, String>>>): Known {
        val (phase, number) = STAGE_ID.matchEntire(stage)?.destructured ?: return Known.Unknown("$stage is no stage's id")
        val list = runCatching { folder.listDirectoryEntries("tasks-p$phase-s$number-*.md").singleOrNull() }.getOrNull()
        // The list's title, front matter or none before it (S4.34): the first line of its head that begins `# `.
        val branch = list?.let { runCatching { listTitle(it.readText().lines())?.value }.getOrNull() }?.let { BRANCH.find(it)?.groupValues?.get(1) }
        val seen = observed[stage]
        if (branch == null && seen == null) return Known.Unknown("no list of it names a branch, and no judgement about it observed a pr.* fact")
        return Known.Is(listOfNotNull(branch?.let { "branch $it" },
            seen?.let { (at, values) -> "observed at $at: " + values.entries.joinToString(", ") { "${it.key} ${it.value}" } }).joinToString(" · "))
    }

    /** stage → when, and the `pr.*` values the last judgement about it observed — a delivery's or a refusal's record. */
    private fun observedPullRequests(lines: List<Envelope>): Map<String, Pair<String, Map<String, String>>> {
        val stages = HashMap<String, String>()
        val seen = HashMap<String, Pair<String, Map<String, String>>>()
        for (line in lines) {
            val (id, observed) = when (line) {
                is Message -> { line.stage?.let { stages[line.id.value] = it.value }; continue }
                is Delivered -> line.id to line.observed
                is Refused -> line.id to line.observed
                else -> continue
            }
            val stage = stages[id] ?: continue
            val pr = observed.orEmpty().filterKeys { it.startsWith("pr.") && '(' !in it }.mapValues { (_, value) -> (value as? JsonPrimitive)?.contentOrNull ?: value.toString() }
            if (pr.isNotEmpty()) seen[stage] = line.at.value to pr
        }
        return seen
    }

    // ---- Seats and Budgets (T3)

    private fun seat(position: kp.board.Position, seats: SeatLog, facts: PoolFacts, records: List<Fact>): Seat {
        val name = position.name
        fun asked(fact: String): Known = known(facts.observation(FactRef(fact, mapOf("seat" to Datum.Text(name))), null)?.second)
        val transcript = transcripts?.resolve("$name.log")
        // How long since its agent last wrote, from the time of its transcript's last line — the time only: the board names a
        // transcript by its path and shows nothing of its text (T3).
        val wrote = transcript?.let { Transcripts.last(it) }?.let { (at, _) ->
            val silent = java.time.Duration.between(at, office.clock.now()).coerceAtLeast(java.time.Duration.ZERO)
            Known.Is("${kp.daemon.seats.StageQuiet.written(silent)} ago, at $at")
        } ?: Known.Unknown(if (transcript == null) "this daemon reads no transcripts" else "its transcript holds no line with a time")
        val last = records.filter { it.fact.startsWith("seat.") && it.param("seat") == name }
            .groupBy { record -> record.fact + (record.params?.filterKeys { it != "seat" }.orEmpty().entries.joinToString("") { (key, value) -> " $key ${(value as? JsonPrimitive)?.contentOrNull ?: value}" }) }
            .mapValues { (_, each) -> each.last() }
        return Seat(
            position = position,
            stage = seats.known[name]?.stage,
            role = asked("seat.role"),
            model = asked("seat.model"),
            effort = asked("seat.effort"),
            facts = last.toSortedMap().map { (fact, record) -> fact to "${record.value} at ${record.at.value}" },
            wrote = wrote,
            transcript = transcript?.toString() ?: "none: this daemon reads no transcripts",
        )
    }

    private fun budgets(state: State, seats: SeatLog, facts: PoolFacts, records: List<Fact>): Budgets {
        val pool = office.rules.ruleSet.pool
        val budgets = pool.budgets
        val slots = budgets.slots
        val lines = listOf(
            "slots: ${slots.total} in all",
            "per subscription: ${slots.perSubscription.entries.joinToString(", ") { "${it.key} ${it.value}" }.ifEmpty { "none" }}",
            "per office: ${slots.perOffice.entries.joinToString(", ") { "${it.key} ${it.value}" }.ifEmpty { "none" }}",
            "stages in flight per effort: ${slots.stagesInFlightPerEffort}",
            "warn at: ${budgets.warn.joinToString(", ") { it.toPlainString() }}",
            "on cap: ${budgets.onCap}",
        )
        val inUse = PoolFacts.inUse(state).toSortedMap().map { (seat, machine) ->
            val known = seats.known[seat]
            "$seat · ${machine.state} since ${machine.since} · role ${known?.role ?: "unknown"} · stage ${known?.stage ?: "none"}" +
                (bound(seat)?.let { (model, effort) -> " · $model at $effort" } ?: "")
        }
        val consumption = pool.roster.vendors.keys.sorted().map { vendor ->
            val fact = FactRef("budget.consumption", mapOf("subscription" to Datum.Text(vendor), "window" to Datum.Text(kp.facts.BudgetFacts.FULLEST)))
            "budget.consumption{subscription=$vendor, window=${kp.facts.BudgetFacts.FULLEST}}" to known(facts.observation(fact, null)?.second)
        }
        val usage = records.filter { it.fact == kp.driver.SeatFacts.USAGE }
            .groupBy { "seat.usage of ${it.param("seat") ?: it.subject}, window ${it.param("window") ?: "none"}" }
            .mapValues { (_, each) -> each.last() }
            .toSortedMap().map { (fact, record) -> fact to "${record.value} at ${record.at.value}" + (record.evidence?.let { " — $it" } ?: "") }
        return Budgets(lines, inUse, consumption, usage)
    }

    private fun Fact.param(name: String): String? = (params?.get(name) as? JsonPrimitive)?.contentOrNull

    private fun known(observation: Observation?): Known = when (observation) {
        is Observation.Value -> Known.Is(observation.value.toString())
        is Observation.Unknown -> Known.Unknown(observation.missing)
        null -> Known.Unknown("no fact answers it")
    }

    // ---- Messages (T4)

    /** The log's messages, each with what became of it: its delivery, its refusal and the rule that said no, or its hold. */
    private fun mails(lines: List<Envelope>): List<Mail> {
        val outcomes = HashMap<String, Outcome>()
        for (line in lines) when (line) {
            is Delivered -> outcomes[line.id] = Outcome.Delivered(line.deliveryClass)
            is Refused -> outcomes[line.id] = Outcome.Refused(line.rule, line.requirement)
            is Held -> outcomes[line.id] = Outcome.Held(line.by, line.until)
            is Expired -> Unit
            else -> Unit
        }
        return lines.filterIsInstance<Message>().map { message ->
            Mail(
                seq = message.seq.toLong(), id = message.id.value, thread = message.thread.value, re = message.re?.value, kind = message.kind,
                stage = message.stage?.value, from = message.from.value, to = message.to.value, cc = message.cc.orEmpty().map { it.value },
                at = message.at.value, subject = message.subject, body = message.body, pointers = message.pointers.orEmpty().map { it.value },
                args = message.args?.toString(), outcome = outcomes[message.id.value] ?: Outcome.Pending,
            )
        }
    }

    private fun text(file: Path): Known = try {
        if (!file.isRegularFile()) Known.Unknown("${office.project.relativize(file)} does not exist") else Known.Is(file.readText())
    } catch (error: java.io.IOException) {
        Known.Unknown("${office.project.relativize(file)} cannot be read: ${error.javaClass.simpleName}")
    }

    private fun frontMatter(text: String): Map<String, String>? {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != "---") return null
        val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: return null
        return lines.subList(1, end).mapNotNull { line ->
            val key = line.substringBefore(':', "").trim().takeIf { it.isNotEmpty() && !line.startsWith(" ") } ?: return@mapNotNull null
            key to line.substringAfter(':').trim().removeSurrounding("\"")
        }.toMap()
    }

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val THREAD = "kp-board"
        private const val JOIN_MILLIS = 10_000L
        /** How long the board's thread waits for a change before it looks again whether it is closed. */
        private const val WAIT_MILLIS = 60_000L
        private const val FINAL = "final"
        private const val STATUS = "STATUS.md"
        private const val PLAN = "plan.md"
        private const val REGISTER = "REGISTER.md"
        private val ENTRY = Regex("^- \\*\\*[0-9]{4}-[0-9]{2}-[0-9]{2}")
        private val STAGE_ID = Regex("^[A-Z][A-Z0-9-]*/P([0-9]+)/S([0-9]+\\.[0-9]+)$")
        /** How a list's head names its branch: `(PR: <branch>)`. */
        private val BRANCH = Regex("\\(PR: ([^)\\s]+)\\)")
    }
}

/**
 * What the board has read of the log (T4, T6): each file of the office's log — every stage's, and this office's of each
 * month, as `kp-log` lays them out — read from where the last run stopped, only its whole lines. A stage that has ended
 * adds nothing a later run reads; the month's file is read from its last whole line on. A line that does not parse is
 * passed over, as no fold would take it.
 */
internal class LogTail(private val project: Path, private val office: String) {
    private class Read(var offset: Long = 0, var number: Int = 0)

    private val files = HashMap<Path, Read>()
    private val lines = TreeMap<Long, LogLine>()

    /** Every line read so far, in `seq` order, up to [upTo] — the fold's: a line written after it is the next run's. */
    fun read(upTo: Long = Long.MAX_VALUE): List<LogLine> {
        for (file in files()) {
            val at = files.getOrPut(file) { Read() }
            val size = runCatching { Files.size(file) }.getOrNull() ?: continue
            if (size < at.offset) {
                lines.values.removeIf { it.file == file }
                at.offset = 0
                at.number = 0
            }
            if (size == at.offset) continue
            val bytes = ByteBuffer.allocate((size - at.offset).toInt())
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                channel.position(at.offset)
                while (bytes.hasRemaining() && channel.read(bytes) >= 0) Unit
            }
            val array = bytes.array()
            var start = 0
            for (index in 0 until bytes.position()) {
                if (array[index] != NEWLINE) continue
                at.number++
                runCatching { parseLine(String(array, start, index - start, Charsets.UTF_8)) }.getOrNull()?.let { entry ->
                    lines[entry.seq.toLong()] = LogLine(file, at.number, entry)
                }
                start = index + 1
            }
            at.offset += start
        }
        return lines.headMap(upTo, true).values.toList()
    }

    private fun files(): List<Path> {
        val mail = project.resolve("mail")
        if (!mail.isDirectory()) return emptyList()
        val stages = mail.listDirectoryEntries().filter { it.isDirectory() && EFFORT.matches(it.name) }.sortedBy { it.name }
            .flatMap { effort -> effort.listDirectoryEntries().filter { STAGE_FILE.matches(it.name) && it.isRegularFile() }.sortedBy { it.name } }
        val ownFile = Regex("^${Regex.escape(office)}-[0-9]{4}-[0-9]{2}\\.jsonl$")
        val offices = mail.resolve("_office").takeIf { it.isDirectory() }?.listDirectoryEntries()?.filter { ownFile.matches(it.name) }?.sortedBy { it.name }.orEmpty()
        return stages + offices
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
        val EFFORT = Regex("^[A-Z][A-Z0-9-]*$")
        val STAGE_FILE = Regex("^p[0-9]+-s[0-9]+\\.[0-9]+\\.jsonl$")
    }
}

/**
 * Whether an office's board is served, as `kp status` says it (T7): told by the service when its listener opens or cannot,
 * read by [Views] — an office with none, a rehearsal's, says nothing.
 */
internal object Boards {
    private val said = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Office, String>())

    fun said(office: Office): String? = said[office]

    fun say(office: Office, line: String) {
        said[office] = line
    }
}
