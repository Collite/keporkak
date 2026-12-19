package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Delivered
import kp.model.Message
import kp.model.Transition
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.23 T1, T2 — a QA job that can end (D-252; `T-96` to `T-100` beside `T-15`; contracts.md §2.2 "For S4.23",
 * Amendment 95). On master `9b7e165` a `qa-report` had one arrow, a pass from `building`: a `fail` was refused, a second
 * `[QA]` item could not be reported, and after a fix round nothing could verify the mended head, so the exit was refused for
 * good. The seam is S4.1's ([TheQaSeatSpec]): S3.5's fixture office started as the service starts ([Serviced]) with four
 * standing seats on a faked cluster, the toy's list `live: bp-dsk` with its `[QA]` DONE item D5. The coder asks QA as its
 * persona now says ([FakeScripts.coderAsksQa]): last, the commit's sha in `verify`, again after a `fail`. The QA seat
 * ([FakeScripts.qa] with `outcomes`) answers each job with the outcome the case plans, its fixture written and its namespace
 * dropped first; on one job of each case — one in each of the three states — it first sends the two reports the rules
 * refuse, as in `building` today. Each case is a stage of its own: a stage has three requests. No case reaches a cluster.
 */
class AQaJobThatCanEndSpec : StringSpec({
    // [T-98 · T-15 · qa-report's requirements in building · the asker woken by the report]
    "in building: a failing report is delivered, the stage stays and the coder is woken with it; asked again, the pass moves the stage; the two reports the rules refuse are refused".config(timeout = 12.minutes) {
        val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coderAsksQa(office, markers, "building"), "qa-1" to FakeScripts.qa(office, markers, outcomes = listOf("fail", "pass"), refusing = 1))).use { s ->
            s.start()
            s.until("the second report delivered and the stage candidate_deployed", seconds = 300) {
                s.reports().count { s.outcome(it) == "delivered" } == 2 && s.fold().stage(CARRIED) == "candidate_deployed"
            }

            s.reports().map { "${it.arg("outcome")} ${s.outcome(it)} ${s.judgedBy(it)}" } shouldBe listOf(
                "fail refused qa-report: live.namespace_absent", "fail refused qa-report: fixture.exists",
                "fail delivered T-98 building→building", "pass delivered T-15 building→candidate_deployed",
            )
            s.answeredOnTheirCommits()
            s.answeredOn(office) shouldBe listOf(WORK, WORK)
            // The failing report woke the coder — the TeamLead its copy — and the coder's second request came after it.
            val fail = s.reports().single { it.arg("outcome") == "fail" && s.outcome(it) == "delivered" }
            s.lines().filterIsInstance<Delivered>().single { it.id == fail.id.value }.woke shouldBe listOf("coder-1", "teamlead-1")
            (s.requests().map { it.seq } == s.requests().map { it.seq }.sorted() && s.requests()[1].seq > fail.seq) shouldBe true
            s.requests().size shouldBe 2
            s.notSentByTheirSeats().shouldBeEmpty()
            s.refusedByTheirRenders().shouldBeEmpty()
        }
    }

    // [T-15 · T-99 · T-96 · qa-report's requirements in candidate_deployed · qa-request's cap, three a stage]
    "a second [QA] item: its fail and its pass are delivered while the stage is candidate_deployed; the two reports the rules refuse are refused there; a fourth qa-request is refused".config(timeout = 12.minutes) {
        val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coderAsksQa(office, markers, "second-item"),
            "qa-1" to FakeScripts.qa(office, markers, outcomes = listOf("pass", "fail", "pass"), refusing = 2))).use { s ->
            s.start()
            s.until("the fourth request judged", seconds = 300) { s.requests().size == 4 && s.outcome(s.requests()[3]) != "none" }

            s.reports().map { "${it.arg("outcome")} ${s.outcome(it)} ${s.judgedBy(it)}" } shouldBe listOf(
                "pass delivered T-15 building→candidate_deployed",
                "fail refused qa-report: live.namespace_absent", "fail refused qa-report: fixture.exists",
                "fail delivered T-99 candidate_deployed→candidate_deployed", "pass delivered T-96 candidate_deployed→candidate_deployed",
            )
            s.answeredOnTheirCommits()
            s.answeredOn(office) shouldBe listOf(WORK, WORK, WORK)
            s.requests().map { s.outcome(it) } shouldBe listOf("delivered", "delivered", "delivered", "refused")
            s.judgedBy(s.requests()[3]) shouldBe "qa-request: max_fires: 3, window: stage"
            s.fold().stage(CARRIED) shouldBe "candidate_deployed"
            s.notSentByTheirSeats().shouldBeEmpty()
            s.refusedByTheirRenders().shouldBeEmpty()
        }
    }

    // [T-15 · T-100 · T-97 · qa-report's requirements in fix_round · repair-done, re-verdict · T-44 on pr.head]
    // Taken out on Bora's word (D-312): it fails by chance in CI. Collite/keporkak#182 names it and what puts it back.
    "a fix round: the mended head's fail and pass are delivered in fix_round, then repair-done and the re-verdict; the exit is refused on a head pushed after the last pass and holds on its head".config(enabled = false, timeout = 15.minutes) {
        val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf(
            "coder-1" to FakeScripts.coderAsksQa(office, markers, "fix-round"),
            "reviewer-1" to FakeScripts.reviewer(office, markers, fixFirst = true, records = true),
            "teamlead-1" to FakeScripts.teamlead(office, markers, exitsWhenTold = true),
            "qa-1" to FakeScripts.qa(office, markers, outcomes = listOf("pass", "fail", "pass"), refusing = 2),
        )).use { s ->
            s.start()
            s.until("the stage merged", seconds = 400) { s.fold().stage(CARRIED) == "merged" }

            s.reports().map { "${it.arg("outcome")} ${s.outcome(it)} ${s.judgedBy(it)}" } shouldBe listOf(
                "pass delivered T-15 building→candidate_deployed",
                "fail refused qa-report: live.namespace_absent", "fail refused qa-report: fixture.exists",
                "fail delivered T-100 fix_round→fix_round", "pass delivered T-97 fix_round→fix_round",
            )
            s.answeredOnTheirCommits()
            // #138: the commits the reports name, read from the toy's remote and not from the requests the fake QA copies — the
            // first pass on the work's commit, the fix round's T-100 fail and T-97 pass on the mended head.
            s.answeredOn(office) shouldBe listOf(WORK, MENDED, MENDED)
            // The mended head is the one verified last, and repair-done came after its pass.
            val verified = s.reports().last().arg("sha")!!
            val repairDone = s.messages().single { it.kind == "repair-done" && it.by == "seat:coder-1" }
            (repairDone.seq > s.reports().last().seq) shouldBe true
            s.outcome(repairDone) shouldBe "delivered"
            s.messages().single { it.kind == "re-verdict" && it.by == "seat:reviewer-1" }.arg("sha") shouldBe verified
            remoteHead(office) shouldBe verified

            // A push after the last pass: the exit is refused on that head (T-44), and holds once the head is the verified one.
            val pushed = commitOnTop(office, verified)
            moveBranch(office, pushed)
            markers.resolve("teamlead-1/${FakeScripts.EXIT_FIRST}").toFile().createNewFile()
            s.until("the first stage-exit judged") { s.exits().isNotEmpty() && s.outcome(s.exits()[0]) != "none" }
            s.judgedBy(s.exits()[0]) shouldBe """T-44: {"any":[{"fact":"stage.live","eq":"none"},{"fact":"log.count","kind":"qa-report","scope":"stage","where":{"outcome":"pass","sha":{"fact":"pr.head"}},"gt":0}]}"""
            s.fold().stage(CARRIED) shouldBe "merged"
            moveBranch(office, verified)
            markers.resolve("teamlead-1/${FakeScripts.EXIT_AGAIN}").toFile().createNewFile()
            s.until("the stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.exits().map { s.outcome(it) } shouldBe listOf("refused", "delivered")
            s.notSentByTheirSeats().shouldBeEmpty()
            s.refusedByTheirRenders().shouldBeEmpty()
        }
    }
})

