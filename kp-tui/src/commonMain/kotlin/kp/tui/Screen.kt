package kp.tui

/** The lines to show, and which of them is the cursor's row. */
data class Drawn(val lines: List<String>, val cursor: Int?)

/** Cuts a text to a number of cells. Natively it is the terminal layer's; [plainCut] is the module's own. */
typealias Cut = (text: String, cells: Int) -> String

/** The screen of [state] at [size]; [times] has for each office the time its last head was made, as this machine's clock shows it. */
fun screen(state: State, size: Size, cut: Cut, times: List<String?>): Drawn = Drawn(emptyList(), null)

/** What [screen] is given of the time: [offset] says how many seconds this machine's clock is ahead of UTC at an instant. */
fun times(state: State, offset: (epochSeconds: Long) -> Int): List<String?> = emptyList()

val plainCut: Cut = { text, _ -> text }
