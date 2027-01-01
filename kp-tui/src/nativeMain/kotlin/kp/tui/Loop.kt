package kp.tui

import platform.posix.SIGHUP
import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.SIGWINCH

internal const val KEYBOARD = 0

/** The longest wait: a tick comes at least once a second. */
private const val SECOND = 1000

/**
 * The program on its terminal (project kb/architecture.md §2): one wait for the keyboard, the [signals] and every child. What
 * happens is an event for [update], what that gives is done here, and the screen is drawn once after all of it.
 */
internal class Loop(offices: List<String>, private val display: Display, private val children: Children, private val signals: Int) {
    private val began = uptime()
    private var state = started(offices, display.size, display::cut)

    /** The exit, once something has said that the program leaves. */
    private var exit: Int? = null

    /** Runs until the program leaves: its exit. */
    fun run(): Int {
        tick()
        while (true) {
            exit?.let { return it }
            display.draw(screen(state, state.size, state.cut, times(state, ::offsetAt)))
            val ready = woken(listOf(signals, KEYBOARD) + children.descriptors, SECOND)
            tick()
            if (signals in ready) signalled(bytesOf(signals) ?: ByteArray(0))
            children.heard(ready).forEach(::happens)
            if (KEYBOARD in ready) typed()
        }
    }

    private fun tick() = happens(Event.Tick(uptime() - began))

    private fun happens(event: Event) {
        val next = update(state, event)
        state = next.state
        next.effects.forEach(::carryOut)
    }

    private fun carryOut(effect: Effect) {
        if (effect is Effect.Leave) leave(effect.code)
        else children.does(effect, state.offices)?.let(::happens)
    }

    private fun signalled(numbers: ByteArray) {
        for (number in numbers) when (number.toInt()) {
            SIGWINCH -> { display.forget(); happens(Event.Sized(display.size)) }
            SIGINT -> leave(INTERRUPTED)
            SIGTERM, SIGHUP -> leave(0)
        }
    }

    /** One key: what is typed after it wakes the next wait. A keyboard that is ready with nothing to read is gone. */
    private fun typed() {
        if (waiting(KEYBOARD) <= 0) leave(0) else display.keys().forEach { happens(Event.Pressed(it)) }
    }

    /** The first that says so counts. */
    private fun leave(code: Int) { if (exit == null) exit = code }
}
