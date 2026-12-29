package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import java.io.File

/**
 * `update` and `screen` know no clock, file, process or random source (architecture §2), and keep nothing between two calls.
 * `commonMain` cannot name the JDK or POSIX; what Kotlin's own library has of these is looked for here, in every source file of it.
 */
class PureSpec : FunSpec({
    val impure = Regex("""\b(Clock|TimeSource|TimeMark|measureTime\w*|Random|random|shuffled|Uuid|println|print(?=\()|readln\w*|readLine|kotlin\.(time|random|io|concurrent|native)|kotlinx\.io|expect)\b""")
    val declared = Regex("""^\s*(?:@\w+\s+|\w+\s+)*?(?:(var)|val)\s.*""")
    val filled = Regex("""\b(mutable\w+Of|ArrayList|ArrayDeque|(Linked)?Hash(Map|Set)|\w*[aA]rray(Of|OfNulls)?\s*\(|StringBuilder|Atomic\w+|(by )?lazy)\b""")

    /** A property that can hold something from one call to the next: a `var`, or a `val` of what can be filled, outside every function. */
    fun kept(lines: List<String>): List<String> = lines.filterIndexed { at, line ->
        val property = declared.matchEntire(line) ?: return@filterIndexed false
        val indent = line.length - line.trimStart().length
        val within = lines.take(at).lastOrNull { it.isNotBlank() && it.length - it.trimStart().length < indent }.orEmpty()
        val outside = indent == 0 || Regex("""\b(object|class|interface)\b.*\{\s*$""").containsMatchIn(within)
        outside && (property.groupValues[1] == "var" || filled.containsMatchIn(line))
    }

    val files = File("src/commonMain/kotlin").walk().filter { it.extension == "kt" }.toList()

    test("no source of commonMain names a clock, a random source, the console or a call of the machine's") {
        files.size shouldBeGreaterThan 5
        files.flatMap { file -> file.readLines().mapIndexedNotNull { at, line -> impure.find(line)?.let { "${file.name}:${at + 1}: ${it.value}" } } }.shouldBeEmpty()
    }

    test("no source of commonMain keeps a value between two calls") {
        files.flatMap { file -> kept(file.readLines()).map { "${file.name}: $it" } }.shouldBeEmpty()
    }

    test("what keeps a value is seen: on a file's own level, in an object, in what can be filled; a function's own is not") {
        val source = """
            private var drawn = 0
            internal val seen = mutableMapOf<String, Int>()
            val times by lazy { 1 }
            val fixed = listOf(1)
            object Kept {
                private var last = ""
            }
            fun screen(): Int {
                var used = 0
                val lines = ArrayList<String>()
                return used
            }
        """.trimIndent().lines()
        kept(source).map(String::trim) shouldContainExactly listOf(
            "private var drawn = 0", "internal val seen = mutableMapOf<String, Int>()", "val times by lazy { 1 }", "private var last = \"\"",
        )
    }
})
