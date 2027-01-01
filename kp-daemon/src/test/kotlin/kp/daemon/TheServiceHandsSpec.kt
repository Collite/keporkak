package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kp.model.Fact
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

/**
 * KP/P5/S5.7 T6–T8 (D-423, D-424, D-444; contracts.md §6 "For S5.7", Amendment 134) — the Admin's hands on the service, asked of a daemon
 * of the spec ([Serving]): `kp stop` leaves its mark beside the socket and ends the daemon with 0, and the next start records the stop and
 * the start; a close of the unit's leaves the service's mark, a daemon that ended with none is recorded `unasked`; `kp restart` refuses
 * while a stage is in flight, naming it, unless `--now`, and asks systemd; `kp swap-back` proves first that the kept daemon's fold reads
 * today's log. `systemctl` and `systemd-run` are fakes first on the daemon's PATH, which note what they are asked: the real ones are
 * never reached — and a daemon systemd did not start refuses both hands.
 */
class TheServiceHandsSpec : StringSpec({
    "sudo kp stop: refused unsigned; signed, it says what it did, leaves its mark and ends the daemon with 0 — the next start records both" {
        Serving().use { run ->
            run.kp("stop").let { it.code shouldBe 1; it.text shouldContain "counts only under sudo" }
            run.ended.get() shouldBe -1

            val said = run.kp("stop", root = true)

            said.code shouldBe 0
            said.text shouldContain "stopping the office panda"
            said.text shouldContain "   nothing in flight"
            said.text shouldContain "sudo kp start starts it again"
            ServiceHands.read(run.folder.resolve(ServiceHands.STOPPED))!!.let { listOf(it.how, it.by) } shouldBe listOf("stop", "the Admin")
            run.until("the daemon ended") { run.ended.get() == 0 }
            run.kp("status").code shouldBe 4

            run.startAgain()

            run.facts("office.stopped").map { (it.value as kotlinx.serialization.json.JsonPrimitive).content } shouldBe listOf("stop")
            run.facts("office.stopped").single().evidence!! shouldContain "stop by the Admin at "
            run.facts("office.started").size shouldBe 1 // the first start in a folder has no end to record
            run.facts("office.started").last().evidence!! shouldContain "after its stop at "
            run.folder.resolve(ServiceHands.STOPPED).exists() shouldBe false
            run.folder.resolve(ServiceHands.RUNNING).exists() shouldBe true
            run.kp("start").let { it.code shouldBe 0; it.text shouldContain "the office panda runs, since " }
        }
    }

    "a stop of the unit's — the daemon closed — leaves the service's mark; a daemon that ended with none is recorded unasked" {
        Serving().use { run ->
            run.closeDaemon()
            ServiceHands.read(run.folder.resolve(ServiceHands.STOPPED))!!.how shouldBe "service"
            run.startAgain()
            run.facts("office.stopped").map { (it.value as kotlinx.serialization.json.JsonPrimitive).content } shouldBe listOf("service")

            run.closeDaemon()
            Files.delete(run.folder.resolve(ServiceHands.STOPPED)) // as a daemon killed leaves it: its own mark, and no stop's
            run.startAgain()

            run.facts("office.stopped").map { (it.value as kotlinx.serialization.json.JsonPrimitive).content } shouldBe listOf("service", "unasked")
            run.facts("office.stopped").last().evidence!! shouldContain "ended on its own — crashed or killed"
        }
    }

    "sudo kp restart: refused while a stage is in flight, which it names, unless --now; then systemd is asked to restart the unit" {
        Serving(stage = "building").use { run ->
            run.kp("restart").code shouldBe 1

            val refused = run.kp("restart", root = true)

            refused.code shouldBe 1
            refused.text shouldContain "the stages in flight: KP/P1/S1.1 building — nothing is restarted"
            refused.text shouldContain "sudo kp restart --now"
            run.calls() shouldBe emptyList()
            run.folder.resolve(ServiceHands.STOPPED).exists() shouldBe false

            val now = run.kp("restart", "--now", root = true)

            now.code shouldBe 0
            now.text shouldContain "restarting the office panda — systemd restarts keporkak.service"
            now.text shouldContain "interrupted: KP/P1/S1.1 building"
            run.calls() shouldBe listOf("systemctl --user restart --no-block keporkak.service")
            ServiceHands.read(run.folder.resolve(ServiceHands.STOPPED))!!.how shouldBe "restart"
            run.ended.get() shouldBe -1 // systemd ends it, not the hand
        }
        Serving().use { run ->
            run.failing("systemctl")
            val failed = run.kp("restart", root = true)
            failed.code shouldBe 3
            failed.text shouldContain "systemd was asked to restart keporkak.service and answered 1"
            run.folder.resolve(ServiceHands.STOPPED).exists() shouldBe false
        }
    }

    "a daemon systemd did not start — a rehearsal's — refuses restart and swap-back, and acts on no other daemon's unit" {
        Serving(systemd = false).use { run ->
            listOf("restart", "swap-back").forEach { hand ->
                val said = run.kp(hand, root = true)
                said.code shouldBe 1
                said.text shouldContain "this daemon is no service systemd started"
            }
            run.calls() shouldBe emptyList()
        }
    }

    "sudo kp swap-back: none kept is refused; a kept daemon whose fold cannot read today's log is refused with what it said, and nothing is swapped" {
        Serving().use { run ->
            run.kp("swap-back", root = true).let { it.code shouldBe 1; it.text shouldContain "no daemon is kept from before a swap" }

            run.keep(exit = 1, says = "fold --check: seq 12 cannot be read — an unknown form of held")
            val refused = run.kp("swap-back", root = true)

            refused.code shouldBe 1
            refused.text shouldContain "the kept daemon cannot read today's log — nothing is swapped; this daemon runs on"
            refused.text shouldContain "   | fold --check: seq 12 cannot be read — an unknown form of held"
            run.calls() shouldBe emptyList()
            run.folder.resolve(ServiceHands.STOPPED).exists() shouldBe false
            run.kept().single() shouldContain "fold --check ${run.office.office.project} --office panda --root "
        }
    }

    "sudo kp swap-back: the kept daemon's fold, with the rules of its own commit, reads today's log — a transient unit puts it back" {
        Serving().use { run ->
            val commit = run.keep(exit = 0, says = "seq 9 · rules of the kept commit · passed over: nothing")

            val said = run.kp("swap-back", root = true)

            said.code shouldBe 0
            said.text shouldContain "proving that the kept daemon ($commit) reads today's log"
            said.text shouldContain "   | seq 9 · rules of the kept commit · passed over: nothing"
            said.text shouldContain "swapping back to the daemon of $commit"
            // The fold read the rules of the kept commit: the checkout's file at it, in the worktree it was given.
            run.kept().single() shouldContain "the rules file says: the kept commit"
            val call = run.calls().joinToString("\n") // the script the transient unit runs is lines of its own
            call shouldContain "systemd-run --user --no-block --collect --unit keporkak-swap-back -- sh -c "
            call shouldContain "reset --keep $commit"
            call shouldContain "systemctl --user start 'keporkak.service'"
            ServiceHands.read(run.folder.resolve(ServiceHands.STOPPED))!!.let { listOf(it.how, it.detail) } shouldBe listOf("swap-back", "to the daemon of $commit")
            run.git("worktree", "list").trim().lines().size shouldBe 1 // the proof's worktree removed
        }
    }
})

