package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kp.board.Html
import kp.board.Pages
import kp.engine.Datum
import kp.engine.FactRef
import kp.log.LogWriter
import kp.mailroom.Operations
import kp.mailroom.Sender
import kp.model.OfficeId
import kp.model.StageId
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.4 T1, T3–T6 — the board (contracts.md §13 "For S4.4", Amendment 117). The seam: the daemon's [Board] on an office
 * on a throwaway log — the office's own fold and `kp status` through `KpCommands` beside it — its pages read as files. A
 * run is made on the spec's thread ([Board.run]) where the spec reads what one run does, and on the board's own thread
 * ([Board.start]) where it reads how runs follow records. No case waits on the machine's speed: each waits on the thing
 * itself — a latch the board's thread reaches, the `seq` its pages show (D-303).
 */
class TheBoardSpec : StringSpec({
    "T1: the board's stages, seats, tickets and operations in flight are what kp status --full says, name by name" {
        positioned().use { office ->
            val board = office.board()
            board.run()
            val page = board.page("index.html")
            val status = office.kp("status", "--full").text.lines()

            rows(page, "stages") shouldContainExactly status.filter { it.startsWith("stage ") }.map { it.removePrefix("stage ").substringBefore(" · ") }
            rows(page, "seats") shouldContainExactly status.filter { it.startsWith("seat ") }.map { it.removePrefix("seat ").substringBefore(" · ") }
            entries(page, "tickets") shouldBe status.single { it.startsWith("open tickets: ") }.removePrefix("open tickets: ").let { if (it == "none") emptyList() else it.split(", ") }
            entries(page, "in-flight") shouldBe status.single { it.startsWith(IN_FLIGHT) }.removePrefix(IN_FLIGHT).let { if (it == "none") emptyList() else it.split("; ") }
            // S5.6 T8: the board's "held" is the band of holds, chain by chain; "waiting" is no line of kp status any more.
            entries(page, "held") shouldBe status.dropWhile { it != "holds:" }.drop(1).takeWhile { it.startsWith("   ") }.map { it.trim() }
            entries(page, "waiting") shouldBe emptyList()
            rows(page, "stages").shouldNotBeEmpty()
            entries(page, "in-flight").shouldNotBeEmpty()
            entries(page, "tickets").shouldNotBeEmpty()
            // What waits for Bora is at the top, as `kp inbox` prints it — each ticket with the command that answers it.
            val inbox = office.kp("inbox").text.lines().filter { it.isNotBlank() }
            page.substringAfter("<h2>What waits for Bora</h2>").substringBefore("<h2>") shouldContain Html.text(inbox.first())
            inbox.any { it.trim().startsWith("sudo kp approve ") } shouldBe true
            page shouldContain Html.text(inbox.first { it.trim().startsWith("sudo kp approve ") }.trim())
        }
    }

    "T3: Seats names a seat's transcript by its path, never its text, and says how long since its agent wrote; an unknown fact says unknown and why" {
        positioned().use { office ->
            val transcripts = office.folder.resolve("transcripts").createDirectories()
            transcripts.resolve("coder-1.log").writeText("2026-11-17T08:58:00Z coder-1 agent: THE TRANSCRIPT'S OWN TEXT\n")
            val board = office.board(transcripts = transcripts)
            board.run()
            val seats = board.page("seats.html")
            seats shouldContain Html.text(transcripts.resolve("coder-1.log").toString())
            seats shouldNotContain "TRANSCRIPT"
            seats shouldContain "2m ago, at 2026-11-17T08:58:00Z"
            seats shouldContain "unknown — its transcript holds no line with a time"
            val budgets = board.page("budgets.html")
            budgets shouldContain "unknown — the vendor has reported no window of claude"
            budgets shouldContain "unknown — the log holds no seat.usage"
        }
    }

    "T4: the log as threads; a refusal marked with its rule; one page per stage, seat and kind; a message's page its body whole" {
        positioned().use { office ->
            office.send("coder-1", """{"kind": "started", "stage": "KP/P2/S2.1", "subject": "begun", "body": "line one\nline two\nline three"}""")
            office.office.submit(Sender.Seat("nobody-9"), json("""{"kind": "started", "stage": "KP/P2/S2.1", "subject": "who?"}"""))
            val board = office.board()
            board.run()
            val messages = board.page("messages.html")
            val refused = office.messages().single { it.subject == "who?" }
            val record = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Refused>().single { it.id == refused.id.value }
            messages shouldContain "REFUSED by ${Html.text(record.rule)}"
            val started = office.messages().single { it.subject == "begun" }
            board.page(Pages.messagePage(started.id.value)) shouldContain "<pre>line one\nline two\nline three</pre>"
            board.page(Pages.stagePage("KP/P2/S2.1")) shouldContain "begun"
            board.page(Pages.seatPage("nobody-9")) shouldContain "who?"
            board.page(Pages.kindPage("started")) shouldContain "begun"
            // Threads newest first: the refused one, sent last, before the first.
            messages.indexOf("who?") shouldNotBe -1
            (messages.indexOf("who?") < messages.indexOf("begun")) shouldBe true
        }
    }

    "T4: a stage that has exited keeps its pages, and a later run writes none of them" {
        positioned().use { office ->
            val board = office.board()
            board.run()
            val exited = listOf(Pages.stagePage("KP/P2/S2.2"), Pages.messagePage("m-panda-900001"))
            board.wroteLast.filter { it in exited } shouldContainExactly exited
            office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(12))
            board.run()
            board.wroteLast.shouldNotBeEmpty()
            board.wroteLast.filter { it in exited }.shouldBeEmpty()
            board.page(exited[1]) shouldContain "for the exited stage"
        }
    }

    "T5: nothing a seat wrote is markup — a body, a subject, a seat's name in a refusal and a line of STATUS — and no page holds a script, a form or an address outside the board" {
        positioned().use { office ->
            office.project.resolve("STATUS.md").writeText("---\nstate: \"$WORST\"\nphase: p\nnext: n\n---\n\n- **2026-11-17 — $WORST\n  under it $WORST\n")
            office.send("coder-1", buildJsonObject { put("kind", "started"); put("stage", "KP/P2/S2.1"); put("subject", WORST_SUBJECT); put("body", WORST) }.toString())
            // A seat's name in a refusal: the proposal names it, and is refused — its stage is not planned.
            office.send("teamlead", buildJsonObject {
                put("kind", "assignment-proposal"); put("stage", "KP/P2/S2.1"); put("subject", "a seat named badly")
                put("args", buildJsonObject { put("role", "coder"); put("level", "senior"); put("seat", WORST_SEAT) })
            }.toString())
            val board = office.board()
            board.run()
            val files = Files.walk(board.folder).use { walk -> walk.filter { Files.isRegularFile(it) && it.toString().endsWith(".html") }.toList() }
            files.shouldNotBeEmpty()
            files.forEach { file ->
                val page = file.readText()
                withClue(file.toString()) {
                    val tags = Regex("<\\s*/?\\s*([^\\s>/]+)([^>]*)>").findAll(page).toList()
                    tags.map { it.groupValues[1].lowercase() }.toSet().filterNot { it in TAGS }.shouldBeEmpty()
                    tags.flatMap { tag -> Regex("([a-zA-Z-]+)=\"").findAll(tag.groupValues[2]).map { it.groupValues[1].lowercase() } }.toSet().filterNot { it in ATTRIBUTES }.shouldBeEmpty()
                    Regex("href=\"([^\"]*)\"").findAll(page).map { it.groupValues[1] }.filter { ':' in it || it.startsWith("/") }.toList().shouldBeEmpty()
                    page shouldContain "<meta http-equiv=\"Content-Security-Policy\" content=\"${Html.text(Html.POLICY)}\">"
                }
            }
            val started = office.messages().single { it.subject == WORST_SUBJECT }
            board.page("messages.html") shouldContain Html.text(WORST_SUBJECT)
            board.page(Pages.messagePage(started.id.value)) shouldContain "<pre>${Html.text(WORST)}</pre>"
            val named = office.messages().single { it.subject == "a seat named badly" }
            val page = board.page(Pages.messagePage(named.id.value))
            page shouldContain "REFUSED by "
            page shouldContain Html.text(named.args.toString())
            named.args.toString() shouldContain "<script>"
            board.page("index.html") shouldContain Html.text("- **2026-11-17 — $WORST")
            board.page("index.html") shouldContain "<td>${Html.text(WORST)}</td>"
        }
    }

    "T6: a hundred records while a run is under way are one run more, not a hundred; each on the board's own thread" {
        positioned().use { office ->
            val gate = Gate()
            val board = office.board(running = gate::enter).start()
            office.until("the first run") { board.shows == office.office.state.seq }
            gate.arm()
            office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(1))
            gate.entered.await(60, TimeUnit.SECONDS) shouldBe true
            val runs = board.runs
            repeat(99) { office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(it + 2)) }
            gate.release()
            office.until("the board waits, its pages showing the last record") { board.idle && board.shows == office.office.state.seq }
            (board.runs - runs) shouldBe 2
            gate.threads.toSet() shouldBe setOf(Board.THREAD)
            board.close()
        }
    }

    "T6: a board that hangs keeps no delivery waiting" {
        positioned().use { office ->
            val gate = Gate(sticky = true)
            val board = office.board(running = gate::enter).start()
            office.until("the first run") { board.shows == office.office.state.seq }
            gate.arm()
            // Released whatever the case finds: a run held on a delivering thread would otherwise hold the office's close.
            try {
                office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(1))
                gate.entered.await(60, TimeUnit.SECONDS) shouldBe true
                // Every run of the board now hangs; a message is judged all the same — sent on a thread of the spec's, its
                // answer waited for with a bound of its own, so that a delivery the board held would fail here, not hang.
                val before = office.office.state.seq
                val sent = java.util.concurrent.CompletableFuture.supplyAsync {
                    office.send("coder-1", """{"kind": "started", "stage": "KP/P2/S2.1", "subject": "while the board hangs"}""")
                }
                runCatching { sent.get(60, TimeUnit.SECONDS) }.isSuccess shouldBe true
                (office.office.state.seq > before) shouldBe true
                // Judged — delivered or refused — while the board's run still hangs.
                office.office.state.pending.containsKey(office.messages().single { m -> m.subject == "while the board hangs" }.id.value) shouldBe false
                gate.inRun shouldBe true
            } finally {
                gate.release()
                board.close()
            }
        }
    }

    "T6: written beside and swapped in by a rename — a reader holding the old page reads it whole; each page says when and which seq" {
        positioned().use { office ->
            val board = office.board()
            board.run()
            val old = Files.newInputStream(board.folder.resolve("index.html"))
            val seq = office.office.state.seq
            office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(3))
            board.run()
            val held = old.use { String(it.readAllBytes()) }
            held shouldContain "<meta name=\"kp-seq\" content=\"$seq\">"
            held shouldContain "</html>"
            val now = board.page("index.html")
            now shouldContain "<meta name=\"kp-seq\" content=\"${office.office.state.seq}\">"
            now shouldContain "written 2026-11-17T09:00:00Z · shows the log at seq <span class=\"seq\">${office.office.state.seq}</span>"
            Files.list(board.folder).use { files -> files.toList().filter { it.fileName.toString().endsWith(".next") }.shouldBeEmpty() }
        }
    }

    "T6: a run that fails keeps the old pages, says one line, and is tried at the next record; no run writes a record" {
        positioned().use { office ->
            val gate = Gate(fail = true)
            val board = office.board(running = gate::enter).start()
            office.until("the first run") { board.shows == office.office.state.seq }
            val shown = board.shows
            val linesBefore = office.office.lines().size
            gate.arm()
            office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(4))
            gate.entered.await(60, TimeUnit.SECONDS) shouldBe true
            office.until("the failed run is said") { office.journal.any { it.startsWith("board: a run failed") } }
            board.page("index.html") shouldContain "<meta name=\"kp-seq\" content=\"$shown\">"
            office.journal.count { it.startsWith("board: a run failed") } shouldBe 1
            office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(5))
            val last = office.office.state.seq
            office.until("the next record's run, and the board waits") { board.idle && board.shows == last }
            board.page("index.html") shouldContain "<meta name=\"kp-seq\" content=\"$last\">"
            // The board's runs wrote nothing on the log: the last line is the spec's record's.
            office.office.state.seq shouldBe last
            (office.office.lines().size > linesBefore) shouldBe true
            office.office.lines().none { (it.entry as? kp.model.Op)?.op == "board.regenerate" } shouldBe true
            board.close()
        }
    }

    "T6's DONE line: on a log of 20 000 records a run's time is printed; an exited stage costs a later run no file" {
        long(20_000).use { office ->
            val board = office.board()
            board.run()
            println("the board's first run on ${office.office.state.seq} lines: ${board.lastTook} ms, ${board.wroteLast.size} files written")
            office.office.recorded(FactRef("seat.context_used", mapOf("seat" to Datum.Text("coder-1"))), Datum.of(7))
            board.run()
            println("a later run, one record more: ${board.lastTook} ms, ${board.wroteLast.size} files written: ${board.wroteLast}")
            (office.office.state.seq >= 20_000) shouldBe true
            board.wroteLast.filter { it == Pages.stagePage("KP/P2/S2.2") || (it.startsWith("messages/message-") && "m-panda-9" in it) }.shouldBeEmpty()
        }
    }
})

