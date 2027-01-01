package kp.tui

import com.github.ajalt.mordant.terminal.Terminal
import kp.cli.NativeMachine
import platform.posix.SIGHUP
import platform.posix.SIGINT
import platform.posix.SIGTERM
import kotlin.system.exitProcess

/** `kp-tui`, the linked program: [entry] on this machine, then the screen until it is left. */
fun main(arguments: Array<String>) {
    notDumpable()
    if (arguments.size > 1 && arguments[0] == GUARD && isGuard()) exitProcess(guard(arguments.drop(1)))
    val terminal by lazy { Terminal() }
    val said = entry(arguments.toList(), NativeMachine.target, ::linesOfInput, ::offsetAt) { terminal.terminalInfo.interactive }
    NativeMachine.err(said.err.encodeToByteArray())
    NativeMachine.out(said.out.encodeToByteArray())
    exitProcess(said.exit ?: said.print?.let(::printing) ?: onTerminal(said.offices, terminal))
}

/** `--print` of an office: [Printing] on this machine, until it is over or a signal ends it. */
private fun printing(printed: Printed): Int {
    val signals = wakeOnSignals()
    val children = Children()
    val offices = listOf(Office(printed.office))
    val began = uptime()
    var now = Printing(printed)
    fun happens(event: Event) {
        if (now.entry != null) return
        now = now.after(event, ::offsetAt)
        now.does.forEach { effect -> children.does(effect, offices)?.let(::happens) }
    }
    try {
        now.does.forEach { effect -> children.does(effect, offices)?.let(::happens) }
        while (now.entry == null) {
            val ready = woken(listOf(signals) + children.descriptors, TENTH)
            if (signals in ready) bytesOf(signals)?.firstOrNull { it.toInt() in ENDING }?.let { return if (it.toInt() == SIGINT) INTERRUPTED else 128 + it }
            happens(Event.Tick(uptime() - began))
            children.heard(ready).forEach(::happens)
        }
    } finally {
        children.end()
    }
    val entry = now.entry!!
    NativeMachine.err(entry.err.encodeToByteArray())
    NativeMachine.out(entry.out.encodeToByteArray())
    return entry.exit!!
}

private val ENDING = setOf(SIGINT, SIGTERM, SIGHUP)

/** While it waits for one office the clock is looked at so often, in milliseconds. */
private const val TENTH = 100

/** Every way out, an error too, ends the children first and then gives the terminal back. */
private fun onTerminal(offices: List<String>, terminal: Terminal): Int {
    // Before anything is changed: from here on a signal is a byte, and leaves by the same way.
    val signals = wakeOnSignals()
    val children = Children()
    val display = Display(terminal)
    try {
        display.open()
        return Loop(offices, display, children, signals).run()
    } finally {
        runCatching { children.end() }
        display.close()
    }
}

/** The standard input's lines, to its end. */
private fun linesOfInput(): List<String> {
    val chunks = generateSequence { bytesOf(KEYBOARD) }.toList()
    val all = ByteArray(chunks.sumOf { it.size })
    chunks.fold(0) { at, chunk -> chunk.copyInto(all, at); at + chunk.size }
    return all.decodeToString().lines()
}
