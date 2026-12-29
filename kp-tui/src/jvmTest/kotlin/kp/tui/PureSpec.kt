package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import java.io.File

/**
 * `update` and `screen` know no clock, file, process or random source (architecture §2). `commonMain` cannot name the JDK or POSIX;
 * what Kotlin's own library has of these is looked for here, in every source file of it.
 */
class PureSpec : FunSpec({
    test("no source of commonMain names a clock, a random source, the console or a call of the machine's") {
        val files = File("src/commonMain/kotlin").walk().filter { it.extension == "kt" }.toList()
        files.size shouldBeGreaterThan 5
        val impure = Regex("""\b(Clock|TimeSource|TimeMark|measureTime\w*|Random|random|shuffled|Uuid|println|readln\w*|readLine|kotlin\.time|kotlin\.random|kotlinx\.io|expect)\b""")
        files.flatMap { file -> file.readLines().mapIndexedNotNull { at, line -> impure.find(line)?.let { "${file.name}:${at + 1}: ${it.value}" } } }.shouldBeEmpty()
    }
})
