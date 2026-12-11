package kp.daemon.seats

/**
 * What a robot's wake of a standing seat does now (contracts.md §2.2, Amendments 62, 71, 89): the seat prompted at once, the
 * wake kept for the seat's next idle, or the wake failed.
 */
internal enum class WakeNow {
    PROMPT, KEEP, FAIL;

    companion object {
        /**
         * The seat is prompted when it is not [opening], has a [session] and could be [claimed] — marked busy, which only an
         * idle seat can be. It is kept when it is opening — its start or re-seat being performed here — or has a session with
         * a turn in flight, or its re-seat or start is [seating] on the log (Amendment 71); and, until this daemon's start has
         * [startReported] the seats it found gone, when the log holds it [inUse] with no session yet: at a start, before its
         * re-seat is asked (Amendment 89, S4.18's run, finding 1). Otherwise — a retired seat, one the log does not hold
         * live, or one in use after the start's report with no re-seat in flight — it fails. [claimed], [seating] and [inUse]
         * are asked only as far as the answer needs them, in that order: [claimed] marks the seat busy.
         */
        fun of(opening: Boolean, session: Boolean, claimed: () -> Boolean, seating: () -> Boolean, inUse: () -> Boolean, startReported: Boolean): WakeNow = when {
            !opening && session && claimed() -> PROMPT
            opening || session || seating() -> KEEP
            !startReported && inUse() -> KEEP
            else -> FAIL
        }
    }
}
