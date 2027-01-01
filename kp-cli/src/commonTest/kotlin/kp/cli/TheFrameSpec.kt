package kp.cli

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * The frame (contracts.md §6, Amendment 126; KB's K-1): the line `{"frame": {…}}`, and the shapes of `kb/contracts.md` §3
 * and §4 as drawn on 2026-12-27.
 */
class TheFrameSpec : FunSpec({
    // KB's three example lines: §3's hello and head as written; §4's view, its object under "view", on one line.
    val hello = """{"hello": {"feed": 1, "office": "dsk", "beat": "5s", "kinds": ["inbox", "holds", "stages", "seats", "messages", "budgets", "plan"], "first": ["inbox", "holds", "stages"]}}"""
    val head = """{"head": {"seq": 48211, "at": "2026-12-25T13:02:07Z", "line": "office dsk · rules 278b46af6c93 · log at seq 48211", "presence": "Bora: present", "counts": "1 ticket · 0 told · 2 holds · 1 stage · 5 seats", "sitting": {"gives": false, "reason": "seats write folders that programs outside the fence run from"}}}"""
    val view = """{"view": {"name": "inbox", "seq": 48211, "title": "inbox · 2", "empty": "nothing waits for Bora",
 "shown": [2, 2],
 "rows": [
  {"key": "#4127",
   "line": "#4127 · B · ruling-request · KP/P4/S4.14 · from pool",
   "enter": ["view", "item", "#4127"],
   "prints": ["show", "4127"],
   "hands": [
     {"key": "R", "name": "rule", "words": ["rule", "4127"], "first": 1, "tail": ["seat=reviewer-5"], "text": true,
      "default": "cleared", "reaches": "pool", "signed": "signed by Bora"},
     {"key": "D", "name": "decline", "words": ["decline", "4127"], "first": 0, "tail": [], "text": true, "reaches": "pool",
      "signed": "signed by Bora"}
   ]}
 ]}}"""

    fun compact(json: String) = Json.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(json))
    fun again(json: String) = FrameJson.encodeToString(Frame.serializer(), FrameJson.decodeFromString(Frame.serializer(), json))

    test("KB's three example lines decode and encode to themselves") {
        for (line in listOf(hello, head, view)) again(line) shouldBe compact(line)
    }

    test("they decode to the shapes KB draws") {
        FrameJson.decodeFromString(Frame.serializer(), hello).hello?.first shouldBe listOf("inbox", "holds", "stages")
        FrameJson.decodeFromString(Frame.serializer(), head).head?.sitting shouldBe Sitting(false, "seats write folders that programs outside the fence run from")
        val hands = FrameJson.decodeFromString(Frame.serializer(), view).view!!.rows!!.single().hands!!
        hands.map { it.key to it.default } shouldBe listOf("R" to "cleared", "D" to null)
        hands[1].tail shouldBe emptyList()
    }

    test("a row with no key: a line of the office's between rows") {
        val line = """{"view":{"name":"holds","seq":7,"title":"holds · 1","empty":"no holds","rows":[{"key":"h1","line":"a hold"},{"line":"solved in the last day"}]}}"""
        val rows = FrameJson.decodeFromString(Frame.serializer(), line).view!!.rows!!
        rows.map { it.key } shouldBe listOf("h1", null)
        again(line) shouldBe line
    }

    test("a view with lines and no rows") {
        val line = """{"view":{"name":"item #4127","seq":9,"title":"#4127","empty":"","lines":["one","two"],"typed":["sudo kp reverse 4131"]}}"""
        val shown = FrameJson.decodeFromString(Frame.serializer(), line).view!!
        (shown.lines to shown.rows) shouldBe (listOf("one", "two") to null)
        again(line) shouldBe line
    }

    test("a head with no sitting") {
        val line = """{"head":{"seq":1,"at":"2026-12-27T11:00:00Z","line":"office dsk","presence":"Bora: away","counts":"0 tickets"}}"""
        FrameJson.decodeFromString(Frame.serializer(), line).head!!.sitting shouldBe null
        again(line) shouldBe line
    }

    test("an unknown field is passed over, never a failure; an unknown kind of frame decodes to none of the three") {
        val line = """{"head":{"seq":1,"at":"t","line":"l","presence":"p","counts":"c","colour":"red","sitting":{"gives":true,"why":1}}}"""
        FrameJson.decodeFromString(Frame.serializer(), line).head!!.sitting shouldBe Sitting(true)
        FrameJson.decodeFromString(Frame.serializer(), """{"bye":{"at":"t"}}""") shouldBe Frame()
    }

    test("the client prints a frame as one line: the object under frame, compact, keys in the order received, nothing added") {
        val machine = FakeMachine(lines("""{"frame": {"zeta": 1, "alpha": {"b": [1, 2.50, "ü  "], "a": null}}}""", """{"done": true, "code": 0}"""))
        client(listOf("feed"), machine) shouldBe 0
        machine.printed.toString() shouldBe """{"zeta":1,"alpha":{"b":[1,2.5,"ü """ + " " + """"],"a":null}}""" + "\n"
    }

    test("S5.16 T3: hello.goes and sitting.accepted — a frame written and read again is the same") {
        val hello = """{"hello":{"feed":1,"office":"dsk","beat":"5s","kinds":["inbox","stages","seats","messages","plan"],"first":["inbox","stages"],"goes":{"inbox":"first","stages":"first"}}}"""
        FrameJson.decodeFromString(Frame.serializer(), hello).hello!!.goes shouldBe mapOf("inbox" to "first", "stages" to "first")
        again(hello) shouldBe hello
        val head = """{"head":{"seq":3,"at":"2026-12-28T08:00:00Z","line":"office dsk","presence":"Bora: present","counts":"0 tickets","sitting":{"gives":true,"accepted":["fence.written-and-run"]}}}"""
        FrameJson.decodeFromString(Frame.serializer(), head).head!!.sitting shouldBe Sitting(true, accepted = listOf("fence.written-and-run"))
        again(head) shouldBe head
        val note = """{"view":{"name":"inbox","seq":1,"title":"inbox · 1","empty":"e","rows":[{"key":"m-1","line":"l","hands":[{"key":"S","name":"seen","words":["seen","m-1"],"first":0,"tail":[],"text":false,"note":"sends no message","signed":"signed by Bora"}]}]}}"""
        FrameJson.decodeFromString(Frame.serializer(), note).view!!.rows!!.single().hands!!.single().note shouldBe "sends no message"
        again(note) shouldBe note
    }

    test("S5.16 T3: a frame with fields it does not know decodes — at every level — and drops only them") {
        val line = """{"hello":{"feed":1,"office":"dsk","beat":"5s","kinds":[],"first":[],"goes":{},"later":{"x":1}},"head":{"seq":1,"at":"t","line":"l","presence":"p","counts":"c","sitting":{"gives":false,"reason":"r","accepted":[],"since":"t"}},"view":{"name":"v","seq":1,"title":"t","empty":"e","rows":[{"line":"x","colour":"red"}],"budget":3}}"""
        val frame = FrameJson.decodeFromString(Frame.serializer(), line)
        frame.hello!!.goes shouldBe emptyMap()
        frame.head!!.sitting shouldBe Sitting(false, "r", emptyList())
        frame.view!!.rows!!.single() shouldBe Row(line = "x")
    }

    test("S5.16 T12: kp view and kp feed print their frames one a line; kp feed and kp transcript --follow watch kp's input, kp view does not") {
        for (words in listOf(listOf("view", "inbox"), listOf("feed"), listOf("transcript", "coder-1", "--follow"), listOf("transcript", "coder-1"))) {
            val machine = Watching(FakeMachine(lines("""{"frame": {"view": {"name": "inbox"}}}""", """{"frame": {"head": {"seq": 2}}}""", """{"done": true, "code": 0}""")))
            client(words, machine) shouldBe 0
            machine.inner.printed.toString() shouldBe """{"view":{"name":"inbox"}}""" + "\n" + """{"head":{"seq":2}}""" + "\n"
            machine.watched shouldBe (words.first() == "feed" || "--follow" in words)
        }
    }

    test("S5.16 T12, S5.7: kp --client prints version 3 — S5.7 taught it kp start, the marks beside the socket and that an unknown line is a newer office") {
        val machine = FakeMachine(emptyList())
        client(listOf("--client"), machine) shouldBe 0
        machine.printed.toString() shouldBe "kp-cli 3 jvm\n"
    }

    test("S5.7 T10: a text, a frame and a kind of line the client does not know, in order: at the unknown one it says it is older, and ends") {
        val machine = FakeMachine(lines("""{"text": "a"}""", """{"frame": {"hello": {"feed": 1}}}""", """{"figure": {"x": 1}}""", """{"done": true, "code": 0}"""))
        client(listOf("feed"), machine) shouldBe NO_DAEMON
        machine.printed.toString() shouldBe "a\n" + """{"hello":{"feed":1}}""" + "\n"
        machine.errors.toString() shouldBe "$OLDER\n"
    }
})

/** S5.16 T12: a [FakeMachine] that notes whether the client asked it to watch its input. */
private class Watching(val inner: FakeMachine) : Machine by inner {
    var watched = false

    override fun watchInput(link: Link) {
        watched = true
    }
}
