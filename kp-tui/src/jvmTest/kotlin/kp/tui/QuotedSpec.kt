package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File

/** ssh gives an office's shell one line; what a shell of sh's family makes of it are the words that were meant, and never a command. */
class QuotedSpec : FunSpec({
    val shells = listOf("/bin/sh", "/bin/bash", "/bin/zsh").filter { File(it).canExecute() }

    /** What the [shell] prints for this command's line, `kp` played by a function that prints each word and a mark. */
    fun printed(shell: String, command: List<String>): String {
        // A program is given each argument as far as its first NUL; what is after the host ssh joins with spaces.
        val line = command.let { it.drop(it.indexOf("dsk") + 1) }.joinToString(" ") { it.substringBefore('\u0000') }
        val started = ProcessBuilder(shell, "-c", "kp() { for word in \"\$@\"; do printf '%s\\001' \"\$word\"; done; }; $line").redirectErrorStream(true).start()
        return started.inputStream.readBytes().decodeToString().also { started.waitFor() }
    }

    test("a shell reads the words back as they were") {
        val words = listOf(
            "view", "item", "#4127", "a b", "it's", "", "\$HOME", "`id`", "\\", "a\\", "\\'", "\"", "*", "~", "--match", "KP/P5/S5.9", "čtyři", "a;b", "a&b", "!x", "=ls", "=nothing", "a=b", "[a]", "{a,b}", "%1",
        )
        for (shell in shells) withClue(shell) { printed(shell, command("dsk", words, null)!!).split('\u0001').dropLast(1) shouldBe words }
    }

    test("no command is made of a word with a control character: a NUL would cut it before its closing quote, and the next word would run") {
        for (code in (0..31) + (127..159)) for (shell in shells) withClue("$shell $code") {
            val made = command("dsk", listOf("view", "a${Char(code)}b", ";echo RUNS #"), null)
            // What a shell would do with it, had one been made.
            made?.let { "RUNS" in printed(shell, it).replace(";echo RUNS #", "") } shouldBe null
            made shouldBe null
        }
    }
})
