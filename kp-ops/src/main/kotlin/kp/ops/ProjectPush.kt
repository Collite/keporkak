package kp.ops

import java.nio.file.Files
import java.nio.file.Path

/**
 * `project.commit_push` (contracts.md §7, Amendment 36) on the project [checkout]: commits every changed path that is
 * not ignored, as `kp-merger`; fetches; merges the remote's branch in when it has moved — never a rebase, and never a
 * file of `mail/` rewritten: the log's writer holds those files open; pushes to the branch's upstream with a token
 * [mint] gives for that repository — over https when the remote is GitHub's, to any other remote as it is — handed
 * to `git` through its environment. A merge settles a conflict in a file of the office's own and takes a file named for a
 * side whole from it (Amendment 73); a conflict left is given up: `failed(conflict: <files>)`. After any failure the
 * checkout holds every change it held and no merge in progress. `ok` carries the pushed sha.
 *
 * A merge it finds in progress — one an earlier run was cut off in — is given up before anything is added or committed,
 * and [say], the journal, hears it: no conflict marker, and nothing of a half-made merge, is ever committed (Amendment 43;
 * Collite/keporkak#65, 1). It reads no configuration of the office user's or the system's, and its git runs no hook of the
 * checkout's (GitCommand): no hook, signing or credential of anyone's takes part.
 */
