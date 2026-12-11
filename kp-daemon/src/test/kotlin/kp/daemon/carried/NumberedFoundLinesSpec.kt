package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kp.model.Delivered
import kp.model.Message
import kp.model.Refused
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.19 T1, T3 — a Found line is counted whatever its mark (S4.17's run, finding 2). S4.17's coder numbered its Found
 * lines; `list.found_untriaged` read zero, `T-17` emitted no `found-batch`, and only the TeamLead's own care held `merge`. The
 * seam: S3.5's fixture office started as the service starts ([Serviced]) — the real mailroom, facts and seats, S2.1's fake
 * agent as every seat, S4.0's fake standing seats — the fake coder writing two numbered Found lines into the list, and the
 * Principal's wake by the `found-batch` held ([Holding]) so that its triage comes after the TeamLead's `merge`.
 *
 * S4.20 T4 (Collite/keporkak#125): a third line, marked `*`, is counted and moved by the fake Principal as the others are.
 */
class NumberedFoundLinesSpec : StringSpec({
    // [StageList.found · list.found_untriaged · T-17's found-batch · T-35's requirement list.found_untriaged = 0]
    "a review-request whose list holds two numbered Found lines is followed by a found-batch, and a merge before their triage is refused".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val principal = Holding(wakes = { seat, message -> seat == "principal-1" && message.kind == "found-batch" })
        val coder = FakeScripts.coder(office, office.markers(), found = "1. the version could be read from the jar name too\\n2) the README names no version\\n* the list names no README section")
        Serviced(office, mapOf("coder-1" to coder), hold = principal).use { s ->
            s.start()
            principal.awaitCome()
            s.until("the TeamLead's merge judged", seconds = 300) { s.messages().any { it.kind == "merge" && s.judged(it) } }

            office.list.readText() shouldContain "1. the version could be read from the jar name too\n2) the README names no version\n* the list names no README section\n"
            val request = s.messages().single { it.kind == "review-request" }
            val batch = s.messages().single { it.kind == "found-batch" }
            batch.by shouldBe "effect:T-17"
            (batch.seq.toLong() > request.seq.toLong()) shouldBe true
            val merge = s.messages().first { it.kind == "merge" }
            val refused = s.lines().filterIsInstance<Refused>().single { it.id == merge.id.value }
            // T-35's requirement is written as its kind's too, which is judged first: the refusal names the kind.
            refused.json["rule"].toString() shouldBe "\"merge\""
            refused.json["failed"].toString() shouldContain "\"list.found_untriaged\""
            s.lines().filterIsInstance<Delivered>().map { it.id } shouldContain batch.id.value

            // S4.18 T6 (S4.19's Found line 8): the Principal's triage moves both numbered lines out of the list, and the merge
            // the TeamLead sends again on the triage's copy is let go.
            principal.release()
            s.until("a merge delivered after the triage", seconds = 300) {
                s.messages().filter { it.kind == "merge" }.any { m -> s.lines().filterIsInstance<Delivered>().any { it.id == m.id.value } }
            }
            val triages = s.messages().filter { it.kind == "triage" && it.re?.value == batch.id.value }
            triages.map { it.args?.get("found")?.let { found -> (found as JsonPrimitive).content } } shouldBe listOf("1", "2", "3")
            val let = s.messages().filter { it.kind == "merge" }.first { m -> s.lines().filterIsInstance<Delivered>().any { it.id == m.id.value } }
            (let.seq.toLong() > triages.maxOf { it.seq.toLong() }) shouldBe true
            office.list.readText().substringAfter("## Found while doing").lines().none { it.startsWith("1. ") || it.startsWith("2) ") || it.startsWith("* ") } shouldBe true
        }
    }
})

/** The folder the fake seats keep their marks in. */
private fun FixtureOffice.markers(): java.nio.file.Path = folder.resolve("markers").createDirectories()

/** Whether [message] was judged: delivered or refused. */
private fun Serviced.judged(message: Message): Boolean =
    lines().any { it.json["id"] == JsonPrimitive(message.id.value) && it.json["event"] in listOf(JsonPrimitive("delivered"), JsonPrimitive("refused")) }
