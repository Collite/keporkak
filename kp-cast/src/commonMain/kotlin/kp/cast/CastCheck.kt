package kp.cast

import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * `cast-check [--cast DIR] [--project DIR] [--json] [-v]` (kt/contracts.md §8; `--project` taken and nothing read from it,
 * KT-a S3.2 flag 5): every file of the cast keeps its form, and the cast its
 * rules. The cast is `--cast`, else `$KP_CAST`, else none and exit 2 (flag 2). Findings and `ok` lines are printed;
 * what could not be read goes to the errors and exits 2 (flag 4). A breach of a form or a rule is 1, however bad.
 */
fun castCheck(options: List<String>, files: FileSystem, environment: (String) -> String?): Ran {
    var cast: String? = null
    var json = false
    var verbose = false
    var at = 0
    while (at < options.size) {
        when (val option = options[at]) {
            "--cast" -> cast = options.getOrNull(++at) ?: return refused("--cast names no folder")
            "--project" -> options.getOrNull(++at) ?: return refused("--project names no folder")
            "--json" -> json = true
            "-v" -> verbose = true
            else -> return refused("'$option' is no option; cast-check takes --cast DIR, --project DIR, --json and -v")
        }
        at++
    }
    val named = cast ?: environment("KP_CAST")?.takeIf { it.isNotEmpty() }
        ?: return refused("no cast: give --cast DIR, or set KP_CAST")
    val folder = named.toPath()
    if (files.metadataOrNull(folder)?.isDirectory != true) return refused("$named is no folder")

    val checked = checkCast(files, folder)
    fun shown(path: String) = "${named.trimEnd('/')}/$path"
    fun line(level: String, finding: Finding) = if (json) {
        """{"level":${quote(level)},"path":${quote(shown(finding.path))},"rule":${quote(finding.rule)},"text":${quote(finding.text)}}"""
    } else {
        "${shown(finding.path)}: ${finding.rule}: ${finding.text}"
    }
    if (checked.unreadable.isNotEmpty()) {
        return Ran(emptyList(), Exit.UNREADABLE, checked.unreadable.map { line("unreadable", it) })
    }
    val breached = checked.findings.map { it.path }.toSet()
    val holds = if (!verbose) emptyList() else checked.cast.files.filter { it.path !in breached }.map { file ->
        Finding(file.path, "ok", if (file.id == null) "the ${file.kind} file holds" else "the ${file.kind} '${file.id}' holds")
    }
    val printed = (checked.findings.map { "fail" to it } + holds.map { "ok" to it })
        .sortedWith(compareBy({ it.second.path }, { it.second.rule }, { it.second.text }))
        .map { (level, finding) -> line(level, finding) }
    return Ran(printed, if (checked.findings.isEmpty()) Exit.HOLDS else Exit.FAILS)
}

private fun refused(why: String) = Ran(emptyList(), Exit.UNREADABLE, listOf("kp-cast: cast-check: $why"))

/** [text] as a JSON string. */
internal fun quote(text: String): String = buildString {
    append('"')
    for (char in text) {
        when {
            char == '"' -> append("\\\"")
            char == '\\' -> append("\\\\")
            char == '\n' -> append("\\n")
            char == '\r' -> append("\\r")
            char == '\t' -> append("\\t")
            char < ' ' -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
            else -> append(char)
        }
    }
    append('"')
}
