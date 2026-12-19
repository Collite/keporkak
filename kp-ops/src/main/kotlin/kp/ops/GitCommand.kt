package kp.ops

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Duration

/**
 * `git`, as its command line (architecture.md §6: no library for git): [executable], run with the office user's
 * environment and [environment] added — what a spec traces it with. A secret is handed to it through its
 * environment, never its arguments (contracts.md §4.4, Amendment 33): no variable that would print a request's
 * headers is passed on, and it never prompts. It runs no hook, in any checkout (Amendment 43): a hook of the checkout
 * would run with a token in its environment — its hooks' path is a place that holds none. A command that does not end
 * within [limit] is ended, and fails.
 *
 * **It obeys no file a seat could write (contracts.md §7 "For S4.31", Amendment 113), on every office.** Before a command
 * runs, the folder it runs in is judged, and a refusal is one line and nothing run: in a linked worktree its `.git` file and
 * `commondir` must lead to the git folder of the main checkout the caller names ([GitPointers]); the repository's local
 * configuration — the common `config`, the worktree's `config.worktree`, what they include — must hold only keys of [KEPT],
 * each read from a file inside that git folder, with `remote.origin.url` the address the pool names for the main checkout,
 * when [addresses] names one — or, for the project's, GitHub's in the organization [organizations] names (S4.32) — and a branch's `remote` `origin`; and its index must hold no nested repository, whose own
 * configuration git would read outside that folder. A refusal names the key and the file, never a value.
 */
