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

/** A file split by kt/contracts.md §4's first point: its front matter, if it has one, and its body. */
class Split(val front: Tree.Mapping?, val body: String)

/**
 * Front matter is there only when the first line is exactly `---`, a later line is exactly `---`, and what stands between
 * is a YAML mapping; the body is what follows the closing line. Any other file is all body. What stands between that is
 * no YAML at all is [Unreadable]: the file meant front matter and it cannot be read.
 */
fun frontMatter(text: String): Split {
    val lines = text.split("\n")
    if (lines.first() != "---") return Split(null, text)
    val closing = (1 until lines.size).firstOrNull { lines[it] == "---" } ?: return Split(null, text)
    val between = lines.subList(1, closing).joinToString("\n")
    if (between.isBlank()) return Split(null, text)
    val front = readYaml(between) as? Tree.Mapping ?: return Split(null, text)
    return Split(front, lines.drop(closing + 1).joinToString("\n"))
}

/** Whether a line opens or closes a fenced code block (§4): it begins with three backticks or three tildes. */
private fun fence(line: String) = line.startsWith("```") || line.startsWith("~~~")

/** The body's lines outside fenced code blocks. */
fun prose(body: String): List<String> {
    var fenced = false
    return body.split("\n").filter { line ->
        if (fence(line)) {
            fenced = !fenced
            false
        } else {
            !fenced
        }
    }
}

/** The body's `## ` headings, outside fenced code blocks, as written but for blanks at the line's end. */
fun headings(body: String): List<String> = prose(body).filter { it.startsWith("## ") }.map { it.trimEnd() }

private val span = Regex("`([^`]+)`")

/** What the body's prose holds between single backticks. */
fun codeSpans(body: String): List<String> = prose(body).flatMap { line -> span.findAll(line).map { it.groupValues[1] } }
