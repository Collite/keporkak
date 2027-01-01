package kp.tui

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CArrayPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kp.tui.glue.kp_clock
import kp.tui.glue.kp_ended
import kp.tui.glue.kp_folder
import kp.tui.glue.kp_guard
import kp.tui.glue.kp_is_guard
import kp.tui.glue.kp_not_dumpable
import kp.tui.glue.kp_offset
import kp.tui.glue.kp_poll
import kp.tui.glue.kp_self
import kp.tui.glue.kp_signals
import kp.tui.glue.kp_start
import kp.tui.glue.kp_waiting

// The C file's calls. The same text as the other target's: an interop's bindings are one target's, not nativeMain's.

private const val PATH = 4096

@OptIn(ExperimentalForeignApi::class)
internal actual fun notDumpable() = kp_not_dumpable()

@OptIn(ExperimentalForeignApi::class)
internal actual fun wakeOnSignals(): Int = kp_signals().also { check(it >= 0) { "no pipe for the signals" } }

@OptIn(ExperimentalForeignApi::class)
internal actual fun awaitAny(descriptors: IntArray, milliseconds: Int): BooleanArray {
    val ready = UByteArray(descriptors.size)
    val failed = descriptors.usePinned { watched -> ready.usePinned { kp_poll(watched.addressOf(0), it.addressOf(0), descriptors.size, milliseconds) } }
    check(failed == 0) { "poll failed" }
    return BooleanArray(ready.size) { ready[it] != 0.toUByte() }
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun waiting(descriptor: Int): Int = kp_waiting(descriptor)

@OptIn(ExperimentalForeignApi::class)
internal actual fun spawn(words: List<String>): Child? = memScoped {
    val ends = allocArray<IntVar>(4)
    val number = kp_start(list(words), ends)
    if (number > 0) Child(number, ends[0], ends[1], ends[2], ends[3]) else null
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun ended(number: Int): Int? = kp_ended(number, 0).takeIf { it >= 0 }

@OptIn(ExperimentalForeignApi::class)
internal actual fun isGuard(): Boolean = kp_is_guard() != 0

@OptIn(ExperimentalForeignApi::class)
internal actual fun guard(words: List<String>): Int = memScoped { kp_guard(list(words)) }

/** The words as C has them: a list that ends with none. */
@OptIn(ExperimentalForeignApi::class)
private fun MemScope.list(words: List<String>): CArrayPointer<CPointerVar<ByteVar>> {
    val list = allocArray<CPointerVar<ByteVar>>(words.size + 1)
    words.forEachIndexed { at, word -> list[at] = word.cstr.getPointer(this) }
    list[words.size] = null
    return list
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun ownPath(): String = memScoped {
    val path = allocArray<ByteVar>(PATH)
    check(kp_self(path, PATH) == 0) { "this program's own path is not known" }
    path.toKString()
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun userFolder(): String? = memScoped {
    val path = allocArray<ByteVar>(PATH)
    if (kp_folder(path, PATH) == 0) path.toKString() else null
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun uptime(): Long = kp_clock()

@OptIn(ExperimentalForeignApi::class)
internal actual fun offsetAt(epochSeconds: Long): Int = kp_offset(epochSeconds)
