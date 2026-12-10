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
) : AutoCloseable {
    @Volatile private var stopped = false

    /** Whether the daemon is ending because its log's writer is spent ([spent]): it closes, says so last, and exits. */
    @Volatile var ending = false
        private set

    /**
     * A judgement's lines could not all be written from `seq` [from] (S4.18 T4; contracts.md §2.2 "For S4.18", §3, Amendment
     * 87; Collite/keporkak#118, Bora's choice D-233): a writer that cannot write ends the service. Unless a stop is under way —
     * the daemon closing, or [error] the interrupt a stop gives a write, which ends it as it did (S4.19) — the daemon closes on
     * a thread of its own (the caller holds the mailroom's lock, which the close takes), says as its last line that the log
     * could not be written, from which seq, and that a start settles it, and ends with [EXIT]: the unit's `Restart=on-failure`
     * starts it again, and the start voids what reached the disk (Amendment 84). It does not stay up and refuse.
     */
    internal fun spent(from: Long, error: Throwable) {
        if (stopped || office.closed || interrupt(error)) return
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

    /** Whether [error] is what a stop's interrupt gives a write: its thread interrupted while it wrote, or waited. */
    private fun interrupt(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { it is java.nio.channels.ClosedByInterruptException || it is InterruptedException }

    /** Stops the daemon cleanly; a second call does nothing. */
    @Synchronized
    override fun close() {
        if (stopped) return
        stopped = true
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
        ): Daemon {
            val timers = Thread.ofPlatform().name("kp-timers").daemon(true).unstarted { timers(office) }
            timers.start()
            val socket = try {
                ControlSocket.open(socketPath, peers, KpCommands(office, world, say, transcripts))
            } catch (error: Exception) {
                timers.interrupt()
                beside.forEach { runCatching(it::close) }
                office.close()
                throw error
            }
            Journal.say("started: office ${office.name} · project ${office.project} · rules ${office.rules.hash} · socket $socketPath")
            return Daemon(office, socket, timers, beside, say, end).also { daemon -> office.spent = daemon::spent }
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
