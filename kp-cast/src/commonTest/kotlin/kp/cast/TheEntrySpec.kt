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
    val contract = listOf("cast-check", "artefact-check", "walk", "gate", "marks", "ratify", "reopen", "grant", "cast-install")

    test("a command that is not one of the contract's exits 2 and names it") {
        val ran = entry(listOf("frobnicate", "--cast", "cast"))
        ran.exit shouldBe 2
        ran.printed.joinToString("\n") shouldContain "'frobnicate'"
    }

    test("with no command it prints the nine commands of the contract, one a line, and exits 2") {
        val ran = entry(emptyList())
        ran.printed shouldBe contract
        ran.exit shouldBe 2
    }

    test("every command of the contract is built (KT-a S3.1): none says that it is not built") {
        contract.forEach { command ->
            val ran = entry(listOf(command))
            ran.exit shouldBe 2
            (ran.printed + ran.errors).joinToString("\n").contains("not built") shouldBe false
        }
    }

    test("--help prints the same list and exits 0") {
        val ran = entry(listOf("--help"))
        ran.printed shouldBe contract
        ran.exit shouldBe 0
    }
})