/** A spec's office: a [TestOffice] on [project], a folder for the board, and the journal the board says its lines to. */
private class BoardOffice(val project: Path, operations: Operations) : AutoCloseable {
    private val office0 = TestOffice(project = project, operations = operations)
    val office: Office get() = office0.office
    val folder: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "board-")
    val journal = CopyOnWriteArrayList<String>()
    private val boards = ArrayList<Board>()

    fun board(transcripts: Path? = null, running: () -> Unit = {}): Board =
        Board(office, folder.resolve("board"), office0.facts, transcripts, say = { journal += it }, running = running).also { boards += it }

    fun kp(vararg args: String, peer: Peer = Peer("bora")) = office0.kp(*args, peer = peer)
    fun send(seat: String, input: String) = office0.send(seat, input)
    fun messages() = office0.messages()

    fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 120_000_000_000
        while (!done()) {
            check(System.nanoTime() < end) { "$what did not happen in 120 s; the journal: $journal" }
            Thread.onSpinWait()
            Thread.sleep(LOOK_MILLIS)
        }
    }

    override fun close() {
        boards.forEach { it.close() }
        office0.close()
    }
}

private const val LOOK_MILLIS = 20L

/** A run held where it begins: armed, the next run waits there until released — or, with [fail], throws once. */
private class Gate(private val fail: Boolean = false, private val sticky: Boolean = false) {
    @Volatile private var armed = false
    val entered = CountDownLatch(1)
    private val released = CountDownLatch(1)
    val threads = CopyOnWriteArrayList<String>()
    @Volatile var inRun = false

