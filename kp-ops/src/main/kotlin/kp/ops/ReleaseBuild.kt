package kp.ops

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Duration

/**
 * A stage's release as `release.build` sees it (contracts.md §7, Amendment 97): the [main] checkout of its repository, the
 * release [worktree] — `<roots.worktrees>/<repository>-<stage>-release` — the [commit] of the stage's `git.merge` that
 * ended `ok`, null when none did, the [tools] a seat finds first on its path (`seat_path`), and the [limit] a run may take:
 * the `release` kind's `deadline` in the rules in force; the office's [fence], null when it names none (Amendment 108).
 */
data class StageRelease(val stage: String, val main: Path, val worktree: Path, val commit: String?, val tools: List<Path>, val limit: Duration, val fence: Fence? = null)

/**
 * `release.build` (contracts.md §7, Amendment 97), as the office user, with [git]: the main checkout fetches `origin` — no
 * file of it changes; a detached worktree is made at the merge's commit; there the recipe `just release` runs through the one
 * runner, [Recipe] (Amendment 98: its session, its environment, its limit) — the tools first on its path and the office
 * user's [environment] without a variable that holds a token. `ok(tag)`: it exits 0 and the last line of its output that
 * begins `tag: ` names the tag. `failed`, with the output's last lines: any other end, or a run longer than the limit — the
 * recipe and what it started, its whole session, are ended. The worktree is removed whatever the result; one an interrupted
 * run left there is removed before the build.
 */
class ReleaseBuild(private val git: GitCommand = GitCommand(), private val environment: Map<String, String> = System.getenv()) {
    fun perform(release: StageRelease): Performed {
        val commit = release.commit ?: return Performed.Failed("no git.merge of ${release.stage} ended ok: there is no commit to build — nothing was run")
        val worktree = DetachedWorktree(git, release.main, release.worktree)
        worktree.removed()?.let { return Performed.Failed("the release worktree an interrupted build left could not be removed: $it — nothing was run") }
        val fetched = git.run(release.main, "fetch", "--quiet", ORIGIN)
        if (!fetched.ok) return Performed.Failed("fetching $ORIGIN in ${release.main} failed: ${fetched.output}")
        worktree.add(commit)?.let { return Performed.Failed("adding the release worktree ${release.worktree} at $commit in ${release.main} failed: $it") }
        val built = runCatching { built(release) }
        worktree.removed()?.let { return Performed.Failed("the release worktree ${release.worktree} could not be removed after the build: $it") }
        return built.getOrElse { Performed.Failed("just release could not be run in ${release.worktree}: ${it.javaClass.simpleName}${it.message?.let { m -> ": $m" }.orEmpty()}") }
    }

    /** What is at the release worktree's path, as the journal says it after an interruption: only read. */
    fun describe(path: Path): String =
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) "nothing is at $path"
        else "$path is a release worktree an interrupted build left: the next build removes it before its own"

    /** The recipe's run in the worktree: its answer. */
    private fun built(release: StageRelease): Performed {
        val ran = Recipe(environment, release.fence).run(release.worktree, listOf(RECIPE), release.tools, release.limit, remember = TAG_LINE, behind = Behind(checkout = release.main))
        ran.refused?.let { return Performed.Failed("just release was not run in ${release.worktree}: $it") }
        val tag = ran.remembered?.removePrefix(TAG_LINE)?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            ran.exit == null -> Performed.Failed("just release did not end within ${release.limit} in ${release.worktree}: it and what it started were ended — ${ran.last}")
            ran.exit != 0 -> Performed.Failed("just release exited ${ran.exit} in ${release.worktree} — ${ran.last}")
            tag == null -> Performed.Failed("just release printed no line 'tag: <name>' in ${release.worktree} — ${ran.last}")
            else -> Performed.Ok(mapOf(TAG to tag))
        }
    }

    companion object {
        private const val ORIGIN = "origin"
        private const val RECIPE = "release"
        private const val TAG = "tag"
        private const val TAG_LINE = "tag: "

        /** A variable not passed on to the recipe: [Recipe.holdsAToken]. */
        fun holdsAToken(name: String, value: String): Boolean = Recipe.holdsAToken(name, value)
    }
}
