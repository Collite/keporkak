package kp.ops

import java.nio.file.Files
import java.nio.file.Path

/**
 * What a recipe's caller names behind the fence (contracts.md §7 "For S4.28", Amendment 108), beside the worktree it runs in,
 * which is written: the recipe's repository's main [checkout], read — a worktree's git folder is in it; the files it is
 * [handed] by path, read — the QA kubeconfig of the rollout's reading; and the folders it [written] into — the build's folder
 * under `next/`. An office without a fence reads none of it.
 *
 * A seat's session (contracts.md §7 "For S4.29", Amendment 109) is named by the same class, through the same [Fence.arguments]
 * — a seat is one more caller, not a second fence: the folders it [reads] beside the checkout — the project checkout,
 * Keporkak's checkout, the code repositories' checkouts; what it has [written] — its home, its scratch, the `.git` folder of
 * the repository whose worktree it works in, its own file and the folders of its own globs; what is shown read once more
 * over what is written, [kept] — the project's log and git folder when a glob's folder holds them; and whether the folder it
 * works in is written, [writesItsFolder] — not for a seat with no stage, which works in the project checkout.
 */
data class Behind(
    val checkout: Path? = null,
    val handed: List<Path> = emptyList(),
    val written: List<Path> = emptyList(),
    val reads: List<Path> = emptyList(),
    val kept: List<Path> = emptyList(),
    val writesItsFolder: Boolean = true,
    /**
     * S4.31 (Amendment 113): what is bound after [kept], in its order, each written (`true`) or read — a worktree's own git folder
     * written again inside a folder kept, and its pointers kept over it.
     */
    val over: List<Pair<Path, Boolean>> = emptyList(),
)

/**
 * An office's fence (contracts.md §7 "For S4.28", §9, Amendment 108; D-281), as the one runner, [Recipe], puts a recipe behind
 * it: the office's `fence` — [reads] and [writes] — and its `seat_path`, [tools], each a path as the pool writes it, `~` the
 * office user's [home]; the user's [runtime] folder — its sockets — when it has one; and the [program] that makes the fence,
 * `bwrap`. **[arguments] is the one function that gives a recipe's fence**: every recipe the daemon runs for a repository goes
 * through it, and so is every seat's session the daemon starts (S4.29, Amendment 109).
 */