    fun arm() { armed = true }
    fun release() = released.countDown()

    fun enter() {
        threads += Thread.currentThread().name
        if (!armed) return
        if (!sticky) armed = false
        entered.countDown()
        if (fail) error("the spec's board fails this run")
        inRun = true
        try { released.await() } finally { inRun = false }
    }
}

private fun Board.page(path: String): String = folder.resolve(path).readText()

/** The names and states of the rows of the table [what] — `stages` or `seats` — of the Board page's position, as `kp status` prints them. */
private fun rows(page: String, what: String): List<String> {
    val table = page.substringAfter("<h2>Position").substringAfter("<table class=\"$what\">").substringBefore("</table>")
    return Regex("<td class=\"name\"><a href=\"[^\"]*\">([^<]*)</a></td><td class=\"state\">([^<]*)</td>").findAll(table).map { "${it.groupValues[1]}: ${it.groupValues[2]}" }.toList()
}

/** The entries of the position's line [kind]: open tickets, operations in flight, waiting. */
private fun entries(page: String, kind: String): List<String> =
    Regex("<span class=\"entry\">([^<]*)</span>").findAll(page.substringAfter("<p class=\"$kind\">").substringBefore("</p>")).map { unescape(it.groupValues[1]) }.toList()

private fun unescape(text: String) = text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

