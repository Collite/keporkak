package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.JsonPrimitive
import kp.daemon.Judgements
import kp.daemon.KpCommands
import kp.daemon.NoSeats
import kp.daemon.Office
import kp.daemon.Peer
import kp.daemon.Request
import kp.daemon.TestOffice
import kp.daemon.checkout
import kp.daemon.git
import kp.daemon.repository
import kp.daemon.rewrite
import kp.daemon.write
import kp.mailroom.Clock
import kp.mailroom.FactSource
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Message
import java.nio.file.Files
import java.time.Instant
import kotlin.io.path.createDirectories

/**
 * KP/P4/S4.6 T7 — a job asked by hand (contracts.md §9 "For S4.6", Amendment 119; the Principal's triage m-dsk-016196): Bora's
 * `sudo kp tell <seat>` to a seat the office's pool names under `scheduled`, which the log has never started, is sent — about
 * no stage, as a standing seat's is; a name that neither the log nor the pool holds still sends nothing, and says so. The
 * seam: `kp`'s commands, signed, on an office whose pool names `reaper-1` scheduled; no seat is driven.
 */
class ATellToAScheduledSeatSpec : StringSpec({
    "a tell to reaper-1, scheduled and never started, is delivered to it about no stage" {
        TellOffice().use { o ->
            val (code, said) = o.ran("tell", "reaper-1", "scan", "now")
            code shouldBe 0
            said.first() shouldStartWith "delivered "
            val told = o.tells().single()
            listOf(told.to.value, told.stage?.value, told.body, (told.args?.get("seat") as? JsonPrimitive)?.content) shouldBe listOf("reaper-1", null, "scan now", "reaper-1")
        }
    }

    "a tell to a name neither the log nor the pool holds sends nothing, and says so" {
        TellOffice().use { o ->
            o.ran("tell", "reaper-9", "scan") shouldBe (1 to listOf("kp: the office holds no seat reaper-9; nothing is sent — kp status lists its seats"))
            o.tells() shouldBe emptyList()
        }
    }
})

/** panda's office on a project of its own, its pool the checkout's with `reaper-1` scheduled; operations end `ok`, no seat is driven. */
private class TellOffice : AutoCloseable {
    private val project = repository(Files.createTempDirectory(checkout.resolve("build").createDirectories(), "tell-").resolve("project")).also { dir ->
        write(dir, "README.md", "the tell's project\n")
        git(dir, "add", "-A")
        git(dir, "commit", "--quiet", "-m", "a project")
    }
    private val root = TestOffice.copyOfTheRules().also { root ->
        root.resolve("pool/offices.yaml").rewrite { text ->
            val watch = "    watch: {every: 30s, origin_every: 2m}\n"
            check(watch in text) { "panda's watch is not as the spec reads it" }
            text.replaceFirst(watch, watch + "    scheduled:\n      linger: 10m\n      seats: [{seat: reaper-1, role: reaper}]\n")
        }
    }
    private val office = Office.start("panda", project, root, FactSource { _, _ -> null }, Operations { _, done -> done(OperationResult.Ok()) }, NoSeats,
        Clock { Instant.parse("2026-12-20T12:00:00Z") })
    private val commands = KpCommands(office, FactSource { _, _ -> null }, say = { })

    /** `sudo kp <args>`: its exit and its lines. */
    fun ran(vararg args: String): Pair<Int, List<String>> {
        val out = ArrayList<String>()
        val code = commands.run(Request(args.first(), args.drop(1), tty = false), Peer(Peer.ROOT)) { out += it }
        return code to out
    }

    fun tells(): List<Message> = office.counted().filterIsInstance<Message>().filter { it.kind == "tell" }

    override fun close() {
        office.close()
        Judgements.check(project)
    }
}
