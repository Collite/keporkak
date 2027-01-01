package kp.cli

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cstr
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.cinterop.set
import platform.posix.EINTR
import platform.posix.O_RDONLY
import platform.posix.execvp
import platform.posix.fork
import platform.posix.getpwuid
import platform.posix.open
import platform.posix.usleep
import platform.posix.waitpid
import platform.posix.SHUT_WR
import platform.posix.close
import platform.posix.shutdown
import platform.posix.PATH_MAX
import platform.posix.errno
import platform.posix.read
import platform.posix.SIGINT
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix._exit
import platform.posix.getcwd
import platform.posix.getenv
import platform.posix.getuid
import platform.posix.isatty
import platform.posix.signal
import kotlin.experimental.ExperimentalNativeApi
import kotlin.system.exitProcess

/**
 * `kp`, the linked program (contracts.md §6, Amendment 126): [client] on this machine. As `scripts/kp`: Ctrl-C is exit 130
 * and nothing more; a reader that went away is no signal but a failed write, which the client answers with silence and 0.
 * It connects in the process `sudo` started — the daemon reads the peer's credentials from the socket.
 */
@OptIn(ExperimentalForeignApi::class)
fun main(arguments: Array<String>) {
    signal(SIGPIPE, SIG_IGN)
    signal(SIGINT, staticCFunction { _: Int -> _exit(130) })
    exitProcess(client(arguments.toList(), NativeMachine))
}

/** This machine, by its own calls; output written straight to its descriptor, line by line, with no buffer between. */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
object NativeMachine : Machine {
    override val target: String = when (Platform.osFamily) {
        OsFamily.LINUX -> "linux"
        OsFamily.MACOSX -> "macos"
        else -> Platform.osFamily.name.lowercase()
    } + when (Platform.cpuArchitecture) {
        CpuArchitecture.X64 -> "X64"
        CpuArchitecture.ARM64 -> "Arm64"
        else -> Platform.cpuArchitecture.name
    }
    override val uid: Long get() = getuid().toLong()
    override val tty: Boolean get() = isatty(1) == 1

    override fun environment(name: String): String? = getenv(name)?.toKString()

    override fun cwd(): String = memScoped {
        val buffer = allocArray<ByteVar>(PATH_MAX + 1)
        getcwd(buffer, (PATH_MAX + 1).toULong())?.toKString() ?: throw IllegalStateException("the working folder cannot be read")
    }

    override fun connect(path: String): Link = HalfClosing(path)

    override fun out(bytes: ByteArray): Boolean = writeAll(1, bytes)

    override fun err(bytes: ByteArray) {
        writeAll(2, bytes)
    }

    /**
     * S5.16 T10: a worker reads standard input and throws away what it reads; at its end — or a read that fails for any reason but
     * an interruption — it closes [link]'s writing side: the daemon reads the end, ends the feed and answers `done`, which the client
     * prints after all that came before it.
     */
    @OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
    override fun watchInput(link: Link) {
        kotlin.native.concurrent.Worker.start(name = "kp-input").executeAfter(0L) {
            memScoped {
                val buffer = allocArray<ByteVar>(INPUT_BUFFER)
                while (true) {
                    val count = read(0, buffer, INPUT_BUFFER.toULong())
                    if (count > 0) continue
                    if (count < 0 && errno == EINTR) continue
                    break
                }
            }
            link.endInput()
        }
    }

    /** S5.7 T6: the whole file, read with the platform's own calls; null when it cannot be opened or read, or is no UTF-8. */
    override fun readFile(path: String): String? {
        val fd = open(path, O_RDONLY)
        if (fd < 0) return null
        try {
            val bytes = ArrayList<Byte>()
            val buffer = ByteArray(INPUT_BUFFER)
            while (true) {
                val count = buffer.usePinned { read(fd, it.addressOf(0), buffer.size.convert()) }
                if (count < 0L && errno == EINTR) continue
                if (count < 0L) return null
                if (count == 0L) break
                for (at in 0 until count.toInt()) bytes.add(buffer[at])
            }
            return try {
                bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            } catch (failure: CharacterCodingException) {
                null
            }
        } finally {
            close(fd)
        }
    }

    /**
     * S5.7 T6: [words] run in a child — `fork`, then `execvp`, which finds the command on the PATH — with this process's input, output
     * and errors; its exit, as the shell gives it. A child that cannot run its command exits 127, as the shell's does.
     */
    override fun run(words: List<String>): Int = memScoped {
        val argv = allocArray<kotlinx.cinterop.CPointerVar<ByteVar>>(words.size + 1)
        words.forEachIndexed { at, word -> argv[at] = word.cstr.ptr }
        argv[words.size] = null
        val child = fork()
        if (child < 0) return@memScoped 127
        if (child == 0) {
            execvp(words.first(), argv)
            _exit(127)
        }
        val status = alloc<IntVar>()
        while (waitpid(child, status.ptr, 0) < 0) {
            if (errno != EINTR) return@memScoped 127
        }
        val raw = status.value
        if (raw and 0x7f == 0) (raw shr 8) and 0xff else 128 + (raw and 0x7f)
    }

    override fun pause(millis: Long) {
        usleep((millis * 1000).toUInt())
    }

    override fun userName(uid: Long): String? = getpwuid(uid.toUInt())?.pointed?.pw_name?.toKString()

    private const val INPUT_BUFFER = 4096
}

/**
 * S5.16 T10: the connection of the linked program — `UnixConnection`'s calls (Socket.native.kt), and one more, [endInput]: the
 * writing side shut down while the reading side reads on. Its own descriptor, which `UnixConnection` keeps to itself.
 */
@OptIn(ExperimentalForeignApi::class)
private class HalfClosing(path: String) : Link {
    private val fd = connectUnix(path)

    override fun send(bytes: ByteArray): Boolean = writeAll(fd, bytes)

    override fun receive(buffer: ByteArray): Int? {
        while (true) {
            val count = buffer.usePinned { read(fd, it.addressOf(0), buffer.size.convert()) }
            if (count > 0) return count.toInt()
            if (count == 0L || errno != EINTR) return null
        }
    }

    override fun endInput() {
        shutdown(fd, SHUT_WR)
    }

    override fun close() {
        close(fd)
    }
}
