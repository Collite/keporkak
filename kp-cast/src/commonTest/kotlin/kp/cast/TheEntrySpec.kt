package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The program's entry as a function of its arguments (KT-a S0.1 T1): what it printed and its exit code, against the
 * commands and the exits of kt/contracts.md §8. A command of the contract not built yet names itself as not built.
 */
class TheEntrySpec : FunSpec({
    // kt/contracts.md §8, in its order: written here, not read from the program, so a command dropped there is seen.
    val contract = listOf("cast-check", "artefact-check", "walk", "gate", "marks", "ratify", "reopen", "grant")

    test("a command that is not one of the contract's exits 2 and names it") {
        val ran = entry(listOf("frobnicate", "--cast", "cast"))
        ran.exit shouldBe 2
        ran.printed.joinToString("\n") shouldContain "'frobnicate'"
    }

    test("with no command it prints the eight commands of the contract, one a line, and exits 2") {
        val ran = entry(emptyList())
        ran.printed shouldBe contract
        ran.exit shouldBe 2
    }

    test("a command of the contract that is not built yet exits 2 and says that it is not built") {
        contract.filter { it !in listOf("cast-check", "artefact-check", "walk", "marks", "ratify", "reopen", "grant") }.also { it shouldBe listOf("gate") }.forEach { command ->
            val ran = entry(listOf(command))
            ran.exit shouldBe 2
            ran.printed.joinToString("\n") shouldContain "$command is not built"
        }
    }

    test("--help prints the same list and exits 0") {
        val ran = entry(listOf("--help"))
        ran.printed shouldBe contract
        ran.exit shouldBe 0
    }
})
