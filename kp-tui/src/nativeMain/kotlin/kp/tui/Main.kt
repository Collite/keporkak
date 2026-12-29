package kp.tui

import com.github.ajalt.mordant.terminal.Terminal
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kp.cli.NativeMachine
import platform.posix.SIGINT
import platform.posix.read
import kotlin.system.exitProcess

/**
 * `kp-tui`, the linked program: [entry] on this machine. On a terminal it says its one line and waits; no raw mode and no
 * other screen yet, so the terminal is left as it was found.
 */
fun main(arguments: Array<String>) {
    notDumpable()
    val said = entry(arguments.toList(), NativeMachine.target, ::linesOfInput, ::offsetAt) { Terminal().terminalInfo.interactive }
    // Before the line is printed: whoever has read it may send a signal at once.
    val signals = if (said.exit == null) wakeOnSignals() else -1
    NativeMachine.err(said.err.encodeToByteArray())
    NativeMachine.out(said.out.encodeToByteArray())
    exitProcess(said.exit ?: waitToLeave(signals))
}

private const val KEYBOARD = 0

/** One `poll` over the keyboard and the signals' pipe, until one of them says how to leave. */
private fun waitToLeave(signals: Int): Int {
    while (true) {
        val (typed, signalled) = awaitAny(intArrayOf(signals, KEYBOARD)).let { it[1] to it[0] }
        if (signalled) return if (bytesOf(signals).any { it.toInt() == SIGINT }) INTERRUPTED else 0
        if (typed) leaves(bytesOf(KEYBOARD))?.let { return it }
    }
}

/** The standard input's lines, to its end. */
private fun linesOfInput(): List<String> {
    val chunks = generateSequence { bytesOf(KEYBOARD).takeIf { it.isNotEmpty() } }.toList()
    val all = ByteArray(chunks.sumOf { it.size })
    chunks.fold(0) { at, chunk -> chunk.copyInto(all, at); at + chunk.size }
    return all.decodeToString().lines()
}

/** What is there to read; empty at the end of the input, and when the terminal is gone. */
@OptIn(ExperimentalForeignApi::class)
private fun bytesOf(descriptor: Int): ByteArray {
    val buffer = ByteArray(4096)
    val count = buffer.usePinned { read(descriptor, it.addressOf(0), buffer.size.convert()) }
    return buffer.copyOf(maxOf(0, count.toInt()))
}

/** Asks the system that no other process of this user looks into this one: `prctl` on Linux, nothing on macOS. */
internal expect fun notDumpable()

/** From now on SIGINT and SIGTERM are bytes, their numbers, to be read from the descriptor returned. */
internal expect fun wakeOnSignals(): Int

/** Waits until one of the [descriptors] has something to read or has ended: which. All false when a signal woke it. */
internal expect fun awaitAny(descriptors: IntArray): BooleanArray

/** The seconds this machine's clock is ahead of UTC at an instant, as its time zone has it. */
internal expect fun offsetAt(epochSeconds: Long): Int
