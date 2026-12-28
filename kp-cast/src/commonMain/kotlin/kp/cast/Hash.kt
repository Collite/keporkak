package kp.cast

import okio.ByteString.Companion.encodeUtf8

/**
 * [text] as kt/contracts.md §4 hashes it: a byte-order mark dropped · CRLF and CR made LF · blanks and tabs at each
 * line's end dropped · empty lines at the start and at the end dropped · exactly one LF at the end. A text with no line
 * left is empty: it has no line to end.
 */
fun normalised(text: String): String {
    val lines = lineEnds(text.removePrefix("\uFEFF")).split("\n").map { it.trimEnd(' ', '\t') }
    val first = lines.indexOfFirst { it.isNotEmpty() }
    if (first < 0) return ""
    return lines.subList(first, lines.indexOfLast { it.isNotEmpty() } + 1).joinToString("\n") + "\n"
}

/** kt/contracts.md §4's hash of [text]: SHA-256 of its [normalised] text as UTF-8, the first 12 hex digits, lower case. */
fun hash(text: String): String = normalised(text).encodeUtf8().sha256().hex().take(12)

/**
 * The lines of the section `{#id}` of the file [text] (kt/contracts.md §4): from its heading `## … {#id}` to the line
 * before the next `## ` outside a code block, or the file's end; the heading included. A section is looked for in the
 * body, after the front matter. An id that is not there, or is there twice, is [Unreadable], naming it.
 */
fun section(text: String, id: String): String {
    val split = frontMatter(lineEnds(text.removePrefix("\uFEFF")))
    val body = readBody(split.body, split.bodyLine)
    val found = body.sections(id)
    when {
        found.isEmpty() -> throw Unreadable("no section {#$id}: no heading '## … {#$id}' outside a code block")
        found.size > 1 -> throw Unreadable("the section {#$id} stands ${found.size} times, at lines ${found.joinToString(", ") { "${it.first}" }}; an id stands once")
    }
    return body.lines.filter { it.number in found.single() }.joinToString("\n") { it.text }
}

/**
 * The body of the file [text] (Bora's ruling m-dsk-026252; kt/contracts.md §4): what the reader gives after the front
 * matter, a byte-order mark dropped first so that the front matter is found behind it. A file with no front matter is all
 * body, and so is one whose first `---` never closes, or closes over what is no mapping — YAML that cannot be read included.
 */
fun bodyOf(text: String): String {
    val lines = lineEnds(text.removePrefix("\uFEFF"))
    return try {
        frontMatter(lines).body
    } catch (noMapping: Unreadable) {
        lines
    }
}

/**
 * The hash of the file [text] — of its [bodyOf], never its front matter — or of its section [id] when there is one. The one
 * function every mark, every `made_from` entry, every gating path and every `at` is hashed by.
 */
fun hashOf(text: String, id: String? = null): String = hash(if (id == null) bodyOf(text) else section(text, id))

/** [text] with CRLF and CR made LF. */
private fun lineEnds(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')
