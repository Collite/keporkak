package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

/** The messages of one office: older ones below the newest, and those of the whole log that match (KB S1.2 T10; architecture §4.2). */
class MessagesSpec : FunSpec({
    /** The view `messages`, newest first, with the messages of these numbers. */
    fun view(numbers: Iterable<Int>, of: Int = 48211, name: String = "messages") = numbers.toList().let { rows ->
        """{"view": {"name": "$name", "seq": 1, "title": "messages · $of", "empty": "the log holds no message", "shown": [${rows.size}, $of], "rows": [${
            rows.joinToString { """{"key": "m-$it", "line": "m-$it · note", "enter": ["view", "message", "m-$it"]}""" }}]}}"""
    }
    fun nothing(empty: String) = """{"view": {"name": "messages", "seq": 1, "title": "messages · 5", "empty": "$empty", "shown": [0, 5], "rows": []}}"""
    fun State.does(key: Key): Next = update(this, Event.Pressed(key))
    fun State.brings(words: List<String>, vararg lines: String, code: Int = 0) = update(this, Event.Brought(0, words, lines.toList(), code)).state
    fun State.body() = drawn().lines.let { it.drop(2).dropLast(2) }.dropLastWhile { it.isEmpty() }
    fun before(key: Int) = listOf("view", "messages", "--before", "m-$key")
    fun matching(text: String) = listOf("view", "messages", "--match", text)

    fun messages(numbers: IntProgression = 9 downTo 7) = heard(FIRST_SCREEN + view(numbers), Size(120, 20)).types(":messages")
    val title = "messages · 48211 · 3 of 48211"

    test("Down at the last held row asks for older ones once, and they come below") {
        val last = messages().presses(Key.Down, Key.Down)
        val asked = last.does(Key.Down)
        asked.effects shouldBe listOf(Effect.Ask(0, before(7)))
        asked.state.body() shouldBe listOf(title, "  m-9 · note", "  m-8 · note", "> m-7 · note", "  dsk is asked for older ones")
        for (key in listOf(Key.Down, Key.Typed("j"), Key.PageDown)) withClue(key) { asked.state.does(key).effects shouldBe emptyList() }
        val older = asked.state.brings(before(7), view(6 downTo 5, name = "messages --before m-7"))
        older.body() shouldBe listOf(title, "  m-9 · note", "  m-8 · note", "> m-7 · note", "older", "  m-6 · note", "  m-5 · note")
        older.does(Key.Down).effects shouldBe emptyList()
        older.presses(Key.Down, Key.Down).does(Key.Down).effects shouldBe listOf(Effect.Ask(0, before(5)))
    }

    test("a row that is not the last asks nothing; nor does any row of another kind, of all messages, or of all offices") {
        messages().does(Key.Down).effects shouldBe emptyList()
        messages().does(Key.PageDown).effects shouldBe emptyList()
        messages().does(Key.End).effects shouldBe emptyList()
        heard(FIRST_SCREEN).types(":seats").presses(Key.Down).does(Key.Down).effects shouldBe emptyList()
        val all = view(3 downTo 1, of = 3).replace("\"shown\": [3, 3], ", "")
        heard(FIRST_SCREEN + all).types(":messages").presses(Key.End).does(Key.Down).effects shouldBe emptyList()
    }

    test("when the office has none it says so in its own words, and is not asked again") {
        val none = messages().presses(Key.End).does(Key.Down).state.brings(before(7), nothing("the log holds no message before m-7"))
        none.body().last() shouldBe "  the log holds no message before m-7"
        none.does(Key.Down).effects shouldBe emptyList()
    }

    test("a question that fails says what kp said, and Down asks again") {
        val failed = messages().presses(Key.End).does(Key.Down).state.brings(before(7), "kp: no daemon answers", code = 4)
        failed.body().last() shouldBe "  kp: no daemon answers"
        failed.does(Key.Down).effects shouldBe listOf(Effect.Ask(0, before(7)))
        failed.does(Key.Down).state.body().last() shouldBe "  dsk is asked for older ones"
    }

    test("new messages come above, and none is missing between them and the older ones") {
        val older = messages().presses(Key.End).does(Key.Down).state.brings(before(7), view(6 downTo 5))
        val more = older.hears(0, listOf(view(11 downTo 9)))
        more.body() shouldBe listOf(title, "  m-11 · note", "  m-10 · note", "  m-9 · note", "older", "  m-8 · note", "> m-7 · note", "  m-6 · note", "  m-5 · note")
        // So many new ones that the two do not meet: what is between them is not known, and Down asks for it.
        val gap = older.hears(0, listOf(view(30 downTo 28)))
        gap.body() shouldBe listOf(title, "  m-30 · note", "  m-29 · note", "> m-28 · note")
        gap.does(Key.Down).effects shouldBe listOf(Effect.Ask(0, before(28)))
    }

    test("new messages while the office is asked: the answer still comes below the row it was asked with") {
        val asked = messages().presses(Key.End).does(Key.Down).state.hears(0, listOf(view(10 downTo 8)))
        asked.brings(before(7), view(6 downTo 5)).body() shouldBe
            listOf(title, "  m-10 · note", "  m-9 · note", "  m-8 · note", "older", "> m-7 · note", "  m-6 · note", "  m-5 · note")
    }

    test("/ and Enter ask the office for the matches of its whole log; until they come the held rows are narrowed under a line that says so") {
        val typed = messages().types("/m-8")
        typed.body() shouldBe listOf("$title · 1 of 3 matching", "> m-8 · note")
        val asked = typed.does(Key.Enter)
        asked.effects shouldBe listOf(Effect.Ask(0, matching("m-8")))
        asked.state.body() shouldBe listOf("dsk is asked for the messages of its whole log that match m-8", "$title · 1 of 3 matching", "> m-8 · note")
        val came = asked.state.brings(matching("m-8"), view(listOf(88, 80, 8), of = 40))
        came.body() shouldBe listOf("messages · 40 · 3 of 40", "> m-88 · note", "  m-80 · note", "  m-8 · note")
        // What the feed brings meanwhile changes nothing of it.
        came.hears(0, listOf(view(11 downTo 9))).body() shouldBe came.body()
        // Below its last row are older ones that match.
        came.presses(Key.End).does(Key.Down).effects shouldBe listOf(Effect.Ask(0, before(8) + listOf("--match", "m-8")))
    }

    test("Esc returns to the fed view, and ends what is still asked") {
        val asked = messages().types("/m-8").does(Key.Enter).state
        val back = asked.does(Key.Esc)
        back.effects shouldBe listOf(Effect.End(0, matching("m-8")))
        back.state.body().first() shouldBe title
        val came = asked.brings(matching("m-8"), view(listOf(88), of = 40))
        came.drawn().lines.last().split("   ") shouldContain "<esc> all rows"
        came.does(Key.Esc).let { it.effects to it.state.body().first() } shouldBe (emptyList<Effect>() to title)
        // Leaving the screen ends the question for older ones too.
        messages().presses(Key.End, Key.Down).does(Key.Esc).effects shouldBe listOf(Effect.End(0, before(7)))
    }

    test("no match, and a question that fails, are the office's words") {
        val asked = messages().types("/xyz").does(Key.Enter).state
        asked.brings(matching("xyz"), nothing("no message matches xyz")).body() shouldBe listOf("messages · 5 · 0 of 5", "  no message matches xyz")
        asked.brings(matching("xyz"), "kp: no daemon answers", code = 4).body() shouldBe listOf("kp: no daemon answers", "$title · 0 of 3 matching")
    }

    test("on any other list Enter asks nothing and the narrowing stays; so does an empty text") {
        heard(FIRST_SCREEN).types(":seats").types("/coder").does(Key.Enter).effects shouldBe emptyList()
        messages().types("/").does(Key.Enter).let { it.effects to it.state.body().first() } shouldBe (emptyList<Effect>() to title)
    }
})
