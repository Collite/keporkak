package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.mailroom.Sender
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

/**
 * KP/P5/S5.7's DONE, rehearsed (contracts.md §6 "For S5.7", Amendment 134) — a daemon of the office on a throwaway log behind a real
 * socket, the Admin's commands typed with the real clients — `scripts/kp`, and the linked program of `kp-cli` where `just kp-cli` has
 * linked it — their lines compared, the ids of the messages each run writes put aside. The Admin's signed commands come over a peer
 * the spec makes root ([SimulatedPeers]); systemd is a fake first on the PATH of the daemon and the clients, which notes what it is
 * asked and starts the daemon again when asked to; the kept daemon is this build's own launcher on the test's classpath, whose fold
 * reads the log for real. Slow: each client is a process, twice, and a fold of the log runs in one more.
 * - a tell answered prints under `--wait`; one not answered is a hold of the Admin's in `kp inbox`;
 * - `kp as teamlead` and `kp log`;
 * - stop, start, restart, and a swap-back refused on a log the kept daemon cannot read.
 */
class TheHandsRehearsedSpec : StringSpec({
    "a tell answered prints under --wait, from both clients alike; one not answered is a hold of the Admin's in kp inbox" {
        HandsRehearsal().use { run ->
            val said = run.both { client ->
                val waiting = CompletableFuture.supplyAsync { run.kp(client, "tell", "--wait", "teamlead-1", "where", "are", "you?", root = true) }
                val tell = run.until("the tell delivered") { run.office.messages().lastOrNull { it.kind == "tell" }?.takeIf { it.id.value !in run.answered }?.id?.value }
                run.answered += tell
                run.office.send("teamlead-1", """{"kind": "tell-answer", "re": "$tell", "subject": "an answer", "body": "at T4\nnext: T5"}""")
                waiting.get(60, TimeUnit.SECONDS)
            }
            said.code shouldBe 0
            said.text shouldContain "answer <id> from teamlead-1 · "
            said.text shouldContain "   | at T4\n   | next: T5\n"

            val unanswered = CompletableFuture.supplyAsync { run.kp(run.python, "tell", "--wait", "teamlead-1", "and", "now?", root = true) }
            run.until("the tell delivered") { run.office.messages().lastOrNull { it.kind == "tell" }?.takeIf { it.id.value !in run.answered }?.id?.value }
            run.office.now = run.office.now.plusSeconds(2 * 3600 + 1)
            run.office.office.tick()
            unanswered.get(60, TimeUnit.SECONDS).let { it.code shouldBe 1; it.text shouldContain "no answer from teamlead-1 by " }
            val inbox = run.both { client -> run.kp(client, "inbox") }
            inbox.text shouldContain "the answer of teamlead-1 to the Admin's tell"
        }
    }

    "kp as teamlead and kp log give the same lines from both clients" {
        HandsRehearsal().use { run ->
            run.both { client -> run.kp(client, "as", "teamlead", "status-report", "doing_now=quiet", "after_approval=nothing", "--reason", "a", "rehearsal", root = true) }
                .let { it.code shouldBe 0; it.text shouldContain "(from teamlead, by the Admin)" }
            run.both { client -> run.kp(client, "log", "--kind", "status-report") }.text.lines().filter { it.isNotEmpty() }.size shouldBe run.clients // one status-report per client that sent
            run.both { client -> run.kp(client, "log", "--seat", "teamlead", "--since", "1h") }.code shouldBe 0
        }
    }

    "stop, start and restart on the rehearsal's daemon, from both clients alike" {
        HandsRehearsal().use { run ->
            val stopped = run.both(between = { run.startAgain() }) { client ->
                run.kp(client, "stop", root = true).also { run.awaitEnded() }
            }
            stopped.text shouldContain "stopping the office panda"

            // With no daemon answering: what the stop left; then kp start through the fake systemd, which starts the daemon again.
            run.both { client -> run.kp(client, "inbox") }.let { it.code shouldBe 4; it.text shouldContain "the office is stopped since " }
            // Between the two: the office stopped again as the first was, by the Admin's stop, so that each client reads the same mark.
            val started = run.both(between = { run.kp(run.python, "stop", root = true); run.awaitEnded() }) { client ->
                run.kp(client, "start", root = true)
            }
            started.code shouldBe 0
            started.text shouldContain "the office answers again — it was stopped since "
            run.facts("office.stopped").isNotEmpty() shouldBe true

            val restarted = run.both { client -> run.kp(client, "restart", root = true) }
            restarted.code shouldBe 0
            restarted.text shouldContain "restarting the office panda — systemd restarts kp-rehearsal.service"
        }
    }

    "a swap-back refused on a log the kept daemon cannot read: its own fold says which line, and nothing is swapped" {
        HandsRehearsal().use { run ->
            run.keep()
            val log = run.office.office.project.resolve("mail/_office").let { folder ->
                Files.list(folder).use { files -> files.filter { it.toString().endsWith(".jsonl") }.findFirst().get() }
            }
            val before = log.readText()
            log.appendText("this line is no JSON\n")

            val refused = run.both { client -> run.kp(client, "swap-back", root = true) }

            refused.code shouldBe 1
            refused.text shouldContain "the kept daemon cannot read today's log — nothing is swapped; this daemon runs on"
            refused.text shouldContain "   | "
            run.calls().none { "systemd-run" in it } shouldBe true
            log.writeText(before) // the office's own close reads its log whole
        }
    }
})