data class Fence(
    val reads: List<String>,
    val writes: List<String>,
    val tools: List<String>,
    val home: Path,
    val runtime: Path?,
    val program: String = BWRAP,
) {
    /**
     * The arguments of [program], before the command it runs, for a recipe in [worktree] and what its caller names, [behind].
     * `bwrap` takes them in order, each later one over the earlier: the machine read-only; `/dev`, `/proc` and `/tmp` its own;
     * the home an empty folder of its own, written and gone at the end, and the runtime folder empty; then shown of them, read
     * — the folders of `seat_path`, what `reads` names, the checkout, what is handed — and then written — what `writes` names,
     * the worktree, what the caller names. A path of the pool's that is not there is not shown (`-try`): `just office-check`
     * says it; one the caller names must be there. A process space of its own, ended with the runner.
     *
     * A seat's session (S4.29) comes through here too, its [Behind] naming what a seat names: its folders read after the
     * checkout, [worktree] — its working directory — written only when [Behind.writesItsFolder], and what is [Behind.kept] shown
     * read again last, over what is written. A recipe's [Behind] names none of it, and its arguments are S4.28's to the byte.
     */
    fun arguments(worktree: Path, behind: Behind = Behind()): List<String> = buildList {
        add("--ro-bind"); add("/"); add("/")
        add("--dev"); add("/dev")
        add("--proc"); add("/proc")
        add("--tmpfs"); add("/tmp")
        add("--tmpfs"); add(home.toString())
        runtime?.let { add("--tmpfs"); add(it.toString()) }
        (tools + reads).map(::resolved).forEach { add("--ro-bind-try"); add(it); add(it) }
        (listOfNotNull(behind.checkout) + behind.reads + behind.handed).map(Path::toString).forEach { add("--ro-bind"); add(it); add(it) }
        writes.map(::resolved).forEach { add("--bind-try"); add(it); add(it) }
        (listOfNotNull(worktree.takeIf { behind.writesItsFolder }) + behind.written).map(Path::toString).forEach { add("--bind"); add(it); add(it) }
        behind.kept.map(Path::toString).forEach { add("--ro-bind"); add(it); add(it) }
        behind.over.forEach { (path, written) -> add(if (written) "--bind" else "--ro-bind"); add(path.toString()); add(path.toString()) }
        add("--chdir"); add(worktree.toString())
        add("--unshare-pid")
        add("--die-with-parent")
        add("--")
    }

    /**
     * Why a seat's session cannot start behind this fence, or null when it can (contracts.md §7 "For S4.29", Amendment 109:
     * never unfenced): [program] not on the [environment]'s `PATH`, or the fence of [arguments] — tried in [folder] with `true`
     * in it — not ending 0 within [PROBE], with `bwrap`'s own last lines. [command] is the session's command when it can: the
     * program found, the arguments, then [agent].
     */
    fun tried(arguments: List<String>, agent: List<String>, folder: Path, environment: Map<String, String>): Tried {
        val program = located(environment) ?: return Tried.Refused("the office names a fence and $program is not on the daemon's path")
        val output = Files.createTempFile("kp-seat-fence-", ".log")
        try {
            val process = try {
                ProcessBuilder(listOf(program) + arguments + "true").directory(folder.toFile()).redirectErrorStream(true)
                    .redirectOutput(output.toFile()).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
                    .apply { environment().clear(); environment().putAll(environment) }.start()
            } catch (error: java.io.IOException) {
                return Tried.Refused("the office names a fence and $program could not be started: ${error.message}")
            }
            val ended = process.waitFor(PROBE.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!ended) process.destroyForcibly().waitFor()
            val said = Files.readAllLines(output).map { it.trim() }.filter { it.isNotEmpty() }.takeLast(LINES).joinToString(" | ")
            return when {
                !ended -> Tried.Refused("the office names a fence and $program did not end within $PROBE with nothing in it")
                process.exitValue() != 0 -> Tried.Refused("the office names a fence and $program refused it, exit ${process.exitValue()}: $said")
                else -> Tried.Holds(listOf(program) + arguments + agent)
            }
        } finally {
            Files.deleteIfExists(output)
        }
    }

    /** What [tried] found: the fence holds, and the session's [command]; or it is [why] refused. */
    sealed interface Tried {
        data class Holds(val command: List<String>) : Tried
        data class Refused(val why: String) : Tried
    }

    /** [program] as it is started: itself when it names a folder, else the first of that name on the [environment]'s `PATH`. */
    private fun located(environment: Map<String, String>): String? =
        if ('/' in program) program.takeIf { Files.isExecutable(Path.of(it)) }
        else environment["PATH"].orEmpty().split(java.io.File.pathSeparator).filter { it.isNotEmpty() }.map { Path.of(it, program) }
            .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }?.toString()

    /** [path] as the pool writes it, `~` the office user's [home]. */
    private fun resolved(path: String): String = if (path == "~" || path.startsWith("~/")) home.toString() + path.removePrefix("~") else path

    companion object {
        const val BWRAP = "bwrap"
        /** How long the fence may take to show it holds, with nothing in it: as a recipe's. */
        private val PROBE: java.time.Duration = java.time.Duration.ofSeconds(30)
        private const val LINES = 12
        /** What a seat's session behind a fence is not given beside [ofTheSession] (Amendment 109): the runtime folder is empty there. */
        const val RUNTIME = "XDG_RUNTIME_DIR"

        /** A seat's environment behind a fence (Amendment 109): [environment] without what [ofTheSession] names and without [RUNTIME]. */
        fun forASeat(environment: Map<String, String>): Map<String, String> = environment.filterKeys { !ofTheSession(it) && it != RUNTIME }
        /** The variables of the office user's session that name a socket or an agent, which a recipe behind a fence is not given. */
        private val SESSION = setOf("DBUS_SESSION_BUS_ADDRESS", "DOCKER_HOST", "DISPLAY", "WAYLAND_DISPLAY", "XAUTHORITY")

        /**
         * The fence of an office's entry — its `fence`'s [reads] and [writes], its `seat_path` [tools] — for the office user whose
         * home is [home], with the runtime folder the [environment] names (`XDG_RUNTIME_DIR`) when it is there, else `/run/user/<the
         * home's owner>` when that is.
         */
        fun of(reads: List<String>, writes: List<String>, tools: List<String>, home: Path, environment: Map<String, String>, program: String = BWRAP): Fence {
            val named = environment["XDG_RUNTIME_DIR"]?.takeIf { it.startsWith("/") }?.let { Path.of(it) }
            val owners = runCatching { Path.of("/run/user/${Files.getAttribute(home, "unix:uid")}") }.getOrNull()
            return Fence(reads, writes, tools, home, listOfNotNull(named, owners).firstOrNull { Files.isDirectory(it) }, program)
        }

        /**
         * A variable not given to a recipe behind a fence, beside one that holds a token ([Recipe.holdsAToken]): one that names a
         * socket or an agent of the office user's session — its name holds `SOCK` or `AGENT` (`SSH_AUTH_SOCK`, `SSH_AGENT_PID`,
         * `GPG_AGENT_INFO`), or it is the session's bus, Docker's, or a display's.
         */
        fun ofTheSession(name: String): Boolean = name.uppercase().let { "SOCK" in it || "AGENT" in it || it in SESSION }
    }
}
