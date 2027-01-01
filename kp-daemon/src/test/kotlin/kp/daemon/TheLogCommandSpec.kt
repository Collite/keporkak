package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * KP/P5/S5.7 T5 (contracts.md §6 "For S5.7", Amendment 134) — `kp log`: the log's messages by stage, seat, kind or time, newest first, one
 * line each as the view `messages` prints its row; `--follow` then each as it comes. The seam: `kp` on the office of [TestOffice], three
 * messages an hour apart — a seat's about one stage, another seat's about another, the Admin's about none.
 */
class TheLogCommandSpec : StringSpec({
    /** The office with its three messages: [test] gets it and their ids, oldest first. */
    fun withThree(test: (TestOffice, List<String>) -> Unit) = TestOffice().use { office ->
        val first = office.send("coder-1", """{"kind": "started", "stage": "KP/P1/S1.1", "subject": "one"}""").id
        office.now = office.now.plusSeconds(3600)
        val second = office.send("reviewer-1", """{"kind": "verdict", "stage": "KP/P1/S1.2", "subject": "two", "args": {"seat": "coder-1"}}""").id
        office.now = office.now.plusSeconds(3600)
        val third = office.office.submit(kp.mailroom.Sender.Bora(signed = true), json("""{"kind": "away", "subject": "three"}""")).answered().id
        test(office, listOf(first, second, third))
    }

    "kp log prints every message newest first, each line the view messages' row for it" {
        withThree { office, ids ->
            val rows = office.kp("messages").text.lines().filter { line -> ids.any { " · $it · " in line } }
            val said = office.kp("log")
            said.code shouldBe 0
            said.text.lines().filter { it.isNotEmpty() } shouldBe rows
            said.text.lines().map { line -> ids.indexOfFirst { " · $it · " in line } }.filter { it >= 0 } shouldBe listOf(2, 1, 0)
        }
    }

    "each word narrows it: --stage, --seat as sender, addressee or the seat its args name, --kind, --since from the office's clock" {
        withThree { office, (first, second, third) ->
            fun ids(vararg words: String): List<String> = office.kp("log", *words).text.lines().mapNotNull { line -> listOf(first, second, third).firstOrNull { " · $it · " in line } }
            ids("--stage", "KP/P1/S1.1") shouldBe listOf(first)
            ids("--seat", "reviewer-1") shouldBe listOf(second)
            ids("--seat", "coder-1") shouldBe listOf(second, first)
            ids("--seat", "teamlead") shouldBe listOf(first) // as the addressee of coder-1's started, and of nothing else
            ids("--kind", "away") shouldBe listOf(third)
            ids("--since", "90m") shouldBe listOf(third, second)
            ids("--seat", "coder-1", "--since", "90m") shouldBe listOf(second)
            office.kp("log", "--kind", "nothing-of-the-sort").text shouldContain "no message on the log matches --kind nothing-of-the-sort"
            office.kp("log", "--since", "an-hour").text shouldContain "kp: kp log [--stage <stage>]"
            office.kp("log", "--kind").text shouldContain "kp: kp log [--stage <stage>]"
        }
    }

    "--follow prints what matches as it is written, and ends when kp has gone" {
        withThree { office, _ ->
            val lines = CopyOnWriteArrayList<String>()
            val gone = java.util.concurrent.atomic.AtomicBoolean(false)
            val out = object : Out {
                override fun line(text: String) { lines += text }
                override val open: Boolean get() = !gone.get()
            }
            val ran = CompletableFuture.supplyAsync { office.commands.run(Request("log", listOf("--kind", "started", "--follow"), tty = false), Peer("bora"), out) }
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (lines.size < 1) { check(System.nanoTime() < end) { "the first line: not within 20s" }; Thread.sleep(20) }
            val next = office.send("reviewer-1", """{"kind": "started", "stage": "KP/P1/S1.2", "subject": "four"}""").id
            office.send("coder-1", """{"kind": "verdict", "stage": "KP/P1/S1.2", "subject": "five"}""")
            while (lines.none { " · $next · " in it }) { check(System.nanoTime() < end) { "the followed line: not within 20s" }; Thread.sleep(20) }
            gone.set(true)
            ran.get(5, TimeUnit.SECONDS) shouldBe 0
            lines.size shouldBe 2
            lines.none { "five" in it } shouldBe true
        }
    }
})
