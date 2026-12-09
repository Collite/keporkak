package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kp.ops.git
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.14 T1, T3 — the office's project follows origin (contracts.md §7, Amendment 73). The seam: S3.5's fixture office
 * started as the service starts ([Serviced]), its `watch.origin_every` 2m on the service's moving clock; its project's origin
 * a bare remote on disk that a second clone pushes to ([kp.ops.Remote.moves]), and the real `git`. No rule asks the follow,
 * and it sends no message.
 */
class TheOfficeFollowsOriginSpec : StringSpec({
    "origin moves and the checkout is strictly behind: within origin_every it is at origin, no message sent and no commit made; then a file the office changed that origin changed too is not touched, and the journal says so".config(timeout = 10.minutes) {
        following().use { s ->
            s.start()
            s.quiet()
            val messages = s.messages().size
            s.office.projectRemote.moves(mapOf("notes.md" to "# notes, pushed from elsewhere\n"))
            val origin = s.office.projectRemote.head()
            (git(s.office.project, "rev-parse", "HEAD") == origin) shouldBe false

            s.clock.pass(Duration.ofMinutes(2))
            s.until("the project checkout at origin") { git(s.office.project, "rev-parse", "HEAD") == origin }

            s.said.filter { it.startsWith("the project checkout followed") } shouldBe listOf("the project checkout followed origin/master to $origin: notes.md")
            git(s.office.project, "log", "--format=%H", "master") shouldBe git(s.office.projectRemote.dir, "log", "--format=%H", "master")
            Thread.sleep(SETTLE)
            s.messages().size shouldBe messages

            val status = s.office.project.resolve("toy/STATUS.md")
            s.office.projectRemote.moves(mapOf("toy/STATUS.md" to status.readText() + "- origin's line\n"))
            status.writeText(status.readText() + "- the TeamLead's line, being written\n")
            s.clock.pass(Duration.ofMinutes(2))
            s.until("the journal says the follow was refused") { s.said.any { it.startsWith("the project checkout did not follow origin: git refused") } }

            git(s.office.project, "rev-parse", "HEAD") shouldBe origin
            status.readText().lines().filter { it.startsWith("- ") }.last() shouldBe "- the TeamLead's line, being written"
            s.messages().size shouldBe messages
        }
    }

    "origin that moved in mail/ is not followed".config(timeout = 10.minutes) {
        following().use { s ->
            s.start()
            s.quiet()
            val before = git(s.office.project, "rev-parse", "HEAD")
            s.office.projectRemote.moves(mapOf("mail/TOY/p9-s9.9.jsonl" to "{\"seq\":1}\n"))

            s.clock.pass(Duration.ofMinutes(2))
            s.until("the journal says mail/ is not followed") { s.said.any { it.endsWith("a file of the log, which no fast-forward rewrites") } }

            s.said.single { it.startsWith("the project checkout did not follow origin") } shouldStartWith
                "the project checkout did not follow origin: origin/master moved in mail/TOY/p9-s9.9.jsonl"
            git(s.office.project, "rev-parse", "HEAD") shouldBe before
        }
    }

    // [S4.17 T7 · OfficeOperations.follow: the journal's line when what it says differs from the follow's last (Amendment 81; S4.14's Found line 5)]
    "the follow says a thing once: origin stays moved in mail/ for three periods more and the journal has one line of it; origin moves in another file of mail/ and it has one more".config(timeout = 10.minutes) {
        following().use { s ->
            s.start()
            s.quiet()
            s.office.projectRemote.moves(mapOf("mail/TOY/p9-s9.9.jsonl" to "{\"seq\":1}\n"))
            s.clock.pass(Duration.ofMinutes(2))
            s.until("the journal says mail/ is not followed") { s.said.any { it.startsWith("the project checkout did not follow origin") } }

            repeat(3) { s.clock.pass(Duration.ofMinutes(2)); Thread.sleep(SETTLE) }
            s.office.projectRemote.moves(mapOf("mail/TOY/p9-s9.8.jsonl" to "{\"seq\":1}\n"))
            s.clock.pass(Duration.ofMinutes(2))
            s.until("the journal says what changed") { s.said.count { it.startsWith("the project checkout did not follow origin") } >= 2 }
            repeat(2) { s.clock.pass(Duration.ofMinutes(2)); Thread.sleep(SETTLE) }

            s.said.filter { it.startsWith("the project checkout did not follow origin") } shouldBe listOf(
                "the project checkout did not follow origin: origin/master moved in mail/TOY/p9-s9.9.jsonl — a file of the log, which no fast-forward rewrites",
                "the project checkout did not follow origin: origin/master moved in mail/TOY/p9-s9.8.jsonl, mail/TOY/p9-s9.9.jsonl — a file of the log, which no fast-forward rewrites",
            )
        }
    }
}) {
    companion object {
        const val SETTLE = 3000L
    }
}

/** The fixture office's service, following its project's origin every 2m; its TeamLead proposes nothing. */
private fun following(): Serviced {
    val office = FixtureOffice(standing = true, originEvery = "2m")
    val markers = office.folder.resolve("markers").createDirectories()
    return Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)))
}

/** The standing seats ready and idle, and the log still for a while: what the start sends is sent. */
private fun Serviced.quiet() {
    until("the three standing seats ready and idle") {
        STANDING.all { (seat, _) -> fold().machine("seat", seat)?.state == "ready" && running!!.seated.seats.session(seat) != null && !running!!.seated.seats.busy(seat) }
    }
    var lines = -1
    until("the log still for three seconds") {
        val now = lines().size
        (now == lines).also { lines = now; if (!it) Thread.sleep(TheOfficeFollowsOriginSpec.SETTLE) }
    }
}
