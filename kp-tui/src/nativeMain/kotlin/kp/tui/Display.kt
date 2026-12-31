package kp.tui

import com.github.ajalt.mordant.input.KeyboardEvent
import com.github.ajalt.mordant.input.RawModeScope
import com.github.ajalt.mordant.input.enterRawMode
import com.github.ajalt.mordant.rendering.Whitespace
import com.github.ajalt.mordant.terminal.Terminal
import com.github.ajalt.mordant.widgets.Text
import kp.cli.NativeMachine
import kotlin.time.Duration

/** The terminal (project kb/architecture.md §4.3, §4.4): its other screen, its keys and its size, and a line cut by its cells. */
internal class Display(private val terminal: Terminal) {
    private var raw: RawModeScope? = null

    /** The lines that stand on it now, as they were written. */
    private var written: List<String> = emptyList()

    val size: Size get() = terminal.updateSize().let { Size(it.width, it.height) }

    /**
     * Every key comes at once and is not echoed, and the lines that were there are kept for [close]. A line that the terminal draws wider
     * than it was counted ends at the edge and does not run into the next one.
     */
    fun open() {
        raw = terminal.enterRawMode()
        write("$ESC[?1049h$ESC[?25l$ESC[?7l")
    }

    /** The terminal as it was found. It may be gone, and then nothing of this can be done. */
    fun close() {
        runCatching { write("$ESC[0m$ESC[?7h$ESC[?25h$ESC[?1049l") }
        runCatching { raw?.close() }
        raw = null
    }

    /** What is there is no longer known: the next drawing writes every line. */
    fun forget() {
        written = emptyList()
        write("$ESC[2J")
    }

    /** Writes the lines that changed; the cursor's row is shown reversed, and that is all the styling there is. */
    fun draw(drawn: Drawn) {
        val lines = drawn.lines.mapIndexed { at, line -> if (at == drawn.cursor) "$ESC[7m$line$ESC[0m" else line }
        // A line is emptied before it is written: after one that fills the width the terminal would take its last character away.
        val changes = (0 until maxOf(lines.size, written.size)).filter { lines.getOrNull(it) != written.getOrNull(it) }
            .joinToString("") { "$ESC[${it + 1};1H$ESC[2K" + lines.getOrNull(it).orEmpty() }
        if (changes.isNotEmpty()) write(changes)
        written = lines
    }

    private fun write(text: String) { NativeMachine.out(text.encodeToByteArray()) }

    /** The cells of each sign that was asked for: there are few, and the same ones stand on every screen. */
    private val widths = HashMap<String, Int>()

    /** The text as far as it fits into so many cells, as Mordant counts them: its own cut, `Viewport`, counts characters. */
    fun cut(text: String, cells: Int): String = cutBy(text, cells) { sign ->
        if (widths.size > SIGNS) widths.clear()
        // With a letter after it: a sign that may begin a joined one, as a woman does, is counted only when it is seen that it does not.
        widths.getOrPut(sign) { Text(sign + "x", whitespace = Whitespace.PRE).measure(terminal, cells).max - 1 }
    }

    /** The key that was typed, once there is something to read: two for Alt and a key, none for a byte that is no text or a key without a meaning. */
    fun keys(): List<Key> = runCatching { raw?.readKeyOrNull(Duration.ZERO) }.getOrNull()?.let(::keysOf).orEmpty()
}

private const val ESC = "\u001b"

/** So many signs are remembered at most. */
private const val SIGNS = 10_000

private fun keysOf(typed: KeyboardEvent): List<Key> {
    val key = when {
        typed.ctrl -> if (typed.key == "c") Key.CtrlC else null
        else -> when (typed.key) {
            "Enter" -> Key.Enter
            "Escape" -> Key.Esc
            "Backspace" -> Key.Typed("\u007f")
            "ArrowUp" -> Key.Up
            "ArrowDown" -> Key.Down
            "ArrowLeft" -> Key.Left
            "ArrowRight" -> Key.Right
            "PageUp" -> Key.PageUp
            "PageDown" -> Key.PageDown
            "End" -> Key.End
            // Every other name is longer than a character.
            else -> Key.Typed(typed.key).takeIf { typed.key.length == 1 || typed.key.length == 2 && typed.key[0].isHighSurrogate() }
        }
    }
    // Esc and a key that follows at once come as Alt and the key.
    return listOfNotNull(Key.Esc.takeIf { typed.alt && key != Key.Esc }, key)
}
