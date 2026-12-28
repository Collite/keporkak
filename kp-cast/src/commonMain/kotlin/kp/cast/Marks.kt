package kp.cast

/**
 * Who counts (kt/contracts.md §5): for each key of the markers file's `marks`, the identities of the roles it lists. A
 * key that is not there, or names no role, counts nobody (flag 4). `Granted: by-resource` counts the identities of the
 * role the resource's `granted_by` names (S2.2, [countsGrant]). An identity is compared as the contract writes it,
 * e-mail for e-mail: case counts.
 */
class Markers(
    private val counted: Map<String, Set<String>>,
    private val roles: Map<String, Set<String>> = emptyMap(),
    private val byResource: Set<String> = emptySet(),
) {
    /** Whether a trailer of [key] written by [email] counts. */
    fun counts(key: String, email: String): Boolean = email in (counted[key] ?: emptySet())

    /** Whether a `Granted:` for [resource] written by [email] counts: by its `granted_by` role when the markers say `by-resource`. */
    fun countsGrant(resource: CastFile?, email: String): Boolean =
        if (GRANTED in byResource) resource?.text("granted_by")?.let { email in (roles[it] ?: emptySet()) } == true else counts(GRANTED, email)

    companion object {
        /** The markers of [cast]; with no markers file, nobody counts for anything. */
        fun of(cast: Cast): Markers {
            val file = cast.markers ?: return Markers(emptyMap())
            val roles = (file.fields["roles"] as? Tree.Mapping)?.entries ?: emptyMap()
            fun identities(role: String): List<String> =
                (((roles[role] as? Tree.Mapping)?.entries?.get("identities") as? Tree.Sequence)?.items ?: emptyList()).mapNotNull { (it as? Tree.Scalar)?.text }
            val marks = (file.fields["marks"] as? Tree.Mapping)?.entries ?: emptyMap()
            return Markers(
                marks.mapValues { (_, listed) -> ((listed as? Tree.Sequence)?.items ?: emptyList()).mapNotNull { (it as? Tree.Scalar)?.text }.flatMap(::identities).toSet() },
                roles.keys.associateWith { identities(it).toSet() },
                marks.filterValues { it == Tree.Scalar("by-resource") }.keys,
            )
        }
    }
}

/** §5's four answers for `path[#id]`. */
sealed interface Answer {
    data class Reopened(val commit: String) : Answer
    data class Ratified(val commit: String, val date: String) : Answer
    data class ClaimedSince(val commit: String) : Answer
    data object NotRatified : Answer
}

/** A trailer for the path whose author is not listed for its key: §5 says it, never drops it. */
data class Uncounted(val key: String, val commit: String, val email: String)

/**
 * A trailer of a mark for the path whose value is not its key's form (the list's flag 7; `Collite/keporkak#240`): a
 * `Reopened:` that is the path and more, a `Ratified:` or an `Audited:` that is not `<path> <12 hex digits>`. It marks
 * nothing, and `marks` says so.
 */
data class Malformed(val key: String, val commit: String, val value: String)

/**
 * What the history says of one `path[#id]`: its answer, the trailers for it that do not count, and those of no form
 * ([Malformed]), each newest first.
 */
data class Reading(val answer: Answer, val uncounted: List<Uncounted>, val malformed: List<Malformed> = emptyList())

const val RATIFIED = "Ratified"
const val REOPENED = "Reopened"
const val AUDITED = "Audited"

private val markHash = Regex("[0-9a-f]{12}")

/**
 * The path a trailer is for, or null: `Reopened:` is `<path>`; `Ratified:` and `Audited:` are `<path> <hash>` — the hash
 * the last word, the path the rest (a path may hold a blank). One whose last word is no hash of §4 is for no path.
 */
private fun Trailer.path(): String? = when (key) {
    REOPENED -> value.trim().ifEmpty { null }
    RATIFIED, AUDITED -> value.trim().substringBeforeLast(' ', "").trimEnd().takeIf { it.isNotEmpty() && markOf() != null }
    else -> null
}

/** The hash a `Ratified:` or an `Audited:` holds: its last word, when it is 12 hex digits, lower case. */
private fun Trailer.markOf(): String? = value.trim().substringAfterLast(' ', "").takeIf { markHash.matches(it) }

/**
 * §5's answer for [target], `path` or `path#id`, whose body — or section — now hashes to [hash], from [history] newest first and
 * [markers] — a function of these alone: no git and no file in it (AF-15, AF-16). A trailer is for [target] when it
 * names that path, never by its hash: a `Ratified:` names [target] itself, a `Reopened:` [target] or, for a section,
 * its file. "Newer" is earlier in [history]; a `Ratified:` in the same commit as a `Reopened:` is not newer than it.
 * [isFile] tells whether a `Reopened:` value is a file of the project's working folder; it decides a note, never the answer.
 */
fun answer(target: String, hash: String, history: List<Commit>, markers: Markers, isFile: (String) -> Boolean = { false }): Reading {
    val file = target.substringBefore('#').takeIf { '#' in target }
    data class Mark(val at: Int, val commit: Commit, val trailer: Trailer)

    val marks = history.flatMapIndexed { at, commit -> commit.trailers.map { Mark(at, commit, it) } }.filter { mark ->
        val path = mark.trailer.path()
        when (mark.trailer.key) {
            RATIFIED, AUDITED -> path == target
            REOPENED -> path == target || (file != null && path == file)
            else -> false
        }
    }
    val (counted, uncounted) = marks.partition { markers.counts(it.trailer.key, it.commit.email) }
    val notes = uncounted.map { Uncounted(it.trailer.key, it.commit.id, it.commit.email) }

    val ratifications = counted.filter { it.trailer.key == RATIFIED }
    val reopened = counted.firstOrNull { it.trailer.key == REOPENED }
    val newer = ratifications.filter { reopened == null || it.at < reopened.at }
    val result = when {
        reopened != null && newer.isEmpty() -> Answer.Reopened(reopened.commit.id)
        else -> newer.firstOrNull { it.trailer.markOf() == hash }?.let { Answer.Ratified(it.commit.id, it.commit.date) }
            ?: ratifications.firstOrNull()?.let { Answer.ClaimedSince(it.commit.id) }
            ?: Answer.NotRatified
    }
    return Reading(result, notes, malformed(target, file, history, isFile))
}

/**
 * The trailers of [history] of no form for [target] (flag 7), newest first, whoever wrote them: a `Ratified:` or an
 * `Audited:` that names [target] — its value [target], or [target], a blank and more — and is for no path; a `Reopened:`
 * that is [target] or its [file], a blank and more, and whose whole value is no file of the project ([isFile]): a value
 * with blanks is one path (S2.4, flag 7), and one that is a file is its mark. Each marks nothing: it changes no answer, and is never dropped
 * without a word.
 */
private fun malformed(target: String, file: String?, history: List<Commit>, isFile: (String) -> Boolean): List<Malformed> = history.flatMap { commit ->
    commit.trailers.filter { trailer ->
        val value = trailer.value.trim()
        fun names(path: String) = value.startsWith("$path ")
        when (trailer.key) {
            RATIFIED, AUDITED -> trailer.path() == null && (value == target || names(target))
            REOPENED -> value != target && value != file && (names(target) || (file != null && names(file))) && !isFile(value)
            else -> false
        }
    }.map { Malformed(it.key, commit.id, it.value.trim()) }
}
