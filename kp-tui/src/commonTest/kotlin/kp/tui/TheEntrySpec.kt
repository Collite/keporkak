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
            listOf("kp-tui [<office>…]", "kp-tui --print <view> [<word>…] [-- <office>…]", "kp-tui --version", "")
    }

    test("a word after --version is a form that is none: exit 2") {
        on("--version", "dsk") shouldBe Entry(err = FORMS, exit = 2)
    }

    test("--print: the words before -- are the view's, whatever they begin with, and the one after it is the office") {
        for ((said, print) in listOf(
            listOf("inbox") to Printed(listOf("inbox"), "."),
            listOf("item", "#4127", "--", "dsk") to Printed(listOf("item", "#4127"), "dsk"),
            listOf("messages", "--before", "m-1", "--", "dsk") to Printed(listOf("messages", "--before", "m-1"), "dsk"),
            listOf("inbox", "dsk") to Printed(listOf("inbox", "dsk"), "."),
            listOf("inbox", "--") to Printed(listOf("inbox"), "."),
        )) withClue(said) { for (given in listOf(off("--print", *said.toTypedArray()), on("--print", *said.toTypedArray()))) given shouldBe Entry(print = print) }
    }

    test("--print of no view, of an office that would be an option, or of standard input and an office, is no form") {
        for (none in listOf(listOf("--before", "m-1"), listOf("-"), listOf("--", "dsk"), listOf("", "--", "dsk"), listOf("inbox", "--", "-oProxyCommand=x"), listOf("inbox", "--", ""), listOf("inbox", "-", "--", "dsk"), listOf("inbox", "--", "-"))) {
            withClue(none) { off("--print", *none.toTypedArray()) shouldBe Entry(err = FORMS, exit = 2) }
        }
    }

    test("--print of several offices is not built, and a word with a control character is not sent: one line, exit 2") {
        off("--print", "inbox", "--", "dsk", "hartland") shouldBe Entry(err = "kp-tui: --print of several offices is not built: name one after --\n", exit = 2)
        off("--print", "item", "a\nb") shouldBe Entry(err = "kp-tui: nothing is asked: a word holds a control character\n", exit = 2)
    }

    test("with no terminal and no --print it says so and exits 2, with an office named or none") {
        val none = Entry(err = "kp-tui: no terminal here: its input and its output must both be one\n", exit = 2)
        off() shouldBe none
        off("dsk", "hartland") shouldBe none
    }

    test("on a terminal it prints nothing and stays open with the offices named, or with this machine's") {
        on("dsk", "hartland") shouldBe Entry(exit = null, offices = listOf("dsk", "hartland"))
        on() shouldBe Entry(exit = null, offices = listOf("."))
    }

    test("the hello of the feed's contract decodes with kp-cli's shape, a field it does not know passed over: feed 1") {
        val hello = """{"hello": {"feed": 1, "office": "dsk", "beat": "5s", "kinds": ["inbox", "holds", "stages", "seats", "messages", "budgets", "plan"], "first": ["inbox", "holds", "stages"], "goes": {"inbox": "first", "stages": "first"}}}"""
        FrameJson.decodeFromString(Frame.serializer(), hello).hello?.feed shouldBe 1
    }
})
