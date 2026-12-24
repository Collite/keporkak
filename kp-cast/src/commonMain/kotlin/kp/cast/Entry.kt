package kp.cast

/** The program's exits (kt/contracts.md §8). */
object Exit {
    /** It holds. */
    const val HOLDS = 0

    /** It does not, and each cause is named. */
    const val FAILS = 1

    /** It could not be read — a file, the cast's `form`, the history; and a command line the program cannot read. */
    const val UNREADABLE = 2
}

/** The commands of kt/contracts.md §8, in its order. None is built yet (KT-a S0.1): each comes with its stage. */
val COMMANDS: List<String> = listOf("cast-check", "artefact-check", "walk", "gate", "marks", "ratify", "reopen", "grant")

/** What a run printed, one line each, and the code it exits with. */
data class Ran(val printed: List<String>, val exit: Int)

/**
 * The program as a function of its arguments: each `main` prints [Ran.printed] and exits with [Ran.exit]. With no
 * command it prints the commands and exits 2, with `--help` the same and 0; a command it does not know, or one of the
 * contract not built yet, exits 2 and says which.
 */
fun entry(arguments: List<String>): Ran {
    val command = arguments.firstOrNull() ?: return Ran(COMMANDS, Exit.UNREADABLE)
    return when (command) {
        "--help", "-h" -> Ran(COMMANDS, Exit.HOLDS)
        in COMMANDS -> Ran(listOf("kp-cast: $command is not built yet"), Exit.UNREADABLE)
        else -> Ran(listOf("kp-cast: '$command' is no command; the commands are ${COMMANDS.joinToString(", ")}"), Exit.UNREADABLE)
    }
}
