@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package kp.ops

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * The office's container engine (KP S5.11 T1; architecture.md §10.8; D-451): a second rootless engine of the office's user whose
 * root its wrapper builds anew, run by the user unit [unit], listening on [socket] — under the office user's home, which every
 * seat's fence hides. [home] is its folder: `<data home>/keporkak/engine`, the one office/systemd/kp-engine.service names.
 */
data class ContainerEngine(val home: Path, val unit: String = UNIT) {
    /** The engine's socket: what a run with containers is handed by path, and nothing else is. */
    val socket: Path get() = home.resolve("run/engine.sock")

    companion object {
        const val UNIT = "kp-engine.service"

        /** The engine of the office user whose home is [userHome] — the folder the unit names under `~/.local/share`. */
        fun of(userHome: Path): ContainerEngine = ContainerEngine(userHome.resolve(".local/share/keporkak/engine"))
    }
}

/**
 * What `tests.containers` runs (KP S5.11 T2; contracts.md §7 "For S5.11", Amendment 133): the [tests] a seat of QA named, at
 * [commit] of the repository whose main checkout is [main], in the detached [worktree]; its whole output kept as [report]. [tools]
 * come first on the recipe's path; [limit] bounds the run; [fence] is the office's — the run is never a seat's, and never
 * unfenced on an office that names one.
 */
data class ContainersAsked(
    val stage: String, val main: Path, val worktree: Path, val commit: String?, val tests: List<String>, val report: Path,
    val tools: List<Path>, val limit: Duration, val fence: Fence?,
)

/**
 * `tests.containers` (KP S5.11 T2; architecture.md §10.8), as the office user, outside every seat's fence: the office's engine
 * started when its socket is not there ([ContainerEngine.unit], through `systemctl --user`), waited for at most [UP]; a detached
 * worktree of the stage's repository at the commit asked; then `just spec <tests…>` in it, through the one runner, [Recipe] —
 * **behind a fence of its own**, the office's, which hides the home and with it the secrets folder and every other socket; the
 * engine's socket handed in by path ([Behind.handed]) and `DOCKER_HOST` naming it, the only thing of the engine the run gets. A
 * container sees what the engine's root binds and nothing of the office's (T1): not the worktree either — **a test gives a
 * container its files by copy**, and a bind of the worktree gives it an empty folder.
 *
 * `ok(outcome, exit, report)`: the specs ran — `outcome` `passed` when `just` ended 0, else `failed` — and `report` is the file
 * that holds their whole output. `failed`: they could not be run — no commit, an engine that did not come up, a worktree that
 * could not be made, a fence that refused, the limit passed — with why. The worktree is removed whatever the result.
 */
class ContainerRun(
    private val engine: ContainerEngine,
    private val git: GitCommand = GitCommand(),
    private val environment: Map<String, String> = System.getenv(),
    /** Starts the engine's unit; true when `systemctl --user start` ended 0. A spec gives its own. */
    private val start: (String) -> Boolean = { unit -> started(unit, environment) },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    fun perform(asked: ContainersAsked): Performed {
        val commit = asked.commit ?: return Performed.Failed("no commit is named for ${asked.stage}: there is nothing to run the tests at — nothing was run")
        if (asked.tests.isEmpty()) return Performed.Failed("no test is named: `just spec` would run none — nothing was run")
        up()?.let { return Performed.Failed("$it — nothing was run") }
        val worktree = DetachedWorktree(git, asked.main, asked.worktree)
        worktree.removed()?.let { return Performed.Failed("the worktree an interrupted run left could not be removed: $it — nothing was run") }
        return try {
            val fetched = git.run(asked.main, "fetch", "--quiet", ORIGIN)
            if (!fetched.ok) return Performed.Failed("fetching $ORIGIN in ${asked.main} failed: ${fetched.output.trim()} — nothing was run")
            worktree.add(commit)?.let { return Performed.Failed("adding the worktree ${asked.worktree} at $commit failed: $it — nothing was run") }
            Files.createDirectories(asked.report.parent)
            val ran = Recipe(environment, asked.fence).run(asked.worktree, listOf(SPEC) + asked.tests, asked.tools, asked.limit,
                given = mapOf(DOCKER_HOST to "unix://${engine.socket}"), behind = Behind(checkout = asked.main, handed = listOf(engine.socket)), keep = asked.report)
            when {
                ran.refused != null -> Performed.Failed("the fence refused the run: ${ran.refused}")
                ran.exit == null -> Performed.Failed("it did not end within ${asked.limit}: it and what it started were ended — ${ran.last} — report: ${asked.report}")
                else -> Performed.Ok(mapOf(OUTCOME to if (ran.exit == 0) PASSED else FAILED, EXIT to ran.exit.toString(), REPORT to asked.report.toString()))
            }
        } catch (thrown: Exception) {
            Performed.Failed("${thrown.javaClass.simpleName}${thrown.message?.let { ": $it" }.orEmpty()}")
        } finally {
            worktree.removed()
        }
    }

    /** Null when the engine's socket is there, or comes within [UP] of starting its unit; else why not. */
    private fun up(): String? {
        if (Files.exists(engine.socket)) return null
        if (!start(engine.unit)) return "the office's container engine is not up and `systemctl --user start ${engine.unit}` failed: its wrapper may not be installed (the Admin's root step)"
        var waited = 0L
        while (waited < UP.toMillis()) {
            if (Files.exists(engine.socket)) return null
            sleep(POLL)
            waited += POLL
        }
        return "the office's container engine was started and its socket ${engine.socket} did not come within $UP"
    }

    companion object {
        /** How long the engine may take to come up: it did in about a second in spike 1. */
        val UP: Duration = Duration.ofSeconds(60)
        private const val POLL = 250L
        private const val ORIGIN = "origin"
        /** What runs the named tests: the recipe a seat runs them with (D-482). */
        const val SPEC = "spec"
        const val DOCKER_HOST = "DOCKER_HOST"
        const val OUTCOME = "outcome"
        const val EXIT = "exit"
        const val REPORT = "report"
        const val PASSED = "passed"
        const val FAILED = "failed"

        /** `systemctl --user start <unit>` with [environment]; true when it ended 0 within a minute. */
        fun started(unit: String, environment: Map<String, String>): Boolean = runCatching {
            val process = ProcessBuilder("systemctl", "--user", "start", unit).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
                .apply { environment().clear(); environment().putAll(environment.filterKeys { !Recipe.holdsAToken(it, environment.getValue(it)) }) }.start()
            process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0
        }.getOrDefault(false)
    }
}
