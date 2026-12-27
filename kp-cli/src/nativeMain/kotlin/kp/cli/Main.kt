package kp.cli

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import platform.posix.PATH_MAX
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

    override fun connect(path: String): Link = UnixConnection(path)

    override fun out(bytes: ByteArray): Boolean = writeAll(1, bytes)

    override fun err(bytes: ByteArray) {
        writeAll(2, bytes)
    }
}
