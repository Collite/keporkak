package kp.cast

/** A trailer of a commit's message: its key and its value, apart, as git reads them — the value unfolded. */
data class Trailer(val key: String, val value: String)

/** A commit of the project's history: its whole [id], its author's e-mail as written, its author date, a day (`%as`: the same on every git) and its trailers in their order. */
data class Commit(val id: String, val email: String, val date: String, val trailers: List<Trailer>)

/**
 * The format of one commit: id, e-mail and date, then each trailer's key and value, every field on a line of its own.
 * A key holds no line end, and an unfolded value none: a line is one field. `-z` ends each commit with a NUL.
 */
private const val FORMAT = "--format=%H%n%ae%n%as%n%(trailers:only,unfold,separator=%n,key_value_separator=%n)"

/** kt/contracts.md §5's one call of git, from `HEAD`, run in [project]: `--literal-pathspecs` and flag 6's guards are [gitCall]'s. */
fun historyCall(project: String): Call = gitCall(project, listOf("log", "--topo-order", "-z", FORMAT, "HEAD"))

/**
 * The history of the repository at [project], newest first — "newer" is earlier in `--topo-order` from `HEAD`, never a
 * date (§5). [Unreadable] when git cannot be started or says it cannot read it: no work tree, no commit (flag 7).
 */
fun readHistory(project: String, run: Runner): List<Commit> {
    val output = try {
        run(historyCall(project))
    } catch (refused: Unstartable) {
        throw Unreadable("the history cannot be read: git cannot be started: ${refused.message}")
    }
    if (output.exit != 0) {
        throw Unreadable("the history of $project cannot be read: git exits ${output.exit}" + (lastLine(output.err)?.let { ": $it" } ?: ""))
    }
    return history(output.out)
}

/** The question of flag 7 (KT-a S2.3), asked of git in [project]: is its history shallow? */
fun shallowCall(project: String): Call = gitCall(project, listOf("rev-parse", "--is-shallow-repository"))

/**
 * Whether the history of [project] is whole (KT-a S2.3, flag 7; S2.1's found line 12), asked before it is read by `marks`
 * and by `gate`: in a shallow clone a mark the history does not hold cannot be told from one never written. [Unreadable]
 * when it is shallow — with how to mend it — and when git cannot say, or says anything but `false` (fails closed).
 */
fun wholeHistory(project: String, run: Runner) {
    val output = try {
        run(shallowCall(project))
    } catch (refused: Unstartable) {
        throw Unreadable("the history cannot be read: git cannot be started: ${refused.message}")
    }
    if (output.exit != 0) {
        throw Unreadable("the history of $project cannot be read: git exits ${output.exit}" + (lastLine(output.err)?.let { ": $it" } ?: ""))
    }
    when (val answer = lastLine(output.out)?.trim()) {
        "false" -> {}
        "true" -> throw Unreadable(
            "the history of $project is shallow, a clone made with --depth: a mark it does not hold cannot be told from one never " +
                "written, and nothing is answered — mend it with git fetch --unshallow there",
        )
        else -> throw Unreadable("the history of $project cannot be read: git says neither true nor false of whether it is shallow: ${answer ?: "nothing"}")
    }
}

/** The commits of git's output [bytes]: split on NUL as bytes, before anything is decoded; then each read by [FORMAT]. */
fun history(bytes: ByteArray): List<Commit> = records(bytes).map { commit(it.decodeToString()) }

private val commitId = Regex("[0-9a-f]{40}([0-9a-f]{24})?")

private fun commit(record: String): Commit {
    val lines = record.split("\n")
    if (lines.size < 3 || !commitId.matches(lines[0])) throw Unreadable("the history cannot be read: git printed a record that is not a commit: ${lines[0].take(80)}")
    // With no trailer the record ends in the line end before them; with trailers, each key is followed by its value.
    val fields = lines.drop(3).let { if (it.size % 2 == 1 && it.last().isEmpty()) it.dropLast(1) else it }
    if (fields.size % 2 == 1) throw Unreadable("the history cannot be read: the trailers of ${lines[0]} do not pair as key and value")
    return Commit(lines[0], lines[1], lines[2], fields.chunked(2).map { (key, value) -> Trailer(key, value) })
}
