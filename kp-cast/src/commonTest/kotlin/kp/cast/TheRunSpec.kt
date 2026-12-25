package kp.cast

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Running a program (KT-a S1.3 T6), on the JVM where the specs run: real programs of the system, started through
 * [runProgram]. The native side has no spec (architecture §3); the built program's runs in the hand-off are its proof.
 */
class TheRunSpec : FunSpec({
    test("each argument reaches the program as it is: no shell reads a blank, a quote or a dollar") {
        val ran = runProgram(Call("/bin/echo", listOf("a b", "'c'", "\$HOME", "*"), "/"))
        ran.out.decodeToString() shouldBe "a b 'c' \$HOME *\n"
        ran.exit shouldBe 0
    }

    test("the program runs in the working folder it is given") {
        withCast(mapOf("here.txt" to "")) { temporary ->
            val folder = disk.canonicalize(temporary)
            runProgram(Call("/bin/ls", emptyList(), "$folder")).out.decodeToString() shouldBe "here.txt\n"
        }
    }

    test("both streams are kept apart, a NUL byte survives, and the exit code is the program's") {
        val ran = runProgram(Call("/bin/sh", listOf("-c", "printf 'a\\000b'; echo wrong >&2; exit 3"), "/"))
        ran.out.toList() shouldBe listOf('a'.code.toByte(), 0, 'b'.code.toByte())
        ran.err.decodeToString() shouldBe "wrong\n"
        ran.exit shouldBe 3
    }

    test("a program that fills standard error while its output is long does not hang") {
        val ran = runProgram(Call("/bin/sh", listOf("-c", "i=0; while [ \$i -lt 20000 ]; do echo eeeeeeeeeeeeeeee >&2; echo oooooooooooooooo; i=\$((i+1)); done"), "/"))
        ran.out.size shouldBe 20000 * 17
        ran.err.size shouldBe 20000 * 17
    }

    test("a program that is not there cannot be started, and says which") {
        shouldThrow<Unstartable> { runProgram(Call("/kp-cast-no-such-folder/program", emptyList(), "/")) }.message shouldContain "/kp-cast-no-such-folder/program"
    }

    test("the last line is the last one that is not blank") {
        lastLine("one\ntwo\r\n\n  \n".encodeToByteArray()) shouldBe "two"
        lastLine(ByteArray(0)) shouldBe null
    }
})
