package kp.ops

import java.nio.file.Files
import java.nio.file.Path

/**
 * What a recipe's caller names behind the fence (contracts.md §7 "For S4.28", Amendment 108), beside the worktree it runs in,
 * which is written: the recipe's repository's main [checkout], read — a worktree's git folder is in it; the files it is
 * [handed] by path, read — the QA kubeconfig of the rollout's reading; and the folders it [written] into — the build's folder
 * under `next/`. An office without a fence reads none of it.
 */
data class Behind(val checkout: Path? = null, val handed: List<Path> = emptyList(), val written: List<Path> = emptyList())

/**
 * An office's fence (contracts.md §7 "For S4.28", §9, Amendment 108; D-281), as the one runner, [Recipe], puts a recipe behind
 * it: the office's `fence` — [reads] and [writes] — and its `seat_path`, [tools], each a path as the pool writes it, `~` the
 * office user's [home]; the user's [runtime] folder — its sockets — when it has one; and the [program] that makes the fence,
 * `bwrap`. **[arguments] is the one function that gives a recipe's fence**: every recipe the daemon runs for a repository goes
 * through it, and a seat's session is to be started through it (S4.29).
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
     */
    fun arguments(worktree: Path, behind: Behind = Behind()): List<String> = buildList {
        add("--ro-bind"); add("/"); add("/")
        add("--dev"); add("/dev")
        add("--proc"); add("/proc")
        add("--tmpfs"); add("/tmp")
        add("--tmpfs"); add(home.toString())
        runtime?.let { add("--tmpfs"); add(it.toString()) }
        (tools + reads).map(::resolved).forEach { add("--ro-bind-try"); add(it); add(it) }
        (listOfNotNull(behind.checkout) + behind.handed).map(Path::toString).forEach { add("--ro-bind"); add(it); add(it) }
        writes.map(::resolved).forEach { add("--bind-try"); add(it); add(it) }
        (listOf(worktree) + behind.written).map(Path::toString).forEach { add("--bind"); add(it); add(it) }
        add("--chdir"); add(worktree.toString())
        add("--unshare-pid")
        add("--die-with-parent")
        add("--")
    }

    /** [path] as the pool writes it, `~` the office user's [home]. */
    private fun resolved(path: String): String = if (path == "~" || path.startsWith("~/")) home.toString() + path.removePrefix("~") else path

    companion object {
        const val BWRAP = "bwrap"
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
