package kp.cast

import com.charleskorn.kaml.DuplicateKeyException
import com.charleskorn.kaml.ForbiddenAnchorOrAliasException
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlException
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar
import com.charleskorn.kaml.YamlTaggedNode

/** YAML as plain values, in the order written: no form sees a kaml type. A scalar keeps its text, quoted or not. */
sealed interface Tree {
    data class Scalar(val text: String) : Tree
    data class Sequence(val items: List<Tree>) : Tree
    data class Mapping(val entries: Map<String, Tree>) : Tree
    data object Null : Tree
}

/** What could not be read: exit 2, never a finding (kt/contracts.md §8). */
class Unreadable(message: String) : Exception(message)

/** kaml's default refuses anchors and aliases, and a key written twice: every value of the cast is written out. */
private val yaml = Yaml.default

/** [text] as a [Tree], or [Unreadable] when it is no YAML, or holds an anchor, an alias, a key written twice or a tag. */
fun readYaml(text: String): Tree = try {
    tree(yaml.parseToYamlNode(text))
} catch (refused: ForbiddenAnchorOrAliasException) {
    throw Unreadable("an anchor or an alias at line ${refused.line}; the cast writes each value out")
} catch (twice: DuplicateKeyException) {
    throw Unreadable("the key ${twice.key} is written twice (lines ${twice.originalLocation.line} and ${twice.duplicateLocation.line})")
} catch (broken: YamlException) {
    throw Unreadable("line ${broken.line}: ${broken.message}")
}

private fun tree(node: YamlNode): Tree = when (node) {
    is YamlScalar -> Tree.Scalar(node.content)
    is YamlNull -> Tree.Null
    is YamlList -> Tree.Sequence(node.items.map(::tree))
    is YamlMap -> Tree.Mapping(node.entries.entries.associate { (key, value) -> key.content to tree(value) })
    is YamlTaggedNode -> throw Unreadable("an explicit tag '${node.tag}' at line ${node.path.endLocation.line}; the cast's forms take none")
}

/**
 * A file split by kt/contracts.md §4's first point: its front matter, if it has one, and its body — its lines without
 * a CR at their end (flag 6 of S1.3) — and the line of the file its body begins on.
 */
class Split(val front: Tree.Mapping?, val body: String, val bodyLine: Int = 1)

/**
 * Front matter is there only when the first line is exactly `---`, a later line is exactly `---`, and what stands between
 * is a YAML mapping; the body is what follows the closing line. Any other file is all body. What stands between that is
 * no YAML at all is [Unreadable]: the file meant front matter and it cannot be read. One CR at each line's end is dropped
 * first, so a file written with CRLF reads as the same file with LF (S1.3, flag 6).
 */
fun frontMatter(text: String): Split {
    val lines = text.split("\n").map { it.removeSuffix("\r") }
    val whole = Split(null, lines.joinToString("\n"))
    if (lines.first() != "---") return whole
    val closing = (1 until lines.size).firstOrNull { lines[it] == "---" } ?: return whole
    val between = lines.subList(1, closing).joinToString("\n")
    if (between.isBlank()) return whole
    val front = readYaml(between) as? Tree.Mapping ?: return whole
    return Split(front, lines.drop(closing + 1).joinToString("\n"), closing + 2)
}

/** A fence's line (S2.1, flag 8): its character, a backtick or a tilde, how many stand in a row, and what follows them. */
private class Fence(val char: Char, val length: Int, val rest: String)

/**
 * [line] as a fence, or null (S2.1, flag 8; CommonMark's fenced code block): after at most three blanks, three or more
 * backticks or tildes in a row. A backtick fence whose info string holds a backtick is none (S3.2 flag 7): CommonMark
 * reads that line as code spans; a tilde fence's may hold one.
 */
private fun fence(line: String): Fence? {
    val indent = line.length - line.trimStart(' ').length
    if (indent > 3) return null
    val char = line.getOrNull(indent)?.takeIf { it == '`' || it == '~' } ?: return null
    val length = line.drop(indent).takeWhile { it == char }.length
    val rest = line.drop(indent + length)
    return if (length < 3 || (char == '`' && '`' in rest)) null else Fence(char, length, rest)
}

