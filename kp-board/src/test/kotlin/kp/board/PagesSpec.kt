package kp.board

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * KP/P4/S4.4 T5, at the board's own seam (contracts.md §13 "For S4.4"): a reading whose every text holds the worst a seat can
 * write — a script tag, a closing tag, quotes, an attribute's end, a link outside the board — made into the pages. Each page
 * shows those texts as text; no page holds a script, a form, or an address outside the board. The daemon's spec sends the
 * same through the mailroom (TheBoardSpec).
 */
class PagesSpec : StringSpec({
    "every text a seat wrote is shown as text: no tag of it, no attribute of it, on any page" {
        val pages = Pages.of(reading(WORST)).associate { it.path to it.document(it.body(), reading(WORST)) }
        pages.forEach { (path, page) ->
            withClue(path) {
                // Every tag on the page is one the board writes, and every attribute in a tag is one it writes.
                val tags = Regex("<\\s*/?\\s*([^\\s>/]+)([^>]*)>").findAll(page).toList()
                tags.map { it.groupValues[1].lowercase() }.toSet().filterNot { it in TAGS }.shouldBeEmpty()
                tags.flatMap { tag -> Regex("([a-zA-Z-]+)=\"").findAll(tag.groupValues[2]).map { it.groupValues[1].lowercase() } }.toSet().filterNot { it in ATTRIBUTES }.shouldBeEmpty()
            }
        }
        val message = pages.getValue(Pages.messagePage("m-x-1"))
        message shouldContain Html.text(WORST)
        message shouldContain "&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;"
    }

    "every address a page names is a file of the board: relative, inside its folder, no scheme" {
        val read = reading(WORST)
        val pages = Pages.of(read)
        val paths = pages.map { it.path }.toSet()
        pages.forEach { page ->
            val html = page.document(page.body(), read)
            val addresses = Regex("(?:href|src|action)=\"([^\"]*)\"").findAll(html).map { it.groupValues[1] }.toList()
            addresses.filter { ':' in it || it.startsWith("/") }.shouldBeEmpty()
            // Each address resolves, from the page's folder, to a page the board writes.
            val folder = page.path.substringBeforeLast('/', "")
            addresses.map { resolve(folder, it) }.filterNot { it in paths }.shouldBeEmpty()
        }
    }

    "a name from the log is a file's name that stays in its folder" {
        listOf("..", ".", "/", "a/../../b", "KP/P4/S4.4", "", "é", "x\u0000y").forEach { name ->
            val file = Html.file(name)
            file shouldNotContain "/"
            file shouldNotContain ".."
            (file == "." || file.isEmpty()) shouldBe false
        }
        Html.file("KP/P4/S4.4") shouldBe "nKP.2fP4.2fS4.2e4"
    }

    // S4.6 T8 (Amendment 119, KB D-5): the scheduled seats' lines, the one reading kp status prints, on the board and the seats page.
    "each scheduled seat's line, as kp status says it, is on the board's position and on the seats page" {
        val line = "scheduled seat reaper-1 (reaper): not live, retired since 2026-12-20T09:00:00Z — waits: tell m-x-3 unread; not started: no slot open"
        val read = reading("x").let { it.copy(status = it.status.copy(scheduled = listOf(line))) }
        val pages = Pages.of(read).associate { it.path to it.document(it.body(), read) }
        pages.getValue("index.html") shouldContain Html.text(line)
        pages.getValue("seats.html") shouldContain Html.text(line)
        val none = reading("x").let { it.copy(status = it.status.copy(scheduled = emptyList())) }
        Pages.of(none).single { it.path == "seats.html" }.body() shouldNotContain "scheduled seats"
    }

    "an exited stage's pages, and its messages' pages, are final; a live stage's and every filter of seat and kind are not" {
        val pages = Pages.of(reading("x")).associateBy { it.path }
        pages.getValue(Pages.stagePage("KP/P1/S1.1")).final shouldBe true
        pages.getValue(Pages.messagePage("m-x-2")).final shouldBe true
        pages.getValue(Pages.stagePage("KP/P4/S4.4")).final shouldBe false
        pages.getValue(Pages.messagePage("m-x-1")).final shouldBe false
        pages.getValue(Pages.seatPage("coder-1")).final shouldBe false
        pages.getValue(Pages.kindPage("started")).final shouldBe false
    }

    "an unknown fact says unknown and what is missing, never a zero" {
        val read = reading("x")
        val budgets = Pages.of(read).single { it.path == "budgets.html" }.body()
        budgets shouldContain "unknown — no vendor report"
        budgets shouldNotContain ">0<"
    }
})

