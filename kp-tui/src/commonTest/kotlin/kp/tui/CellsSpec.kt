package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** A line cut by its cells, with the widths a terminal gives (KB S1.2 T7). */
class CellsSpec : FunSpec({
    /** A whale and a woman take two cells, an accent written over a letter none, and a woman joined to her computer two together. */
    fun width(text: String): Int = text.replace("👩\u200d💻", "鯨").replace("👩", "鯨").replace("💻", "鯨").replace("🐋", "鯨").sumOf { sign ->
        when (sign) { '鯨' -> 2; '\u0301', '\u200d' -> 0; else -> 1 }.toInt()
    }

    test("a text is cut where its cells end, never inside a sign") {
        val cuts = listOf(
            Triple("abcdef", 4, "abcd"), Triple("abcd", 4, "abcd"), Triple("abcd", 0, ""), Triple("", 4, ""),
            Triple("鯨鯨鯨", 4, "鯨鯨"), Triple("鯨鯨鯨", 5, "鯨鯨"), Triple("a🐋🐋", 4, "a🐋"), Triple("🐋🐋", 4, "🐋🐋"), Triple("a·b·c", 3, "a·b"),
        )
        for ((text, cells, cut) in cuts) withClue("$text at $cells") { cutBy(text, cells, ::width) shouldBe cut }
    }

    test("what is written over a sign or joined to it goes with it, and takes no cell") {
        cutBy("e\u0301e\u0301e\u0301", 2, ::width) shouldBe "e\u0301e\u0301"
        cutBy("👩\u200d💻👩\u200d💻", 2, ::width) shouldBe "👩\u200d💻"
        cutBy("👩\u200d💻👩\u200d💻", 3, ::width) shouldBe "👩\u200d💻"
        cutBy("👩💻", 2, ::width) shouldBe "👩"
    }

    test("nothing is asked of plain letters, and a text without end is cut soon") {
        var asked = 0
        val counted = { text: String -> asked++; width(text) }
        cutBy("x".repeat(1_000_000), 80, counted).length shouldBe 80
        asked shouldBe 0
        cutBy("鯨".repeat(1_000_000), 80, counted).length shouldBe 40
        (asked < 200) shouldBe true
    }

    test("accents without end over one letter are asked for in short pieces") {
        var longest = 0
        cutBy("e" + "\u0301".repeat(10_000), 4) { text -> longest = maxOf(longest, text.length); width(text) }.length shouldBe 10_001
        (longest <= 33) shouldBe true
    }
})
