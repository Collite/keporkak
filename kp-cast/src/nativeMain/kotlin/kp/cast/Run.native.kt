package kp.cast

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import okio.Buffer
import platform.posix.EINTR
import platform.posix.FD_CLOEXEC
import platform.posix.F_SETFD
import platform.posix.POLLIN
import platform.posix._exit
import platform.posix.chdir
import platform.posix.close
import platform.posix.dup2
import platform.posix.errno
import platform.posix.execvp
import platform.posix.fcntl
import platform.posix.fork
import platform.posix.pipe
import platform.posix.pollfd
import platform.posix.read
import platform.posix.strerror
import platform.posix.waitpid
import platform.posix.write

/**
 * POSIX, the same on macOS and on Linux: three pipes — standard output, standard error, and one closed on `exec` that
 * carries the child's `errno` back when it cannot enter the folder or start the program — then `fork`, and in the child
 * `chdir`, `dup2` and `execvp` with the arguments as an array. Everything the child touches is made before the `fork`;
 * between `fork` and `exec` it calls only those, `write` and `_exit`. The parent reads both streams by `poll`, so neither
 * fills while the other is read, and waits for the child's status.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun runProgram(call: Call): Output = memScoped {
    val out = allocArray<IntVar>(2)
    val err = allocArray<IntVar>(2)
    val failed = allocArray<IntVar>(2)
    if (pipe(out) != 0 || pipe(err) != 0 || pipe(failed) != 0) throw Unstartable("no pipe: ${strerror(errno)?.toKString()}")
    fcntl(failed[1], F_SETFD, FD_CLOEXEC)
    val words = listOf(call.program) + call.arguments
    val argv = allocArray<CPointerVar<ByteVar>>(words.size + 1)
    words.forEachIndexed { at, word -> argv[at] = word.cstr.ptr }
    argv[words.size] = null
    val folder = call.folder.cstr.ptr
    val report = allocArray<IntVar>(2)

    val pid = fork()
    if (pid < 0) throw Unstartable("no fork: ${strerror(errno)?.toKString()}")
    if (pid == 0) {
        report[0] = 1
        if (chdir(folder) == 0) {
            report[0] = 2
            dup2(out[1], 1)
            dup2(err[1], 2)
            // KT-a S3.2 flag 9 (#235): both ends of each pipe copied onto the output closed, so the program started
            // holds its output once — as 1 and 2 — and no pipe end of the parent's beside them.
            close(out[0])
            close(err[0])
            if (out[1] != 1) close(out[1])
            if (err[1] != 2) close(err[1])
            close(failed[0])
            execvp(argv[0], argv)
        }
        report[1] = errno
        write(failed[1], report, 8.convert())
        _exit(127)
    }
    close(out[1])
    close(err[1])
    close(failed[1])

    // The child's report, or nothing when exec closed the pipe: the program has started.
    val heard = read(failed[0], report, 8.convert())
    close(failed[0])
    if (heard == 8L) {
        close(out[0])
        close(err[0])
        waitpid(pid, null, 0)
        val why = strerror(report[1])?.toKString()
        throw Unstartable(if (report[0] == 1) "cannot enter ${call.folder}: $why" else "$why: ${call.program}")
    }

    val streams = allocArray<pollfd>(2)
    streams[0].fd = out[0]
    streams[1].fd = err[0]
    val printed = listOf(Buffer(), Buffer())
    val chunk = ByteArray(64 * 1024)
    while (streams[0].fd >= 0 || streams[1].fd >= 0) {
        for (at in 0..1) {
            streams[at].events = POLLIN.convert()
            streams[at].revents = 0
        }
        if (pollBoth(streams) < 0) {
            if (errno == EINTR) continue
            throw Unstartable("poll: ${strerror(errno)?.toKString()}")
        }
        for (at in 0..1) {
            if (streams[at].fd < 0 || streams[at].revents.toInt() == 0) continue
            val count = chunk.usePinned { read(streams[at].fd, it.addressOf(0), chunk.size.convert()) }
            when {
                count > 0 -> printed[at].write(chunk, 0, count.toInt())
                count < 0 && errno == EINTR -> {}
                else -> {
                    close(streams[at].fd)
                    streams[at].fd = -1
                }
            }
        }
    }

    val status = allocArray<IntVar>(1)
    while (waitpid(pid, status, 0) < 0) {
        if (errno != EINTR) throw Unstartable("waitpid: ${strerror(errno)?.toKString()}")
    }
    val code = status[0]
    // POSIX's wait status, the same layout on Linux and macOS: the low seven bits a signal, else the exit in the next byte.
    val exit = if (code and 0x7f == 0) (code shr 8) and 0xff else 128 + (code and 0x7f)
    Output(printed[0].readByteArray(), printed[1].readByteArray(), exit)
}

/** `poll` of both streams with no timeout: its count's type, `nfds_t`, is 64 bits on Linux and 32 on macOS, so each has its own. */
@OptIn(ExperimentalForeignApi::class)
internal expect fun pollBoth(streams: CPointer<pollfd>): Int
