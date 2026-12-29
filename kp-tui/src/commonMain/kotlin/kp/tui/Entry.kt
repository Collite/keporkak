package kp.tui

/** The program's name and version, as `kp-tui --version` prints them. */
const val PROGRAM = "kp-tui"
const val VERSION = "1"

/** Exit 2: not a form of `kb/contracts.md` §8, or a form that cannot be served here. */
const val NOT_A_FORM = 2

/** Exit 130: Ctrl-C. */
const val INTERRUPTED = 130

/** The three forms of `kb/contracts.md` §8. */
val FORMS: String = """
    usage: kp-tui [<office>…]
           kp-tui --print <view> [<word>…] [<office>…]
           kp-tui --version
""".trimIndent() + "\n"

/** What a start of the program prints on each stream, and its exit; no [exit]: it stays open on the terminal. */
data class Entry(val out: String = "", val err: String = "", val exit: Int? = null)

/**
 * `kp-tui` given its [arguments] (`kb/contracts.md` §8), without touching the machine. [terminal] is asked only when the
 * form needs one: do the input and the output both stand on a terminal? [input], the lines of the standard input to its end, and
 * [offset], the seconds this machine's clock is ahead of UTC at an instant, only for `--print … -`.
 */
fun entry(
    arguments: List<String>, target: String, input: () -> List<String> = { emptyList() }, offset: (Long) -> Int = { 0 }, terminal: () -> Boolean,
): Entry = when {
    arguments == listOf("--version") -> Entry(out = "$PROGRAM $VERSION $target\n", exit = 0)
    arguments.size > 2 && arguments.first() == "--print" && arguments.last() == ON_INPUT && arguments.drop(1).dropLast(1).all { it.isName() } ->
        printed(arguments.drop(1).dropLast(1), input(), offset)
    arguments.firstOrNull() == "--print" && arguments.getOrNull(1).isName() ->
        Entry(err = "$PROGRAM: --print of an office is not built yet; with - as the last word it reads the frames of kp feed on its input\n", exit = NOT_A_FORM)
    !arguments.all { it.isName() } -> Entry(err = FORMS, exit = NOT_A_FORM)
    !terminal() -> Entry(err = "$PROGRAM: no terminal here: its input and its output must both be one\n", exit = NOT_A_FORM)
    else -> Entry(out = "$PROGRAM $VERSION: no screen is built yet; Enter or Ctrl-C leaves\n")
}

/** An office or a view is named by a word; one that begins with `-` would be an option, and there is no other. */
private fun String?.isName(): Boolean = !isNullOrEmpty() && !startsWith("-")

/**
 * How the program leaves on what was typed, or null to wait on: Ctrl-C as a byte, from a terminal that sends no signal for
 * it, is [INTERRUPTED]; Enter, or the end of the input ([typed] is empty), is 0. The first of them counts.
 */
fun leaves(typed: ByteArray): Int? {
    if (typed.isEmpty()) return 0
    return typed.asList().firstNotNullOfOrNull { byte ->
        when (byte.toInt()) {
            3 -> INTERRUPTED
            '\n'.code, '\r'.code -> 0
            else -> null
        }
    }
}
