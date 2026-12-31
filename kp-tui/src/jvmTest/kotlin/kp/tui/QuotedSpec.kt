package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** ssh gives an office's shell one line; what a shell makes of it are the words that were meant. */
class QuotedSpec : FunSpec({
    test("a shell reads the words back as they were") {
        val words = listOf("view", "item", "#4127", "a b", "it's", "", "\$HOME", "`id`", "a\nb", "\\", "\"", "*", "~", "--match", "KP/P5/S5.9", "čtyři", "a;b", "a&b", "!x")
        // What is after the host, joined as ssh joins it, `kp` played by a function that prints each word and a mark.
        val line = command("dsk", words, null).let { it.drop(it.indexOf("dsk") + 1) }.joinToString(" ")
        val shell = ProcessBuilder("/bin/sh", "-c", "kp() { for word in \"\$@\"; do printf '%s\\001' \"\$word\"; done; }; $line").redirectErrorStream(true).start()
        shell.inputStream.readBytes().decodeToString().split('\u0001').dropLast(1) shouldBe words
        shell.waitFor() shouldBe 0
    }
})
