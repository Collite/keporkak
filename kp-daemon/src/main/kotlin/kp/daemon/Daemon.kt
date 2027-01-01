package kp.daemon

import kp.mailroom.FactSource
import java.nio.file.Path
import java.time.Duration

/**
 * The daemon as a process (architecture.md §2, §4): start-up — the rules, the fold of every log file, the timers, the
 * control socket, in that order — and a clean stop: the socket first, so no command arrives half-way; then the
 * timers; then what runs beside the mailroom — the seats, which die with the daemon, and the seat API (S2.4); then the
 * mailroom, whose writer lets go of the log's lock. The office it runs is built by its caller: the service's, or a
 * rehearsal's.
 */
class Daemon private constructor(
    val office: Office, private val socket: ControlSocket, private val timers: Thread, private val beside: List<AutoCloseable>,
    private val say: (String) -> Unit, private val end: (Int) -> Unit,
    /** S5.7 T6: the Admin's hands on the service, and what records its stop and its start. */
    private val hands: ServiceHands,
) : AutoCloseable {
    @Volatile private var stopped = false

    /** Whether the daemon is ending because its log's writer is spent ([spent]): it closes, says so last, and exits. */
    @Volatile var ending = false
        private set

    /**
     * A judgement's lines could not all be written from `seq` [from] (S4.18 T4; contracts.md §2.2 "For S4.18", §3, Amendment
     * 87; Collite/keporkak#118, Bora's choice D-233): a writer that cannot write ends the service. Unless a stop is under way —
     * the daemon closing, which marks itself stopped before it interrupts anything, so that the interrupt a stop gives a write
     * ends it as it did (S4.19) — the daemon closes on a thread of its own (the caller holds the mailroom's lock, which the close takes), says as its last line that the log
     * could not be written, from which seq, and that a start settles it, and ends with [EXIT]: the unit's `Restart=on-failure`
     * starts it again, and the start voids what reached the disk (Amendment 84). It does not stay up and refuse.
     */
    internal fun spent(from: Long, error: Throwable) {
        // An interrupt that is no stop's ends the daemon as any failed write does (S4.20 T3, #123): only a stop under way is spared.
        if (stopped || office.closed) return
        synchronized(this) {
            if (ending) return
            ending = true
        }
        Thread.ofPlatform().name("kp-spent").start {
            close()
            say("ends: the log could not be written from seq $from (${error.javaClass.simpleName}: ${error.message ?: "no message"}) — " +
                "the daemon exits $EXIT and takes nothing more; a start settles it, voiding what reached the disk")
            end(EXIT)
        }
    }

    /** Stops the daemon cleanly; a second call does nothing. */
    @Synchronized
    override fun close() {
        if (stopped) return
        stopped = true
        // S5.7 T6 (D-424): a clean stop leaves its mark beside the socket before the socket goes — a hand's, else the service's. A writer
        // that is spent ([ending]) leaves none: the next start finds the daemon ended with no stop asked.
        if (!ending) hands.stopping()
        socket.close()
        timers.interrupt()
        timers.join(JOIN_MILLIS)
        beside.forEach { runCatching(it::close).onFailure { error -> Journal.say("stopping: ${error.message ?: error.javaClass.simpleName}") } }
        office.close()
        Journal.say("stopped: office ${office.name}")
    }

    companion object {
        private const val JOIN_MILLIS = 10_000L
        /** The exit of a daemon whose log's writer is spent: a failure, which the unit's `Restart=on-failure` starts again. */
        const val EXIT = 1
        /** How often the rule texts are compared with those in force (hot reload), at most. */
        private val RELOAD_EVERY: Duration = Duration.ofSeconds(5)

        /**
         * Starts the daemon around [office]: its timers, then its control socket at [socketPath], whose peers [peers]
         * reads. [world] is what the office observes besides Bora's presence — the three lines of a stage list among it.
         * [beside] runs beside the mailroom and is stopped, in order, before it. [say] is the journal `kp`'s commands write
         * to (Amendment 64: an unsigned `kp seen`). [transcripts] is the seats' transcripts' folder: what `kp show` and `kp inbox`
         * read of the seats of a ticket's stage (S4.19). [end] ends the process with an exit, after the daemon has closed, when
         * its log's writer is spent (S4.18 T4): the JVM's at once, its shutdown hooks having nothing left to close; a spec's own.
         */
        fun start(
            office: Office, world: FactSource, socketPath: Path, peers: PeerReader, beside: List<AutoCloseable> = emptyList(), say: (String) -> Unit = Journal::say,
            transcripts: Path? = null, end: (Int) -> Unit = { Runtime.getRuntime().halt(it) },
            /** S5.7 T8: the office's own install — what `swap-back` goes back to; the working folder's, as `kp-daemon run` reads its rules. */
            own: kp.facts.OwnInstall? = null,
            /** S5.7 T7, T8: the environment `restart` and `swap-back` ask systemd in: the process's own. */
            environment: Map<String, String> = System.getenv(),
        ): Daemon {
            val hands = ServiceHands(office, socketPath.toAbsolutePath().parent, own ?: kp.facts.OwnInstall.of(Path.of("").toAbsolutePath(), environment), environment)
            val timers = Thread.ofPlatform().name("kp-timers").daemon(true).unstarted { timers(office) }
            timers.start()
            val socket = try {
                ControlSocket.open(socketPath, peers, KpCommands(office, world, say, transcripts, hands = hands))
            } catch (error: Exception) {
                timers.interrupt()
                beside.forEach { runCatching(it::close) }
                office.close()
                throw error
            }
            // S5.7 T6 (D-424): the start records how the service last ended, and that it started.
            runCatching(hands::started).onFailure { error -> Journal.say("start: the service's stop and start not recorded — ${error.message ?: error.javaClass.simpleName}") }
            Journal.say("started: office ${office.name} · project ${office.project} · rules ${office.rules.hash} · socket $socketPath")
            return Daemon(office, socket, timers, beside, say, end, hands).also { daemon ->
                office.spent = daemon::spent
                // A hand that stops the daemon ends it as a stop does: closed, then exit 0, which the unit does not start again.
                hands.ending = { daemon.close(); end(0) }
            }
        }

        /** Fires each deadline when the clock passes it, and puts changed rule texts to the mailroom, until interrupted. */
        private fun timers(office: Office) {
            while (!Thread.currentThread().isInterrupted && !office.closed) {
                try {
                    val now = office.clock.now()
                    val next = listOfNotNull(office.nextDeadline(), now.plus(RELOAD_EVERY)).min()
                    val wait = Duration.between(now, next).toMillis()
                    if (wait > 0) Thread.sleep(wait)
                    if (office.nextDeadline()?.let { !it.isAfter(office.clock.now()) } == true) office.tick()
                    office.reloadIfChanged()
                } catch (_: InterruptedException) {
                    return
                } catch (error: Exception) {
                    if (office.closed) return
                    Journal.say("timers: ${error.message ?: error.javaClass.simpleName}")
                    try {
                        Thread.sleep(RELOAD_EVERY.toMillis())
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        }
    }
}
