package kp.tui

import platform.posix.close

/** What a child was started for: an office's feed, one read of these [words], or a transcript whose lines are brought as they come. */
internal data class Errand(val office: Int, val words: List<String>, val kind: Kind) {
    enum class Kind { FEED, READ, TRANSCRIPT }
}

/** One of a child's two pipes: what it has brought and is no line yet. */
private class Pipe(val descriptor: Int) {
    private var rest = Rest()
    var open = true
        private set

    /** The lines of what there is to read now. */
    fun read(): Pieces {
        val bytes = bytesOf(descriptor)
        if (bytes == null) open = false
        return pieces(rest, bytes ?: ByteArray(0)).also { rest = it.rest }
    }

    /** Its last line, when nothing ended it. */
    fun end(): Pieces = pieces(rest, ByteArray(0), ended = true)
}

/** A child that runs, and what is remembered of its lines until it ends. */
private class Running(val errand: Errand, val child: Child) {
    val output = Pipe(child.output)
    val errors = Pipe(child.errors)
    val pipes = listOf(output, errors)

    /** A read's lines; the others' are events of their own. */
    val printed = ArrayList<String>()
    val complained = ArrayList<String>()

    /** The last line that said something, for the reason of a feed's end. */
    var last: String? = null
}

/** The words by which this program is started as a guard; what follows is the command it guards. No form of the usage: nobody types it. */
internal const val GUARD = "--guard"

/**
 * The programs that run for this one (project kb/architecture.md §2), each under a guard: this program once more, which ends it when
 * this one is gone, however it went.
 */
internal class Children {
    private val self = ownPath()
    private val folder = userFolder()
    private val running = ArrayList<Running>()

    /** Told to end, and not ended yet. */
    private val leaving = ArrayList<Int>()

    /** What a wait must watch: the pipes that are open. */
    val descriptors: List<Int> get() = running.flatMap { it.pipes }.filter { it.open }.map { it.descriptor }

    /** Starts this [command]; what it brings are the events of [errand]. False when the system gives no process. */
    private fun start(errand: Errand, command: List<String>): Boolean {
        val child = spawn(listOf(self, GUARD) + command) ?: return false
        running += Running(errand, child)
        return true
    }

    /** What the children whose pipes are [ready] have written, one reading of each pipe, and which of them have ended. */
    fun heard(ready: Set<Int>): List<Event> = buildList {
        leaving.removeAll { ended(it) != null }
        for (one in running.toList()) {
            for (pipe in one.pipes) if (pipe.open && pipe.descriptor in ready) heard(one, pipe, pipe.read())
            val code = ended(one.child.number) ?: continue
            for (pipe in one.pipes) {
                // What is still in it; no more than it holds, should somebody else keep it open and write on.
                repeat(DRAINS) { if (pipe.open && waiting(pipe.descriptor) > 0) heard(one, pipe, pipe.read()) }
                heard(one, pipe, pipe.end())
            }
            running -= one
            shut(one.child)
            add(over(one.errand, code, reason(code, one.last, one.complained.lastOrNull()), shownOf(code, one.printed, one.complained)))
        }
    }

    private fun MutableList<Event>.heard(one: Running, pipe: Pipe, pieces: Pieces) {
        if (pieces.tooLong) add(Event.TooLong(one.errand.office))
        when {
            pipe === one.errors -> {
                one.complained += pieces.lines.mapNotNull(::said)
                one.complained.subList(0, (one.complained.size - COMPLAINTS).coerceAtLeast(0)).clear()
            }
            one.errand.kind == Errand.Kind.READ -> one.printed += pieces.lines
            one.errand.kind == Errand.Kind.TRANSCRIPT -> pieces.lines.mapTo(this) { Event.Written(one.errand.office, one.errand.words, it) }
            else -> {
                pieces.lines.mapNotNull(::said).lastOrNull()?.let { one.last = it }
                pieces.lines.mapTo(this) { Event.Heard(one.errand.office, it) }
            }
        }
    }

    /** Ends those started for this office with these words, or all: their guards see it at once, and see to it. */
    fun end(only: Effect.End? = null) {
        val ends = running.filter { only == null || it.errand.office == only.office && it.errand.words == only.words }
        ends.forEach { shut(it.child); leaving += it.child.number }
        running -= ends.toSet()
    }

    /** Starts what [effect] asks of one of the [offices], or ends it. What comes of it is [heard]; at once only that nothing could be started. */
    fun does(effect: Effect, offices: List<Office>): Event? {
        val errand = when (effect) {
            is Effect.StartFeed -> Errand(effect.office, FEED_WORDS, Errand.Kind.FEED)
            is Effect.Run -> Errand(effect.office, effect.words, Errand.Kind.READ)
            is Effect.Ask -> Errand(effect.office, effect.words, Errand.Kind.READ)
            is Effect.Follow -> Errand(effect.office, effect.words, Errand.Kind.TRANSCRIPT)
            is Effect.End -> { end(effect); return null }
            is Effect.Leave -> return null
        }
        val command = command(offices[errand.office].word, errand.words, folder)
        if (command != null && start(errand, command)) return null
        return over(errand, NOT_STARTED, "this machine starts no more programs", listOf("this machine starts no more programs"))
    }

    private fun over(errand: Errand, code: Int, reason: String?, lines: List<String>): Event =
        if (errand.kind == Errand.Kind.FEED) Event.Ended(errand.office, code, reason) else Event.Brought(errand.office, errand.words, lines, code)

    private fun shut(child: Child) = listOf(child.life, child.input, child.output, child.errors).forEach { close(it) }
}

/** A pipe holds 64 KiB at most, which is one reading. */
private const val DRAINS = 4

/** An error stream is remembered by its last lines: a child that complains without end is not kept whole. */
private const val COMPLAINTS = 200