/** The `qa-report`s qa-1 sent, in order. */
private fun Serviced.reports(): List<Message> = messages().filter { it.kind == "qa-report" && it.by == "seat:qa-1" }

/** The `qa-request`s coder-1 sent, in order. */
private fun Serviced.requests(): List<Message> = messages().filter { it.kind == "qa-request" && it.by == "seat:coder-1" }

/**
 * S4.25 T6 (#138): what each delivered report's `sha` is on the toy's remote — the subject of the stage branch's commit it names,
 * read from the remote's history: a report's commit is checked against what was pushed, not against the request it copies.
 */
private fun Serviced.answeredOn(office: FixtureOffice): List<String> {
    val subjects = git(office.toyRemote.dir, "log", "--format=%H %s", "refs/heads/$CARRIED_BRANCH").lines().associate { it.substringBefore(' ') to it.substringAfter(' ') }
    return reports().filter { outcome(it) == "delivered" }.map { subjects[it.arg("sha")] ?: "no commit of the stage branch: ${it.arg("sha")}" }
}

/** The subjects of the fake coder's two commits on the stage branch: its work, and the fix round's mend. */
private const val WORK = "S0.2: the version, said once, in gradle.properties"
private const val MENDED = "B1: the version, said once again"

/** The `stage-exit`s teamlead-1 sent, in order. */
private fun Serviced.exits(): List<Message> = messages().filter { it.kind == "stage-exit" && it.by == "seat:teamlead-1" }

