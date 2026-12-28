package kp.cast

/**
 * What every call of git by the program shuts off (the list's flag 6; S2.1's found line 11): what the user's or the
 * system's configuration can add to git's output or to a commit. A setting given by `-c` beats every configuration file;
 * it does not beat what the environment sets for git (`GIT_CONFIG_COUNT`, `GIT_CONFIG_PARAMETERS`, `GIT_DIR`,
 * `GIT_INDEX_FILE` …), which is the caller's own choice. The user's name and e-mail are the one thing read — from the
 * configuration only, never guessed from the host (flag 4).
 */
val GIT_GUARDS: List<String> = listOf(
    "log.showSignature=false",        // no signature lines in the log's output
    "commit.gpgSign=false",           // no signature on a commit, and no signing program run
    "core.hooksPath=/dev/null",       // no hook, the user's or the repository's
    "commit.template=",               // no template (a message given by -m reads none in any case)
    "core.quotePath=false",           // paths as bytes (with -z git quotes none in any case)
    "core.commentChar=#",             // no line of a message taken for a comment
    "trailer.separators=:",           // a trailer is `Key: value`, as §5 writes it
    "i18n.logOutputEncoding=UTF-8",   // the log's text in UTF-8, as it is read
    "core.useReplaceRefs=false",      // the history as committed, no replacement object
    "core.fsmonitor=false",           // no monitor program started
    "color.ui=false",                 // no colour codes
    "user.useConfigOnly=true",        // no identity guessed from the host: none is git's failure (flag 4)
).flatMap { listOf("-c", it) } + listOf("--no-optional-locks", "--literal-pathspecs")

/** The one builder of a call of git (flag 6): [arguments] after [GIT_GUARDS], run in [folder]. */
fun gitCall(folder: String, arguments: List<String>): Call = Call("git", GIT_GUARDS + arguments, folder)

/** Git could not do what it was asked, or could not be started: exit 2, with git's last line (flag 8). */
class GitFailed(message: String) : Exception(message)

/** Runs `git` [arguments] in [folder] through [gitCall]; its output when it exits 0, else [GitFailed] naming [what] and git's last line. */
internal fun git(run: Runner, folder: String, what: String, vararg arguments: String): Output {
    val output = try {
        run(gitCall(folder, arguments.toList()))
    } catch (refused: Unstartable) {
        throw GitFailed("$what: git cannot be started: ${refused.message}")
    }
    if (output.exit != 0) throw GitFailed("$what: git exits ${output.exit}" + (lastLine(output.err)?.let { ": $it" } ?: ""))
    return output
}

/** The records of [bytes], split on NUL as bytes before anything is decoded; an empty record is dropped. */
fun records(bytes: ByteArray): List<ByteArray> {
    val records = mutableListOf<ByteArray>()
    var start = 0
    for (at in bytes.indices) {
        if (bytes[at] == 0.toByte()) {
            records += bytes.copyOfRange(start, at)
            start = at + 1
        }
    }
    if (start < bytes.size) records += bytes.copyOfRange(start, bytes.size)
    return records.filter { it.isNotEmpty() }
}

/** One record of `git status --porcelain=v1`: the index's code [staged], the working folder's [unstaged], and the path. */
data class Change(val staged: Char, val unstaged: Char, val path: String)

/**
 * What a write needs to know, as functions with no printing (the list's T6): each one call of git through [gitCall], run
 * in the project's [root], its records split on NUL. A path is relative to the root, with `/`, as a trailer names it.
 */
class WorkTree(val root: String, private val run: Runner) {
    /** Whether [path] is tracked: a file the index holds (`git ls-files -z --cached`); a folder is not. */
    fun isTracked(path: String): Boolean =
        records(git(run, root, "whether $path is tracked cannot be read", "ls-files", "-z", "--cached", "--", path).out).any { it.decodeToString() == path }

    /**
     * Whether git's index holds [path] as a symbolic link, mode 120000 (`git ls-files -z -s`): read from the index, never by
     * following the link (S2.4, flag 6).
     */
    fun isLink(path: String): Boolean =
        records(git(run, root, "how git holds $path cannot be read", "ls-files", "-z", "-s", "--", path).out).map { it.decodeToString() }
            .any { it.substringAfter('\t') == path && it.substringBefore(' ') == "120000" }

    /**
     * The changes not committed of [path], or of every tracked path when it is null: staged or not, a deletion and a mode
     * changed among them (`git status --porcelain=v1 -z --untracked-files=no`). A rename's or a copy's second record, the
     * path it came from, is read with it.
     */
    fun changes(path: String? = null): List<Change> {
        val arguments = listOf("status", "--porcelain=v1", "-z", "--untracked-files=no", "--ignore-submodules=none") + (path?.let { listOf("--", it) } ?: emptyList())
        val read = records(git(run, root, "the changes of ${path ?: root} cannot be read", *arguments.toTypedArray()).out).map { it.decodeToString() }
        val changes = mutableListOf<Change>()
        var at = 0
        while (at < read.size) {
            val record = read[at]
            if (record.length < 4 || record[2] != ' ') throw GitFailed("the changes of ${path ?: root} cannot be read: git printed '${record.take(80)}'")
            changes += Change(record[0], record[1], record.substring(3))
            at += if (record[0] == 'R' || record[0] == 'C') 2 else 1
        }
        return changes
    }

    /** The paths whose change is staged: what a commit with no `--only` would take. */
    fun staged(): List<String> = changes().filter { it.staged != ' ' && it.staged != '?' }.map { it.path }

    /** `HEAD`'s whole id, or null when there is no commit yet. */
    fun head(): String? {
        val output = try {
            run(gitCall(root, listOf("rev-parse", "--verify", "-q", "HEAD^{commit}")))
        } catch (refused: Unstartable) {
            throw GitFailed("HEAD cannot be read: git cannot be started: ${refused.message}")
        }
        return when (output.exit) {
            0 -> lastLine(output.out)?.trim()
            1 -> null
            else -> throw GitFailed("HEAD cannot be read: git exits ${output.exit}" + (lastLine(output.err)?.let { ": $it" } ?: ""))
        }
    }

    /** The root of the work tree [root] is in, as git says it (`git rev-parse --show-toplevel`). */
    fun topLevel(): String = lastLine(git(run, root, "$root is in no git work tree", "rev-parse", "--show-toplevel").out)?.trim()
        ?: throw GitFailed("$root is in no git work tree: git printed no root")

    /**
     * Writes one commit whose message is [subject], an empty line and [trailers], one a line, and returns its id: with no
     * [paths], of no file (`--allow-empty --only`: what is staged stays staged and out of it, flag 5); with [paths], of
     * those as they are in the working folder and nothing else. The author and the committer are git's user (flag 4);
     * the message is kept as given, and no hook runs.
     */
    fun commit(subject: String, trailers: List<String>, paths: List<String> = emptyList()): String {
        val message = listOf("-m", subject, "-m", trailers.joinToString("\n"))
        val only = listOf("commit", "-q", "--only", "--allow-empty", "--no-verify", "--no-gpg-sign", "--cleanup=verbatim") + message
        git(run, root, "the commit was not written", *(only + (if (paths.isEmpty()) emptyList() else listOf("--") + paths)).toTypedArray())
        return head() ?: throw GitFailed("the commit was written and HEAD names none")
    }

    /** Fails with git's line when git has no identity for the author or the committer (flag 4): before anything is written. */
    fun identity() {
        git(run, root, "git has no identity to commit with", "var", "GIT_AUTHOR_IDENT")
        git(run, root, "git has no identity to commit with", "var", "GIT_COMMITTER_IDENT")
    }
}