private fun withClue(clue: String, check: () -> Unit) = io.kotest.assertions.withClue(clue) { check() }

private const val WORST = "</td></title><script>alert('x')</script>\"'><img src=x onerror=alert(1)><a href=\"https://evil.example/\">x</a><form action=//evil>"
/** A subject is at most 120 characters: the worst of it that fits. */
private const val WORST_SUBJECT = "</td></a><script>alert('s')</script>\"'><img src=x onerror=alert(1)>"
private const val WORST_SEAT = "</td><script>alert(\"seat\")</script>"
private val TAGS = setOf("!doctype", "html", "head", "meta", "title", "link", "body", "nav", "a", "h1", "h2", "h3", "p", "pre", "table", "tr", "th", "td", "span", "br", "footer")
private val ATTRIBUTES = setOf("lang", "charset", "http-equiv", "content", "name", "rel", "href", "class")

/**
 * An office whose log holds: KP/P2/S2.1 `building`, KP/P2/S2.2 `exited` with one message of its own, coder-1 `ready` and
 * coder-3 `retired`; then the TeamLead's proposal for KP/P2/S2.3, approved by Bora — an operation the spec's performers never
 * end: one in flight — and the proposal for KP/P2/S2.4, which waits for him: a ticket. Its clock reads 09:00.
 */
