package kp.ops

import java.nio.file.Path
import java.time.Duration

/**
 * A stage's roll as `gitops.roll` sees it (contracts.md §7 "For S4.2", Amendment 99): the stage, its live [target], what it
 * [rolls] — the list's `rolls:` — and the [pin] the `roll` message names; the GitOps [repository] the pool names for the target
 * — its name under `repos` — its [main] checkout and the [branch] a roll commits to; the detached [worktree] the recipe runs in,
 * the [tools] a seat finds first on its path, and the [limit] a run may take: the `roll` kind's `deadline` in the rules in force;
 * the office's [fence], null when it names none (Amendment 108).
 */
data class StageRoll(
    val stage: String, val target: String, val rolls: String, val pin: String, val repository: String, val main: Path, val branch: String,
    val worktree: Path, val tools: List<Path>, val limit: Duration, val fence: Fence? = null,
)

/**
 * A stage's revert as `gitops.revert` sees it (Amendment 99): the [commit] of the stage's last `gitops.roll` that ended `ok` —
 * null when none did — and the GitOps [repository], its [main] checkout, the [branch] and the detached [worktree] it is made in.
 */
data class StageRevert(val stage: String, val commit: String?, val repository: String, val main: Path, val branch: String, val worktree: Path)

/**
 * `gitops.roll` and `gitops.revert` (contracts.md §7 "For S4.2", Amendment 99), as the office user, with [git], each pushed as
 * `kp-merger` with a token [mint] gives for the GitOps repository — modelled on the project's push, but merging nothing in.
 * The main checkout fetches the branch — no file of it changes, and it is never checked out or reset; a detached worktree is
 * made at the branch's head; the worktree is removed whatever the result, and one an interrupted run left is removed first.
 * - A roll runs the repository's own recipe `just pin <target> <what rolls> <pin>` there through the one runner, [Recipe] —
 *   its session, the office user's [environment] without a token, its limit; what it changed is one commit that names the
 *   stage and the pin, pushed to the branch: `ok(sha)`, with the target, the pin, the repository and the branch the fact
 *   `live.rollout_complete` reads it by. `failed`: the recipe fails, ends past its limit or changes nothing; the push is
 *   refused — the branch moved, or a rule of the remote. The retry is QA's second `roll`.
 * - A revert is `git revert` of the stage's last roll that ended `ok`, pushed the same way: `ok(sha)`. No such roll: `ok`,
 *   saying there is nothing to revert, and nothing is fetched, made or pushed — so that QA can report a roll that never
 *   landed (`T-50`). A revert that conflicts: `failed`, and the branch is as it was.
 */
class GitOps(private val mint: (repository: String) -> Minted, private val git: GitCommand = GitCommand(), private val environment: Map<String, String> = System.getenv()) {
    fun roll(roll: StageRoll): Performed {
        val what = "just pin ${roll.target} ${roll.rolls} ${roll.pin}"
        return inWorktree(roll.repository, roll.main, roll.branch, roll.worktree) { worktree, reaching ->
            val ran = Recipe(environment, roll.fence).run(worktree.path, listOf(PIN, roll.target, roll.rolls, roll.pin), roll.tools, roll.limit, behind = Behind(checkout = roll.main))
            when {
                ran.refused != null -> return@inWorktree Performed.Failed("$what was not run in ${roll.worktree}: ${ran.refused}")
                ran.exit == null -> return@inWorktree Performed.Failed("$what did not end within ${roll.limit} in ${roll.worktree}: it and what it started were ended — ${ran.last}")
                ran.exit != 0 -> return@inWorktree Performed.Failed("$what exited ${ran.exit} in ${roll.worktree} — ${ran.last}")
            }
            val added = run(worktree, "add", "--all", ".")
            if (!added.ok) return@inWorktree Performed.Failed("git add in ${roll.worktree} failed: ${added.output.trim()}")
            if (run(worktree, "diff", "--cached", "--quiet").ok) return@inWorktree Performed.Failed("$what changed nothing in ${roll.worktree} — nothing to commit — ${ran.last}")
            val committed = run(worktree, "commit", "--quiet", "--message", "gitops: ${roll.stage} rolls ${roll.rolls} to ${roll.pin} on ${roll.target}")
            if (!committed.ok) return@inWorktree Performed.Failed("the roll's commit failed: ${committed.output.trim()}")
            pushed(worktree, roll.repository, roll.branch, reaching)?.let { return@inWorktree it }
            Performed.Ok(mapOf(SHA to head(worktree), TARGET to roll.target, PIN_FIELD to roll.pin, REPOSITORY to roll.repository, BRANCH to roll.branch))
        }
    }

