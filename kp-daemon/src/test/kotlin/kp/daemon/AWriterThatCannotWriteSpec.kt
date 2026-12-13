package kp.daemon

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldNotBeZero
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kp.log.Channels
import kp.log.LogReader
import kp.log.LogRefusal
import kp.mailroom.Clock
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.mailroom.Sender
import kp.model.Message
import kp.model.OfficeId
import kp.model.Voided
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.Files
import java.nio.file.OpenOption
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories

/**
 * KP/P4/S4.18 T1, T4 — a writer that can no longer write ends the service (Collite/keporkak#118; contracts.md §2.2 "For
 * S4.18", §3, Amendment 87; Bora's choice, D-233). S4.19 left a daemon whose writer was spent up and deaf: every arrival
 * refused, and only the journal saying so. Now, after a failed write that is no stop, the daemon ends — one last line that
 * says the log could not be written, from which seq, and that a start settles it; an exit that is not 0 — and a start
 * takes the log. A stop's interrupt still ends as it did in S4.19: the stop ends the daemon, not the failed write. The seam:
 * a daemon of the spec — the office's mailroom on a throwaway log, master's rules, h1-prime's table, no seat — on a disk
 * the spec fails ([Disk]), and its end told to the spec, not to the JVM that runs it.
 *
 * S4.20 T3 (review-056's follow-ups): an interrupt that is no stop's ends the daemon too — only a stop under way is spared
 * (#123); a write that fails before the daemon is listening is told to it when it is (#124). S4.23 T7 (#128): and one that
 * fails during the fold, before [Office.start] has made the office: the start fails, and `early` is never reached.
 */
class AWriterThatCannotWriteSpec : StringSpec({
    "a write that fails and is no stop: the daemon ends, its exit is not 0, its last line says the log could not be written, from which seq, and that a start settles it; a start after it takes the log" {
        Daemoned().use { run ->
            val from = run.office.state.seq + 1
            run.disk.failing = { IOException("No space left on device") }

            runCatching { run.office.submit(Sender.Seat("teamlead"), json(REPORT)) }

            val exit = run.ended.get(60, TimeUnit.SECONDS)
            exit.shouldNotBeZero()
            run.office.closed shouldBe true
            val last = run.said.last()
            last shouldContain "the log could not be written from seq $from"
            last shouldContain "No space left on device"
            last shouldContain "a start settles it"

            run.disk.failing = null
            run.startAgain().use { again ->
                LogReader(run.project, OfficeId("panda")).read().problems.shouldBeEmpty()
                // Nothing of the judgement that could not be written counts: its report is not on the log the start took.
                again.lines().map { it.entry }.filterIsInstance<Message>().none { it.kind == "status-report" } shouldBe true
                again.state.seq shouldBe again.lines().last().entry.seq.toLong()
            }
        }
    }

    // [S4.20 T3, Collite/keporkak#123 · Daemon.spent: only a stop under way is spared, not an interrupt as such]
    "an interrupt that is no stop's ends the daemon as any failed write does: its exit is not 0, its last line says from which seq" {
        Daemoned().use { run ->
            val from = run.office.state.seq + 1
            run.disk.failing = { ClosedByInterruptException() }

            runCatching { run.office.submit(Sender.Seat("teamlead"), json(REPORT)) }

            run.ended.get(60, TimeUnit.SECONDS).shouldNotBeZero()
            run.office.closed shouldBe true
            run.said.last() shouldContain "the log could not be written from seq $from (ClosedByInterruptException"
        }
    }

    "a stop's interrupt still ends as it did: a write that fails while the daemon stops does not end it — the stop does — and a start after it takes the log" {
        val failed = CompletableFuture<Throwable>()
        lateinit var run: Daemoned
        // What a stop's interrupt gives a write: the daemon closes what runs beside it, and one of them writes as it ends.
        val beside = AutoCloseable {
            run.disk.failing = { ClosedByInterruptException() }
            runCatching { run.office.submit(Sender.Seat("teamlead"), json(REPORT)) }.exceptionOrNull()?.let(failed::complete)
        }
        run = Daemoned(beside = listOf(beside))
        run.use {
            run.daemon.close()
            failed.get(10, TimeUnit.SECONDS) shouldNotBe null
            run.daemon.ending shouldBe false
            run.ended.isDone shouldBe false
            run.disk.failing = null
            run.startAgain().use { again ->
                LogReader(run.project, OfficeId("panda")).read().problems.shouldBeEmpty()
                again.lines().map { it.entry }.filterIsInstance<Message>().none { it.kind == "status-report" } shouldBe true
            }
        }
    }

    // [S4.20 T3, Collite/keporkak#124 · Office.spent: a failed write told before the daemon listens is kept for it]
    "a write that fails after the mailroom's start and before the daemon's is told to the daemon when it starts: it ends, saying from which seq" {
        Daemoned(daemonNow = false).use { run ->
            val from = run.office.state.seq + 1
            run.disk.failing = { IOException("No space left on device") }
            runCatching { run.office.submit(Sender.Seat("teamlead"), json(REPORT)) }
            run.disk.failing = null

            run.startDaemon()

            run.ended.get(60, TimeUnit.SECONDS).shouldNotBeZero()
            run.office.closed shouldBe true
            run.said.last() shouldContain "the log could not be written from seq $from"
        }
    }

    // [S4.23 T7, Collite/keporkak#128 · Office.start's early path: a write that fails while the office is being made, before Office.start has it]
    // What #124's `early` was to carry never reaches a daemon: the failed write spends the writer, and the start's own `rules`
    // record after the fold is then refused — Office.start throws, and the start fails as a start that cannot write does (S4.20 T3).
    "a write that fails during the fold, before Office.start has made the office: the start throws, naming the judgement that could not be written, and a start after it takes the log" {
        var from = 0L
        lateinit var folder: Path
        val thrown = shouldThrow<LogRefusal> {
            Daemoned(daemonNow = false, folded = { made ->
                folder = project
                from = made.state.seq + 1
                disk.failing = { IOException("No space left on device") }
                runCatching { made.submit(Sender.Seat("teamlead"), json(REPORT)) }
                disk.failing = null
            }).close()
        }
        from shouldNotBe 0L
        thrown.message!! shouldContain "the lines of a judgement from seq $from to "
        thrown.message!! shouldContain "(IOException)"
        Office.start("panda", folder, checkout, TableFacts(Walk.read(checkout.resolve("rules/walks/h1-prime.yaml")).facts), Operations { _, done -> done(OperationResult.Ok()) },
            NoSeats, Clock { Instant.parse("2026-12-10T09:00:00Z") }).use { again ->
            LogReader(folder, OfficeId("panda")).read().problems.shouldBeEmpty()
            again.lines().map { it.entry }.filterIsInstance<Message>().none { it.kind == "status-report" } shouldBe true
        }
    }
})

