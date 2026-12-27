package kp.cast

/** One line of a grants file (kt/contracts.md §7): the resource granted and the day. */
data class GrantLine(val resource: String, val date: String)

/** A grants file read: its `form`, its `effort` and its lines. */
class Grants(val form: String?, val effort: String?, val lines: List<GrantLine>)

/** The grants file [text]. Built in T9. */
fun readGrants(text: String): Grants = TODO("T9: $text")

/** Whether [effort] holds [resource]. Built in T9. */
fun held(effort: String, resource: String, grants: Grants?, history: List<Commit>, cast: Cast): Boolean =
    TODO("T9: $effort $resource ${grants != null} ${history.size} ${cast.files.size}")
