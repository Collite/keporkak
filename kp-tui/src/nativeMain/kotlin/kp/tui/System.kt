package kp.tui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.errno
import platform.posix.read

// What the C file does, under names of this module: an interop's bindings are one target's, so each target has them once more.

/** Asks the system that no other process of this user looks into this one: `prctl` on Linux, nothing on macOS. */
internal expect fun notDumpable()

/** From now on SIGINT, SIGTERM, SIGHUP, SIGWINCH and SIGCHLD are bytes, their numbers, to be read from the descriptor returned. */
internal expect fun wakeOnSignals(): Int

/** Waits until one of the [descriptors] has something to read or has ended, at most so many [milliseconds]: which. A signal ends the wait too. */
internal expect fun awaitAny(descriptors: IntArray, milliseconds: Int): BooleanArray

/** Of the [descriptors] those that have something to read or have ended, after at most so many [milliseconds]. */
internal fun woken(descriptors: List<Int>, milliseconds: Int): Set<Int> =
    awaitAny(descriptors.toIntArray(), milliseconds).let { ready -> descriptors.filterIndexed { at, _ -> ready[at] }.toSet() }

/** How many bytes there are to read; none when a wait has just said that there is something: that is the end. */
internal expect fun waiting(descriptor: Int): Int

/** A program that was started, by its number, and this program's ends of its pipes. It ends when [life] is closed. */
internal class Child(val number: Int, val input: Int, val output: Int, val errors: Int, val life: Int)

/** Starts the program of these [words] with no terminal; null when the system gives no process or no pipe. */
internal expect fun spawn(words: List<String>): Child?

/** The exit of a child that has ended, 128 and the signal's number when one ended it; null while it runs. */
internal expect fun ended(number: Int): Int?

/** Whether this program was started as a guard, with the pipe that says how long. */
internal expect fun isGuard(): Boolean

/** Runs the program of these [words] until it ends, or until whoever started this one is gone: its exit. */
internal expect fun guard(words: List<String>): Int

/** The path of this program's own file. */
internal expect fun ownPath(): String

/** The user's own folder for as long as he is signed in, when there is one that only he can read. */
internal expect fun userFolder(): String?

/** Milliseconds from some moment in the past; time in which the machine sleeps counts. */
internal expect fun uptime(): Long

/** The seconds this machine's clock is ahead of UTC at an instant, as its time zone has it. */
internal expect fun offsetAt(epochSeconds: Long): Int

/** What there is to read now, at most [most] bytes: empty when there is nothing yet, null at the end or when the reading fails. */
@OptIn(ExperimentalForeignApi::class)
internal fun bytesOf(descriptor: Int, most: Int = 65_536): ByteArray? {
    val buffer = ByteArray(most)
    val count = buffer.usePinned { read(descriptor, it.addressOf(0), buffer.size.convert()) }.toInt()
    if (count < 0 && (errno == EAGAIN || errno == EINTR)) return ByteArray(0)
    return if (count <= 0) null else buffer.copyOf(count)
}
