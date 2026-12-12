package kp.daemon.carried

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.model.Delivered
import kp.model.Held
import kp.model.Message
import kp.model.Op
import kp.model.Transition
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText

/** [path] as the packaging writes a literal into a pattern (kp-driver's `regexLiteral`): each of `\^$.|?*+()[]{}` escaped. */
private fun literal(path: java.nio.file.Path): String = path.toString().map { if (it in "\\^$.|?*+()[]{}") "\\$it" else "$it" }.joinToString("")

/**
 * KP/P4/S4.1 T1, T7 — the office's QA seat, through the daemon (D-30, D-31, D-207, D-208; contracts.md §2.2 "For S4.1",
 * Amendment 85). Bora reads these. The seam: S3.5's fixture office started as the service starts ([Serviced]) with four
 * standing seats — dsk's three and `qa-1` — on a faked cluster ([FixtureOffice] with `qa`): the faked cluster tool of
 * `tests/fakes/` on the office's `seat_path`, a made-up kubeconfig the pool names, the toy's list `live: bp-dsk` with a
 * `[QA]` DONE item. The QA seat is S2.1's fake agent running `kp-qa` as a QA seat does ([FakeScripts.qa]); the daemon reads
 * `live.namespace_absent` from the same faked cluster. No case reaches a cluster. S4.22 (T2, T5; Amendment 93): what the home
 * the daemon builds for `qa-1` leaves writable in the project, and a fixture the QA seat writes itself before it reports.
 */