class GitCommand(
    val executable: String = "git",
    private val environment: Map<String, String> = emptyMap(),
    private val limit: Duration = LIMIT,
    /** The addresses the pool names for a repository, by its main checkout: what its `remote.origin.url` may be. */
    private val addresses: () -> Map<Path, Set<String>> = { emptyMap() },
    /**
     * The GitHub organization the pool names, by the main checkout whose `remote.origin.url` must be GitHub's `<organization>/<name>`,
     * `<name>` the repository the address itself names — the project's (contracts.md §7 "For S4.32", Amendment 116; #177).
     */
    private val organizations: () -> Map<Path, String> = { emptyMap() },
    /** What happens to [run]'s folder after its check and before its command: nothing — a spec's seam for a seat writing at that moment. */
    private val between: (Path) -> Unit = {},
) {
    /**
     * `git -C <dir> <args>`, with [more] added to its environment — a secret among them, which nothing here prints. [main]: the
     * main checkout whose linked worktree [dir] is, as the daemon's own record names it; null when [dir] is no linked worktree.
     */
    fun run(dir: Path, vararg args: String, more: Map<String, String> = emptyMap(), main: Path? = null): Ran {
        val led = GitPointers.led(dir, main)
        // A linked worktree's index — the one a seat stages in — is judged and used as a copy of the daemon's own (Amendment 114,
        // review-071 B1 again): a gitlink staged after the check, with a `.gitmodules` that has git enter it, is not in what git reads.
        val index = (led as? GitPointers.Led.To)?.own?.let { Index.of(it.resolve(INDEX)) }
        try {
            refusal(dir, led, index?.copy)?.let { return Ran(REFUSED, it) }
            between(dir)
            // What a seat could write after the check holds nothing here (Amendment 114, review-071 F2): the common folder is the one
            // judged, named to git — a `commondir` written in the main checkout's git folder is not followed — and no nested repository is entered.
            val common = (led as? GitPointers.Led.To)?.common
            val ran = runOnce(listOf(executable, "-C", dir.toString(), "-c", "core.hooksPath=$NO_HOOKS") + NO_SUBMODULES + fetching(args), limit) { environment ->
                adjust(environment, more)
                common?.let { environment[COMMON_DIR] = it.toAbsolutePath().normalize().toString() }
                index?.let { environment[INDEX_FILE] = it.copy.toString() }
            }
            index?.back()
            return ran
        } finally {
            index?.close()
        }
    }

    /**
     * A copy of the index [real], in a folder of the daemon's own — a fenced seat's `/tmp` is its own — that git reads and writes
     * in its place. What the command wrote is put [back] as git puts an index, through `index.lock`, and only when the index is
     * as it was copied: a seat that staged meanwhile keeps what it staged, and the daemon's command's own index is lost.
     */
    private class Index(val real: Path, private val folder: Path, private val was: ByteArray?) : AutoCloseable {
        val copy: Path = folder.resolve(INDEX)

        fun back() {
            val now = runCatching { Files.readAllBytes(copy) }.getOrNull() ?: return
            if (was != null && now.contentEquals(was)) return
            val lock = real.resolveSibling("$INDEX.lock")
            runCatching { Files.write(lock, now, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE) }.getOrNull() ?: return
            var moved = false
            try {
                Files.setLastModifiedTime(lock, Files.getLastModifiedTime(copy))
                val current = runCatching { Files.readAllBytes(real) }.getOrNull()
                if ((current == null && was == null) || (current != null && was != null && current.contentEquals(was))) {
                    Files.move(lock, real, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    moved = true
                }
            } finally {
                // The lock is the daemon's until it is moved: once moved, a lock there is another git's.
                if (!moved) Files.deleteIfExists(lock)
            }
        }

        override fun close() {
            folder.toFile().deleteRecursively()
        }

        companion object {
            /**
             * The copy keeps the index's times: git takes an entry whose file was written in the second the index was as possibly
             * changed — racy — and a copy a second younger would have it trust the file's size and times (CI run 50464432195).
             */
            fun of(real: Path): Index {
                val folder = Files.createTempDirectory("kp-git-index-")
                val copy = folder.resolve(INDEX)
                val was = runCatching { Files.copy(real, copy, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES); Files.readAllBytes(copy) }.getOrNull()
                return Index(real, folder, was)
            }
        }
    }

    /** What `git -C <dir> <args>` printed when it succeeded; null when it failed. */
    fun read(dir: Path, vararg args: String, main: Path? = null): String? = run(dir, *args, main = main).takeIf { it.ok }?.output?.trim()

    /** Why the daemon's git does not run in [dir], one line that names a file and a key and no value; null when it may. */
    fun refused(dir: Path, main: Path? = null): String? = refusal(dir, GitPointers.led(dir, main), null)

    /** [index]: the index git reads in [dir] — the daemon's copy of a linked worktree's — or null, its own. */
    private fun refusal(dir: Path, led: GitPointers.Led, index: Path?): String? {
        val folders = when (led) {
            is GitPointers.Led.Refused -> return led.why
            is GitPointers.Led.None -> return null
            is GitPointers.Led.To -> led
        }
        val listed = runOnce(listOf(executable, "-C", dir.toString(), "config", "--list", "--show-scope", "--show-origin", "-z"), limit) { adjust(it, emptyMap()) }
        if (!listed.ok) return "$REFUSAL $dir: its configuration could not be read: ${listed.output.lineSequence().firstOrNull().orEmpty()}"
        val address = addresses().entries.firstOrNull { (checkout, _) -> same(checkout, folders.main) }?.value
        val organization = organizations().entries.firstOrNull { (checkout, _) -> same(checkout, folders.main) }?.value
        listed.output.split('\u0000').dropLast(1).windowed(3, 3).filter { it[0] in LOCAL }.forEach { (_, origin, entry) ->
            val file = dir.resolve(origin.removePrefix("file:")).normalize()
            val key = entry.substringBefore('\n')
            val value = entry.substringAfter('\n', "")
            val within = origin.startsWith("file:") && listOfNotNull(folders.common, folders.own).any { inside(file, it) }
            val lower = key.lowercase()
            when {
                !within -> return "$REFUSAL $dir: $file is read as its configuration (the key $key) and is not in its git folder ${folders.common}"
                !kept(lower) -> return "$REFUSAL $dir: $file holds the key $key, which is not one of its list (contracts.md §7 \"For S4.31\")"
                lower == "remote.origin.url" && address != null && value !in address ->
                    return "$REFUSAL $dir: $file holds the key $key, and it is not the address the pool names for ${folders.main}"
                lower == "remote.origin.url" && organization != null && value !in github("$organization/${ProjectPush.repository(value)}") ->
                    return "$REFUSAL $dir: $file holds the key $key, and it is not the address the pool names for ${folders.main}"
                lower.startsWith("branch.") && lower.endsWith(".remote") && value != ORIGIN ->
                    return "$REFUSAL $dir: $file holds the key $key, and it names another remote than $ORIGIN"
            }
        }
        return nested(dir, folders.common, index)
    }

    /**
     * A nested repository in [dir]'s index — a gitlink — whose own configuration git would read at a `status`, outside [common]
     * (review-071 B1): one line that names its path; null when the index holds none. An untracked nested repository git does not enter.
     */
    private fun nested(dir: Path, common: Path, index: Path?): String? {
        val staged = runOnce(listOf(executable, "-C", dir.toString(), "-c", "core.hooksPath=$NO_HOOKS", "ls-files", "--stage", "-z"), limit) { environment ->
            adjust(environment, emptyMap())
            index?.let { environment[INDEX_FILE] = it.toString() }
        }
        if (!staged.ok) return "$REFUSAL $dir: its index could not be read: ${staged.output.lineSequence().firstOrNull().orEmpty()}"
        val link = staged.output.split('\u0000').firstOrNull { it.startsWith(GITLINK) } ?: return null
        return "$REFUSAL $dir: its index holds ${dir.resolve(link.substringAfter('\t'))}, a nested repository whose configuration is not in its git folder $common"
    }

    private fun adjust(environment: MutableMap<String, String>, more: Map<String, String>) {
        environment.keys.removeAll { it in UNPASSED }
        environment["GIT_TERMINAL_PROMPT"] = "0"
        environment.putAll(this.environment)
        environment.putAll(more)
    }

    companion object {
        /** Where the daemon's git looks for hooks: nowhere a hook can be. */
        const val NO_HOOKS = "/dev/null"

        /** How long one git command may take: a fetch or a push reaches a network. */
        val LIMIT: Duration = Duration.ofMinutes(5)

        /** The status of a command the daemon's git did not run: refused before it ran. */
        const val REFUSED = 128

        /** How a refusal begins. */
        const val REFUSAL = "the daemon's git does not run in"

        /**
         * The keys a repository's own configuration may hold for the daemon's git to run there (Amendment 113): what git writes
         * itself at a clone — on any of the offices' systems — a `worktree add` and a `push -u`; nothing that names a command.
         * A `*` stands for a branch's name.
         */
        val KEPT: List<String> = listOf(
            "core.repositoryformatversion", "core.filemode", "core.bare", "core.logallrefupdates",
            "core.ignorecase", "core.precomposeunicode", "core.symlinks",
            "remote.origin.url", "remote.origin.fetch",
            "branch.*.remote", "branch.*.merge",
        )

        /** The addresses of GitHub's repository [repository] — `<organization>/<name>` — as a clone may write it. */
        fun github(repository: String): Set<String> = listOf("https://github.com/", "git@github.com:", "ssh://git@github.com/")
            .flatMap { listOf("$it$repository", "$it$repository.git") }.toSet()

        /** What has the daemon's git enter no nested repository: a status, a diff, a fetch or a checkout leave them alone. */
        private val NO_SUBMODULES = listOf("-c", "diff.ignoreSubmodules=all", "-c", "submodule.recurse=false", "-c", "fetch.recurseSubmodules=false")

        /** A fetch's own no to a nested repository, on its command line: what outweighs every file's say (gitmodules(5); #184). */
        const val NO_RECURSION = "--no-recurse-submodules"

        /**
         * [args], with [NO_RECURSION] after `fetch` when they are a fetch (contracts.md §7 "For S4.32", Amendment 115): every fetch of the
         * daemon's says on its command line that git enters no nested repository, beside [NO_SUBMODULES], whatever a `.gitmodules` asks.
         */
        internal fun fetching(args: Array<out String>): List<String> =
            if (args.firstOrNull() == FETCH) listOf(FETCH, NO_RECURSION) + args.drop(1) else args.toList()

        private const val FETCH = "fetch"

        /** The variable that names the common git folder to git, which then reads no `commondir`. */
        private const val COMMON_DIR = "GIT_COMMON_DIR"

        /** The variable that names the index git reads and writes in place of the worktree's own. */
        private const val INDEX_FILE = "GIT_INDEX_FILE"
        private const val INDEX = "index"

        private const val ORIGIN = "origin"
        /** How `ls-files --stage` begins the line of a gitlink: a nested repository's mode. */
        private const val GITLINK = "160000 "
        private val LOCAL = setOf("local", "worktree")

        /** Whether [key], lower-cased, is one of [KEPT]. */
        private fun kept(key: String): Boolean = PATTERNS.any { it.matches(key) }

        /** [KEPT] as patterns: a `*` one or more characters — a branch's name may hold dots. */
        private val PATTERNS: List<Regex> = KEPT.map { kept -> Regex(kept.split('*').joinToString(".+") { Regex.escape(it) }) }

        private fun inside(file: Path, folder: Path): Boolean = real(file).startsWith(real(folder))
        private fun same(a: Path, b: Path): Boolean = real(a) == real(b)
        private fun real(path: Path): Path = runCatching { path.toRealPath() }.getOrElse { path.toAbsolutePath().normalize() }

        /**
         * Variables not passed on to git: those that would print a request's headers — a token's among them — and those that
         * would point it at another repository than the one it is run in, or have it ask anyone anything.
         */
        private val UNPASSED = setOf(
            "GIT_TRACE_CURL", "GIT_TRACE_CURL_NO_DATA", "GIT_CURL_VERBOSE", "GIT_TRACE_PACKET",
            "GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR", "GIT_ASKPASS", "SSH_ASKPASS",
            "GIT_CONFIG", "GIT_CONFIG_PARAMETERS", "GIT_CEILING_DIRECTORIES", "GIT_DISCOVERY_ACROSS_FILESYSTEM",
        )
    }
}

/**
 * Where a folder's git leads, read by the daemon without git (contracts.md §7 "For S4.31", Amendment 113): the one place that
 * judges a linked worktree's pointers — its `.git` file and the `commondir` it leads to — against the main checkout the daemon's
 * own record names. The daemon's git ([GitCommand.refused]) and the seat's fence (`SeatFence.gitFolder`) read the same lines.
 */
object GitPointers {
    /** What [led] found: no repository, a refusal, or the repository's [main] checkout, its [common] git folder and its [own]. */
    sealed interface Led {
        data object None : Led
        data class Refused(val why: String) : Led
        data class To(val main: Path, val common: Path, val own: Path?) : Led
    }

    /**
     * Where [dir]'s git leads: the nearest `.git` at or above it, as git finds it. A folder — a main checkout — must hold no
     * `commondir`, and be [main] when one is named. A file — a linked worktree — must name a folder `worktrees/<name>` of
     * [main]'s `.git`, whose `commondir` leads back to that `.git`; with no [main] named, it is refused.
     */
    fun led(dir: Path, main: Path?): Led {
        val top = generateSequence(dir.toAbsolutePath().normalize()) { it.parent }
            .firstOrNull { Files.exists(it.resolve(GIT), LinkOption.NOFOLLOW_LINKS) } ?: return Led.None
        val git = top.resolve(GIT)
        if (Files.isSymbolicLink(git)) return Led.Refused("$REFUSAL $dir: $git is a link")
        if (Files.isDirectory(git, LinkOption.NOFOLLOW_LINKS)) {
            git.resolve(COMMONDIR).takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }?.let { return Led.Refused("$REFUSAL $dir: $it is there, and a main checkout's git folder holds none") }
            if (main != null && !same(top, main)) return Led.Refused("$REFUSAL $dir: it is the checkout $top, not $main")
            return Led.To(top, git, null)
        }
        if (main == null) return Led.Refused("$REFUSAL $dir: $git leads to a linked worktree's git folder, and the daemon names no main checkout for it")
        val common = main.resolve(GIT)
        if (!Files.isDirectory(common, LinkOption.NOFOLLOW_LINKS)) return Led.Refused("$REFUSAL $dir: $common is no git folder")
        common.resolve(COMMONDIR).takeIf { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }?.let { return Led.Refused("$REFUSAL $dir: $it is there, and a main checkout's git folder holds none") }
        val own = pointer(git, GITDIR)?.let { top.resolve(it).normalize() }
            ?: return Led.Refused("$REFUSAL $dir: $git names no git folder")
        if (!Files.isDirectory(own, LinkOption.NOFOLLOW_LINKS) || !same(own.parent ?: own, common.resolve(WORKTREES))) {
            return Led.Refused("$REFUSAL $dir: $git leads to $own, not to a worktree's folder in $common")
        }
        val commondir = own.resolve(COMMONDIR)
        val back = pointer(commondir, "")?.let { own.resolve(it).normalize() }
        if (back == null || !Files.isDirectory(back) || !same(back, common)) return Led.Refused("$REFUSAL $dir: $commondir leads to ${back ?: "nothing"}, not to $common")
        // The worktree's own folder is its own: its `gitdir` leads back to the `.git` file that led there, not another worktree's.
        val gitdir = own.resolve(GITDIR_FILE)
        val home = pointer(gitdir, "")?.let { own.resolve(it).normalize() }
        if (home == null || !same(home, git)) return Led.Refused("$REFUSAL $dir: $gitdir leads to ${home ?: "nothing"}, not to $git")
        return Led.To(main, common, own)
    }

    /** The common git folder [worktree]'s pointers lead to when they lead to [main]'s; null when they lead elsewhere, or none. */
    fun common(worktree: Path, main: Path): Path? =
        (led(worktree, main) as? Led.To)?.takeIf { it.own != null && same(it.main, main) }?.common?.toAbsolutePath()?.normalize()

    /** The first line of [file] that begins with [prefix], without it, trimmed; null when the file is no regular file or has none. */
    private fun pointer(file: Path, prefix: String): String? =
        file.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }?.let { Files.readAllLines(it) }
            ?.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.takeIf { it.isNotEmpty() }

    private fun same(a: Path, b: Path): Boolean = real(a) == real(b)
    private fun real(path: Path): Path = runCatching { path.toRealPath() }.getOrElse { path.toAbsolutePath().normalize() }

    private const val REFUSAL = GitCommand.REFUSAL
    private const val GIT = ".git"
    private const val GITDIR = "gitdir:"
    private const val COMMONDIR = "commondir"
    private const val GITDIR_FILE = "gitdir"
    private const val WORKTREES = "worktrees"
}
