package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

/** What an office is asked once, and a transcript that is followed (KB S1.2 T8, T9). */
class AskedSpec : FunSpec({
    fun first(size: Size = Size(120, 13)) = heard(FIRST_SCREEN, size)
    fun State.does(key: Key): Next = update(this, Event.Pressed(key))
    fun State.brings(words: List<String>, lines: List<String>, code: Int = 0) = update(this, Event.Brought(0, words, lines, code)).state
    val item = listOf("view", "item", "#4127")

    test("a read that fails shows what kp said, escaped, and Esc goes back") {
        val failed = first().does(Key.Enter).state.brings(item, listOf("kp: no item #4127\u001b[2J"), 1)
        failed.drawn().lines.drop(2).take(2) shouldBe listOf("kp view item #4127", "kp: no item #4127\\u001b[2J")
        failed.does(Key.Esc) shouldBe Next(first())
    }

    test("a second Enter while one waits starts no second child, on that screen or on another that leads to the same") {
        val waits = first().does(Key.Enter)
        waits.effects shouldBe listOf(Effect.Ask(0, item))
        waits.state.does(Key.Enter) shouldBe Next(waits.state)
        val twice = waits.state.types(":inbox").does(Key.Enter)
        // The word leads to the first screen, which takes the page away: asked again, it is a new question.
        twice.effects shouldBe listOf(Effect.Ask(0, item))
    }

    test("the same question from two screens is one child, and its answer is on both") {
        val row = """{"key": "a", "line": "a", "enter": ["view", "item", "x"]}"""
        val both = first().hears(0, listOf("seats", "messages").map { """{"view": {"name": "$it", "seq": 1, "title": "$it", "empty": "", "rows": [$row]}}""" })
        val one = both.types(":seats").does(Key.Enter)
        one.effects shouldBe listOf(Effect.Ask(0, listOf("view", "item", "x")))
        val two = one.state.types(":messages").does(Key.Enter)
        two.effects shouldBe emptyList()
        val answered = two.state.brings(listOf("view", "item", "x"), listOf("no view"))
        answered.stack.count { (it.on as? On.Asked)?.lines == listOf("no view") } shouldBe 2
    }

    test("a key that leaves a page that waits ends its child; one that leaves an answer ends none") {
        val waits = first().does(Key.Enter).state
        waits.does(Key.Esc).effects shouldBe listOf(Effect.End(0, item))
        waits.brings(item, listOf("x")).does(Key.Esc).effects shouldBe emptyList()
        waits.does(Key.Typed("?")).effects shouldBe emptyList()
        waits.presses(Key.Typed(":"), Key.Typed("i"), Key.Typed("n"), Key.Typed("b"), Key.Typed("o"), Key.Typed("x")).does(Key.Enter).effects shouldBe listOf(Effect.End(0, item))
        // Gone, and asked again: a new child.
        waits.presses(Key.Esc).does(Key.Enter).effects shouldBe listOf(Effect.Ask(0, item))
    }

    val words = listOf("transcript", "coder-9", "--follow")
    fun State.writes(vararg lines: String) = lines.fold(this) { state, line -> update(state, Event.Written(0, words, line)).state }
    fun transcript(size: Size = Size(120, 9)) = first(size).types(":seats").does(Key.Typed("l")).let { it.effects shouldBe listOf(Effect.Follow(0, words)); it.state }
    fun State.body() = drawn().lines.let { it.drop(2).dropLast(2) }

    test("a transcript opens at its end and follows it") {
        val page = transcript()
        page.body().first() shouldBe "waiting for kp transcript coder-9 --follow on dsk"
        page.writes("one").body() shouldBe listOf("kp transcript coder-9 --follow", "one", "", "", "")
        val five = page.writes(*(1..9).map { "line $it" }.toTypedArray())
        five.body() shouldBe (5..9).map { "line $it" }
        five.writes("line 10").body() shouldBe (6..10).map { "line $it" }
        five.drawn().lines.takeLast(2).first() shouldBe ""
    }

    test("a key that scrolls back stops the following, and the screen says so; the end key follows again") {
        val page = transcript().writes(*(1..9).map { "line $it" }.toTypedArray())
        for ((key, from) in listOf(Key.Up to 4, Key.Typed("k") to 4, Key.PageUp to 1)) withClue(key) {
            val back = page.presses(key)
            back.body() shouldBe (from..from + 4).map { "line $it" }
            val more = back.writes("line 10", "line 11")
            more.body() shouldBe back.body()
            more.drawn().lines.takeLast(2).first() shouldBe "it is not followed: what is written now comes below"
            more.drawn().lines.last().split("   ") shouldContain "<end> follow"
            val end = more.presses(Key.End)
            end.body() shouldBe (7..11).map { "line $it" }
            end.writes("line 12").body() shouldBe (8..12).map { "line $it" }
            end.drawn().lines.takeLast(2).first() shouldBe ""
        }
        // Down to the last line is the end too.
        page.presses(Key.Up, Key.Down).writes("line 10").body() shouldBe (6..10).map { "line $it" }
    }

    test("a transcript that is opened again while it runs has the lines that came before, and both screens go on") {
        val first = transcript().writes(*(1..9).map { "line $it" }.toTypedArray())
        // Whoever reads further up on the one screen follows the end on the other.
        for (page in listOf(first, first.presses(Key.PageUp))) {
            val again = page.types(":seats").does(Key.Typed("l"))
            again.effects shouldBe emptyList()
            again.state.body() shouldBe (5..9).map { "line $it" }
            val more = again.state.writes("line 10")
            more.body() shouldBe (6..10).map { "line $it" }
            more.stack.count { (it.on as? On.Asked)?.lines?.last() == "line 10" } shouldBe 2
            // The child is the first screen's too: it ends with the last of the two.
            more.does(Key.Esc).effects shouldBe emptyList()
        }
        // One that has not written yet is waited for on both.
        transcript().types(":seats").does(Key.Typed("l")).state.body().first() shouldBe "waiting for kp transcript coder-9 --follow on dsk"
    }

    test("a new size keeps the end in sight") {
        val page = transcript().writes(*(1..9).map { "line $it" }.toTypedArray())
        update(page, Event.Sized(Size(120, 7))).state.body() shouldBe (7..9).map { "line $it" }
        update(page, Event.Sized(Size(120, 11))).state.writes("line 10").body() shouldBe (4..10).map { "line $it" }
    }

    test("Esc ends the child; a transcript that has ended itself says so and is not ended again") {
        val page = transcript().writes("one")
        page.does(Key.Esc).effects shouldBe listOf(Effect.End(0, words))
        val ended = page.brings(words, listOf("Connection to dsk closed."), 255)
        ended.body().take(3) shouldBe listOf("kp transcript coder-9 --follow", "one", "Connection to dsk closed.")
        ended.drawn().lines.takeLast(2).first() shouldBe "it is no longer followed: kp ended with 255"
        ended.does(Key.Esc).effects shouldBe emptyList()
        ended.writes("late").body() shouldBe ended.body()
    }

    test("a seat with no transcript is the office's one line") {
        transcript().writes("seat coder-9 has written no transcript yet").brings(words, emptyList()).body() shouldBe
            listOf("kp transcript coder-9 --follow", "seat coder-9 has written no transcript yet", "", "", "")
    }

    test("of a transcript that is followed for days the last ten thousand lines are kept, and the line in sight stays") {
        val long = (1..10_000).fold(transcript()) { state, n -> state.writes("line $n") }
        val back = long.presses(Key.PageUp)
        val more = back.writes("line 10001", "line 10002")
        (more.here.on as On.Asked).lines!!.let { it.size to it.first() } shouldBe (10_000 to "line 3")
        more.body() shouldBe back.body()
    }
})
