package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kp.mailroom.Sender
import kp.model.Delivered
import kp.ops.git
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.27 T5 — the push when Bora is asked (contracts.md §7 "For S4.27", §10, Amendment 106; Bora's choice (a), D-278). The
 * seam: S3.5's fixture office started as the service starts ([Serviced]), following its project's origin every 2m on the
 * service's moving clock; its project's origin a bare remote on disk, and the real `git`. The TeamLead's seat asks Bora — a
 * `ruling-request`, which opens a ticket — through the mailroom's one way in, as its seat API's `send` hands it on.
 *
 * On an office with `keep_runs`, the watch that follows origin also pushes the project when a message that opens a ticket was
 * delivered and origin's log does not hold it: one journal line a push, no message sent, and nothing pushed again for it.
 */
class ThePushWhenBoraIsAskedSpec : StringSpec({
    // [OfficeOperations.pushAsked · a ruling-request about a stage · the watch's push · one line · no second push]
    "a ruling-request about a stage is delivered: within origin_every origin's log holds it, the journal says so once, and no message is sent".config(timeout = 10.minutes) {
        asking(keepsRuns = true).use { s ->
            s.start()
            s.quiet()
            val id = s.asks(stage = CARRIED)
            val messages = s.messages().size
            s.office.originHolds(id) shouldBe false

            s.clock.pass(Duration.ofMinutes(2))
            s.until("origin's log holds the ruling-request") { s.office.originHolds(id) }
            s.until("the journal's line of the push") { s.pushed().isNotEmpty() }

            s.clock.pass(Duration.ofMinutes(2))
            Thread.sleep(SETTLE)
            val ticket = s.fold().tickets.entries.single { it.value.item == id }.key
            s.pushed() shouldBe listOf("the project is pushed: Bora is asked, ticket $ticket")
            s.messages().size shouldBe messages
        }
    }

    // [OfficeOperations.pushAsked · a ruling-request about no stage — its log is the office's own]
    "a ruling-request about no stage is delivered: within origin_every origin's log holds it".config(timeout = 10.minutes) {
        asking(keepsRuns = true).use { s ->
            s.start()
            s.quiet()
            val id = s.asks(stage = null)

            s.clock.pass(Duration.ofMinutes(2))
            s.until("origin's log holds the ruling-request") { s.office.originHolds(id) }
            s.until("the journal's line of the push") { s.pushed().size == 1 }
        }
    }

    // [OfficeOperations.pushAsked · no ticket: nothing to push]
    "with no message that opens a ticket, the watch pushes nothing: origin stays where it was".config(timeout = 10.minutes) {
        asking(keepsRuns = true).use { s ->
            s.start()
            s.quiet()
            val origin = s.office.projectRemote.head()

            repeat(2) { s.clock.pass(Duration.ofMinutes(2)); Thread.sleep(SETTLE) }
            s.pushed().shouldBeEmpty()
            s.office.projectRemote.head() shouldBe origin
        }
    }

    // KP/P4/S4.28 T7 (#153; contracts.md §7 "For S4.28", Amendment 108): a push that fails is journalled, tells nobody, and is
    // tried at the next watch. The remote refuses while its folder cannot be written.
    // [OfficeOperations.pushAsked · the push refused · one journal line · the next watch pushes it]
    "a push that fails is journalled once, sends nothing, and the next watch pushes it".config(timeout = 10.minutes) {
        asking(keepsRuns = true).use { s ->
            s.start()
            s.quiet()
            val remote = s.office.projectRemote.dir
            writable(remote, false)
            val id = try {
                val id = s.asks(stage = CARRIED)
                val messages = s.messages().size
                s.clock.pass(Duration.ofMinutes(2))
                s.until("the journal's line of the push that failed") { s.notPushed().isNotEmpty() }
                s.office.originHolds(id) shouldBe false
                s.messages().size shouldBe messages
                id
            } finally {
                writable(remote, true)
            }
            val ticket = s.fold().tickets.entries.single { it.value.item == id }.key
            s.notPushed().single() shouldStartWith "the project was not pushed for Bora's ticket $ticket: "
            s.notPushed().single() shouldEndWith " — tried at the next watch"

            s.clock.pass(Duration.ofMinutes(2))
            s.until("origin's log holds the ruling-request") { s.office.originHolds(id) }
            s.until("the journal's line of the push") { s.pushed().isNotEmpty() }
            s.pushed() shouldBe listOf("the project is pushed: Bora is asked, ticket $ticket")
        }
    }

    // KP/P5/S5.6 T9 (contracts.md §6 "For S5.6", Amendment 130; architecture.md §10.9): the Admin's holds reach the Mac.
    // [OfficeOperations.pushHolds · Bora away · the Deputy keeps a class-B ask · a hold whose release is his · the watch's push · the indicators' file]
    "S5.6 T9: a hold whose release is the Admin's opens — the Deputy keeps an ask while he is away — and the watch pushes it; the indicators' file counts it".config(timeout = 10.minutes) {
        asking(keepsRuns = true).use { s ->
            s.start()
            s.quiet()
            s.kp("away", root = true)
            s.until("Bora away") { s.fold().presence("bora") == "absent" }
            val input = """{"kind": "ruling-request", "to": "bora", "stage": "$CARRIED", "subject": "a question for Bora", "body": "the spec asks", """ +
                """"args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": "contracts.md §7"}}"""
            s.running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(input) as JsonObject)
            s.until("the ask kept by the Deputy") { s.fold().holds.values.any { it.by.startsWith("robot:DEP") } }
            val hold = s.fold().holds.values.single { it.by.startsWith("robot:DEP") }
            hold.owner shouldBe "bora"

            s.clock.pass(Duration.ofMinutes(2))
            s.until("the journal's line of the Admin's holds pushed") { s.said.any { it.startsWith("the project is pushed: the Admin's holds h-${hold.key}") } }
            s.until("origin's log holds the held record") { s.office.originHolds(hold.id) }
            val indicators = git(s.office.projectRemote.dir, "show", "master:mail/_office/$FIXTURE_OFFICE-indicators.json")
            (Json.parseToJsonElement(indicators) as JsonObject)["holds_open_by_owner"].toString() shouldBe """{"bora":1}"""
        }
    }

    // [OfficeOperations.pushAsked · an office without keep_runs: no push]
    // Taken out on Bora's word (D-312): it fails by chance in CI. Collite/keporkak#182 names it and what puts it back.
    "on an office without keep_runs, a ruling-request delivered is not pushed by the watch".config(enabled = false, timeout = 10.minutes) {
        asking(keepsRuns = false).use { s ->
            s.start()
            s.quiet()
            val id = s.asks(stage = CARRIED)

            repeat(2) { s.clock.pass(Duration.ofMinutes(2)); Thread.sleep(SETTLE) }
            s.pushed().shouldBeEmpty()
            s.office.originHolds(id) shouldBe false
        }
    }
}) {
    companion object {
        const val SETTLE = 3000L
    }
}

