package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** `kp-tui --print <view> [<word>…] -`: a screen from frames on the input (KB S1.1, flag 9). */
class PrintSpec : FunSpec({
    fun printed(vararg words: String, frames: List<String> = FIRST_SCREEN) = entry(listOf("--print", *words), "jvm", { frames }, { HOUR }) { false }

    test("--print inbox - writes the first screen of §7.2, without its foot") {
        printed("inbox", "-") shouldBe Entry(
            out = """
                office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · not signed in

                inbox · 2
                > #4127 · B · ruling-request · KP/P5/S5.9 · from principal
                  m-0512 · status-report · KP/P5/S5.9 · from teamlead-1

                holds · 1
                  reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04

                stages · 1
                  KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100
            """.trimIndent() + "\n",
            exit = 0,
        )
    }

    test("a kind with a screen of its own, a page the frames hold, and a line of any length: nothing is cut") {
        printed("seats", "-").out.lines()[2] shouldBe "seats · 2"
        val long = "x".repeat(5000)
        val page = """{"view": {"name": "item #4127", "seq": 1, "title": "#4127", "empty": "", "lines": ["$long"]}}"""
        printed("item", "#4127", "-", frames = FIRST_SCREEN + page).out.lines().drop(2) shouldBe listOf("#4127", long, "")
    }

    test("frames that hold no such view, and an office of another feed, are exit 1, said on the error stream") {
        printed("whales", "-") shouldBe Entry(err = "kp-tui: the frames hold no view whales\n", exit = 1)
        printed("inbox", "-", frames = emptyList()) shouldBe Entry(err = "kp-tui: the frames hold no view inbox\n", exit = 1)
        printed("inbox", "-", frames = listOf("""{"hello": {"feed": 2, "office": "dsk"}}""")) shouldBe Entry(err = "kp-tui: dsk speaks feed 2; this kp-tui reads feed 1\n", exit = 1)
    }

    test("no view, or a first word that is an option, is a form that is none: exit 2") {
        for (none in listOf(listOf("-"), listOf("--version", "-"), listOf("-", "-"))) printed(*none.toTypedArray()).exit shouldBe 2
    }

    test("a later word may begin with -, as the office's own words do: a view the frames do not hold") {
        printed("messages", "--before", "m-1", "-") shouldBe Entry(err = "kp-tui: the frames hold no view messages --before m-1\n", exit = 1)
    }
})
