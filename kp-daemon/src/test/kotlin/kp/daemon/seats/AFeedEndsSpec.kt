package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kp.daemon.ControlSocket
import kp.daemon.KpCommands
import kp.daemon.Peer
import java.io.IOException
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * KP/P5/S5.16 T10 — a feed ends, and a reader that does not read harms nobody (kb/contracts.md §3, §5; Amendment 127). On the
 * control socket as the service opens it, the office the service's (ServiceOffice): `kp feed` and `kp transcript --follow` end when
 * `kp`'s input ends — `kp` closes its side; the daemon ends the loop and answers `done`. A connection whose reader stops reading is
 * closed by the daemon once a write has waited [STALL] — the service's minute, shortened here — and `kp status` beside it answers
 * in its usual time.
 */
class AFeedEndsSpec : StringSpec({
    "kp feed and kp transcript --follow end when kp's input ends: the daemon ends the loop and answers done" {
        Socketed().use { s ->
            for (request in listOf("""{"v":1,"cmd":"feed","args":[],"tty":false}""", """{"v":1,"cmd":"transcript","args":["coder-1","--follow"],"tty":false}""")) {
                SocketChannel.open(UnixDomainSocketAddress.of(s.path)).use { kp ->
                    kp.write(ByteBuffer.wrap("$request\n".toByteArray()))
                    val first = s.lines(kp, until = { it.isNotEmpty() })
                    first.first() shouldStartWith if ("feed" in request) """{"frame":{"hello":""" else """{"text":"""
                    kp.shutdownOutput() // kp's input ended: it closes its side
                    val began = System.nanoTime()
                    val rest = s.lines(kp, until = { lines -> lines.any { it.startsWith("""{"done"""") } })
                    rest.last() shouldBe """{"done":true,"code":0}"""
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) shouldBeLessThan 5_000L
                }
            }
        }
    }

    "KP S6.7 T9: a feed asked while the eight places are taken waits for one whose reader has gone, and is served when it is given back" {
        // kp-tui's `--print` leaves before its guard ends the client it started: the place that client held comes back a moment after
        // the next print asks. Eight readers hold the eight places (KpCommands' FOLLOWERS, office/README.md); a ninth asks, and half a
        // second later the first reader goes. Red every time without the mend: the ninth was refused at once, "they are all open".
        Socketed().use { s ->
            val eight = List(8) {
                SocketChannel.open(UnixDomainSocketAddress.of(s.path)).also { kp ->
                    kp.write(ByteBuffer.wrap("""{"v":1,"cmd":"feed","args":[],"tty":false}""".toByteArray() + "\n".toByteArray()))
                    s.lines(kp, until = { it.isNotEmpty() }).first() shouldStartWith """{"frame":{"hello":"""
                }
            }
            SocketChannel.open(UnixDomainSocketAddress.of(s.path)).use { ninth ->
                ninth.write(ByteBuffer.wrap("""{"v":1,"cmd":"feed","args":[],"tty":false}""".toByteArray() + "\n".toByteArray()))
                Thread.sleep(500)
                // Half a second on, the ninth has been answered nothing — no refusal: it waits for a place.
                ninth.configureBlocking(false)
                ninth.read(ByteBuffer.allocate(256)) shouldBe 0
                ninth.configureBlocking(true)
                eight.first().close()
                s.lines(ninth, until = { it.isNotEmpty() }).first() shouldStartWith """{"frame":{"hello":"""
            }
            eight.drop(1).forEach { it.close() }
        }
    }

    "a reader that never reads is closed by the daemon once a write has waited the stall; kp status beside it answers in its usual time" {
        Socketed().use { s ->
            val usual = s.timed { s.exchange("""{"v":1,"cmd":"status","args":[],"tty":false}""") }
            SocketChannel.open(UnixDomainSocketAddress.of(s.path)).use { stalled ->
                stalled.write(ByteBuffer.wrap("""{"v":1,"cmd":"feed","args":["messages"],"tty":false}""".toByteArray() + "\n".toByteArray()))
                // Messages enough that the view `messages` — written again at every change — fills the socket's buffers; all the while
                // `kp status` on a connection of its own answers in its usual time.
                var n = 0
                val busy = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (System.nanoTime() < busy) {
                    repeat(20) { s.office.send("teamlead", "status-report", """{"doing_now": "${"a long line of what is done now ".repeat(4)}$n", "after_approval": "nothing"}""", null); n++ }
                    val (lines, took) = s.timed { s.exchange("""{"v":1,"cmd":"status","args":[],"tty":false}""") }
                    lines.last() shouldBe """{"done":true,"code":0}"""
                    took shouldBeLessThan usual.second + 2_000L
                    Thread.sleep(200)
                }
                // Past the stall with the buffers full, the daemon has closed it: what is left is read to its end, and no head follows —
                // a feed still open would write one every half second, and the read would not end.
                Thread.sleep(STALL.toMillis() * 3)
                val left = s.lines(stalled, until = { false })
                left.none { it.startsWith("""{"done"""") } shouldBe true
                s.ended(stalled) shouldBe true
            }
            s.timed { s.exchange("""{"v":1,"cmd":"status","args":[],"tty":false}""") }.first.last() shouldBe """{"done":true,"code":0}"""
        }
    }
})

/** The stall of these cases: a write that waits this long on a reader closes its connection. */
private val STALL: Duration = Duration.ofSeconds(2)

/** The office of these cases ([ServiceOffice]), its commands on a control socket of its own, and a transcript for coder-1. */
private class Socketed(beat: Duration = Duration.ofMillis(500)) : AutoCloseable {
    val office = ServiceOffice(mapOf("KP/P3/S3.1" to "building"), seats = listOf(SeatAt("coder-1", "coder", "KP/P3/S3.1", "junior", "idle")))
    val path: Path = Files.createTempDirectory("kp-feed-").resolve("kp.sock")
    private val transcripts = office.folder.resolve("transcripts").createDirectories().also { it.resolve("coder-1.log").writeText("2026-11-25T09:00:00Z coder-1 one\n") }
    private val socket = ControlSocket.open(path, { Peer("bora") }, STALL,
        KpCommands(office.office, office.world.view, transcripts = transcripts, zone = ZoneOffset.UTC, beat = beat, pace = Duration.ofMillis(50)))

    /** Reads whole lines from [kp] until [until] holds of those read, or 20 s pass. */
    fun lines(kp: SocketChannel, until: (List<String>) -> Boolean): List<String> {
        val lines = ArrayList<String>()
        val pending = StringBuilder()
        val buffer = ByteBuffer.allocate(65536)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!until(lines) && System.nanoTime() < end) {
            buffer.clear()
            if (kp.read(buffer) < 0) break
            pending.append(String(buffer.array(), 0, buffer.position(), Charsets.UTF_8))
            while ('\n' in pending) {
                lines += pending.substring(0, pending.indexOf("\n"))
                pending.delete(0, pending.indexOf("\n") + 1)
            }
        }
        return lines
    }

    /** One request on a connection of its own, every line of its answer. */
    fun exchange(request: String): List<String> = SocketChannel.open(UnixDomainSocketAddress.of(path)).use { kp ->
        kp.write(ByteBuffer.wrap("$request\n".toByteArray()))
        lines(kp, until = { lines -> lines.any { it.startsWith("""{"done"""") } })
    }

    /** Whether [kp] has reached its end — the daemon closed it — a read now ending, or failing, at once. */
    fun ended(kp: SocketChannel): Boolean = try {
        kp.read(ByteBuffer.allocate(1)) < 0
    } catch (_: IOException) {
        true
    }

    fun <T> timed(body: () -> T): Pair<T, Long> {
        val began = System.nanoTime()
        return body() to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
    }

    override fun close() {
        socket.close()
        office.close()
    }
}
