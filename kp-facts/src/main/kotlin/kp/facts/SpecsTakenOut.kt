package kp.facts

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.relativeTo

/**
 * KP S5.11 T8, T11 (architecture.md §10.13; contracts.md §4 "For S5.11", Amendment 133): `specs.taken_out(repo)` — each spec of the
 * repository whose checkout takes a case of it out, by its mark: a comment line that begins `// Taken out` and names the issue,
 * `<organization>/<repo>#<n>`, on that line or the comment lines right after it. A spec is its module — the checkout's first folder
 * — and its class, the file's name: `<module>:<SpecClass>#<n>`, one each, in order. What the nightly's apart part runs, one run a
 * spec, and whose result is written to that issue (D-384). Read from the checkout as it stands: the office's, which follows origin.
 */
internal fun Reading.specsTakenOut(): Observation {
    val repo = asked.text("repo")
    val checkout = where.repos[repo] ?: throw Missing("the office holds no repository '$repo'")
    if (!Files.isDirectory(checkout)) throw Missing("$checkout, the office's checkout of $repo, is not there")
    val found = takenOut(checkout)
    return Observation.Value(found, "$checkout: ${found.size} ${if (found.size == 1) "spec takes" else "specs take"} a case out by its mark" +
        if (found.isEmpty()) "" else " — ${found.joinToString()}")
}

/** The specs under [checkout] that carry the mark, as [specsTakenOut] names them; the build's and git's folders are not read. */
internal fun takenOut(checkout: Path): List<String> {
    val found = sortedSetOf<String>()
    Files.walk(checkout).use { paths ->
        paths.filter { path -> Files.isRegularFile(path) && path.extension == "kt" && "/src/test/" in path.toString() && path.relativeTo(checkout).none { it.name in SKIPPED } }
            .forEach { file -> issues(Files.readAllLines(file)).forEach { issue -> found += "${file.relativeTo(checkout).first()}:${file.name.removeSuffix(".kt")}#$issue" } }
    }
    return found.toList()
}

/** The issues the marks of [lines] name: a `// Taken out` comment, and the comment lines that follow it, naming `<org>/<repo>#<n>`. */
private fun issues(lines: List<String>): List<String> {
    val issues = ArrayList<String>()
    var index = 0
    while (index < lines.size) {
        if (!lines[index].trim().startsWith(MARK)) { index++; continue }
        var end = index + 1
        while (end < lines.size && lines[end].trim().startsWith("//")) end++
        ISSUE.find(lines.subList(index, end).joinToString(" "))?.let { issues += it.groupValues[1] }
        index = end
    }
    return issues
}

private const val MARK = "// Taken out"
private val ISSUE = Regex("""\b[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+#([0-9]+)\b""")
private val SKIPPED = setOf("build", ".git", ".gradle", "node_modules")