/** The record that judged [message]: the last of its `delivered` or `refused`, or null yet. */
private fun Serviced.judgement(message: Message): JsonObject? =
    lines().map { it.json }.lastOrNull { it.text("id") == message.id.value && it.text("event") in setOf("delivered", "refused") }

/** What became of [message]: `delivered`, `refused`, or `none` yet. */
private fun Serviced.outcome(message: Message): String = judgement(message)?.text("event") ?: "none"

/**
 * How [message] was judged: delivered, the stage's transitions it fired, `<rule> <from>→<to>`; refused, the rule that
 * refused it and the fact or counter its failed requirement names — or, a cap, its words — `<rule>: <name>`.
 */
private fun Serviced.judgedBy(message: Message): String {
    val judged = judgement(message) ?: return "not judged"
    if (judged.text("event") == "delivered") {
        return lines().filterIsInstance<Transition>().filter { it.machine == "stage" && it.cause == message.id.value }.joinToString(", ") { "${it.rule} ${it.from}→${it.to}" }
    }
    val failed = judged["failed"] as? JsonObject
    val named = failed?.let { it.text("fact") ?: it.text("counter") ?: "$it" } ?: judged.text("requirement")
    return "${judged.text("rule")}: $named"
}

/** Each delivered report names, as its `sha`, the commit the request it answers names in `verify`. */
private fun Serviced.answeredOnTheirCommits() {
    val requests = requests().associateBy { it.id.value }
    reports().filter { outcome(it) == "delivered" }.forEach { report ->
        val request = requests.getValue(report.re!!.value)
        report.arg("sha") shouldBe Regex("\\b[0-9a-f]{40}\\b").find(request.arg("verify")!!)!!.value
    }
}

/** The stage branch's commit on the toy's remote: the pull request's head as the fixture's GitHub gives it. */
private fun remoteHead(office: FixtureOffice): String = git(office.toyRemote.dir, "rev-parse", "refs/heads/$CARRIED_BRANCH")

/** A commit on top of [parent] on the toy's remote, its tree the same: what a push after the report adds. */
private fun commitOnTop(office: FixtureOffice, parent: String): String =
    git(office.toyRemote.dir, "commit-tree", "$parent^{tree}", "-p", parent, "-m", "a push after the last report")

/** The stage branch on the toy's remote moved to [sha], as a push — or a push back — would. */
private fun moveBranch(office: FixtureOffice, sha: String) {
    git(office.toyRemote.dir, "update-ref", "refs/heads/$CARRIED_BRANCH", sha)
}

private fun git(dir: Path, vararg args: String): String {
    val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args).redirectErrorStream(true).apply {
        environment().keys.removeAll { it.startsWith("GIT_") }
        environment().putAll(mapOf("GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_AUTHOR_NAME" to "Fixture", "GIT_AUTHOR_EMAIL" to "fixture@example.invalid",
            "GIT_COMMITTER_NAME" to "Fixture", "GIT_COMMITTER_EMAIL" to "fixture@example.invalid"))
    }.start()
    val output = process.inputStream.bufferedReader().readText().trim()
    check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
    return output
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