/** Whether [line] closes the block [open] opened: the same character, at least as long, nothing after it but blanks. */
private fun closes(open: Fence, line: String): Boolean {
    val fence = fence(line) ?: return false
    return fence.char == open.char && fence.length >= open.length && fence.rest.isBlank()
}

/** One line of a body: its [number] in the file, its [text], and whether it is [code] — a fence's line, or one between fences. */
data class BodyLine(val number: Int, val text: String, val code: Boolean)

/** A `## ` heading outside code: its [line] in the file, its [text] as written but for blanks at its end, and the [id] of a `{#id}` at its end. */
data class Heading(val line: Int, val text: String, val id: String?) {
    /** The heading without its ` {#id}`: what a type's `check.headings` names. */
    val title: String get() = if (id == null) text else text.removeSuffix("{#$id}").trimEnd()
}

private val sectionId = Regex("""\{#([a-z0-9-]+)}$""")

/**
 * A body read once (kt/contracts.md §4): its lines, which are code, its headings outside code and its sections. What
 * `artefact-check` reads, and S2.1's hash of a section will.
 */
class Body(val lines: List<BodyLine>, val headings: List<Heading>) {
    private val end = lines.lastOrNull()?.number ?: 0

    /**
     * The lines of each section `{#id}`: from its heading to the line before the next heading outside code, or the body's
     * end. One range is the section; none, or two or more, is §4's error, and the caller's to name.
     */
    fun sections(id: String): List<IntRange> = headings.withIndex().filter { it.value.id == id }.map { (at, heading) ->
        heading.line..((headings.getOrNull(at + 1)?.line ?: (end + 1)) - 1)
    }
}

/**
 * Reads [body], whose first line is line [first] of its file. A code block is read as Markdown reads it (S2.1, flag 8):
 * it opens on a fence and closes only on a line that [closes] it; one never closed runs to the body's end.
 */
fun readBody(body: String, first: Int = 1): Body {
    var open: Fence? = null
    val lines = body.split("\n").mapIndexed { at, text ->
        val inside = open
        if (inside == null) {
            open = fence(text)
        } else if (closes(inside, text)) {
            open = null
        }
        BodyLine(first + at, text, inside != null || open != null)
    }
    val headings = lines.filter { !it.code && it.text.startsWith("## ") }.map { line ->
        val text = line.text.trimEnd()
        Heading(line.number, text, sectionId.find(text)?.groupValues?.get(1))
    }
    return Body(lines, headings)
}

/** A fenced code block: its info string's first word ([language]), the line of its opening fence, and the text between its fences. */
data class Block(val language: String, val line: Int, val text: String)

/**
 * The fenced code blocks among [lines], read as [readBody] reads them (S2.1, flag 8): each opens on a fence and closes on
 * a line that [closes] it; one never closed runs to the last line given. What a section's lines hold (kt/contracts.md §6).
 */
fun blocks(lines: List<BodyLine>): List<Block> {
    val found = mutableListOf<Block>()
    var open: Fence? = null
    var start = 0
    val inside = mutableListOf<String>()
    for (line in lines) {
        val fenced = open
        if (fenced == null) {
            open = fence(line.text)?.also { start = line.number; inside.clear() }
        } else if (closes(fenced, line.text)) {
            found += Block(fenced.rest.trim().substringBefore(' '), start, inside.joinToString("\n"))
            open = null
        } else {
            inside += line.text
        }
    }
    open?.let { found += Block(it.rest.trim().substringBefore(' '), start, inside.joinToString("\n")) }
    return found
}

/** The body's lines outside fenced code blocks. */
fun prose(body: String): List<String> = readBody(body).lines.filterNot { it.code }.map { it.text }

/** The body's `## ` headings, outside fenced code blocks, as written but for blanks at the line's end. */
fun headings(body: String): List<String> = readBody(body).headings.map { it.text }

private val span = Regex("`([^`]+)`")

/** What the body's prose holds between single backticks. */
fun codeSpans(body: String): List<String> = prose(body).flatMap { line -> span.findAll(line).map { it.groupValues[1] } }
