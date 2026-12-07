package kp.daemon.carried

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.net.ServerSocket
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.9 T1 — the fixture's checks (D-141, the retro's candidate 10; D-158). Bora reads these. A fake seat of the
 * fixture may send only what its role's render names (`renders/<role>.md`, its table "Messages you may send" and the
 * column "must carry in args"), the render made from the rules the office runs; and the fixture's two listeners are never
 * handed one port. The seam: the fixture office ([FixtureOffice]) with its fake seats, started as the service starts
 * ([Serviced]); the renders as [Renders] reads them.
 */
class TheFakesFollowTheirRendersSpec : StringSpec({
    // [Renders: a kind the render names; the column's values; attest only where the column names it]
    "a seat's message its render does not name is refused naming the role, the kind and the argument; one it names, with what the column holds, passes".config(timeout = 2.minutes) {
        FixtureOffice(standing = true).use { office ->
            val renders = Renders(office.root)

            renders.refusal("teamlead-1", "assignment-proposal", args("""{"role": "coder", "level": "senior S", "seat": "coder-1", "attest": ["done_lines_hold"]}""")) shouldBe
                "teamlead (teamlead-1) sent assignment-proposal with attest, which renders/teamlead.md's column does not hold: role · level · seat · optional: branch"
            renders.refusal("coder-1", "merge", args("{}")) shouldBe "coder (coder-1) sent merge, which renders/coder.md does not name"
            renders.refusal("reviewer-1", "verdict", args("""{"verdict": "MAYBE", "sha": "abc"}""")) shouldBe
                "reviewer (reviewer-1) sent verdict with verdict MAYBE, which renders/reviewer.md's column does not hold: verdict: PASS, PASS-FU or FIX FIRST · sha · optional: blockers (a list of objects, each with id), follow_ups (a list)"
            renders.refusal("coder-1", "review-request", args("""{"attest": ["floors_checked"]}""")) shouldBe
                "coder (coder-1) sent review-request with attest floors_checked, which renders/coder.md's column does not hold: attest: done_lines_hold · optional: found (a list)"

            renders.refusal("coder-1", "review-request", args("""{"attest": ["done_lines_hold"]}""")) shouldBe null
            renders.refusal("coder-1", "started", args("{}")) shouldBe null
            renders.refusal("reviewer-1", "verdict", args("""{"verdict": "FIX FIRST", "sha": "abc", "blockers": [{"id": "B1", "text": "t"}], "follow_ups": []}""")) shouldBe null
            renders.refusal("principal-1", "triage", args("""{"outcome": "resume", "since": "m-x", "found": "1"}""")) shouldBe null
            renders.refusal("teamlead-1", "session-request", args("""{"action": "add", "role": "coder", "level": "senior S", "seat": "coder-1"}""")) shouldBe null
        }
    }

    // [Serviced.until: the fixture refuses a fake's message its render does not name — at once, not at a timeout's end]
    "a fake TeamLead whose proposal carries attest, which its render names none for, is red naming the role, the kind and the argument".config(timeout = 5.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.folder.resolve("markers"), attests = true))).use { s ->
            s.start()
            val red = shouldThrow<IllegalStateException> { s.until("the toy's stage assigned", seconds = 300) { s.fold().stage(CARRIED) == "assigned" } }

            red.message shouldContain "teamlead (teamlead-1) sent assignment-proposal with attest, which renders/teamlead.md's column does not hold: role · level · seat"
            s.refusedByTheirRenders().map { it.substringBefore(",") } shouldBe listOf("teamlead (teamlead-1) sent assignment-proposal with attest")
        }
    }

    // [FixtureOffice: both listeners' sockets open when their ports are read]
    "the fixture's two listeners are handed two ports: both sockets are open when the ports are read — a port freed before the second is opened would be taken again".config(timeout = 1.minutes) {
        // The spec takes the first port itself again as soon as it is free: as the system may hand it to the second socket.
        var first: Int? = null
        val ports = freePorts(2) {
            first?.let { taken -> runCatching { ServerSocket(taken) }.getOrNull() } ?: ServerSocket(0).also { first = it.localPort }
        }

        ports.distinct().size shouldBe 2
        FixtureOffice().use { office -> office.ports.distinct().size shouldBe 2 }
    }

    // [every default fake follows its render: the uncut service run checks each message as it is judged]
    "the default fakes follow their renders: a stage carried to exited, every message of a seat one its render names".config(timeout = 10.minutes) {
        Serviced().use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }

            s.refusedByTheirRenders().shouldBeEmpty()
        }
    }
})

private fun args(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject
