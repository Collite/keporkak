package kp.ops

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.readLines

/**
 * A stage's release as `release.build` sees it (contracts.md §7, Amendment 97): the [main] checkout of its repository, the
 * release [worktree] — `<roots.worktrees>/<repository>-<stage>-release` — the [commit] of the stage's `git.merge` that
 * ended `ok`, null when none did, the [tools] a seat finds first on its path (`seat_path`), and the [limit] a run may take:
 * the `release` kind's `deadline` in the rules in force.
 */
data class StageRelease(val stage: String, val main: Path, val worktree: Path, val commit: String?, val tools: List<Path>, val limit: Duration)

/**
 * `release.build` (contracts.md §7, Amendment 97), as the office user, with [git]: the main checkout fetches `origin` — no
 * file of it changes; a detached worktree is made at the merge's commit; there the recipe `just release` runs, with the
 * tools first on its path and the office user's [environment] without a variable that holds a token. `ok(tag)`: it exits 0
 * and the last line of its output that begins `tag: ` names the tag. `failed`, with the output's last lines: any other end,
 * or a run longer than the limit — the recipe and what it started, its whole session, are ended. The worktree is removed
 * whatever the result; one an interrupted run left there is removed before the build.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class ReleaseBuild(private val git: GitCommand = GitCommand(), private val environment: Map<String, String> = System.getenv()) {
    fun perform(release: StageRelease): Performed {
        val commit = release.commit ?: return Performed.Failed("no git.merge of ${release.stage} ended ok: there is no commit to build — nothing was run")
        removed(release)?.let { return Performed.Failed("the release worktree an interrupted build left could not be removed: $it — nothing was run") }
        val fetched = git.run(release.main, "fetch", "--quiet", ORIGIN)
        if (!fetched.ok) return Performed.Failed("fetching $ORIGIN in ${release.main} failed: ${fetched.output}")
        val added = git.run(release.main, "worktree", "add", "--quiet", "--detach", release.worktree.toString(), commit)
        if (!added.ok) {
            removed(release)
            return Performed.Failed("adding the release worktree ${release.worktree} at $commit in ${release.main} failed: ${added.output}")
        }
        val built = runCatching { built(release) }
        removed(release)?.let { return Performed.Failed("the release worktree ${release.worktree} could not be removed after the build: $it") }
        return built.getOrElse { Performed.Failed("just release could not be run in ${release.worktree}: ${it.javaClass.simpleName}${it.message?.let { m -> ": $m" }.orEmpty()}") }
    }

    /** What is at the release worktree's path, as the journal says it after an interruption: only read. */
    fun describe(path: Path): String =
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) "nothing is at $path"
        else "$path is a release worktree an interrupted build left: the next build removes it before its own"

    /** The recipe's run in the worktree: its answer. */
    private fun built(release: StageRelease): Performed {
        val output = Files.createTempFile("kp-release-", ".log")
        try {
            val ran = recipe(release, output.toFile())
            val lines = output.readLines().map { it.trimEnd() }
            val last = lines.filter { it.isNotBlank() }.takeLast(LAST_LINES).joinToString(" | ") { if (it.length > LINE) it.take(LINE) + "…" else it }
            val tag = lines.lastOrNull { it.startsWith(TAG_LINE) }?.removePrefix(TAG_LINE)?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                ran == null -> Performed.Failed("just release did not end within ${release.limit} in ${release.worktree}: it and what it started were ended — $last")
                ran != 0 -> Performed.Failed("just release exited $ran in ${release.worktree} — $last")
                tag == null -> Performed.Failed("just release printed no line 'tag: <name>' in ${release.worktree} — $last")
                else -> Performed.Ok(mapOf(TAG to tag))
            }
        } finally {
            output.deleteIfExists()
        }
    }

    /**
     * `just release` in the worktree, in a session of its own, its output into [output]: its exit status, or null when it
     * did not end within the limit. Whatever its end, every process left in its session — a daemon it started — is ended.
     */
    private fun recipe(release: StageRelease, output: File): Int? {
        val builder = ProcessBuilder(SETSID, "--wait", JUST, RECIPE).directory(release.worktree.toFile())
            .redirectErrorStream(true).redirectOutput(output).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        builder.environment().apply {
            clear()
            putAll(environment.filter { (name, value) -> !holdsAToken(name, value) })
            put("PATH", (release.tools.map(Path::toString) + listOfNotNull(environment["PATH"]?.takeIf { it.isNotEmpty() })).joinToString(File.pathSeparator))
        }
        val process = try {
            builder.start()
        } catch (error: java.io.IOException) {
            output.appendText("$SETSID could not be started: ${error.message}\n")
            return -1
        }
        val ended = process.waitFor(release.limit.toMillis(), TimeUnit.MILLISECONDS)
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
            all.forEach { runCatching { it.onExit().get(WAIT_SECONDS, TimeUnit.SECONDS) } }
        }
    }

    /** The worktree removed — listed by the main checkout or a folder left — and the list pruned: null, or why not. */
    private fun removed(release: StageRelease): String? {
        val path = release.worktree
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            git.run(release.main, "worktree", "remove", "--force", "--force", path.toString())
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) runCatching { path.deleteRecursively() }.onFailure { return "$path: ${it.message}" }
        }
        val pruned = git.run(release.main, "worktree", "prune")
        return if (pruned.ok) null else "pruning the worktrees of ${release.main} failed: ${pruned.output}"
    }

    companion object {
        private const val ORIGIN = "origin"
        private const val SETSID = "setsid"
        private const val JUST = "just"
        private const val RECIPE = "release"
        private const val TAG = "tag"
        private const val TAG_LINE = "tag: "
        /** How many of the output's last lines a failure names, and how long each may be. */
        private const val LAST_LINES = 12
        private const val LINE = 300
        private const val ROUNDS = 5
        private const val WAIT_SECONDS = 10L
        private val GITHUB_TOKEN = Regex("^(gh[pousr]_|github_pat_)")

        /** A variable not passed on to the recipe: one whose name says it holds a token, or whose value is a GitHub token. */
        fun holdsAToken(name: String, value: String): Boolean =
            "TOKEN" in name.uppercase() || name in setOf("GIT_ASKPASS", "SSH_ASKPASS") || GITHUB_TOKEN.containsMatchIn(value)

        /** The session of the process [pid], as `/proc/<pid>/stat` names it; null when it is gone. */
        private fun session(pid: Long): Long? = runCatching {
            Files.readString(Path.of("/proc/$pid/stat")).substringAfterLast(") ").split(' ')[3].toLong()
        }.getOrNull()
    }
}
