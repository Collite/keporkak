package kp.ops

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively

/**
 * A recipe's end (contracts.md §7, Amendment 98): its exit status — null when it did not end within its limit, -1 when it
 * could not be started — the last [lines] of its output that are not blank, each with its trailing blanks cut — at most
 * [LAST_LINES], kept as they were read, never the whole output (S4.25, #141) — and the last line that begins with what the
 * caller asked to be [remembered] for, null when none did. [refused]: why a recipe on an office with a fence was not run at
 * all — `bwrap` not there, or refusing (Amendment 108): never unfenced; its exit is then -1.
 */
data class RecipeRan(val exit: Int?, val lines: List<String>, val remembered: String? = null, val refused: String? = null) {
    /** The output's last lines that are not blank, as a failure names them: each cut at 300 characters. */
    val last: String get() = lines.joinToString(" | ") { it.take(LINE) }

    companion object {
        /** How many of its output's last lines that are not blank a recipe's end keeps. */
        const val LAST_LINES = 12
        private const val LINE = 300
    }
}

/**
 * The one runner of a repository's recipe the daemon runs (contracts.md §7, Amendments 97 to 99) — `just release`, `just
 * pin`, `just verify-deploy`: `just <args>` in a folder, in a session of its own (`setsid --wait`), with nothing on its
 * input, a seat's tools first on its path, the office user's [environment] without a variable that holds a token
 * ([holdsAToken]) and with what the caller gives, for at most the limit it is handed. Whatever its end, every process of
 * its session — a daemon it started — is ended. On an office without a [fence] it is the office user and can read what that user
 * can (D-262): the clean environment keeps a token from it, and nothing more.
 *
 * On an office with a [fence] (contracts.md §7 "For S4.28", Amendment 108) the same command runs inside `bwrap`, given
 * [Fence.arguments]: the machine read-only, the office user's home and runtime folder hidden but for what is named, a process
 * space of its own that ends with the runner; its environment without a variable of the session's ([Fence.ofTheSession]). It
 * is **never run unfenced there**: the fence is tried first with `true` in it, and `bwrap` not there, or refusing, is
 * [RecipeRan.refused] — nothing is run.
 */
