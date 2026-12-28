package kp.cli

/**
 * The client's name and version, as `kp --client` prints them. The version moves when the client learns a command or a kind of
 * line, and at no other time (contracts.md §6, Amendment 127): 2 from S5.16, which taught it that `kp feed` and
 * `kp transcript --follow` end when its input ends.
 */
const val CLIENT = "kp-cli"
const val VERSION = "2"

/** Exit 4: no daemon answers, or the connection ends without a code (contracts.md §6). */
const val NO_DAEMON = 4

/** Why no connection was made: the system's own words for it, as Python's `OSError.strerror` gives them. */
class Unconnected(val reason: String) : Exception(reason)

/** A connection to the daemon's socket. */
interface Link {
    /** Writes every byte; false when the peer is gone. */
    fun send(bytes: ByteArray): Boolean

    /** Reads into [buffer]: how many bytes came, or null at the end of the connection. */
    fun receive(buffer: ByteArray): Int?

    /** S5.16 T10: closes the writing side only — the daemon reads its end, ends a feed and answers `done`; what it sends is still read. */
    fun endInput() {}

    fun close()
}

/** What the client needs of the machine it runs on. */
interface Machine {
    /** The target the program was linked for: `linuxX64`, `macosArm64`, `jvm`. */
    val target: String
    val uid: Long
    val tty: Boolean

    fun environment(name: String): String?

    fun cwd(): String

    /** Connects in this process (the daemon reads the peer's credentials from the socket); throws [Unconnected]. */
    fun connect(path: String): Link

    /** Writes to standard output at once; false when its reader went away. */
    fun out(bytes: ByteArray): Boolean

    fun err(bytes: ByteArray)

    /**
     * S5.16 T10 (kb/contracts.md §3, §5): watches standard input from now on and, when it ends, ends [link]'s writing side
     * ([Link.endInput]) — the daemon ends the feed and answers `done`, so that the far side of a fallen ssh connection does not
     * live on. Asked of a feed and a followed transcript only; a machine that cannot watch does nothing.
     */
    fun watchInput(link: Link) {}
}

/** S5.16 T10: whether [words] ask for an answer that lives until `kp`'s input ends: `kp feed`, `kp transcript … --follow`. */
fun endsWithInput(words: List<String>): Boolean =
    words.firstOrNull() == "feed" || (words.firstOrNull() == "transcript" && "--follow" in words.drop(1))

/**
 * `kp` (contracts.md §6, Amendment 126), behaviour for behaviour what `scripts/kp` does: one request line, then each line
 * of the answer handled as it arrives — no buffer between the socket and the screen, so `kp inbox --follow` shows a line when
 * it comes. Returns the exit code: the daemon's; 4 when no daemon answers or the connection ends without one; 0 when the
 * reader of the output went away (`kp inbox | head`), saying nothing; 1 for a line that is no JSON object.
 * `kp --client` prints `kp-cli <version> <target>` and asks no daemon.
 */
fun client(words: List<String>, machine: Machine): Int {
    if (words.firstOrNull() == "--client") {
        machine.out("$CLIENT $VERSION ${machine.target}\n".encodeToByteArray())
        return 0
    }
    val path = socketPath(machine::environment, machine.uid)
    val link = try {
        machine.connect(path)
    } catch (failure: Unconnected) {
        machine.err(
            ("kp: no daemon answers at $path (${failure.reason}) — start it with `just run`, or rehearse a walk with " +
                "`just rehearse <walk>`\n").encodeToByteArray(),
        )
        return NO_DAEMON
    }
    try {
        if (!link.send((request(words, machine::cwd, machine.tty) + "\n").encodeToByteArray())) return 0
        if (endsWithInput(words)) machine.watchInput(link)
        val lines = Lines()
        val buffer = ByteArray(65536)
        while (true) {
            val count = link.receive(buffer)
            for (line in if (count == null) lines.end() else lines.add(buffer, count)) {
                val reply = answer(line)
                for (printed in reply.printed) if (!machine.out((printed + "\n").encodeToByteArray())) return 0
                reply.code?.let { return it }
            }
            if (count == null) break
        }
    } catch (failure: BadLine) {
        machine.err("kp: ${failure.message}\n".encodeToByteArray())
        return 1
    } finally {
        link.close()
    }
    machine.err("kp: the daemon closed the connection without an answer\n".encodeToByteArray())
    return NO_DAEMON
}

/** The bytes of a connection cut into lines at `\n`, each decoded as UTF-8 once it is whole; the last one also unended. */
class Lines {
    // The bytes of the line not yet ended: the first [size] of [pending], which doubles as a long line grows.
    private var pending = ByteArray(4096)
    private var size = 0

    fun add(bytes: ByteArray, count: Int): List<String> {
        val lines = ArrayList<String>()
        var start = 0
        for (at in 0 until count) {
            if (bytes[at] == NEWLINE) {
                keep(bytes, start, at)
                lines.add(take())
                start = at + 1
            }
        }
        keep(bytes, start, count)
        return lines
    }

    fun end(): List<String> = if (size == 0) emptyList() else listOf(take())

    private fun keep(bytes: ByteArray, from: Int, to: Int) {
        val needed = size + to - from
        if (needed > pending.size) pending = pending.copyOf(maxOf(needed, pending.size * 2))
        bytes.copyInto(pending, size, from, to)
        size = needed
    }

    private fun take(): String = try {
        pending.decodeToString(0, size, throwOnInvalidSequence = true)
    } catch (failure: CharacterCodingException) {
        throw BadLine("the daemon sent a line that is no UTF-8")
    } finally {
        size = 0
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
    }
}
