package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The bytes of a pipe as lines, wherever the pipe breaks them (KB S1.2 T5). */
class PiecesSpec : FunSpec({
    /** The lines of these [parts], brought one after another, and how many were too long. */
    fun read(parts: List<ByteArray>, ended: Boolean = true): Pair<List<String>, Int> {
        var rest = Rest()
        val lines = ArrayList<String>()
        var tooLong = 0
        for ((at, part) in parts.withIndex()) pieces(rest, part, ended && at == parts.lastIndex).let { rest = it.rest; lines += it.lines; if (it.tooLong) tooLong++ }
        return lines to tooLong
    }

    test("lines broken at every place, also inside a character, are the lines that were written") {
        val text = "příliš\n\n鯨 🐋\r\nlast".encodeToByteArray()
        for (size in 1..text.size) withClue(size) {
            read(text.asList().chunked(size) { it.toByteArray() }) shouldBe (listOf("příliš", "", "鯨 🐋\r", "last") to 0)
        }
    }

    test("a line that is not ended yet waits; at the end of the pipe it is a line, and nothing is none") {
        read(listOf("a\nb".encodeToByteArray()), ended = false) shouldBe (listOf("a") to 0)
        read(listOf("a\nb".encodeToByteArray(), ByteArray(0))) shouldBe (listOf("a", "b") to 0)
        read(listOf("a\n".encodeToByteArray(), ByteArray(0))) shouldBe (listOf("a") to 0)
    }

    test("a line longer than a megabyte is dropped whole and told once; the lines before and after it are read") {
        val piece = ByteArray(65_536) { 'x'.code.toByte() }
        read(listOf("a\n".encodeToByteArray()) + List(40) { piece } + listOf("y\nb\n".encodeToByteArray())) shouldBe (listOf("a", "b") to 1)
        read(listOf("a\n".encodeToByteArray()) + List(40) { piece }) shouldBe (listOf("a") to 1)
        read(List(16) { piece } + listOf("\nb".encodeToByteArray())).let { (lines, tooLong) -> lines.map { it.length } to tooLong } shouldBe (listOf(1_048_576, 1) to 0)
        read(List(16) { piece } + listOf("x\nb".encodeToByteArray())) shouldBe (listOf("b") to 1)
    }

    test("bytes that are no text are read as the sign for it, and the line stays a line") {
        read(listOf(byteArrayOf(-1, 'a'.code.toByte(), 10, 'b'.code.toByte()))) shouldBe (listOf("\uFFFDa", "b") to 0)
    }
})