class Recipe(private val environment: Map<String, String> = System.getenv(), private val fence: Fence? = null) {
    /**
     * `just <args>` in [folder] with [tools] first on its path, [given] added to its environment, for at most [limit]. Its output
     * is read a line at a time, its last lines that are not blank kept as they are read (#141), and the last that begins with
     * [remember] — a release's `tag: ` line — kept beside them. Behind a fence, [folder] is the worktree, written, and [behind]
     * what the caller names. KP S5.11 T2: [keep], when named, receives the whole output once the recipe has ended — a run with
     * containers' report.
     */
    fun run(folder: Path, args: List<String>, tools: List<Path>, limit: Duration, given: Map<String, String> = emptyMap(), remember: String? = null, behind: Behind = Behind(), keep: Path? = null): RecipeRan {
        val fenced = fence?.let { fence ->
            val program = located(fence.program) ?: return refusal("the office names a fence and ${fence.program} is not on the daemon's path — nothing was run")
            listOf(program) + fence.arguments(folder, behind)
        }.orEmpty()
        if (fence != null) refused(folder, tools, given, fenced)?.let { return refusal(it) }
        val output = Files.createTempFile("kp-recipe-", ".log")
        try {
            val exit = ran(folder, fenced + listOf(SETSID, "--wait", JUST) + args, tools, limit, given, output.toFile())
            // A ring of the last lines that are not blank, each written over the oldest: what is kept is bounded as it is read.
            val ring = arrayOfNulls<String>(RecipeRan.LAST_LINES)
            var read = 0L
            var remembered: String? = null
            output.toFile().bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.map { it.trimEnd() }.forEach { line ->
                    if (remember != null && line.startsWith(remember)) remembered = line
                    if (line.isNotBlank()) ring[(read++ % ring.size).toInt()] = line
                }
            }
            val kept = ring.indices.mapNotNull { ring[((read + it) % ring.size).toInt()] }
            keep?.let { Files.copy(output, it, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
            return RecipeRan(exit, kept.toList(), remembered)
        } finally {
            output.deleteIfExists()
        }
    }

    private fun refusal(why: String) = RecipeRan(-1, listOf(why), refused = why)

    /** [program] as it is started: itself when it names a folder, else the first of that name on the [environment]'s `PATH`; null when none is. */
    private fun located(program: String): String? =
        if ('/' in program) program
        else environment["PATH"].orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() }.map { Path.of(it, program) }
            .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }?.toString()

    /**
     * Whether the fence holds before anything is run: [fenced] with `true` in it. Null when it ended 0; else why not — `bwrap` not
     * there, refusing with its own last lines, or not ending in [PROBE].
     */
    private fun refused(folder: Path, tools: List<Path>, given: Map<String, String>, fenced: List<String>): String? {
        val output = Files.createTempFile("kp-fence-", ".log")
        try {
            val builder = started(folder, fenced + TRUE, tools, given, output.toFile())
            val process = try {
                builder.start()
            } catch (error: java.io.IOException) {
                return "the office names a fence and ${fenced.first()} could not be started: ${error.message} — nothing was run"
            }
            val ended = process.waitFor(PROBE.toMillis(), TimeUnit.MILLISECONDS)
            ended(process)
            val said = output.toFile().readLines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(RecipeRan.LAST_LINES).joinToString(" | ")
            return when {
                !ended -> "the office names a fence and ${fenced.first()} did not end within $PROBE with nothing in it — nothing was run"
                process.exitValue() != 0 -> "the office names a fence and ${fenced.first()} refused it, exit ${process.exitValue()}: $said — nothing was run"
                else -> null
            }
        } finally {
            output.deleteIfExists()
        }
    }

    /** The process [command] would be, in [folder], with the environment a recipe is given: not started. */
    private fun started(folder: Path, command: List<String>, tools: List<Path>, given: Map<String, String>, output: File): ProcessBuilder {
        val builder = ProcessBuilder(command).directory(folder.toFile())
            .redirectErrorStream(true).redirectOutput(output).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        builder.environment().apply {
            clear()
            putAll(environment.filter { (name, value) -> !holdsAToken(name, value) && (fence == null || !Fence.ofTheSession(name)) })
            putAll(given)
            put("PATH", (tools.map(Path::toString) + listOfNotNull(environment["PATH"]?.takeIf { it.isNotEmpty() })).joinToString(File.pathSeparator))
        }
        return builder
    }

    private fun ran(folder: Path, command: List<String>, tools: List<Path>, limit: Duration, given: Map<String, String>, output: File): Int? {
        val builder = started(folder, command, tools, given, output)
        val process = try {
            builder.start()
        } catch (error: java.io.IOException) {
            output.appendText("${command.first()} could not be started: ${error.message}\n")
            return -1
        }
        val ended = process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)
        ended(process)
        return if (ended) process.exitValue() else null
    }

    /** Ends [process], what descends from it, and every process of its sessions: a daemon that outlived its shell among them. */
    private fun ended(process: Process) {
        repeat(ROUNDS) {
            // Never the daemon's own session: the recipe's is one `setsid` made for it.
            val sessions = (listOf(process.toHandle()) + process.descendants().toList()).filter { it.isAlive }.mapNotNull { session(it.pid()) }.toSet() + process.pid() -
                setOfNotNull(session(ProcessHandle.current().pid()))
            val members = ProcessHandle.allProcesses().filter { it.pid() != ProcessHandle.current().pid() && session(it.pid()) in sessions }.toList()
            val all = (members + process.descendants().toList() + process.toHandle()).filter { it.isAlive }
            if (all.isEmpty()) return
            all.forEach { it.destroyForcibly() }
            // A killed process ends: its exit is awaited, so that the next round sees what is left.
            all.forEach { runCatching { it.onExit().join() } }
        }
    }

    companion object {
        private const val SETSID = "setsid"
        private const val JUST = "just"
        private const val ROUNDS = 5
        private val TRUE = listOf("true")
        /** How long the fence may take to show it holds, with nothing in it. */
        private val PROBE: Duration = Duration.ofSeconds(30)
        private val GITHUB_TOKEN = Regex("^(gh[pousr]_|github_pat_)")

        /** A variable not passed on to a recipe: one whose name says it holds a token, or whose value is a GitHub token. */
        fun holdsAToken(name: String, value: String): Boolean =
            "TOKEN" in name.uppercase() || name in setOf("GIT_ASKPASS", "SSH_ASKPASS") || GITHUB_TOKEN.containsMatchIn(value)

        /** The session of the process [pid], as `/proc/<pid>/stat` names it; null when it is gone. */
        private fun session(pid: Long): Long? = runCatching {
            Files.readString(Path.of("/proc/$pid/stat")).substringAfterLast(") ").split(' ')[3].toLong()
        }.getOrNull()
    }
}

/**
 * A detached worktree a recipe runs in (contracts.md §7, Amendments 97 to 99): [path], of the repository whose main checkout
 * is [main], made at a commit and removed whatever the recipe's end — the release's, the roll's, the revert's, the rollout's.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class DetachedWorktree(private val git: GitCommand, val main: Path, val path: Path, private val more: Map<String, String> = emptyMap()) {
    /** The worktree added at [commit]; null, or why not — what an add left is removed. */
    fun add(commit: String): String? {
        val added = git.run(main, "worktree", "add", "--quiet", "--detach", path.toString(), commit, more = more)
        if (added.ok) return null
        removed()
        return added.output.trim()
    }

    /** The worktree removed — listed by the main checkout or a folder left — and the list pruned: null, or why not. */
    fun removed(): String? {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            git.run(main, "worktree", "remove", "--force", "--force", path.toString(), more = more)
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) runCatching { path.deleteRecursively() }.onFailure { return "$path: ${it.message}" }
        }
        val pruned = git.run(main, "worktree", "prune", more = more)
        return if (pruned.ok) null else "pruning the worktrees of $main failed: ${pruned.output}"
    }
}