    fun revert(revert: StageRevert): Performed {
        val commit = revert.commit ?: return nothingToRevert(revert.stage)
        return inWorktree(revert.repository, revert.main, revert.branch, revert.worktree) { worktree, reaching ->
            val reverted = run(worktree, "revert", "--no-edit", "--no-commit", commit)
            if (!reverted.ok) {
                val conflicted = git.read(worktree.path, "diff", "--name-only", "--diff-filter=U", main = worktree.main).orEmpty().lines().filter { it.isNotBlank() }
                run(worktree, "revert", "--abort")
                return@inWorktree Performed.Failed(
                    if (conflicted.isNotEmpty()) "the revert of $commit conflicts on ${revert.branch} of ${revert.repository}: ${conflicted.joinToString(", ")} — nothing was pushed"
                    else "the revert of $commit on ${revert.branch} of ${revert.repository} failed: ${reverted.output.trim()} — nothing was pushed",
                )
            }
            if (run(worktree, "diff", "--cached", "--quiet").ok) return@inWorktree Performed.Failed("the revert of $commit changes nothing on ${revert.branch} of ${revert.repository} — nothing was pushed")
            val committed = run(worktree, "commit", "--quiet", "--message", "gitops: ${revert.stage} reverts its roll ${commit.take(12)}\n\nThis reverts commit $commit.")
            if (!committed.ok) return@inWorktree Performed.Failed("the revert's commit failed: ${committed.output.trim()}")
            pushed(worktree, revert.repository, revert.branch, reaching)?.let { return@inWorktree it }
            Performed.Ok(mapOf(SHA to head(worktree), REVERTED to commit))
        }
    }

    /**
     * [work] in a detached worktree at [branch]'s head of the repository whose main checkout is [main], fetched with a token
     * minted for it; the worktree removed after, whatever the result, and one left before removed first.
     */
    private fun inWorktree(repository: String, main: Path, branch: String, at: Path, work: (DetachedWorktree, Map<String, String>) -> Performed): Performed {
        val worktree = DetachedWorktree(git, main, at, Merger.ISOLATED)
        worktree.removed()?.let { return Performed.Failed("the worktree an interrupted run left could not be removed: $it — nothing was run") }
        val url = git.read(main, "remote", "get-url", ORIGIN) ?: return Performed.Failed("the GitOps checkout $main has no remote $ORIGIN")
        val token = when (val minted = mint(ProjectPush.repository(url))) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed("no token for ${ProjectPush.repository(url)}: ${minted.reason}")
        }
        val reaching = Merger.reaching(url, token)
        // Only the branch's ref is fetched: no file of the main checkout changes, and it is never checked out or reset.
        val fetched = run(main, "fetch", "--quiet", ORIGIN, "+$HEADS$branch:$REMOTES$branch", more = reaching)
        if (!fetched.ok) return Performed.Failed("fetching $branch of $repository in $main failed: ${fetched.output.trim()}")
        worktree.add("$REMOTES$branch")?.let { return Performed.Failed("adding the worktree $at at $branch of $repository failed: $it") }
        val done = runCatching { work(worktree, reaching) }
        worktree.removed()?.let { return Performed.Failed("the worktree $at could not be removed after the run: $it") }
        return done.getOrElse { Performed.Failed("the run in $at failed: ${it.javaClass.simpleName}${it.message?.let { m -> ": $m" }.orEmpty()}") }
    }

    /** The worktree's head pushed to [branch]; null, or why not — a branch that moved is refused, and nothing is merged in. */
    private fun pushed(worktree: DetachedWorktree, repository: String, branch: String, reaching: Map<String, String>): Performed.Failed? {
        val pushed = run(worktree, "push", "--porcelain", ORIGIN, "HEAD:$HEADS$branch", more = reaching)
        return if (pushed.ok) null else Performed.Failed("the push to $branch of $repository was refused: ${pushed.output.trim()}")
    }

    private fun head(worktree: DetachedWorktree): String = git.read(worktree.path, "rev-parse", "HEAD", main = worktree.main).orEmpty()

    /** In [worktree]'s folder: its main checkout named, as the daemon made it (contracts.md §7 "For S4.31"). */
    private fun run(worktree: DetachedWorktree, vararg args: String, more: Map<String, String> = emptyMap()): Ran =
        git.run(worktree.path, *args, more = Merger.ISOLATED + more, main = worktree.main)

    private fun run(dir: Path, vararg args: String, more: Map<String, String> = emptyMap()): Ran = git.run(dir, *args, more = Merger.ISOLATED + more)

    companion object {
        /** A revert with no roll of [stage] that ended `ok` behind it: `ok`, saying so — nothing fetched, made or pushed. */
        fun nothingToRevert(stage: String): Performed = Performed.Ok(mapOf(REVERTED to "nothing to revert: no gitops.roll of $stage ended ok — nothing was pushed"))

        private const val ORIGIN = "origin"
        private const val HEADS = "refs/heads/"
        private const val REMOTES = "refs/remotes/origin/"
        /** The repository's own recipe a roll runs, `just pin` — the repository's word, not a kind the daemon judges. */
        private const val PIN = "pin"
        const val SHA = "sha"
        const val TARGET = "target"
        const val PIN_FIELD = "pin"
        const val REPOSITORY = "repository"
        const val BRANCH = "branch"
        const val REVERTED = "reverted"
    }
}
