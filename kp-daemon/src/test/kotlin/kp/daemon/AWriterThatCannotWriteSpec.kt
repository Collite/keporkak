package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldNotBeZero
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.log.Channels
import kp.log.LogReader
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

    "a stop's interrupt still ends as it did: the failed write does not end the daemon — the stop does — and a start after it takes the log" {
        Daemoned().use { run ->
            run.disk.failing = { ClosedByInterruptException() }

            runCatching { run.office.submit(Sender.Seat("teamlead"), json(REPORT)) }

            run.daemon.ending shouldBe false
            run.office.closed shouldBe false
            run.daemon.close()
            run.ended.isDone shouldBe false
            run.disk.failing = null
            run.startAgain().use { again ->
                LogReader(run.project, OfficeId("panda")).read().problems.shouldBeEmpty()
                again.lines().map { it.entry }.filterIsInstance<Voided>().size shouldBe 0
            }
        }
    }
})

private const val REPORT = """{"kind": "status-report", "stage": "KP/P2/S2.1", "subject": "the entry", "args": {"doing_now": "the STATUS entry", "bora_now": "say how", "after_approval": "stage-exit"}}"""

/**
 * A daemon of the spec on a throwaway log: [Office.start] on [disk], [Daemon.start] around it with its journal in [said]
 * and its end in [ended] — never the JVM's.
 */
private class Daemoned : AutoCloseable {
    val project: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "spent-")
    private val facts = TableFacts(Walk.read(checkout.resolve("rules/walks/h1-prime.yaml")).facts)
    private val operations = Operations { _, done -> done(OperationResult.Ok()) }
    private val clock = Clock { Instant.parse("2026-12-10T09:00:00Z") }
    val disk = Disk()
    val said = CopyOnWriteArrayList<String>()
    val ended = CompletableFuture<Int>()
    val office: Office = Office.start("panda", project, checkout, facts, operations, NoSeats, clock, disk = disk)
    val daemon: Daemon = Daemon.start(office, facts, Files.createTempDirectory("kp-s4.18-").resolve("kp.sock"), SimulatedPeers(),
        say = { said += it }, end = { ended.complete(it) })

    /** The office started again on the same log, on the machine's own disk: what `Restart=on-failure` does. */
    fun startAgain(): Office = Office.start("panda", project, checkout, facts, operations, NoSeats, clock)

    override fun close() {
        daemon.close()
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