private const val REPORT = """{"kind": "status-report", "stage": "KP/P2/S2.1", "subject": "the entry", "args": {"doing_now": "the STATUS entry", "bora_now": "say how", "after_approval": "stage-exit"}}"""

/**
 * A daemon of the spec on a throwaway log: [Office.start] on [disk], [Daemon.start] around it — at once, or at [startDaemon]
 * when not [daemonNow] — with [beside] running beside it, its journal in [said] and its end in [ended], never the JVM's.
 * [folded] is what [Office.start] tells of the office it made once the log is folded, before it returns it (S4.23, #128).
 */
private class Daemoned(
    daemonNow: Boolean = true, private val beside: List<AutoCloseable> = emptyList(), folded: Daemoned.(Office) -> Unit = {},
) : AutoCloseable {
    val project: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "spent-")
    private val facts = TableFacts(Walk.read(checkout.resolve("rules/walks/h1-prime.yaml")).facts)
    private val operations = Operations { _, done -> done(OperationResult.Ok()) }
    private val clock = Clock { Instant.parse("2026-12-10T09:00:00Z") }
    val disk = Disk()
    val said = CopyOnWriteArrayList<String>()
    val ended = CompletableFuture<Int>()
    val office: Office = Office.start("panda", project, checkout, facts, operations, NoSeats, clock, disk = disk, folded = { folded(it) })
    private var started: Daemon? = null
    val daemon: Daemon get() = started ?: error("the daemon is not started")

    init {
        if (daemonNow) startDaemon()
    }

    /** [Daemon.start] around the office. */
    fun startDaemon() {
        started = Daemon.start(office, facts, Files.createTempDirectory("kp-s4.18-").resolve("kp.sock"), SimulatedPeers(), beside = beside,
            say = { said += it }, end = { ended.complete(it) })
    }

    /** The office started again on the same log, on the machine's own disk: what `Restart=on-failure` does. */
    fun startAgain(): Office = Office.start("panda", project, checkout, facts, operations, NoSeats, clock)

    override fun close() {
        started?.close() ?: office.close()
    }
}

/** The machine's disk, until [failing] says what each write throws. */
private class Disk : Channels {
    @Volatile var failing: (() -> IOException)? = null

    override fun open(path: Path, vararg options: OpenOption): FileChannel = object : FileChannel() {
        private val real = FileChannel.open(path, *options)
        override fun write(src: ByteBuffer): Int = failing?.let { throw it() } ?: real.write(src)
        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long = (offset until offset + length).sumOf { write(srcs[it]).toLong() }
        override fun write(src: ByteBuffer, position: Long): Int = throw UnsupportedOperationException("the writer appends")
        override fun force(metaData: Boolean) = real.force(metaData)
        override fun read(dst: ByteBuffer): Int = real.read(dst)
        override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long = real.read(dsts, offset, length)
        override fun read(dst: ByteBuffer, position: Long): Int = real.read(dst, position)
        override fun position(): Long = real.position()
        override fun position(newPosition: Long): FileChannel = apply { real.position(newPosition) }
        override fun size(): Long = real.size()
        override fun truncate(size: Long): FileChannel = apply { real.truncate(size) }
        override fun transferTo(position: Long, count: Long, target: WritableByteChannel): Long = real.transferTo(position, count, target)
        override fun transferFrom(src: ReadableByteChannel, position: Long, count: Long): Long = real.transferFrom(src, position, count)
        override fun map(mode: MapMode, position: Long, size: Long): MappedByteBuffer = real.map(mode, position, size)
        override fun lock(position: Long, size: Long, shared: Boolean): FileLock = real.lock(position, size, shared)
        override fun tryLock(position: Long, size: Long, shared: Boolean): FileLock? = real.tryLock(position, size, shared)
        override fun implCloseChannel() = real.close()
    }
}