class TheQaSeatSpec : StringSpec({
    // [Service.start → POOL-17 for qa-1 · SEAT-01, SEAT-15, SEAT-02 · GitHubIdentity.mint for a role with no App]
    "with QA in the pool, the four standing seats are provisioned and ready after a start; qa-1 is started as pool-1 is, with no App" {
        val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false), "qa-1" to FakeScripts.qa(office, markers))).use { s ->
            s.start()
            s.until("the four standing seats ready") { STANDING_WITH_QA.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            s.messages().filter { it.kind == "session-report" }.map { "${it.by} ${it.arg("seat")} ${it.arg("role")}" } shouldBe
                STANDING_WITH_QA.map { (seat, role) -> "robot:POOL-17 $seat $role" }
            s.lines().filterIsInstance<Transition>().filter { it.machine == "seat" && it.subject == "qa-1" }.mapNotNull { it.rule } shouldBe listOf("SEAT-01", "SEAT-15", "SEAT-02")
            s.binding("qa-1")?.let { "${it.role} stage=${it.stage}" } shouldBe "qa stage=null"
            s.minted("qa-1") shouldBe "none"
            s.minted("pool-1") shouldBe "none"
            // S4.22 T2 (Amendment 93): qa-1's home, as Seats builds it, leaves writable its scratch and fixtures/** of each effort's
            // folder — `.` and `toy`, each normalized — and no own file: not a stage's list, nor anything else of the project.
            val permissions = Json.parseToJsonElement(office.seats.resolve("qa-1/permissions.json").readText()).jsonObject
            val inProject = permissions.getValue("writable").jsonPrimitive.content.removePrefix("^(").removeSuffix(")$").split('|')
                .filter { it.startsWith(literal(office.project) + "/") }
            inProject shouldBe listOf("${literal(office.project)}/fixtures/.*", "${literal(office.project)}/toy/fixtures/.*")
            permissions.getValue("rules").jsonArray.map { it.jsonObject }.single { it.getValue("border").jsonPrimitive.content == "write-project-beyond-own-files" }
                .getValue("except").jsonPrimitive.content shouldBe "^(${inProject.joinToString("|")})$"
            listOf("fixtures/s0.2/a/hello.txt", "toy/fixtures/s0.2/a/hello.txt", "toy/STATUS.md", "toy/tasks-p0-s0.2-smoke.md", "STATUS.md", "fixturesX/a")
                .map { "qa-1 writes $it: ${s.asks("qa-1", it)}" } shouldBe listOf(
                    "qa-1 writes fixtures/s0.2/a/hello.txt: allowed",
                    "qa-1 writes toy/fixtures/s0.2/a/hello.txt: allowed",
                    "qa-1 writes toy/STATUS.md: refused by write-project-beyond-own-files",
                    "qa-1 writes toy/tasks-p0-s0.2-smoke.md: refused by write-project-beyond-own-files",
                    "qa-1 writes STATUS.md: refused by write-project-beyond-own-files",
                    "qa-1 writes fixturesX/a: refused by write-project-beyond-own-files",
                )
        }
    }

    // [coder's qa-request → QA-6 · live.namespace_absent through the daemon's reader · qa-report's requirements · T-15]
    "a [QA] item: qa-request delivered to qa-1; a second held by QA-6 while the namespace stands; the qa-report refused while it stands and delivered once it is gone" {
        val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        // S4.22 T5: the fixture qa-1 writes in this run — not there before it.
        val fixture = "toy/fixtures/${CARRIED.lowercase()}/hello.txt"
        office.project.resolve(fixture).exists() shouldBe false
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, step = "qa-request"), "qa-1" to FakeScripts.qa(office, markers))).use { s ->
            s.start()
            val ran = markers.resolve("qa-1/kp-qa.log")
            s.until("the first qa-request answered by a delivered qa-report, and the second's job done", seconds = 200) {
                s.delivered("qa-report").size == 1 && ran.toFile().exists() && ran.readLines().size == 4
            }

            val requests = s.messages().filter { it.kind == "qa-request" && it.by == "seat:coder-1" }
            requests.size shouldBe 2
            val (first, second) = requests.map { it.id.value }
            // The first is handed over before the second comes — QA's queue, which has handed over no job yet, asks nothing and
            // holds nothing (S4.18 T5: no `held` record); the second is held by the queue while the first job's namespace
            // stands, its hold naming that job's stage, and handed over once it is gone.
            s.lines().filterIsInstance<Held>().filter { it.id == first }.shouldBeEmpty()
            s.lines().filterIsInstance<Held>().filter { it.id == second }.map { "${it.by} until ${it.until}" } shouldBe listOf("robot:QA-6 until live.namespace_absent(stage=$CARRIED)")
            (s.seqOfDelivery(first) < s.seqOf(second)) shouldBe true
            listOf(first, second).forEach { id -> s.lines().filterIsInstance<Delivered>().single { it.id == id }.to shouldBe listOf("qa-1") }

            // The report sent while the namespace stood is refused on live.namespace_absent; the one after `down` is delivered.
            val reports = s.messages().filter { it.kind == "qa-report" && it.by == "seat:qa-1" }
            reports.map { "${if (it.re?.value == first) "first" else "other"} ${it.arg("outcome")} ${s.outcome(it.id.value)}" } shouldBe listOf("first pass refused", "first pass delivered")
            // S4.22 T5: the delivered report names the fixture qa-1 wrote in this run, by its path from the project's root.
            reports.map { it.arg("fixture") } shouldBe listOf(fixture, fixture)
            office.project.resolve(fixture).readText() shouldBe "hello: 1 pod ready, 0 restarts\n"
            s.judged(reports[0].id.value) shouldBe "qa-report: {\"fact\":\"live.namespace_absent\",\"stage\":{\"msg\":\"stage\"}}"
            // The second request is handed over only after the first job's delivered report: its namespace gone.
            (s.seqOfDelivery(reports[1].id.value) < s.seqOfDelivery(second)) shouldBe true
            // A pass on a qa-request for a live task moves the stage: T-15, building → candidate_deployed.
            s.lines().filterIsInstance<Transition>().filter { it.machine == "stage" && it.subject == CARRIED }.map { "${it.rule} ${it.from}→${it.to}" }
                .filter { it.startsWith("T-15") } shouldBe listOf("T-15 building→candidate_deployed")

            // kp-qa ran as a QA seat runs it: up and down for each job, each exit as the world was; no namespace is left.
            ran.readLines().map { Json.parseToJsonElement(it).jsonObject }.map { "${it.getValue("args").jsonArray.first().jsonPrimitive.content} ${it.getValue("exit").jsonPrimitive.int}" } shouldBe listOf("up 0", "down 0", "up 0", "down 0")
            val world = Json.parseToJsonElement(office.cluster.resolve("state.json").toFile().readText()).jsonObject
            world.getValue("namespaces").jsonObject.keys.filter { it.startsWith("qa-") }.shouldBeEmpty()
            // Every call — the seat's kp-qa's and the daemon's reader's — names the target's context; the daemon's names the
            // office's kubeconfig, the seat's has it from its environment.
            val calls = office.cluster.resolve("calls.jsonl").readLines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
            calls.forEach { call ->
                val args = call.getValue("args").jsonArray.map { it.jsonPrimitive.content }
                withClue(args) { args.windowed(2).any { it == listOf("--context", "bp-dsk") } shouldBe true }
                val kubeconfig = (call["kubeconfig"] as? JsonPrimitive)?.contentOrNull
                withClue(args) { (kubeconfig == office.kubeconfig.toString() || args.windowed(2).any { it == listOf("--kubeconfig", office.kubeconfig.toString()) }) shouldBe true }
            }
            calls.count { call -> call.getValue("args").jsonArray.any { it.jsonPrimitive.content == "--kubeconfig" } } shouldBe calls.count { (it["kubeconfig"] as? JsonPrimitive)?.contentOrNull == null }
            (calls.count { (it["kubeconfig"] as? JsonPrimitive)?.contentOrNull == null } > 0) shouldBe true
            s.refusedByTheirRenders().shouldBeEmpty()
        }
    }

    // [qa-report's requirement fixture.exists(pointer: arg fixture) · the daemon's Fixture reader · S4.18 T6, #121]
    "a qa-report whose fixture the project does not hold is refused through the service, naming fixture.exists" {
        val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, step = "qa-request"), "qa-1" to FakeScripts.qa(office, markers, missing = true))).use { s ->
            s.start()
            s.until("qa-1's two reports on its first job judged and its namespace dropped", seconds = 200) {
                s.messages().count { it.kind == "qa-report" && it.by == "seat:qa-1" && s.outcome(it.id.value) != "none" } == 2
            }

            val reports = s.messages().filter { it.kind == "qa-report" && it.by == "seat:qa-1" }
            reports.map { "${it.arg("fixture")} ${s.outcome(it.id.value)}" } shouldBe List(2) { "toy/fixtures/s0.2-missing.txt refused" }
            reports.forEach { s.judged(it.id.value) shouldBe "qa-report: {\"fact\":\"fixture.exists\",\"pointer\":{\"arg\":\"fixture\"}}" }
            s.lines().filterIsInstance<Transition>().none { it.machine == "stage" && it.rule == "T-15" } shouldBe true
        }
    }

    // [qa-request's deadline (2h) · its expiry, `stop SC-9 for the asker` · the fixture's clock · S4.18 T6, #120]
    "a qa-request no report answers expires after two hours of the fixture's clock, as stop SC-9 for the asker, with four standing seats" {
        val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, step = "qa-request"), "qa-1" to FakeScripts.qa(office, markers, answers = false))).use { s ->
            s.start()
            s.until("the first qa-request delivered to qa-1", seconds = 200) {
                s.messages().any { it.kind == "qa-request" && it.by == "seat:coder-1" && s.outcome(it.id.value) == "delivered" }
            }
            STANDING_WITH_QA.map { it.first }.forEach { seat -> s.fold().machine("seat", seat)?.state shouldBe "ready" }
            val request = s.messages().first { it.kind == "qa-request" && it.by == "seat:coder-1" }
            val delivery = s.lines().filterIsInstance<Delivered>().single { it.id == request.id.value }
            java.time.Duration.between(java.time.Instant.parse(delivery.at.value), java.time.Instant.parse(delivery.deadline!!.value)) shouldBe java.time.Duration.ofHours(2)
            // Two hours of the fixture's clock and a minute: the request was handed over at most a moment ago.
            s.clock.pass(java.time.Duration.ofMinutes(121))

            s.until("the qa-request's expiry", seconds = 120) { s.messages().any { it.kind == "nudge" && it.by == "expiry:qa-request" } }
            val nudge = s.messages().single { it.kind == "nudge" && it.by == "expiry:qa-request" }
            "${nudge.to.value} ${nudge.arg("rule")} ${nudge.arg("sc")} ${nudge.arg("failed_guard")}" shouldBe "coder-1 SC-9 SC-9 QA deadline expired"
            nudge.re?.value shouldBe request.id.value
            s.messages().none { it.kind == "qa-report" } shouldBe true
        }
    }
})

