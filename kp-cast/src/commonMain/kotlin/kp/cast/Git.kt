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
