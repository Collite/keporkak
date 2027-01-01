package kp.daemon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kp.engine.Datum
import kp.engine.FactRef
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * KP/P5/S5.7 T6–T8 (D-423, D-424, D-444; contracts.md §6 "For S5.7", Amendment 134; architecture.md §10.5, §10.10) — the Admin's hands
 * on the service itself, and what records a stop and a start of it. They are acts on the service, as `just run` and `just stop` are, and
 * no message: nothing is judged, and the daemon writes no line of them while it ends. What a stop leaves behind is a file beside the
 * control socket, [STOPPED] — when, by whom, how — which `kp` reads when no daemon answers ("the office is stopped since …"), and the
 * daemon's next start records ([started]) and removes. Every start leaves [RUNNING] beside it, so that a daemon that ended with no stop
 * (crashed, or killed) is told apart from one stopped, and from an office that never ran there since the machine started — the runtime
 * folder is the machine's, emptied at its start, as the service is started again at it.
 *
 * - `stop` leaves its mark and ends the daemon cleanly, exit 0: the unit (`Restart=on-failure`) does not start it again.
 * - `restart [--now]` refuses while a stage is in an active state or paused, naming those it would interrupt, unless `--now`; then
 *   leaves its mark and asks systemd to restart the unit ([UNIT] of the environment, else `keporkak.service`).
 * - `swap-back` (D-444) goes back to the daemon `office.swap` kept as previous. First it proves, while this daemon still runs, that the
 *   kept daemon's fold reads today's log — its own `fold --check` on the project, with the rules of its own commit — and refuses with
 *   what that fold says when it cannot: nothing is swapped, and both generations are never down together. Then a transient unit of its
 *   own stops the service, puts the kept daemon and its commit back, and starts the service whatever came before.
 *
 * Nothing here decides: each hand does what the Admin typed, and what it reads — a stage in flight, the kept daemon's exit — is said.
 */
