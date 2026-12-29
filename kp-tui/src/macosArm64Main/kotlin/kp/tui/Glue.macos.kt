package kp.tui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kp.tui.glue.kp_not_dumpable
import kp.tui.glue.kp_offset
import kp.tui.glue.kp_poll
import kp.tui.glue.kp_signals

// The C file's calls. The same text as the other target's: an interop's bindings are one target's, not nativeMain's.

@OptIn(ExperimentalForeignApi::class)
internal actual fun notDumpable() = kp_not_dumpable()

@OptIn(ExperimentalForeignApi::class)
internal actual fun wakeOnSignals(): Int = kp_signals().also { check(it >= 0) { "no pipe for the signals" } }

@OptIn(ExperimentalForeignApi::class)
internal actual fun awaitAny(descriptors: IntArray): BooleanArray {
    val ready = UByteArray(descriptors.size)
    val failed = descriptors.usePinned { watched -> ready.usePinned { kp_poll(watched.addressOf(0), it.addressOf(0), descriptors.size) } }
    check(failed == 0) { "poll failed" }
    return BooleanArray(ready.size) { ready[it] != 0.toUByte() }
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun offsetAt(epochSeconds: Long): Int = kp_offset(epochSeconds)