/**
 * A daemon of the spec on a throwaway log ([TestOffice]) — with a stage of it in [stage] when one is given — behind its own socket, its
 * hands on an install of the spec: a checkout that is a git repository of one commit, a data home of its own, and `systemctl` and
 * `systemd-run` fakes first on the PATH the daemon is given, noting each call. [systemd]: the daemon's environment says systemd started it.
 */
private class Serving(stage: String? = null, private val systemd: Boolean = true) : AutoCloseable {
    private val root: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "hands-")
    private val project: Path = root.resolve("project").createDirectories()
    val folder: Path = root.resolve("run").createDirectories()
    private val socket: Path = folder.resolve("kp.sock")
    private val bin: Path = root.resolve("bin").createDirectories()
    private val calls: Path = root.resolve("calls")
    private val keptCalls: Path = root.resolve("kept-calls")
    private val repository: Path = root.resolve("checkout").createDirectories()
    private val own = kp.facts.OwnInstall(repository, root.resolve("data"))
    private val peers = SimulatedPeers()
    val ended = AtomicInteger(-1)
    private val environment = mapOf("PATH" to "$bin:${System.getenv("PATH")}", "HOME" to root.toString()) + (if (systemd) mapOf(ServiceHands.INVOCATION_ID to "spec") else emptyMap())
    val office: TestOffice
    private var daemon: Daemon

    init {
        stage?.let { seed(it) }
        office = TestOffice(project = project)
        script("systemctl", "#!/bin/sh\nprintf 'systemctl %s\\n' \"$*\" >> '$calls'\n")
        script("systemd-run", "#!/bin/sh\nprintf 'systemd-run %s\\n' \"$*\" >> '$calls'\n")
        git("init", "-q", "-b", "master")
        repository.resolve("rules.txt").writeText("the kept commit\n")
        git("add", ".")
        git("-c", "user.email=spec@kp", "-c", "user.name=spec", "commit", "-q", "-m", "the kept commit")
        daemon = start()
    }

    private fun start(): Daemon = Daemon.start(office.office, office.facts, socket, peers, end = { ended.set(it) }, own = own, environment = environment)

    /** The stage KP/P1/S1.1 in [state], as an earlier part of the log left it. */
    private fun seed(state: String) = kp.log.LogWriter.open(project, kp.model.OfficeId("panda")).use { log ->
        val judgement = log.judgement()
        judgement.add(json("""{"v":1,"at":"2026-11-17T08:00:00Z","event":"transition","machine":"stage","subject":"KP/P1/S1.1","from":"planned","to":"$state","cause":"seeded"}"""))
        judgement.close("2026-11-17T08:00:00Z")
    }

    /** The kept daemon: a launcher that notes its words and the rules file of the root it was given, says [says] and exits [exit]; its commit. */
    fun keep(exit: Int, says: String): String {
        val launcher = own.previous.resolve("bin").createDirectories().resolve("kp-daemon")
        // What it was asked and what the root held, then its words and its exit.
        launcher.writeText("#!/bin/sh\nargs=\"$*\"\nroot=''\nwhile [ $# -gt 0 ]; do [ \"$1\" = --root ] && root=$2; shift; done\n" +
            "printf '%s · the rules file says: %s\\n' \"\$args\" \"\$(cat \"\$root/rules.txt\")\" >> '$keptCalls'\necho '$says'\nexit $exit\n")
        launcher.setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
        val commit = git("rev-parse", "HEAD").trim()
        own.previous.resolve("commit").writeText("$commit\n")
        return commit
    }

    fun kept(): List<String> = if (keptCalls.exists()) keptCalls.readLines() else emptyList()

    fun failing(name: String) = script(name, "#!/bin/sh\necho 'Failed to connect to bus'\nexit 1\n")

    fun calls(): List<String> = if (calls.exists()) calls.readLines() else emptyList()

    fun facts(name: String): List<Fact> = office.office.counted().filterIsInstance<Fact>().filter { it.fact == name }

    /** The daemon closed as a stop of its unit closes it. */
    fun closeDaemon() = daemon.close()

    /** A start after the daemon ended: the office read again from its log, a daemon around it on the same socket. */
    fun startAgain() {
        daemon.close()
        office.restart()
        ended.set(-1)
        daemon = Daemon.start(office.office, office.facts, socket, peers, end = { ended.set(it) }, own = own, environment = environment)
    }

    fun kp(vararg args: String, root: Boolean = false): Ran {
        peers.root = root
        try {
            val process = ProcessBuilder(listOf(checkout.resolve("scripts/kp").toString()) + args).redirectErrorStream(true)
                .apply { environment()["KP_SOCKET"] = socket.toString() }.start()
            val text = process.inputStream.bufferedReader().readText()
            check(process.waitFor(60, TimeUnit.SECONDS)) { "kp ${args.joinToString(" ")} did not end" }
            return Ran(process.exitValue(), text)
        } finally {
            peers.root = false
        }
    }

    fun git(vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", repository.toString()) + args).redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.joinToString(" ")}: $text" }
        return text
    }

    fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < end) { "$what: not within 20s" }
            Thread.sleep(20)
        }
    }

    private fun script(name: String, text: String) = bin.resolve(name).apply {
        writeText(text)
        setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    override fun close() {
        runCatching { daemon.close() }
        office.close()
        root.toFile().deleteRecursively()
    }
}
