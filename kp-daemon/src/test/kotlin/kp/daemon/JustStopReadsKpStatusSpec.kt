package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

/**
 * KP/P4/S4.18 T1, T7 — `just stop` is tested on what `kp status` really prints (Collite/keporkak#117; contracts.md §2.2 "For
 * S4.18", Amendment 87). S4.19's recipe reads the line `kp status` prints of the operations in flight, matched on its words;
 * its test fed it a hand-written status, so a change of those words would have made it refuse every stop with nothing to say
 * why. Now the recipe runs on the real `kp` against a daemon of the spec, and the words it matches are `Views.status`'s own,
 * written in one place ([IN_FLIGHT]). `systemctl` is a fake first on the recipe's PATH: the real one is never reached.
 */
class JustStopReadsKpStatusSpec : StringSpec({
    "with nothing in flight, kp status's own line lets just stop stop the service" {
        Stopping(Operations { _, done -> done(OperationResult.Ok()) }).use { run ->
            run.office.office.state.operations shouldBe emptyList()

            val said = run.stop()

            said.text shouldContain "${IN_FLIGHT}none"
            said.code shouldBe 0
            run.calls() shouldBe listOf("--user stop keporkak.service")
        }
    }

    "with an operation in flight, just stop prints kp status's line of it and does not stop" {
        Stopping(Operations { _, _ -> }).use { run ->
            run.office.send("teamlead", REPORT)
            val flight = run.office.office.state.operations.single()

            val said = run.stop()

            said.text shouldContain "$IN_FLIGHT${flight.op} for ${flight.cause} since ${flight.since}"
            said.text shouldContain "just stop now"
            said.code shouldNotBe 0
            run.calls() shouldBe emptyList()
        }
    }
})

private const val REPORT = """{"kind": "status-report", "stage": "KP/P2/S2.1", "subject": "the entry", "args": {"doing_now": "the STATUS entry", "bora_now": "say how", "after_approval": "stage-exit"}}"""

/** A daemon of the spec on a throwaway log ([TestOffice]) behind its socket, and the checkout's `just stop` run against it. */
private class Stopping(operations: Operations) : AutoCloseable {
    val office = TestOffice(operations = operations)
    private val socket: Path = Files.createTempDirectory("kp-s4.18-").resolve("kp.sock")
    private val daemon = Daemon.start(office.office, office.facts, socket, SimulatedPeers())
    private val folder: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "stop-")
    private val bin: Path = folder.resolve("bin").createDirectories()
    private val calls: Path = folder.resolve("calls")

    init {
        // The real `kp` on the daemon's socket; a fake `systemctl` that writes down what it is asked and does nothing.
        script("kp", "#!/bin/sh\nexec '${checkout.resolve("scripts/kp")}' \"$@\"\n")
        script("systemctl", "#!/bin/sh\nprintf '%s\\n' \"$*\" >> '$calls'\n")
    }

    private fun script(name: String, text: String) = bin.resolve(name).apply {
        writeText(text)
        setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    fun stop(vararg args: String): Ran {
        val process = ProcessBuilder(listOf("just", "--justfile", checkout.resolve("justfile").toString(), "--working-directory", folder.toString(), "stop") + args)
            .redirectErrorStream(true).apply {
                environment()["PATH"] = "$bin:${System.getenv("PATH")}"
                environment()["KP_SOCKET"] = socket.toString()
            }.start()
        val text = process.inputStream.bufferedReader().readText()
        check(process.waitFor(60, TimeUnit.SECONDS)) { "just stop did not end" }
        return Ran(process.exitValue(), text)
    }

    fun calls(): List<String> = if (calls.exists()) calls.readLines() else emptyList()

    override fun close() {
        daemon.close()
    }
}
