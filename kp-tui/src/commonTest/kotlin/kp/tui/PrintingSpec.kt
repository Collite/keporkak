package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** `--print` of an office: what it starts, when it is over, and its exits 0, 1 and 4 (KB S1.2 T11; `kb/contracts.md` §8, D-22). */
class PrintingSpec : FunSpec({
    fun print(vararg words: String) = Printing(Printed(words.toList(), "dsk"))
    fun Printing.after(vararg events: Event) = events.fold(this) { it, event -> it.after(event) { HOUR } }
    fun Printing.hears(lines: List<String>) = after(*lines.map { Event.Heard(0, it) }.toTypedArray())
    val feed = listOf(Effect.StartFeed(0))

    test("a kind that is fed: the feed is read until its view has come after the first head") {
        val asked = print("seats")
        asked.does shouldBe feed
        asked.entry shouldBe null
        val seats = FIRST_SCREEN.indexOfFirst { "\"seats\", \"seq\"" in it }
        val near = asked.hears(FIRST_SCREEN.take(seats))
        (near.entry to near.does) shouldBe (null to emptyList<Effect>())
        near.hears(listOf(FIRST_SCREEN[seats])).entry shouldBe entry(listOf("--print", "seats", "-"), "jvm", { FIRST_SCREEN }, { HOUR }) { false }
    }

    test("a kind that leads to the first screen: until all of its bands have come") {
        val stages = FIRST_SCREEN.indexOfFirst { "\"stages\", \"seq\"" in it }
        print("inbox").hears(FIRST_SCREEN.take(stages)).entry shouldBe null
        print("inbox").hears(FIRST_SCREEN.take(stages + 1)).entry shouldBe entry(listOf("--print", "inbox", "-"), "jvm", { FIRST_SCREEN }, { HOUR }) { false }
    }

    val view = """{"view": {"name": "reach", "seq": 1, "title": "reach · 1", "empty": "", "rows": [{"key": "a", "line": "a\u001b[2J"}]}}"""

    test("a word that names no kind that is fed ends the feed and is asked once: its title and its lines, with no top") {
        val asked = print("reach").hears(FIRST_SCREEN.take(1))
        asked.does shouldBe listOf(Effect.End(0, listOf("feed")), Effect.Ask(0, listOf("view", "reach")))
        asked.hears(FIRST_SCREEN.drop(1)).does shouldBe emptyList()
        asked.after(Event.Brought(0, listOf("view", "reach"), listOf(view), 0)).entry shouldBe Entry(out = "reach · 1\n  a\\u001b[2J\n", exit = 0)
    }

    test("several words are asked once at the start") {
        val asked = print("messages", "--before", "m-1")
        asked.does shouldBe listOf(Effect.Ask(0, listOf("view", "messages", "--before", "m-1")))
        asked.after(Event.Brought(0, listOf("view", "messages", "--before", "m-1"), listOf("kp: the log holds no message m-1"), 1)).entry shouldBe
            Entry(err = "kp: the log holds no message m-1\n", exit = 1)
    }

    test("no office: 4, whichever way it is missing; an office that answers otherwise: 1") {
        for ((code, exit) in listOf(4 to 4, 255 to 4, 127 to 4, 1 to 1, 2 to 1, 0 to 1)) withClue(code) {
            print("inbox").after(Event.Ended(0, code, "why")).entry!!.exit shouldBe exit
            print("item", "x").after(Event.Brought(0, listOf("view", "item", "x"), listOf("why"), code)).entry shouldBe Entry(err = "why\n", exit = exit)
        }
        print("inbox").after(Event.Ended(0, 255, "No route to host")).entry!!.err shouldBe "kp-tui: dsk cannot be reached: No route to host\n"
        print("item", "x").after(Event.Brought(0, listOf("view", "item", "x"), emptyList(), 1)).entry!!.err shouldBe "dsk printed nothing and ended with 1\n"
    }

    test("an office of another feed: 1, with its one line") {
        print("inbox").hears(listOf("""{"hello": {"feed": 2, "office": "dsk"}}""")).entry shouldBe Entry(err = "kp-tui: dsk speaks feed 2; this kp-tui reads feed 1\n", exit = 1)
    }

    test("it waits two beats, of five seconds until the office has said its own, and then it is 4") {
        fun Printing.at(seconds: Double) = after(Event.Tick((seconds * 1000).toLong()))
        print("inbox").at(9.9).entry shouldBe null
        print("inbox").at(10.0).entry shouldBe Entry(err = "kp-tui: dsk has not answered in 10 seconds\n", exit = 4)
        print("item", "x").at(10.0).entry!!.exit shouldBe 4
        val slow = print("inbox").hears(listOf(FIRST_SCREEN.first().replace("\"5s\"", "\"20s\"")))
        slow.at(39.9).entry shouldBe null
        slow.at(40.0).entry!!.exit shouldBe 4
        // The second question has its own two beats.
        val asked = print("reach").at(9.0).hears(FIRST_SCREEN.take(1))
        asked.at(18.9).entry shouldBe null
        asked.at(19.0).entry!!.exit shouldBe 4
    }
})
