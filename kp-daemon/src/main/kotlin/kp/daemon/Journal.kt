package kp.daemon

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * The daemon's own journal: one line per event on standard error, which the systemd user service hands to the
 * journal (`just logs`). The daemon brings no SLF4J provider, so the ACP SDK's logging — which writes whole frames at
 * trace, and a frame carries a seat's token (S2.1's Found line) — goes nowhere at any level (DaemonLoggingSpec).
 */
object Journal {
    fun say(text: String) = System.err.println("${Instant.now().truncatedTo(ChronoUnit.SECONDS)} kp-daemon: $text")

    /** S4.27 T3: a mark of the monotonic clock, from which [took] says how long something took. */
    fun mark(): Long = System.nanoTime()

    /** The seconds since [mark], to a tenth, as a journal line writes them: for the people who read the journal, and nothing else. */
    fun took(mark: Long): String = "%.1f".format(java.util.Locale.ROOT, (System.nanoTime() - mark) / 1e9)
}
