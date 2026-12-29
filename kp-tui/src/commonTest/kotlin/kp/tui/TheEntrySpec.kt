package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kp.cli.Frame
import kp.cli.FrameJson

/** The program's forms and its exits (`kb/contracts.md` §8), as far as KB S0.1 builds them; and kp-cli's `hello` (§3). */
class TheEntrySpec : FunSpec({
    fun off(vararg arguments: String) = entry(arguments.toList(), "jvm") { false }
    fun on(vararg arguments: String) = entry(arguments.toList(), "jvm") { true }

    test("--version prints one line, the program, its version and its target, and exits 0") {
        off("--version") shouldBe Entry(out = "kp-tui 1 jvm\n", exit = 0)
    }

    test("a form that is none of the three prints the three on standard error and exits 2") {
        for (none in listOf(listOf("--bogus"), listOf("-v"), listOf("dsk", "--print", "inbox"), listOf("--print"), listOf("--print", "--version"), listOf(""))) {
            withClue(none) { on(*none.toTypedArray()) shouldBe Entry(err = FORMS, exit = 2) }
        }
        FORMS.lines().map { it.removePrefix("usage:").trim() } shouldBe
            listOf("kp-tui [<office>…]", "kp-tui --print <view> [<word>…] [<office>…]", "kp-tui --version", "")
    }

    test("a word after --version is a form that is none: exit 2") {
        on("--version", "dsk") shouldBe Entry(err = FORMS, exit = 2)
    }

    test("--print of an office says that it is not built yet and exits 2, on a terminal or not") {
        val notYet = Entry(err = "kp-tui: --print of an office is not built yet; with - as the last word it reads the frames of kp feed on its input\n", exit = 2)
        for (said in listOf(off("--print", "inbox"), on("--print", "inbox"), on("--print", "item", "#4127", "dsk"))) said shouldBe notYet
    }

    test("with no terminal and no --print it says so and exits 2, with an office named or none") {
        val none = Entry(err = "kp-tui: no terminal here: its input and its output must both be one\n", exit = 2)
        off() shouldBe none
        off("dsk", "hartland") shouldBe none
    }

    test("on a terminal it prints one line and stays open") {
        on("dsk") shouldBe Entry(out = "kp-tui 1: no screen is built yet; Enter or Ctrl-C leaves\n", exit = null)
    }

    test("Ctrl-C as a byte is 130; Enter and the end of the input are 0; any other key waits on") {
        leaves(byteArrayOf(3)) shouldBe 130
        leaves("dsk\n".encodeToByteArray()) shouldBe 0
        leaves("\r".encodeToByteArray()) shouldBe 0
        leaves(byteArrayOf()) shouldBe 0
        leaves("jk".encodeToByteArray()) shouldBe null
        leaves(byteArrayOf('x'.code.toByte(), 3, 10)) shouldBe 130
    }

    test("the hello of the feed's contract decodes with kp-cli's shape, a field it does not know passed over: feed 1") {
        val hello = """{"hello": {"feed": 1, "office": "dsk", "beat": "5s", "kinds": ["inbox", "holds", "stages", "seats", "messages", "budgets", "plan"], "first": ["inbox", "holds", "stages"], "goes": {"inbox": "first", "stages": "first"}}}"""
        FrameJson.decodeFromString(Frame.serializer(), hello).hello?.feed shouldBe 1
    }
})
