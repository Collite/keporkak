package kp.cli

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.AF_UNIX
import platform.posix.EINTR
import platform.posix.SOCK_STREAM
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.read
import platform.posix.sockaddr_un
import platform.posix.socket
import platform.posix.strerror
import platform.posix.write

/** Why no connection was made: the system's own words for it, as Python's `OSError.strerror` gives them. */
class Unconnected(val reason: String) : Exception(reason)

/**
 * A Unix stream socket, connected in this process with the platform's own calls: the daemon reads the peer's credentials
 * from it, so no helper process stands between `sudo` and the socket (contracts.md §6).
 */
@OptIn(ExperimentalForeignApi::class)
class UnixConnection private constructor(private val fd: Int) {
    /** Writes every byte; false when the peer is gone. */
    fun send(bytes: ByteArray): Boolean = writeAll(fd, bytes)

    /** The next bytes the peer wrote, or null at the end of the connection. */
    fun receive(buffer: ByteArray): Int? {
        while (true) {
            val count = buffer.usePinned { read(fd, it.addressOf(0), buffer.size.convert()) }
            if (count > 0) return count.toInt()
            if (count == 0L) return null
            if (errno != EINTR) return null
        }
    }

    fun close() {
        close(fd)
    }

    companion object {
        /**
         * Connects to [path]. A path too long for `sun_path` is refused before any call, with Python's words for it,
         * "AF_UNIX path too long"; every other failure carries the system's `strerror`.
         */
        fun connect(path: String): UnixConnection = memScoped {
            val address = alloc<sockaddr_un>()
            // sun_path is what follows the family: 108 bytes on Linux (a 2-byte family), 104 on macOS (a length and a family).
            val room = sizeOf<sockaddr_un>().toInt() - 2
            val bytes = path.encodeToByteArray()
            if (bytes.size >= room) throw Unconnected("AF_UNIX path too long")
            val fd = socket(AF_UNIX, SOCK_STREAM, 0)
            if (fd < 0) throw Unconnected(reason())
            address.sun_family = AF_UNIX.convert()
            bytes.forEachIndexed { at, byte -> address.sun_path[at] = byte }
            address.sun_path[bytes.size] = 0
            if (connect(fd, address.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()) != 0) {
                val failed = reason()
                close(fd)
                throw Unconnected(failed)
            }
            UnixConnection(fd)
        }

        private fun reason(): String = strerror(errno)?.toKString() ?: "error $errno"
    }
}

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
