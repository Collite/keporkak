package kp.cast

import okio.FileSystem

/** The program's exits (kt/contracts.md §8). */
object Exit {
    /** It holds. */
    const val HOLDS = 0

    /** It does not, and each cause is named. */
    const val FAILS = 1

    /** It could not be read — a file, the cast's `form`, the history; and a command line the program cannot read. */
    const val UNREADABLE = 2
}

/**
 * The commands of kt/contracts.md §8, in its order. Each comes with its stage: `cast-check` with KT-a S1.1, `marks` with
 * S2.1, `ratify`, `reopen` and `grant` with S2.2, `gate` with S2.3, `cast-install` with S3.1: none is left not built.
 */
val COMMANDS: List<String> = listOf("cast-check", "artefact-check", "walk", "gate", "marks", "ratify", "reopen", "grant", "cast-install")

/**
 * The system's files, okio's `FileSystem.SYSTEM`: each platform has it, the common source set does not see it. Each
 * `main` hands it to [entry]; the default lets a spec that reads no cast call [entry] with its arguments alone.
 */
expect val systemFiles: FileSystem

/** What a run printed, one line each — on standard output, and on standard error — and the code it exits with. */
data class Ran(val printed: List<String>, val exit: Int, val errors: List<String> = emptyList())

/**
 * The program as a function of its arguments, the file system and the environment: each `main` hands it its own,
 * prints [Ran.printed] on standard output and [Ran.errors] on standard error, and exits with [Ran.exit]. With no command
 * it prints the commands and exits 2, with `--help` the same and 0; a command it does not know exits 2 and says which.
 * A spec gives an environment of its own and never reads the real one. A program a command starts is started by
 * [runProgram].
 */
fun entry(arguments: List<String>, files: FileSystem = systemFiles, environment: (String) -> String? = { null }): Ran =
    entry(arguments, files, environment, Runner(::runProgram))

/**
 * [entry] with [run], the one way a command starts a program (S1.3: `artefact-check`'s check command; S2.1: `git` for
 * `marks` and the project; S2.2: `git` for the marks written; S2.3: `git` for `gate`) — a spec's is a stand-in — and
 * [today], the day (UTC) a grant's line carries.
 */
fun entry(arguments: List<String>, files: FileSystem, environment: (String) -> String?, run: Runner, today: () -> String = ::utcToday): Ran {
    val command = arguments.firstOrNull() ?: return Ran(COMMANDS, Exit.UNREADABLE)
    return when (command) {
        "--help", "-h" -> Ran(COMMANDS, Exit.HOLDS)
        "cast-check" -> castCheck(arguments.drop(1), files, environment)
        "artefact-check" -> artefactCheck(arguments.drop(1), files, environment, run)
        "walk" -> walk(arguments.drop(1), files, environment)
        "gate" -> gate(arguments.drop(1), files, environment, run)
        "marks" -> marks(arguments.drop(1), files, environment, run)
        "ratify" -> ratify(arguments.drop(1), files, environment, run)
        "reopen" -> reopen(arguments.drop(1), files, environment, run)
        "grant" -> grant(arguments.drop(1), files, environment, run, today)
        "cast-install" -> castInstall(arguments.drop(1), files, environment)
        else -> Ran(listOf("kp-cast: '$command' is no command; the commands are ${COMMANDS.joinToString(", ")}"), Exit.UNREADABLE)
    }
}
