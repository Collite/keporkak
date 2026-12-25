package kp.cast

/** A program to start: its path, its arguments, each handed over as it is — no shell, no command line joined — and its working folder. */
data class Call(val program: String, val arguments: List<String>, val folder: String)

/** What a program printed on standard output and on standard error, as bytes — a NUL among them is kept — and its exit code. */
class Output(val out: ByteArray, val err: ByteArray, val exit: Int)

/** A program that could not be started: not there, not executable, or the system refused it. */
class Unstartable(message: String) : Exception(message)

/** Starts a [Call] and waits for its end: each `main` hands [runProgram]; a spec, a stand-in. */
fun interface Runner {
    operator fun invoke(call: Call): Output
}

/**
 * Runs [call] and waits for it (architecture §3; the list's T6): what it printed on each stream and its exit code; one that
 * ended by a signal exits 128 plus the signal, as a shell says it. Its standard input is the program's own. Throws
 * [Unstartable] when it cannot be started. The JVM side is `ProcessBuilder`; the native side POSIX `fork` and `execvp`.
 */
expect fun runProgram(call: Call): Output

/** The last line of [bytes] read as UTF-8 that is not blank, or null. */
fun lastLine(bytes: ByteArray): String? = bytes.decodeToString().split("\n").map { it.trimEnd('\r') }.lastOrNull { it.isNotBlank() }