class ProjectPush(
    private val checkout: Path,
    private val mint: (repository: String) -> Minted,
    private val git: GitCommand = GitCommand(),
    /**
     * Whether a path of the checkout, as git names it, is one of the office's own files (contracts.md §7, Amendment 73): a
     * conflict in one is settled for the office's lines. None by default.
     */
    private val own: (String) -> Boolean = { false },
    private val say: (String) -> Unit = {},
) {
    /**
     * One commit, fetch, merge and push, the commit's message naming its [cause]. A merge takes each file of [office] whole
     * from the office's side and each of [origin] whole from origin's (Amendment 73), and settles a conflict left in a file
     * of the office's own ([own]); `ok` then names the settled files and origin's commit.
     */
    fun commitPush(cause: String, office: List<String> = emptyList(), origin: List<String> = emptyList()): Performed {
        refused()?.let { return Performed.Failed(it) }
        val branch = read("symbolic-ref", "--quiet", "--short", "HEAD") ?: return Performed.Failed("the project checkout ${checkout} is on no branch")
        if (inProgress()) {
            val given = run("merge", "--abort")
            if (!given.ok || inProgress()) return Performed.Failed("the project checkout $checkout has a merge in progress that could not be given up: ${given.output.trim()}")
            say("project.commit_push for $cause: the project checkout had a merge in progress — an earlier run's, cut off in it; it was given up before anything was added or committed")
        }
        val added = run("add", "--all", ".")
        if (!added.ok) return Performed.Failed("git add failed: ${added.output.trim()}")
        if (!run("diff", "--cached", "--quiet").ok) {
            val committed = run("commit", "--quiet", "--message", "$PROJECT$cause")
            if (!committed.ok) return Performed.Failed("the commit failed: ${committed.output.trim()}")
        }
        val upstream = when (val found = upstream(branch)) {
            is Found.Ok -> found.upstream
            is Found.Not -> return Performed.Failed(found.reason)
        }
        fetched(upstream)?.let { return Performed.Failed(it) }
        var told = emptyMap<String, String>()
        if (!run("merge-base", "--is-ancestor", upstream.ref, "HEAD").ok) {
            when (val merge = merged(upstream.ref, cause, office, origin)) {
                is Merge.Failed -> return merge.failed
                is Merge.Done -> told = merge.told
            }
        }
        val pushed = run("push", "--porcelain", upstream.remote, "HEAD:${upstream.merge}", more = upstream.reaching)
        if (!pushed.ok) return Performed.Failed("the push to ${upstream.remote} was refused: ${pushed.output.trim()}")
        return Performed.Ok(mapOf(SHA to (read("rev-parse", "HEAD") ?: "")) + told)
    }

    /**
     * The follow of origin (contracts.md §7, Amendment 73): fetches the checkout's upstream as [commitPush] does and, when the
     * checkout's head is an ancestor of origin's, fast-forwards it — never a merge, never a commit. Origin that moved in a
     * file of `mail/` is not followed, and a fast-forward git refuses leaves the checkout as it is. What it did, or why it
     * did nothing, is the journal's line; null when origin has not moved past the checkout — nothing to say.
     */
    fun follow(): String? {
        refused()?.let { return "$NOT_FOLLOWED: $it" }
        val branch = read("symbolic-ref", "--quiet", "--short", "HEAD") ?: return "$NOT_FOLLOWED: the project checkout $checkout is on no branch"
        if (inProgress()) return "$NOT_FOLLOWED: the project checkout $checkout has a merge in progress"
        val upstream = when (val found = upstream(branch)) {
            is Found.Ok -> found.upstream
            is Found.Not -> return "$NOT_FOLLOWED: ${found.reason}"
        }
        fetched(upstream)?.let { return "$NOT_FOLLOWED: $it — tried again at the next period" }
        if (run("merge-base", "--is-ancestor", upstream.ref, "HEAD").ok) return null
        val ahead = read("rev-parse", upstream.ref).orEmpty()
        if (!run("merge-base", "--is-ancestor", "HEAD", upstream.ref).ok) return "$NOT_FOLLOWED: the checkout holds commits ${upstream.ref} does not — the next push merges it"
        val theirs = read("diff", "--name-only", "HEAD", upstream.ref).orEmpty().lines().filter { it.isNotBlank() }
        theirs.filter { it.startsWith(MAIL) }.takeIf { it.isNotEmpty() }?.let { log ->
            return "$NOT_FOLLOWED: ${upstream.ref} moved in ${log.joinToString(", ")} — a file of the log, which no fast-forward rewrites"
        }
        val forward = run("merge", "--ff-only", "--quiet", upstream.ref)
        if (!forward.ok) return "$NOT_FOLLOWED: git refused the fast-forward to ${upstream.ref} $ahead, and nothing was touched: ${forward.output.trim()}"
        return "the project checkout followed ${upstream.ref} to $ahead: ${theirs.joinToString(", ")}"
    }

    /**
     * Of [ids] — messages' ids — those origin's log does not hold (S4.27, contracts.md §7 "For S4.27", Amendment 106): the
     * checkout's upstream fetched as [commitPush] fetches it, then each id looked for, as a whole word, in the files of `mail/`
     * at the upstream's head. Nothing of the checkout is touched. [Lacking.Failed] says why origin could not be read.
     */
    fun lacking(ids: Collection<String>): Lacking {
        if (ids.isEmpty()) return Lacking.Ok(emptySet())
        refused()?.let { return Lacking.Failed(it) }
        val branch = read("symbolic-ref", "--quiet", "--short", "HEAD") ?: return Lacking.Failed("the project checkout $checkout is on no branch")
        val upstream = when (val found = upstream(branch)) {
            is Found.Ok -> found.upstream
            is Found.Not -> return Lacking.Failed(found.reason)
        }
        fetched(upstream)?.let { return Lacking.Failed(it) }
        val patterns = ids.flatMap { listOf("-e", it) }.toTypedArray()
        val found = run("grep", "--no-color", "-h", "-o", "-w", "-F", *patterns, upstream.ref, "--", MAIL)
        // git grep: 0 something found, 1 nothing found; anything else is a failure to read, whatever it printed (#155) — never
        // "origin lacks it", so nothing is pushed for it.
        if (found.status !in FOUND_OR_NOT) return Lacking.Failed("origin's log could not be read: git grep ended ${found.status}${found.output.trim().takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()}")
        val held = found.output.lines().filter { it.isNotBlank() }.flatMap { line -> ids.filter { line.endsWith(it) } }.toSet()
        return Lacking.Ok(ids.toSet() - held)
    }

    /** What [lacking] found: the ids origin's log does not hold, or why origin could not be read. */
    sealed interface Lacking {
        data class Ok(val ids: Set<String>) : Lacking
        data class Failed(val reason: String) : Lacking
    }

    /**
     * What the project checkout holds of an operation interrupted, as the journal says it: read only, nothing touched —
     * a merge in progress, or none.
     */
    fun describe(): String {
        val inProgress = read("rev-parse", "--git-path", "MERGE_HEAD")?.let { checkout.resolve(it) }?.let(Files::exists) == true
        return if (inProgress) "the project checkout $checkout has a merge in progress" else "the project checkout $checkout has no merge in progress"
    }

    /** The checkout's upstream: its remote, its branch there, the ref fetched, and what git needs to reach it. */
    private class Upstream(val remote: String, val merge: String, val ref: String, val reaching: Map<String, String>)

    private sealed interface Found {
        class Ok(val upstream: Upstream) : Found
        class Not(val reason: String) : Found
    }

    /** [branch]'s upstream, with a token minted for its repository; why not, when it has none or no token is given. */
    private fun upstream(branch: String): Found {
        val remote = read("config", "branch.$branch.remote") ?: return Found.Not("the project checkout's branch $branch has no upstream")
        val merge = read("config", "branch.$branch.merge") ?: return Found.Not("the project checkout's branch $branch has no upstream")
        val url = read("remote", "get-url", remote) ?: return Found.Not("the project checkout has no remote $remote")
        val token = when (val minted = mint(repository(url))) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Found.Not("no token for ${repository(url)}: ${minted.reason}")
        }
        return Found.Ok(Upstream(remote, merge, "$remote/${merge.removePrefix(HEADS)}", Merger.reaching(url, token)))
    }

    /** Fetches [upstream]'s remote; null when it was fetched, else why not. */
    private fun fetched(upstream: Upstream): String? {
        val fetched = run("fetch", "--quiet", upstream.remote, more = upstream.reaching)
        return if (fetched.ok) null else "fetching ${upstream.remote} failed: ${fetched.output.trim()}"
    }

    /** A merge's end: committed, with what `ok` tells of it, or given up. */
    private sealed interface Merge {
        class Done(val told: Map<String, String>) : Merge
        class Failed(val failed: Performed.Failed) : Merge
    }

    /**
     * Merges [upstream] in, as a merge and never a rebase: given up when the remote moved in a file of `mail/` — merging
     * would rewrite a file the log's writer holds open — when a file [named] for the office's side or [origined] for origin's
     * is no file of the checkout or one of `mail/`, or when a conflict is left once each such file is taken whole from its
     * side and each conflicted file of the office's own is settled ([settle]). Given up, nothing of the merge is left in
     * progress.
     */
    private fun merged(upstream: String, cause: String, named: List<String>, origined: List<String>): Merge {
        val theirs = read("diff", "--name-only", "HEAD...$upstream").orEmpty().lines().filter { it.isNotBlank() }
        theirs.filter { it.startsWith(MAIL) }.takeIf { it.isNotEmpty() }?.let { log ->
            return Merge.Failed(Performed.Failed("$CONFLICT: the remote moved in ${log.joinToString(", ")} — a file of the log, which no merge rewrites"))
        }
        val message = "${PROJECT}merges $upstream — $cause"
        // The checkout holds nothing origin lacks: a fast-forward, as a merge of no commit of the office's own makes.
        if (run("merge-base", "--is-ancestor", "HEAD", upstream).ok) {
            val forward = run("merge", "--ff-only", "--quiet", upstream)
            return if (forward.ok) Merge.Done(emptyMap()) else Merge.Failed(Performed.Failed("the merge of $upstream was given up: ${forward.output.trim()}"))
        }
        // A named side is a file of the checkout, and never one of the log's (review-049 B1): each name is normalized as git
        // resolves a path — `./`, `<dir>/..` — and only that name reaches git; one that leaves the checkout, or lands under
        // `mail/` — a file the log's writer holds open — gives the merge up before anything is merged.
        fun files(names: List<String>): List<String> = names.map { Path.of(it).normalize().toString() }
        val office = files(named)
        val origin = files(origined)
        (named + origined).zip(office + origin).firstOrNull { (_, file) -> file.isEmpty() || Path.of(file).isAbsolute || file == ".." || file.startsWith("../") }?.let { (name, _) ->
            return Merge.Failed(Performed.Failed("the merge of $upstream was given up: $name names no file of the checkout"))
        }
        (office + origin).firstOrNull { it.startsWith(MAIL) || it == MAIL.trimEnd('/') }?.let { log ->
            return Merge.Failed(Performed.Failed("the merge of $upstream was given up: $log is a file of the log, of which no side is taken"))
        }
        val origins = read("rev-parse", upstream).orEmpty()
        val merging = run("merge", "--no-commit", "--no-ff", "--no-stat", upstream)
        if (!inProgress()) return Merge.Failed(Performed.Failed("the merge of $upstream was given up: ${merging.output.trim()}"))
        fun given(reason: String): Merge {
            run("merge", "--abort")
            return Merge.Failed(Performed.Failed(reason))
        }
        office.distinct().forEach { file -> if (!whole(file, HEAD)) return given("the merge of $upstream was given up: $file could not be taken from the office's side") }
        origin.distinct().forEach { file -> if (!whole(file, MERGE_HEAD)) return given("the merge of $upstream was given up: $file could not be taken from origin's side") }
        val settled = unmerged().filter(own).onEach { file -> if (!settle(file)) return given("the merge of $upstream was given up: $file could not be settled") }
        unmerged().takeIf { it.isNotEmpty() }?.let { left -> return given("$CONFLICT: ${left.joinToString(", ")}") }
        val told = buildMap {
            if (settled.isNotEmpty()) put(SETTLED, settled.joinToString(", "))
            if (settled.isNotEmpty() || office.isNotEmpty() || origin.isNotEmpty()) put(ORIGIN_COMMIT, origins)
        }
        val body = buildList {
            if (settled.isNotEmpty()) add("settled — where both changed the same lines the office's stand: ${settled.joinToString(", ")}")
            if (office.isNotEmpty()) add("taken whole from the office: ${office.distinct().joinToString(", ")}")
            if (origin.isNotEmpty()) add("taken whole from origin: ${origin.distinct().joinToString(", ")}")
            if (isNotEmpty()) add("origin's commit: $origins")
        }
        val committed = run("commit", "--quiet", "--message", if (body.isEmpty()) message else message + "\n\n" + body.joinToString("\n"))
        if (!committed.ok) return given("the merge of $upstream was given up: its commit failed: ${committed.output.trim()}")
        return Merge.Done(told)
    }

    /** The files a merge left in conflict. */
    private fun unmerged(): List<String> = read("diff", "--name-only", "--diff-filter=U").orEmpty().lines().filter { it.isNotBlank() }

    /**
     * [file] taken whole from [side] — `HEAD`, the office's, or `MERGE_HEAD`, origin's: its text there, or deleted where it has
     * none. The name is a file's, read literally: no glob or pathspec magic of git's reaches another file (review-049 B1).
     */
    private fun whole(file: String, side: String): Boolean =
        if (run("cat-file", "-e", "$side:$file").ok) run(LITERAL, "checkout", side, "--", file).ok
        else run(LITERAL, "rm", "--quiet", "--force", "--ignore-unmatch", "--", file).ok

    /**
     * [file], in conflict, settled for the office (contracts.md §7, Amendment 73): where both sides changed the same lines the
     * office's stand, and the rest is merged as git merges it; a file one side deleted keeps the office's state.
     */
    private fun settle(file: String): Boolean {
        val staged = read("ls-files", "--unmerged", "--", file).orEmpty().lines().filter { it.isNotBlank() }.map { it.substringAfter(' ').substringAfter(' ').substringBefore('\t') }.toSet()
        if (OURS !in staged || THEIRS !in staged) return whole(file, HEAD)
        val temps = read("checkout-index", "--stage=all", "--temp", "--", file)?.substringBefore('\t')?.split(' ') ?: return false
        val (base, ours, theirs) = temps.map { name -> name.takeIf { it != "." }?.let(checkout::resolve) }
        val empty = base ?: Files.createTempFile(checkout, ".merge_base_", "")
        try {
            // With --ours a merge leaves no conflict and exits 0; an error — a binary file, a side it cannot read — exits
            // otherwise, and the file is not settled: the merge is given up (S4.16 T8, Collite/keporkak#101).
            if (!run("merge-file", "--ours", "-L", "office", "-L", "base", "-L", "origin", ours.toString(), empty.toString(), theirs.toString()).ok) return false
            Files.copy(ours!!, checkout.resolve(file), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            listOfNotNull(empty, ours, theirs).forEach(Files::deleteIfExists)
        }
        return run("add", "--", file).ok
    }

    /**
     * Why the daemon's git does not run in the checkout — its second lock's one line, the key and the file and no value — before
     * anything runs and before a token is minted: an address not the pool's among them (contracts.md §7 "For S4.32", #177).
     */
    private fun refused(): String? = git.refused(checkout)

    private fun inProgress(): Boolean = read("rev-parse", "--git-path", "MERGE_HEAD")?.let { checkout.resolve(it) }?.let(Files::exists) == true

    private fun run(vararg args: String, more: Map<String, String> = emptyMap()): Ran = git.run(checkout, *args, more = Merger.ISOLATED + more)

    private fun read(vararg args: String): String? = run(*args).takeIf { it.ok }?.output?.trim()

    companion object {
        private const val PROJECT = "project: "
        private const val HEADS = "refs/heads/"
        private const val MAIL = "mail/"
        /** `git grep`'s two ends that read: something found, nothing found. */
        private val FOUND_OR_NOT = setOf(0, 1)
        private const val SHA = "sha"
        private const val CONFLICT = "conflict"
        private const val NOT_FOLLOWED = "the project checkout did not follow origin"
        private const val HEAD = "HEAD"
        /** git's option that reads every pathspec as a literal path: no glob, no `:(…)` magic. */
        private const val LITERAL = "--literal-pathspecs"
        private const val MERGE_HEAD = "MERGE_HEAD"
        /** The index's stages of a file in conflict: the office's, origin's. */
        private const val OURS = "2"
        private const val THEIRS = "3"
        /** What `ok` names of a merge (Amendment 73): the files settled for the office, and origin's commit. */
        const val SETTLED = "settled"
        const val ORIGIN_COMMIT = "origin_commit"

        /** The repository a remote's [url] names: its last part, without `.git` — `keporkak-project` for GitHub's. */
        fun repository(url: String): String = url.trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git")
    }
}
