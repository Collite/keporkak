package kp.cli

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.close
import platform.posix.errno
import platform.posix.read
import platform.posix.strerror
import platform.posix.write

/**
 * A Unix stream socket, connected in this process with the platform's own calls: the daemon reads the peer's credentials
 * from it, so no helper process stands between `sudo` and the socket (contracts.md §6).
 */
class UnixConnection(path: String) : Link {
    private val fd = connectUnix(path)

    override fun send(bytes: ByteArray): Boolean = writeAll(fd, bytes)

    @OptIn(ExperimentalForeignApi::class)
    override fun receive(buffer: ByteArray): Int? {
        while (true) {
            val count = buffer.usePinned { read(fd, it.addressOf(0), buffer.size.convert()) }
            if (count > 0) return count.toInt()
            if (count == 0L || errno != EINTR) return null
        }
    }

    override fun close() {
        close(fd)
    }
}

/**
 * A Unix stream socket connected to [path]: its descriptor. `sockaddr_un` is the platform's own — `platform.linux` on Linux,
 * `platform.posix` on macOS — so each target has its own. A path too long for `sun_path` is refused before any call, with
 * Python's words for it, "AF_UNIX path too long"; every other failure carries the system's `strerror`. Throws [Unconnected].
 */
internal expect fun connectUnix(path: String): Int

/** The system's own words for the last failure, as Python's `OSError.strerror` gives them. */
@OptIn(ExperimentalForeignApi::class)
internal fun reason(): String = strerror(errno)?.toKString() ?: "error $errno"

/** Writes every byte of [bytes] to [fd]; false when the write fails (EPIPE when the reader went away). */
@OptIn(ExperimentalForeignApi::class)
fun writeAll(fd: Int, bytes: ByteArray): Boolean {
    var done = 0
    while (done < bytes.size) {
        val count = bytes.usePinned { write(fd, it.addressOf(done), (bytes.size - done).convert()) }
        if (count < 0) {
            if (errno == EINTR) continue
            return false
        }
        done += count.toInt()
    }
    return true
}