/**
 * A rehearsal's daemon: [TestOffice] on a copy of the rules whose office `panda` has a standing seat, teamlead-1, behind a real socket;
 * a fake `systemctl` and `systemd-run` first on the PATH of the daemon and of the clients — `systemctl … start` asks the spec to start
 * the daemon again; and the daemon's own install, whose kept daemon [keep] makes.
 */
private class HandsRehearsal : AutoCloseable {
    private val root: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "rehearsed-")
    private val rules: Path = TestOffice.copyOfTheRules()
    private val folder: Path = root.resolve("run").createDirectories()
    private val socket: Path = folder.resolve("kp.sock")
    private val bin: Path = root.resolve("bin").createDirectories()
    private val calls: Path = root.resolve("calls")
    private val starts: Path = root.resolve("starts")
    private val clone: Path = root.resolve("checkout")
    private val own = kp.facts.OwnInstall(clone, root.resolve("data"))
    private val peers = SimulatedPeers()
    val ended = AtomicInteger(-1)
    val answered = HashSet<String>()
    private val environment = mapOf("PATH" to "$bin:${System.getenv("PATH")}", "HOME" to root.toString(), ServiceHands.UNIT to "kp-rehearsal.service")
    val office: TestOffice
    @Volatile private var daemon: Daemon? = null
    private val watcher: Thread

    /** The clients: scripts/kp, and the linked program when `just kp-cli` has linked it on this machine. */
    val python: Path = checkout.resolve("scripts/kp")
    private val linked: Path? = checkout.resolve("kp-cli/build/bin/linuxX64/releaseExecutable/kp.kexe").takeIf { it.isRegularFile() }

    /**
     * How many clients [both] runs: two where the linked program is there, else one (S6.6 T1). The whole check runs this spec
     * in `build` before `:kp-cli:linkReleaseExecutableLinuxX64` has linked it, so there only `scripts/kp` sends.
     */
    val clients: Int get() = if (linked == null) 1 else 2

    init {
        val offices = rules.resolve("pool/offices.yaml")
        val end = "    watch: {every: 30s, origin_every: 2m}\n  dsk:"
        check(end in offices.readText())
        offices.writeText(offices.readText().replaceFirst(end, "    watch: {every: 30s, origin_every: 2m}\n    standing:\n      - {seat: teamlead-1, role: teamlead}\n  dsk:"))
        office = TestOffice(root = rules)
        script("systemctl", "#!/bin/sh\nprintf 'systemctl %s\\n' \"$*\" >> '$calls'\ncase \"$*\" in *' start '*) printf 'start\\n' >> '$starts';; esac\n")
        script("systemd-run", "#!/bin/sh\nprintf 'systemd-run %s\\n' \"$*\" >> '$calls'\n")
        start()
        // `systemctl --user start` asked by a client: the spec starts the daemon again, as systemd would.
        watcher = Thread.ofPlatform().daemon(true).start {
            var seen = 0
            while (!Thread.currentThread().isInterrupted) {
                val asked = if (starts.exists()) starts.readText().lines().count { it.isNotEmpty() } else 0
                if (asked > seen) {
                    seen = asked
                    runCatching { startAgain() }
                }
                try { Thread.sleep(50) } catch (_: InterruptedException) { return@start }
            }
        }
    }

    private fun start() {
        daemon = Daemon.start(office.office, office.facts, socket, peers, end = { ended.set(it) }, own = own, environment = environment)
    }

    /** A start after the daemon ended, as the service's: the office read again from its log, a daemon around it on the same socket. */
    @Synchronized
    fun startAgain() {
        daemon?.close()
        office.restart()
        ended.set(-1)
        start()
    }


    /** The kept daemon: this build's launcher — the test's own classpath — and the clone's commit, as `office.swap` keeps them. */
    fun keep() {
        val process = ProcessBuilder("git", "clone", "-q", "--shared", checkout.toString(), clone.toString()).redirectErrorStream(true).start()
        check(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0) { process.inputStream.bufferedReader().readText() }
        val javaCommand = ProcessHandle.current().info().command().get()
        val launcher = own.previous.resolve("bin").createDirectories().resolve("kp-daemon")
        launcher.writeText("#!/bin/sh\nexec '$javaCommand' -cp '${System.getProperty("java.class.path")}' kp.daemon.MainKt \"$@\"\n")
        launcher.setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
        val head = ProcessBuilder("git", "-C", clone.toString(), "rev-parse", "HEAD").start()
        own.previous.resolve("commit").writeText(head.inputStream.bufferedReader().readText())
    }

    fun calls(): List<String> = if (calls.exists()) calls.readText().lines() else emptyList()

    fun facts(name: String) = office.office.counted().filterIsInstance<kp.model.Fact>().filter { it.fact == name }

    /**
     * [command] run with each client, [between] before the second; their outputs the same once the ids of messages and holds and the
     * times are put aside — what each run wrote of its own. What the first said, so put.
     */
    fun both(between: () -> Unit = {}, command: (Path) -> Ran): Ran {
        val first = command(python).let { Ran(it.code, common(it.text)) }
        // #357 (KP S6.7 T9): one client alone compares nothing — said on the spec's output each time, never in silence.
        if (linked == null) System.err.println("TheHandsRehearsedSpec: ONLY scripts/kp RAN — kp-cli is not linked on this machine " +
            "(kp-cli/build/bin/linuxX64/releaseExecutable/kp.kexe), so its answer was compared with nothing; `just kp-cli` links it")
        val second = linked?.let { between(); command(it) }?.let { Ran(it.code, common(it.text)) } ?: return first
        second shouldBe first
        return first
    }

    private fun common(text: String): String = text.replace(Regex("m-panda-[0-9]{6}"), "<id>").replace(Regex("h-[0-9]+"), "h-<key>")
        .replace(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}[T ][0-9:.]+Z?( CET| UTC)?"), "<time>").replace(Regex("[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}"), "<time>")

    fun kp(client: Path, vararg args: String, root: Boolean = false): Ran {
        peers.root = root
        try {
            val process = ProcessBuilder(listOf(client.toString()) + args).redirectErrorStream(true).apply {
                environment()["KP_SOCKET"] = socket.toString()
                environment()["PATH"] = environment["PATH"]
                environment()[ServiceHands.UNIT] = "kp-rehearsal.service"
            }.start()
            process.outputStream.close()
            val text = process.inputStream.bufferedReader().readText()
            check(process.waitFor(120, TimeUnit.SECONDS)) { "kp ${args.joinToString(" ")} did not end" }
            return Ran(process.exitValue(), text)
        } finally {
            peers.root = false
        }
    }

    /** Waits until the daemon has ended with 0, as a stop ends it. */
    fun awaitEnded() {
        until("the daemon ended") { ended.get().takeIf { it == 0 } }
    }

    fun <T : Any> until(what: String, found: () -> T?): T {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (true) {
            found()?.let { return it }
            check(System.nanoTime() < end) { "$what: not within 30s" }
            Thread.sleep(20)
        }
    }

    private fun script(name: String, text: String) = bin.resolve(name).apply {
        writeText(text)
        setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    override fun close() {
        watcher.interrupt()
        runCatching { daemon?.close() }
        office.close()
        root.toFile().deleteRecursively()
        rules.toFile().deleteRecursively()
    }
}
