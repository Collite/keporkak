package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The cursor is held on a row's key when the rows come and go (architecture §4.2; design §4.6). */
class CursorSpec : FunSpec({
    fun row(key: String?, line: String = key.orEmpty()) = "{" + (key?.let { "\"key\": \"$it\", " } ?: "") + "\"line\": \"$line\"}"
    fun view(vararg keys: String?) = """{"view": {"name": "seats", "seq": 1, "title": "seats", "empty": "no seat is in use", "rows": [${keys.joinToString { row(it) }}]}}"""
    fun seats(vararg keys: String?) = heard(FIRST_SCREEN.take(2) + view(*keys)).types(":seats")
    fun State.on(): String? = drawn().let { it.cursor?.let { at -> it.lines[at] } }

    test("a row above it comes or goes: the cursor stays on its key") {
        val on = seats("a", "b", "c").presses(Key.Down)
        on.on() shouldBe "> b"
        on.hears(0, listOf(view("x", "y", "a", "b", "c"))).on() shouldBe "> b"
        on.hears(0, listOf(view("b", "c"))).on() shouldBe "> b"
    }

    test("its row is gone: the cursor stays at the same place, and at the end of a list that is shorter") {
        val on = seats("a", "b", "c").presses(Key.Down)
        on.hears(0, listOf(view("a", "c", "d"))).on() shouldBe "> c"
        on.hears(0, listOf(view("a"))).on() shouldBe "> a"
        on.hears(0, listOf(view())).on() shouldBe null
        on.hears(0, listOf(view(), view("a", "b", "c"))).on() shouldBe "> b"
    }

    test("a row that has moved under it is not followed back: the cursor is on the key it stood on last") {
        seats("a", "b", "c").presses(Key.Down).hears(0, listOf(view("a", "c"), view("a", "b", "c"))).on() shouldBe "> c"
    }

    test("it never rests on a row with no key, and passes over it both ways") {
        val on = seats(null, "a", null, "b", null)
        on.on() shouldBe "> a"
        on.presses(Key.Down).on() shouldBe "> b"
        on.presses(Key.Down, Key.Down).on() shouldBe "> b"
        on.presses(Key.Down, Key.Up, Key.Up).on() shouldBe "> a"
        seats(null, null).on() shouldBe null
    }

    test("two rows with one key are the office's fault: the cursor can be on either, and lands on the first when both have moved") {
        val on = seats("a", "b", "b").presses(Key.Down, Key.Down)
        on.drawn().cursor shouldBe 5
        on.hears(0, listOf(view("a", "b", "b"))).drawn().cursor shouldBe 5
        on.hears(0, listOf(view("b", "b"))).drawn().cursor shouldBe 3
    }

    test("a view replaces the one of its name whole, and no other") {
        val on = seats("a", "b")
        on.hears(0, listOf(view("c"))).drawn().lines.filter { it.startsWith("> ") || it.startsWith("  ") } shouldBe listOf("> c")
        on.hears(0, listOf(view("c"))).offices[0].views.keys shouldBe setOf("seats")
    }

    test("the offices stand in the order they were named at the start, heard or not") {
        started(listOf("mac", "dsk"), Size(80, 24)).hears(1, DSK_OF_TWO).offices.map { it.word to (it.head != null) } shouldBe listOf("mac" to false, "dsk" to true)
    }
})