/** The fixture office's service, following its project's origin every 2m, keeping runs when [keepsRuns]; its TeamLead proposes nothing. */
private fun asking(keepsRuns: Boolean): Serviced {
    val office = FixtureOffice(standing = true, originEvery = "2m", keepsRuns = keepsRuns)
    val markers = office.folder.resolve("markers").createDirectories()
    return Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)))
}

/** The TeamLead's seat asks Bora — a `ruling-request` about [stage], or none — and the mailroom delivers it: its id. */
private fun Serviced.asks(stage: String?): String {
    val input = """{"kind": "ruling-request", "to": "bora", ${stage?.let { "\"stage\": \"$it\", " }.orEmpty()}"subject": "a question for Bora", """ +
        """"body": "the spec asks", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": "contracts.md §7"}}"""
    running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(input) as JsonObject)
    val asked = messages().last { it.kind == "ruling-request" }.id.value
    until("the ruling-request delivered") { lines().any { it is Delivered && it.id == asked } }
    return asked
}

/** The journal's lines of the watch's push that failed. */
private fun Serviced.notPushed(): List<String> = said.filter { it.startsWith("the project was not pushed for Bora's ticket") }

/** [folder] and all it holds made writable, or not, by its owner: a remote that cannot be written refuses a push. */
private fun writable(folder: java.nio.file.Path, yes: Boolean) {
    java.nio.file.Files.walk(folder).use { paths -> paths.forEach { it.toFile().setWritable(yes, true) } }
}

/** The journal's lines of the watch's push. */
private fun Serviced.pushed(): List<String> = said.filter { it.startsWith("the project is pushed: Bora is asked") }.map { it.substringBefore(" (") }

/** Whether the files of `mail/` at origin's `master` hold [id], as a whole word. */
private fun FixtureOffice.originHolds(id: String): Boolean =
    runCatching { git(projectRemote.dir, "grep", "-q", "-w", "-F", id, "master", "--", "mail/") }.isSuccess

/** The standing seats ready and idle, and the log still for a while: what the start sends is sent. */
private fun Serviced.quiet() {
    until("the three standing seats ready and idle") {
        STANDING.all { (seat, _) -> fold().machine("seat", seat)?.state == "ready" && running!!.seated.seats.session(seat) != null && !running!!.seated.seats.busy(seat) }
    }
    var lines = -1
    until("the log still for three seconds") {
        val now = lines().size
        (now == lines).also { lines = now; if (!it) Thread.sleep(ThePushWhenBoraIsAskedSpec.SETTLE) }
    }
}
