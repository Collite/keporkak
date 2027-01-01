package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val ROOT = Peer("root")

/**
 * KP/P5/S5.7 T2 (D-426; contracts.md §6 "For S5.7", Amendment 134) — `sudo kp tell --wait <seat> <text…>` prints the seat's answer when
 * it comes and ends; at the tell's deadline it ends with the words "no answer" and the line of the Admin's hold its expiry wrote. The
 * seam: the office of [TestOffice], `kp` as Bora types it, the seat's answer sent in its name, the office's clock moved past two hours. The seat is a standing one of a copy of the rules.
 */
class ATellWaitsForItsAnswerSpec : StringSpec({
    /** The office on a copy of the rules whose office `panda` has a standing seat, teamlead-1: a seat the office holds, as Bora's hand needs. */
    fun withASeat(test: (TestOffice) -> Unit) {
        val root = TestOffice.copyOfTheRules()
        val offices = root.resolve("pool/offices.yaml")
        val end = "    watch: {every: 30s, origin_every: 2m}\n  dsk:"
        offices.readText().contains(end) shouldBe true
        offices.writeText(offices.readText().replaceFirst(end, "    watch: {every: 30s, origin_every: 2m}\n    standing:\n      - {seat: teamlead-1, role: teamlead}\n  dsk:"))
        try {
            TestOffice(root = root).use(test)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
    fun TestOffice.waiting(): CompletableFuture<Ran> = CompletableFuture.supplyAsync { kp("tell", "--wait", "teamlead-1", "where", "are", "you?", peer = ROOT) }
    fun TestOffice.until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < end) { "$what: not within 20s" }
            Thread.sleep(20)
        }
    }

    "tell --wait prints the seat's answer when it comes, its body as kp show prints it, and ends with 0" {
        withASeat { office ->
            val ran = office.waiting()
            office.until("the tell delivered") { office.messages().any { it.kind == "tell" } }
            val tell = office.id("tell")
            ran.isDone shouldBe false

            val answer = office.send("teamlead-1", """{"kind": "tell-answer", "re": "$tell", "subject": "an answer", "body": "at T4, the specs are red\nI mend them next"}""")

            val said = ran.get(20, TimeUnit.SECONDS)
            said.code shouldBe 0
            said.text shouldContain "delivered $tell"
            said.text shouldContain "   waiting for teamlead-1's answer until "
            said.text shouldContain "answer ${answer.id} from teamlead-1 · "
            said.text shouldContain "   | at T4, the specs are red\n   | I mend them next\n"
            said.text shouldNotContain "no answer"
        }
    }

    "at the tell's deadline with no answer, tell --wait ends with 1, the words no answer and the Admin's hold's line" {
        withASeat { office ->
            val ran = office.waiting()
            office.until("the tell delivered") { office.messages().any { it.kind == "tell" } }
            val tell = office.id("tell")
            office.now = office.now.plusSeconds(2 * 3600 + 1)
            office.office.tick()

            val said = ran.get(20, TimeUnit.SECONDS)
            said.code shouldBe 1
            val held = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Held>().single { it.id == tell }
            said.text shouldContain "no answer from teamlead-1 by "
            said.text shouldContain "   h-${held.seq} · "
            said.text shouldContain "sudo kp rule $tell done ends the wait"
        }
    }

    "without --wait a tell ends at its delivery, as before; --wait is the word after tell only, else it is the seat's name" {
        withASeat { office ->
            val said = office.kp("tell", "teamlead-1", "--wait", peer = ROOT)
            said.code shouldBe 0
            said.text shouldNotContain "waiting for"
            office.messages().single { it.kind == "tell" }.body shouldBe "--wait"
            office.kp("tell", "--wait", peer = ROOT).text shouldContain "kp: sudo kp tell [--wait] <seat> <text…>"
        }
    }
})