/** The messages of [kind] delivered, by id. */
private fun Serviced.delivered(kind: String): List<String> {
    val ids = messages().filter { it.kind == kind }.map { it.id.value }.toSet()
    return lines().filterIsInstance<Delivered>().map { it.id }.filter { it in ids }
}

/** What became of message [id]: `delivered`, `refused` or `held` — the event of the last record of its judgement — or `none` yet. */
private fun Serviced.outcome(id: String): String = judgement(id)?.text("event") ?: "none"

/** The rule and what failed of the record that judged message [id], as `<rule>: <failed>`. */
private fun Serviced.judged(id: String): String = judgement(id).let { "${it?.text("rule")}: ${it?.get("failed")}" }

private fun Serviced.judgement(id: String): kotlinx.serialization.json.JsonObject? =
    lines().map { it.json }.lastOrNull { it.text("id") == id && it.text("event") in setOf("delivered", "refused", "held") }

private fun kotlinx.serialization.json.JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

/** The seq of message [id]'s own line. */
private fun Serviced.seqOf(id: String): java.math.BigInteger = messages().single { it.id.value == id }.seq

/** The seq of [id]'s delivery. */
private fun Serviced.seqOfDelivery(id: String): java.math.BigInteger =lines().filterIsInstance<Delivered>().single { it.id == id }.seq

/** What `token.mint` minted for [seat] at its start: the App, or `none`. */
private fun Serviced.minted(seat: String): String? {
    val ops = lines().filterIsInstance<Op>().filter { it.op == "token.mint" }
    val cause = ops.lastOrNull { it.phase == "requested" && it.with?.get("seat")?.jsonPrimitive?.content == seat }?.cause ?: return null
    return ops.lastOrNull { it.phase == "ok" && it.cause == cause }?.result?.get("app")?.jsonPrimitive?.content
}

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
