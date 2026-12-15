@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package kp.ops

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * The office's new daemon as `office.build` builds it (KP/P4/S4.26; contracts.md §7, Amendment 104): the [main] checkout of
 * the office's own repository, the detached [worktree] it is built in, the [commit] of the stage's `git.merge` that ended
 * `ok` — null when none did — the [tools] a seat finds first on its path, the folder [next] the launchers built are kept in,
 * `<data home>/keporkak/next/`, and the [limit] a build may take; the office's [fence], null when it names none (Amendment 108):
 * behind it the build writes its worktree and [next].
 */
data class OfficeLauncher(val stage: String, val main: Path, val worktree: Path, val commit: String?, val tools: List<Path>, val next: Path, val limit: Duration = OfficeBuild.LIMIT, val fence: Fence? = null)

/**
 * `office.build` (Amendment 104), as the office user, with [git]: the main checkout fetches `origin` — no file of it changes;
 * a detached worktree is made at the merge's commit; there the repository's recipe `just launcher <folder>` builds the
 * daemon's launcher into a folder of [OfficeLauncher.next] through the one runner, [Recipe] (its session, an environment with
 * no token, its limit). `ok(sha)`: it exits 0 and the folder holds `bin/kp-daemon` — kept as `next/<sha>/`, and every other
 * launcher kept there before is removed. `failed`, with the build's last lines: any other end. The worktree is removed
 * whatever the result; one an interrupted build left, and its half-built folder, are removed before the build. Nothing in
 * force changes: the daemon that runs, its checkout and its install are as they were. **What it trusts:** the build is the
 * office user and can read what that user can, as a recipe is (Amendment 99).
 */
class OfficeBuild(private val git: GitCommand = GitCommand(), private val environment: Map<String, String> = System.getenv()) {
    fun perform(build: OfficeLauncher): Performed {
        val commit = build.commit ?: return Performed.Failed("no git.merge of ${build.stage} ended ok: there is no commit to build — nothing was run")
        val worktree = DetachedWorktree(git, build.main, build.worktree)
        val building = build.next.resolve("$BUILDING$commit")
        worktree.removed()?.let { return Performed.Failed("the worktree an interrupted build left could not be removed: $it — nothing was run") }
        removed(building)?.let { return Performed.Failed("the launcher an interrupted build left could not be removed: $it — nothing was run") }
        val fetched = git.run(build.main, "fetch", "--quiet", ORIGIN)
        if (!fetched.ok) return Performed.Failed("fetching $ORIGIN in ${build.main} failed: ${fetched.output}")
        worktree.add(commit)?.let { return Performed.Failed("adding the worktree ${build.worktree} at $commit in ${build.main} failed: $it") }
        val built = runCatching { built(build, building) }
        worktree.removed()?.let { removed(building); return Performed.Failed("the worktree ${build.worktree} could not be removed after the build: $it") }
        val answer = built.getOrElse { Performed.Failed("just $RECIPE could not be run in ${build.worktree}: ${it.javaClass.simpleName}${it.message?.let { m -> ": $m" }.orEmpty()}") }
        if (answer is Performed.Failed) {
            removed(building)
            return answer
        }
        return kept(build, building, commit)
    }

    /** What is at the worktree's path, as the journal says it after an interruption: only read. */
    fun describe(path: Path): String =
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) "nothing is at $path"
        else "$path is a worktree an interrupted office.build left: the next build removes it before its own"

    /** The recipe's run in the worktree, into [building]: null — it built a launcher there — else its failure. */
    private fun built(build: OfficeLauncher, building: Path): Performed {
        Files.createDirectories(build.next)
        val ran = Recipe(environment, build.fence).run(build.worktree, listOf(RECIPE, building.toString()), build.tools, build.limit, behind = Behind(checkout = build.main, written = listOf(build.next)))
        return when {
            ran.refused != null -> Performed.Failed("just $RECIPE was not run in ${build.worktree}: ${ran.refused}")
            ran.exit == null -> Performed.Failed("just $RECIPE did not end within ${build.limit} in ${build.worktree}: it and what it started were ended — ${ran.last}")
            ran.exit != 0 -> Performed.Failed("just $RECIPE exited ${ran.exit} in ${build.worktree} — ${ran.last}")
            !Files.isRegularFile(building.resolve(LAUNCHER)) -> Performed.Failed("just $RECIPE ended 0 and left no $LAUNCHER in $building — ${ran.last}")
            else -> Performed.Ok()
        }
    }

    /** The launcher built kept as `next/<commit>/`, and every other entry of `next/` removed. */
    private fun kept(build: OfficeLauncher, building: Path, commit: String): Performed {
        val kept = build.next.resolve(commit)
        removed(kept)?.let { return Performed.Failed("the launcher kept before for $commit could not be replaced: $it") }
        runCatching { Files.move(building, kept, StandardCopyOption.ATOMIC_MOVE) }.onFailure { return Performed.Failed("the launcher built could not be kept as $kept: ${it.message}") }
        val older = build.next.listDirectoryEntries().filter { it.name != commit }.mapNotNull(::removed)
        if (older.isNotEmpty()) return Performed.Failed("the launcher of $commit is kept as $kept, but an older one could not be removed: ${older.joinToString("; ")}")
        return Performed.Ok(mapOf(SHA to commit))
    }

    /** [path] removed, whatever it is; null when it is gone, else why not. */
    private fun removed(path: Path): String? {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        return runCatching { if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) path.deleteRecursively() else Files.delete(path) }.exceptionOrNull()?.let { "$path: ${it.message}" }
    }

    companion object {
        private const val ORIGIN = "origin"
        /** The repository's recipe that builds the daemon's launcher into the folder it is given (the justfile's `launcher`). */
        private const val RECIPE = "launcher"
        private const val LAUNCHER = "bin/kp-daemon"
        private const val SHA = "sha"
        /** The folder a build writes, under `next/`, until it is kept as `next/<sha>/`. */
        private const val BUILDING = ".building-"
        /** How long a build may take: Gradle builds the daemon's distribution in a fresh worktree, its specs not run. */
        val LIMIT: Duration = Duration.ofMinutes(30)
    }
}
