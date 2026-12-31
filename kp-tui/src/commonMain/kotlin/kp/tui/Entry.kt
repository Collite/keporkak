package kp.tui

/** The program's name and version, as `kp-tui --version` prints them. */
const val PROGRAM = "kp-tui"
const val VERSION = "1"

/** Exit 2: not a form of `kb/contracts.md` §8, or a form that cannot be served here. */
const val NOT_A_FORM = 2

/** Exit 130: Ctrl-C. */
const val INTERRUPTED = 130

/** The three forms of `kb/contracts.md` §8, as KB D-22 has them. */
val FORMS: String = """
    usage: kp-tui [<office>…]
           kp-tui --print <view> [<word>…] [-- <office>…]
           kp-tui --version
""".trimIndent() + "\n"

/**
 * What a start of the program prints on each stream, and its exit. With no [exit] it goes on: with an office's view [print]ed, or on the
 * terminal with these [offices].
 */
data class Entry(val out: String = "", val err: String = "", val exit: Int? = null, val offices: List<String> = emptyList(), val print: Printed? = null)

/**
 * `kp-tui` given its [arguments] (`kb/contracts.md` §8), without touching the machine. [terminal] is asked only when the
 * form needs one: do the input and the output both stand on a terminal? [input], the lines of the standard input to its end, and
 * [offset], the seconds this machine's clock is ahead of UTC at an instant, only for `--print … -`.
 */
fun entry(
    arguments: List<String>, target: String, input: () -> List<String> = { emptyList() }, offset: (Long) -> Int = { 0 }, terminal: () -> Boolean,
): Entry = when {
    arguments == listOf("--version") -> Entry(out = "$PROGRAM $VERSION $target\n", exit = 0)
    arguments.firstOrNull() == "--print" -> asksFor(arguments.drop(1), input, offset)
    !arguments.all { it.isName() } -> Entry(err = FORMS, exit = NOT_A_FORM)
    !terminal() -> Entry(err = "$PROGRAM: no terminal here: its input and its output must both be one\n", exit = NOT_A_FORM)
    else -> Entry(offices = arguments.ifEmpty { listOf(HERE) })
}

/** The words before `--` are the view's, whatever they begin with; those after it name offices. With no `--` it is this machine's. */
private fun asksFor(said: List<String>, input: () -> List<String>, offset: (Long) -> Int): Entry {
    val at = said.indexOf("--")
    val words = if (at < 0) said else said.take(at)
    val offices = if (at < 0) emptyList() else said.drop(at + 1)
    return when {
        !words.firstOrNull().isName() || !offices.all { it.isName() } -> Entry(err = FORMS, exit = NOT_A_FORM)
        words.last() == ON_INPUT -> if (at < 0) printed(words.dropLast(1), input(), offset) else Entry(err = FORMS, exit = NOT_A_FORM)
        offices.size > 1 -> Entry(err = "$PROGRAM: --print of several offices is not built: name one after --\n", exit = NOT_A_FORM)
        !words.all(::sendable) -> Entry(err = "$PROGRAM: nothing is asked: a word holds a control character\n", exit = NOT_A_FORM)
        else -> Entry(print = Printed(words, offices.singleOrNull() ?: HERE))
    }
}

/** An office or a view is named by a word; one that begins with `-` would be an option, of this program's or of ssh's. */
private fun String?.isName(): Boolean = !isNullOrEmpty() && !startsWith("-")
