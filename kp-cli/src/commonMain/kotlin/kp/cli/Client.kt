package kp.cli

/**
 * The client's name and version, as `kp --client` prints them. The version moves when the client learns a command or a kind of
 * line, and at no other time (contracts.md §6, Amendment 127): 2 from S5.16, which taught it that `kp feed` and
 * `kp transcript --follow` end when its input ends; 3 from S5.7, which taught it `kp start` with no daemon answering, what a stop
 * leaves beside the socket, and that a line of a kind it does not know is an office newer than it.
 */
const val CLIENT = "kp-cli"
const val VERSION = "3"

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

    /** S5.7 T6: the text of the file at [path], or null when it cannot be read. */
    fun readFile(path: String): String? = null

    /** S5.7 T6: runs [words] — its command found on the PATH — with this process's input, output and errors; its exit, 127 when it cannot run. */
    fun run(words: List<String>): Int = 127

    /** S5.7 T6: waits [millis]. */
    fun pause(millis: Long) {}

    /** S5.7 T6: the name of the user [uid], or null for none. */
    fun userName(uid: Long): String? = null
}

/** S5.7 T6: how long `kp start` waits for the daemon it started to answer — tries, half a second apart, as `scripts/kp`. */
const val START_TRIES = 120
const val START_PAUSE_MILLIS = 500L

/** S5.7 T6: the exit when systemd did not start the service (the daemon's 3: what was typed was not done). */
const val NOT_STARTED = 3

/** S5.7 T10: what a client older than the office says, with the line to type, as `scripts/kp` says it. */
const val OLDER = "kp: this kp is older than the office: install it again — `just install` in the office's checkout prints the one " +
    "sudo line that puts the new kp in place"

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
        if (words == listOf("start")) return start(path, machine)
        machine.err((unanswered(path, failure.reason, machine) + "\n").encodeToByteArray())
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
                if (reply.older) {
                    machine.err("$OLDER\n".encodeToByteArray())
                    return NO_DAEMON
                }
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

/** S5.7 T6: a mark left beside the socket — `stopped.json`, `running.json` — as `scripts/kp` reads it: null for none, or one not of its form. */
class Mark(val at: String, val by: String?, val how: String?, val detail: String?)

fun mark(folder: String, name: String, machine: Machine): Mark? {
    val text = machine.readFile(join(folder, name)) ?: return null
    val fields = try {
        kotlinx.serialization.json.Json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject
    } catch (failure: IllegalArgumentException) {
        null
    } ?: return null
    fun string(key: String): String? = (fields[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
    return Mark(string("at") ?: return null, string("by"), string("how"), string("detail"))
}

/** Python's `os.path.dirname`: all before the last slash, its trailing slashes dropped unless it is all slashes. */
fun dirname(path: String): String {
    val head = path.substring(0, path.lastIndexOf('/') + 1)
    return if (head.isNotEmpty() && head.any { it != '/' }) head.trimEnd('/') else head
}

/** The unit `kp start` starts: `$KP_UNIT`, else `keporkak.service`. */
fun unit(machine: Machine): String = machine.environment("KP_UNIT")?.takeIf { it.isNotEmpty() } ?: "keporkak.service"

/** S5.7 T6: what `kp` says when no daemon answers at [path] — the stop it left, a daemon that ended on its own, or no office — as `scripts/kp`. */
fun unanswered(path: String, reason: String, machine: Machine): String {
    val folder = dirname(path)
    mark(folder, "stopped.json", machine)?.let { stopped ->
        return "kp: the office is stopped since ${stopped.at} — ${stopped.how ?: "?"} by ${stopped.by ?: "?"}" +
            (stopped.detail?.takeIf { it.isNotEmpty() }?.let { ", $it" } ?: "") + "; sudo kp start starts it"
    }
    mark(folder, "running.json", machine)?.let { running ->
        return "kp: the office's daemon ended with no stop — it started at ${running.at} and crashed or was killed; " +
            "journalctl --user -u ${unit(machine)} says why, sudo kp start starts it"
    }
    return "kp: no daemon answers at $path ($reason) — start it with `just run`, or rehearse a walk with `just rehearse <walk>`"
}

/**
 * S5.7 T6: `kp start` with no daemon answering at [path] — the service started through systemd as the office user (`-M <user>@` under
 * sudo), then the socket awaited — as `scripts/kp` does it, line for line.
 */
fun start(path: String, machine: Machine): Int {
    val stopped = mark(dirname(path), "stopped.json", machine)
    val caller = callerUid(machine::environment, machine.uid)
    val command = if (machine.uid == 0L && caller != 0L) listOf("systemctl", "--user", "-M", "${machine.userName(caller) ?: caller}@", "start", unit(machine))
        else listOf("systemctl", "--user", "start", unit(machine))
    machine.out("starting the office: ${command.joinToString(" ")}\n".encodeToByteArray())
    val exit = machine.run(command)
    if (exit != 0) {
        machine.err("kp: systemctl exited $exit: the office is not started\n".encodeToByteArray())
        return NOT_STARTED
    }
    repeat(START_TRIES) {
        val link = try {
            machine.connect(path)
        } catch (failure: Unconnected) {
            machine.pause(START_PAUSE_MILLIS)
            return@repeat
        }
        link.close()
        val since = stopped?.let { " — it was stopped since ${it.at} (${it.how ?: "?"} by ${it.by ?: "?"}); its start records it" } ?: ""
        machine.out("the office answers again$since\n".encodeToByteArray())
        return 0
    }
    machine.err(("kp: ${unit(machine)} was started, but no daemon answers at $path after ${START_TRIES * START_PAUSE_MILLIS / 1000} s — " +
        "journalctl --user -u ${unit(machine)} says why\n").encodeToByteArray())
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