/** The worst text: a script, a closing tag, both quotes, an attribute's end, a link outside, a control character. */
private const val WORST = "</title><script>alert('x')</script>\"><img src=x onerror=alert(1)><a href=\"https://evil.example/\">x</a><form action=//evil>\u0007"

/** The tags and the attributes the board writes: no script, no form, no image, no frame, no handler. */
private val TAGS = setOf("!doctype", "html", "head", "meta", "title", "link", "body", "nav", "a", "h1", "h2", "h3", "p", "pre", "table", "tr", "th", "td", "span", "br", "footer")
private val ATTRIBUTES = setOf("lang", "charset", "http-equiv", "content", "name", "rel", "href", "class")

private fun resolve(folder: String, address: String): String {
    val parts = (if (folder.isEmpty()) emptyList() else folder.split('/')).toMutableList()
    address.split('/').forEach { part -> if (part == "..") parts.removeAt(parts.size - 1) else parts += part }
    return parts.joinToString("/")
}

private fun withClue(clue: String, check: () -> Unit) = io.kotest.assertions.withClue(clue) { check() }

/** A reading in which [worst] is every text a seat or a project can write. */
private fun reading(worst: String): Reading {
    val live = Position("KP/P4/S4.4", "building", "2026-12-19T16:00:00Z", listOf("refusals" to 1L), ended = false)
    val exited = Position("KP/P1/S1.1", "exited", "2026-11-18T10:00:00Z", emptyList(), ended = true)
    val seat = Position("coder-1", "busy", "2026-12-19T16:01:00Z", emptyList(), ended = false)
    fun mail(seq: Long, id: String, stage: String) = Mail(seq, id, id, null, "started", stage, "coder-1", "teamlead-1", emptyList(), "2026-12-19T16:02:00Z",
        worst, worst, listOf(worst), """{"x":"$worst"}""", Outcome.Refused("SEAT-1", worst))
    return Reading(
        office = "dsk", seq = 42, written = "2026-12-19T16:03:00Z",
        status = Status("office dsk · rules abc · log at seq 42", "present", listOf(live, exited), listOf(seat), null, listOf(worst), listOf(worst), listOf(worst), listOf(7L), worst, listOf(worst), "served on 127.0.0.1:7712",
            scheduled = listOf(worst)),
        inbox = listOf(worst, "   sudo kp approve 7"),
        register = Known.Is(worst),
        efforts = listOf(Effort("KP", Known.Is(worst), Known.Is(worst), Known.Unknown(worst), Known.Is(worst), Known.Is(worst),
            listOf(Stage(live, listOf("coder-1"), Known.Is(worst)), Stage(exited, emptyList(), Known.Unknown("no pr.* fact"))))),
        seats = listOf(Seat(seat, "KP/P4/S4.4", Known.Is(worst), Known.Unknown(worst), Known.Is(worst), listOf("seat.usage" to worst), Known.Is(worst), "/seats/_transcripts/coder-1.log")),
        budgets = Budgets(listOf(worst), listOf(worst), listOf("budget.consumption{subscription=claude, window=week}" to Known.Unknown("no vendor report")), emptyList()),
        messages = listOf(mail(40, "m-x-1", "KP/P4/S4.4"), mail(41, "m-x-2", "KP/P1/S1.1")),
        ended = setOf("KP/P1/S1.1"),
    )
}