private fun positioned(): BoardOffice {
    val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "board-office-")
    LogWriter.open(project, OfficeId("panda")).use { log ->
        move(log, "stage", "KP/P2/S2.1", "planned", "building", "2026-11-17T07:00:00Z")
        mail(log, "KP/P2/S2.2", 900_001, "for the exited stage", "2026-11-17T07:10:00Z")
        move(log, "stage", "KP/P2/S2.2", "pushing", "exited", "2026-11-17T08:00:00Z")
        move(log, "seat", "coder-1", "provisioned", "ready", "2026-11-17T07:00:00Z")
        move(log, "seat", "coder-3", "idle", "retired", "2026-11-17T08:00:00Z")
    }
    return BoardOffice(project, Operations { _, _ -> }).also { office ->
        office.send("teamlead", proposal("KP/P2/S2.3"))
        val ticket = office.office.state.openTickets().keys.single()
        office.kp("approve", ticket.toString(), peer = ROOT)
        office.send("teamlead", proposal("KP/P2/S2.4"))
    }
}

/** An office whose log holds [records] lines and more: KP/P2/S2.2 exited, its messages most of them; KP/P2/S2.1 building. */
private fun long(records: Int): BoardOffice {
    val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "board-long-")
    LogWriter.open(project, OfficeId("panda")).use { log ->
        move(log, "stage", "KP/P2/S2.1", "planned", "building", "2026-11-17T06:00:00Z")
        move(log, "seat", "coder-1", "provisioned", "ready", "2026-11-17T06:00:00Z")
        // Each message is three lines: itself, its delivery and the judged line.
        repeat(records / 3) { n -> mail(log, "KP/P2/S2.2", 900_000L + n, "message $n of the exited stage", "2026-11-17T07:00:00Z") }
        move(log, "stage", "KP/P2/S2.2", "pushing", "exited", "2026-11-17T08:00:00Z")
    }
    return BoardOffice(project, Operations { _, _ -> })
}

private fun move(log: LogWriter, machine: String, subject: String, from: String, to: String, at: String) {
    val judgement = log.judgement()
    judgement.add(json("""{"v":1,"at":"$at","event":"transition","machine":"$machine","subject":"$subject","from":"$from","to":"$to","cause":"fixture"}"""),
        if (machine == "stage") StageId(subject) else null)
    judgement.close(at)
}

private fun mail(log: LogWriter, stage: String, number: Long, subject: String, at: String) {
    val id = "m-panda-%06d".format(number)
    val judgement = log.judgement()
    judgement.add(buildJsonObject {
        put("v", 1); put("at", at); put("id", id); put("thread", id); put("from", "coder-1"); put("to", "teamlead"); put("kind", "started")
        put("stage", stage); put("subject", subject); put("body", "the body of $subject"); put("created", at); put("by", "seat:coder-1")
    }, StageId(stage))
    judgement.add(json("""{"v":1,"at":"$at","event":"delivered","id":"$id","to":["teamlead-1"],"class":"A"}"""), StageId(stage))
    judgement.close(at)
}
private val ROOT = Peer("root")