class ServiceHands(
    private val office: Office,
    /** The folder of the control socket: where a stop leaves its mark and a start its own. */
    private val folder: Path,
    private val own: kp.facts.OwnInstall,
    private val environment: Map<String, String> = System.getenv(),
    /** Runs a command of the service's — systemctl, systemd-run, git, the kept daemon — and gives its exit and what it printed. */
    private val run: Run = Run.PROCESS,
) {
    /** Ends the daemon cleanly, once, after the answer is written: given by the daemon once it has started. */
    @Volatile var ending: () -> Unit = {}
    private val ended = AtomicBoolean(false)

    /** A command the hands run: its words, where, for how long at most; the answer its exit (null: it did not end in time) and its output. */
    fun interface Run {
        fun run(words: List<String>, at: Path?, within: Duration, environment: Map<String, String>): Pair<Int?, List<String>>

        companion object {
            /** A process, its command found on the PATH of [environment] — the one it is given, not this process's own. */
            val PROCESS = Run { words, at, within, environment ->
                try {
                    val command = words.first().takeIf { '/' in it } ?: environment["PATH"].orEmpty().split(java.io.File.pathSeparator).filter { it.isNotEmpty() }
                        .map { Path.of(it, words.first()) }.firstOrNull { Files.isExecutable(it) }?.toString() ?: words.first()
                    val process = ProcessBuilder(listOf(command) + words.drop(1)).redirectErrorStream(true).apply {
                        at?.let { directory(it.toFile()) }
                        environment().clear()
                        environment().putAll(environment)
                    }.start()
                    process.outputStream.close()
                    val output = java.util.concurrent.CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readLines() }
                    if (!process.waitFor(within.toMillis(), TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly()
                        null to runCatching { output.get(1, TimeUnit.SECONDS) }.getOrDefault(emptyList())
                    } else process.exitValue() to output.get(10, TimeUnit.SECONDS)
                } catch (error: java.io.IOException) {
                    127 to listOf(error.message ?: error.javaClass.simpleName)
                }
            }
        }
    }

    /** What a stop left behind: when, by whom, how, and what more it says. */
    data class Mark(val at: String, val by: String, val how: String, val detail: String? = null)

    /**
     * The unit this daemon is: `KP_UNIT` of its environment (the office's unit file sets it), else `keporkak.service` when systemd started
     * it (`INVOCATION_ID`); none for a daemon started by hand — a rehearsal's, a spec's — whose restart and swap-back would act on
     * another daemon than the one asked: they refuse.
     */
    private val unit: String? get() = environment[UNIT]?.takeIf { it.isNotBlank() } ?: DEFAULT_UNIT.takeIf { !environment[INVOCATION_ID].isNullOrBlank() }

    /** The unit, or the refusal of a hand that needs one, said to the Admin. */
    private fun unitOr(command: String, out: Out): String? = unit ?: null.also {
        out.line("kp: this daemon is no service systemd started ($UNIT unset, no $INVOCATION_ID) — a rehearsal's or one started by hand: nothing is done;")
        out.line("   sudo kp $command acts on the office's service; this daemon ends with sudo kp stop and starts as it was started")
    }

    // ---- what records a stop and a start (D-424)

    /**
     * The daemon has started on [folder]: after a daemon that ran there — a stop's mark or a start's — it records how the service last
     * ended and that it started again: the fact `office.stopped`, a stop's or `unasked`, and `office.started`. Each a `fact` record
     * (contracts.md §2.2) that nothing triggers on. The first start in a folder — since the machine started — has no end to record,
     * and records nothing. Then it removes the stop's mark and leaves its own.
     */
    fun started() {
        val stop = read(folder.resolve(STOPPED))
        val before = read(folder.resolve(RUNNING))
        val now = office.clock.now().toString()
        if (stop != null || before != null) recordStart(stop, before, now)
        Files.deleteIfExists(folder.resolve(STOPPED))
        write(folder.resolve(RUNNING), Mark(now, office.name, RUNNING_HOW, "pid ${ProcessHandle.current().pid()}"))
    }

    private fun recordStart(stop: Mark?, before: Mark?, now: String) {
        when {
            stop != null -> office.recorded(FactRef(STOPPED_FACT), Datum.Text(stop.how), evidence = "${stop.how} by ${stop.by} at ${stop.at}" + (stop.detail?.let { " — $it" }.orEmpty()))
            before != null -> office.recorded(FactRef(STOPPED_FACT), Datum.Text(UNASKED),
                evidence = "no stop was asked: the daemon that started at ${before.at} ended on its own — crashed or killed")
        }
        office.recorded(FactRef(STARTED_FACT), Datum.Text(now), evidence = "the office ${office.name} started" + (stop?.let { " after its ${it.how} at ${it.at}" }.orEmpty()) +
            (own.runs()?.let { ", the daemon of $it" }.orEmpty()))
    }

    /** The daemon ends cleanly — a stop of the unit's (`just stop`, systemctl), or a hand's: a hand's mark stands, else the service's is left. */
    fun stopping() {
        if (Files.exists(folder.resolve(STOPPED))) return
        runCatching { write(folder.resolve(STOPPED), Mark(office.clock.now().toString(), "the service", SERVICE_HOW, "its unit was stopped (SIGTERM): just stop, systemctl or a swap")) }
    }

    // ---- the hands

    /** `sudo kp stop`: its mark, what was in flight, and the daemon's clean end after the answer — exit 0, not started again. */
    fun stop(by: String, out: Out): Int {
        val flight = inFlight()
        mark(Mark(office.clock.now().toString(), by, STOP_HOW))
        out.line("stopping the office ${office.name} — its daemon ends once this is said, and the socket answers no more")
        out.line("   " + if (flight.isEmpty()) "nothing in flight" else "in flight, cancelled by the stop and asked again at the start: ${flight.joinToString(", ")}")
        out.line("   sudo kp start starts it again; its start records this stop. Until then kp says since when it is stopped")
        end()
        return OK
    }

    /**
     * `sudo kp restart [--now]`: refused while a stage is in an active state or paused, naming them, unless [now]; else its mark, and
     * systemd asked to restart the unit — the daemon ends clean and starts again; its start records the restart.
     */
    fun restart(by: String, now: Boolean, out: Out): Int {
        val stages = stagesInFlight()
        if (stages.isNotEmpty() && !now) return REFUSED.also {
            out.line("kp: a restart now would interrupt the stages in flight: ${stages.joinToString(", ")} — nothing is restarted")
            out.line("   sudo kp restart --now restarts it all the same; its seats are re-seated after the start")
        }
        val unit = unitOr("restart", out) ?: return REFUSED
        val flight = inFlight()
        mark(Mark(office.clock.now().toString(), by, RESTART_HOW, stages.takeIf { it.isNotEmpty() }?.let { "with ${it.joinToString(", ")} in flight" }))
        val (exit, said) = run.run(listOf(SYSTEMCTL, "--user", "restart", "--no-block", unit), null, SYSTEMCTL_TIME, environment)
        if (exit != 0) {
            Files.deleteIfExists(folder.resolve(STOPPED))
            out.line("kp: systemd was asked to restart $unit and answered ${exit ?: "nothing in time"}: ${said.joinToString(" ").ifBlank { "no word" }} — nothing is restarted")
            return FAILED
        }
        out.line("restarting the office ${office.name} — systemd restarts $unit: this daemon ends, and the next starts and records the restart")
        out.line("   " + (if (stages.isEmpty()) "no stage in flight" else "interrupted: ${stages.joinToString(", ")} — its seats are re-seated after the start") +
            (if (flight.isEmpty()) "" else "; in flight, asked again at the start: ${flight.joinToString(", ")}"))
        out.line("   kp status answers again when it is up")
        return OK
    }

    /**
     * `sudo kp swap-back` (D-444): the daemon `office.swap` kept as previous, proven first — its own `fold --check` of the project, with the
     * rules of its commit in a detached worktree of the checkout — then put back by a transient unit of its own. Refused, with what the
     * kept daemon's fold says, when it cannot read today's log; refused when none is kept.
     */
    fun swapBack(by: String, out: Out): Int {
        val unit = unitOr("swap-back", out) ?: return REFUSED
        val launcher = own.previous.resolve("bin/kp-daemon")
        val commit = runCatching { Files.readString(own.previous.resolve("commit")).trim() }.getOrNull()?.takeIf { SHA.matches(it) }
        if (!Files.isExecutable(launcher) || commit == null) return REFUSED.also {
            out.line("kp: no daemon is kept from before a swap — ${own.previous} holds no launcher and commit; nothing is swapped")
        }
        out.line("proving that the kept daemon ($commit) reads today's log — its own fold --check, with the rules of its commit")
        val proof = prove(launcher, commit)
        if (proof.first != 0) return REFUSED.also {
            out.line("kp: the kept daemon cannot read today's log — nothing is swapped; this daemon runs on")
            out.line("   its fold ${proof.first?.let { "exited $it" } ?: "did not end in time"}:")
            proof.second.takeLast(PROOF_LINES).forEach { out.line("   | ${printable(it)}") }
        }
        proof.second.takeLast(PROOF_LINES).forEach { out.line("   | ${printable(it)}") }
        mark(Mark(office.clock.now().toString(), by, SWAP_BACK_HOW, "to the daemon of $commit"))
        val script = swapBackScript(commit, unit)
        val (exit, said) = run.run(listOf(SYSTEMD_RUN, "--user", "--no-block", "--collect", "--unit", SWAP_BACK_UNIT, "--", "sh", "-c", script), null, SYSTEMCTL_TIME, environment)
        if (exit != 0) {
            Files.deleteIfExists(folder.resolve(STOPPED))
            out.line("kp: systemd-run was asked for $SWAP_BACK_UNIT and answered ${exit ?: "nothing in time"}: ${said.joinToString(" ").ifBlank { "no word" }} — nothing is swapped")
            return FAILED
        }
        out.line("swapping back to the daemon of $commit — $SWAP_BACK_UNIT stops $unit, puts the kept daemon and its commit back, and starts $unit")
        out.line("   journalctl --user -u $SWAP_BACK_UNIT says how it went; the start records the swap-back")
        return OK
    }

    /** `kp start` asked of a daemon that answers: nothing to start, and since when it runs. */
    fun running(out: Out): Int {
        val since = read(folder.resolve(RUNNING))?.at ?: "its start"
        out.line("the office ${office.name} runs, since $since — nothing to start")
        return OK
    }

    /** The kept daemon's fold of the project, with the rules of [commit]: its exit and what it said; the worktree removed whatever the end. */
    private fun prove(launcher: Path, commit: String): Pair<Int?, List<String>> {
        val tree = Files.createTempDirectory("kp-swap-back-")
        Files.delete(tree)
        val added = run.run(listOf(GIT, "-C", own.checkout.toString(), "worktree", "add", "--detach", tree.toString(), commit), null, GIT_TIME, environment)
        if (added.first != 0) return added.first to listOf("the rules of $commit could not be checked out: ") + added.second
        return try {
            run.run(listOf(launcher.toString(), "fold", "--check", office.project.toString(), "--office", office.name, "--root", tree.toString()), tree, PROOF_TIME, environment)
        } finally {
            run.run(listOf(GIT, "-C", own.checkout.toString(), "worktree", "remove", "--force", tree.toString()), null, GIT_TIME, environment)
        }
    }

    /**
     * What the transient unit runs, the daemon gone: the kept daemon copied beside the one in force, the checkout back at its commit —
     * `reset --keep`, which refuses a checkout with changes of its own — then the copy in place; whatever of it fails, the unit is started.
     */
    private fun swapBackScript(commit: String, unit: String): String {
        val daemon = quoted(own.daemon.toString())
        val next = quoted("${own.daemon}.back")
        return listOf(
            "systemctl --user stop ${quoted(unit)}",
            "rm -rf $next",
            "if cp -a ${quoted(own.previous.toString())} $next && git -C ${quoted(own.checkout.toString())} reset --keep $commit && rm -rf $daemon && mv $next $daemon; " +
                "then echo 'swap-back: the daemon of $commit is in place'; else rm -rf $next; echo 'swap-back: failed — the daemon in force is started again' >&2; fi",
            "systemctl --user start ${quoted(unit)}",
        ).joinToString("\n")
    }

    /** The stages the rules hold in flight — an active state or paused — as `office.work_in_flight` reads them: `<stage> <state>`. */
    private fun stagesInFlight(): List<String> {
        val holding = office.rules.ruleSet.lifecycle.activeStates.toSet() + PAUSED
        return office.state.machines[STAGE].orEmpty().filterValues { it.state in holding }.toSortedMap().map { (stage, machine) -> "$stage ${machine.state}" }
    }

    private fun inFlight(): List<String> = office.state.operations.map { "${it.op} for ${it.cause}" }

    private fun mark(mark: Mark) = write(folder.resolve(STOPPED), mark)

    /** Ends the daemon once, after the answer has been written: the connection answered first. */
    private fun end() {
        if (!ended.compareAndSet(false, true)) return
        Thread.ofPlatform().name("kp-stop").start {
            Thread.sleep(ANSWERED_MILLIS)
            ending()
        }
    }

    companion object {
        /** What a stop leaves beside the socket; what a start leaves there. */
        const val STOPPED = "stopped.json"
        const val RUNNING = "running.json"
        /** The unit the hands act on: the environment's `KP_UNIT`, else the office's own. */
        const val UNIT = "KP_UNIT"
        /** What systemd sets in the environment of each unit it starts: this daemon is a service. */
        const val INVOCATION_ID = "INVOCATION_ID"
        const val DEFAULT_UNIT = "keporkak.service"
        const val SWAP_BACK_UNIT = "keporkak-swap-back"
        /** The facts a start records (rules/vocabulary.yaml). */
        const val STOPPED_FACT = "office.stopped"
        const val STARTED_FACT = "office.started"
        const val STOP_HOW = "stop"
        const val RESTART_HOW = "restart"
        const val SWAP_BACK_HOW = "swap-back"
        const val SERVICE_HOW = "service"
        const val UNASKED = "unasked"
        private const val RUNNING_HOW = "running"
        private const val OK = 0
        private const val REFUSED = 1
        /** A hand that asked systemd and was refused: the daemon failed to do what was typed (contracts.md §6's 3). */
        private const val FAILED = 3
        private const val PAUSED = "paused"
        private const val STAGE = "stage"
        private const val SYSTEMCTL = "systemctl"
        private const val SYSTEMD_RUN = "systemd-run"
        private const val GIT = "git"
        private val SHA = Regex("^[0-9a-f]{40}$")
        private val SYSTEMCTL_TIME: Duration = Duration.ofSeconds(30)
        private val GIT_TIME: Duration = Duration.ofMinutes(2)
        private val PROOF_TIME: Duration = Duration.ofMinutes(10)
        private const val PROOF_LINES = 12
        private const val ANSWERED_MILLIS = 500L

        /** The mark in [file], or null for none — or one that cannot be read, said as none. */
        fun read(file: Path): Mark? = runCatching {
            val fields = Json.parseToJsonElement(Files.readString(file)) as JsonObject
            fun text(name: String) = fields[name]?.jsonPrimitive?.contentOrNull
            Mark(text("at")!!, text("by") ?: "?", text("how") ?: "?", text("detail"))
        }.getOrNull()

        /** Writes [mark] to [file] whole: a file beside it, then moved over it. */
        fun write(file: Path, mark: Mark) {
            val json = JsonObject(listOfNotNull("at" to JsonPrimitive(mark.at), "by" to JsonPrimitive(mark.by), "how" to JsonPrimitive(mark.how),
                mark.detail?.let { "detail" to JsonPrimitive(it) }).toMap())
            Files.createDirectories(file.parent)
            val temporary = file.resolveSibling("${file.fileName}.new")
            Files.writeString(temporary, "$json\n")
            Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }

        private fun quoted(text: String): String = "'" + text.replace("'", "'\\''") + "'"
    }
}
