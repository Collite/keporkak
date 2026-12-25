package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File
import java.time.Instant
import kotlin.io.path.readBytes

private const val FILE = "mail/_office/panda-2026-12.jsonl"
private const val SAID = "the log at the start:"

/**
 * An office whose log is the fixture [name] of `kp-log`'s `fixtures/passed-over/` — master's lines with what a later
 * daemon writes among them — started, as a swap back to an older daemon would start it.
 */
private fun startedOn(name: String): Office = Office(seats = emptyList(), at = "2026-12-02T11:30:00Z").also { office ->
    office.stop()
    val mail = office.project.resolve("mail").toFile()
    mail.deleteRecursively()
    File(root, "kp-log/src/test/resources/fixtures/passed-over/$name/mail").copyRecursively(mail)
}

/**
 * KP/P5/S5.2 T1 — a start passes over what it does not know (Amendment 122 §2.2, the part marked ◦): it reads the log, leaves
 * every line of it as it was, and says in one line of its journal what it passed over — also when it passed over nothing.
 */
class AStartPassesOverSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    mapOf(
        "a-unknown-event" to "$SAID passed over budget 1, service 1 · unknown fields kept: none",
        "b-unknown-record-field" to "$SAID passed over none · unknown fields kept: delivered.day 1, rules.settings 1",
        "c-unknown-message-field" to "$SAID passed over none · unknown fields kept: message.phase 1",
        "d-unknown-kind" to "$SAID passed over none · unknown fields kept: none",
    ).forEach { (name, said) ->
        "$name: the start reads the log, appends after every line of it byte for byte, and says once what it passed over" {
            val office = startedOn(name)
            val before = office.project.resolve(FILE).readBytes()

            office.start()

            val after = office.project.resolve(FILE).readBytes()
            (after.size > before.size) shouldBe true
            after.copyOf(before.size).contentEquals(before) shouldBe true
            office.journal.filter { it.startsWith(SAID) } shouldBe listOf(said)
        }
    }

    "a start on a log with nothing unknown says so too: the line is never left out" {
        val office = Office(seats = emptyList())

        office.restart()

        office.journal.filter { it.startsWith(SAID) } shouldBe listOf("$SAID passed over none · unknown fields kept: none", "$SAID passed over none · unknown fields kept: none")
    }

    "(d) the wait of a delivered message of an undeclared kind stands after the start, and no expiry of it is judged" {
        val office = startedOn("d-unknown-kind")

        office.start()

        office.mailroom.nextDeadline() shouldBe Instant.parse("2026-12-02T12:00:00Z")
        office.journal.filterNot { it.startsWith(SAID) }.shouldBeEmpty()
    }

})
