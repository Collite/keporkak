package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kp.engine.Datum
import kp.facts.Observation
import kp.log.LogWriter
import kp.mailroom.Clock
import kp.mailroom.FactSource
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Fact
import kp.model.OfficeId
import kp.model.Op
import kp.model.StageId
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories

/**
 * KP S5.11 T4, T5, T10 — the runs the office dispatched, watched (contracts.md §7 "For S5.11", Amendment 133; architecture.md §10.8):
 * the daemon reports a run's conclusion once it ended — from the log's dispatch and GitHub's run — and never again, **a start
 * included**: a daemon restarted with a run in flight reports that run once. The gate's run ended asks `gate.status` on the commit
 * it ran on (T-122); master's whole check red after a merge opens a hold whose release is the TeamLead's, and a later green one
 * releases it (T-124). The seam: the daemon's office on a project of the case's own whose log holds a stage's worktree made in
 * kp-toy, its gate's run dispatched and its merge; its reports ([Reports]) told of a start and each watch by the case; GitHub the
 * case's — what a run and master read now — and every operation `ok`. No seat is driven.
 */
class TheRunsWatchedSpec : StringSpec({
    "a run still running is not reported; once ended it is, once, and the status is asked on the commit it ran on; a later watch asks nothing" {
        Watched().use { w ->
            w.start()
            w.watch()
            w.reported("gate.run") shouldBe emptyList()
            w.gate = "green"
            w.watch()
            w.watch()
            w.reported("gate.run") shouldBe listOf("green")
            w.statuses() shouldBe listOf("success $COMMIT")
        }
    }

    "a daemon restarted with a run in flight reports that run once: the start after it ended reports it, the next start nothing" {
        val project = Watched().use { w ->
            w.start()
            w.watch()
            w.reported("gate.run") shouldBe emptyList()
            w.project
        }
        Watched(project).use { w ->
            w.gate = "red"
            w.start()
            w.watch()
            w.reported("gate.run") shouldBe listOf("red")
            w.statuses() shouldBe listOf("failure $COMMIT")
        }
        Watched(project).use { w ->
            w.gate = "red"
            w.start()
            w.watch()
            w.reported("gate.run") shouldBe listOf("red")
            w.statuses() shouldBe listOf("failure $COMMIT")
        }
    }

    "KP S6.7 T6: the whole check the office started is watched over a restart — a start after it ended reports it once, cancelled apart from red; the next start nothing" {
        val project = Watched().use { w ->
            w.start()
            w.watch()
            w.reported("whole.run") shouldBe emptyList()
            // T7: while it runs, the stage's status says what its merge waits for.
            w.status().filter { it.startsWith("   waits for the whole check") } shouldBe listOf("   waits for the whole check, started at ${w.time(AT)} (run 19930)")
            w.project
        }
        Watched(project).use { w ->
            w.whole = "cancelled"
            w.start()
            w.watch()
            w.reported("whole.run") shouldBe listOf("cancelled")
            w.status().filter { it.startsWith("   waits for the whole check") } shouldBe emptyList()
            // The office writes no status of it: the run and its verdict are GitHub's (D-450).
            w.statuses().filter { it.contains("19930") } shouldBe emptyList()
        }
        Watched(project).use { w ->
            w.whole = "green"
            w.start()
            w.watch()
            w.reported("whole.run") shouldBe listOf("cancelled")
        }
    }

    "KP S6.7 T8: red, the whole run is asked again by its rule and watched anew for that attempt; red again, the stage goes back to its coder; reported once each" {
        Watched(state = "passed").use { w ->
            w.whole = "red"
            w.start()
            w.settle()
            w.watch()
            w.reported("whole.run") shouldBe listOf("red")
            w.asked("workflow.rerun") shouldBe listOf("kp-toy")
            w.status().filter { it.startsWith("   waits for the whole check") } shouldBe
                listOf("   waits for the whole check, its failed jobs run again at ${w.time(AT)} (run 19930, started at ${w.time(AT)})")
            // The attempt the office asked ends red too: the same run, reported again — this daemon had reported red of it before.
            w.again = 1
            w.attempt = 2
            w.watch()
            w.settle()
            w.reported("whole.run") shouldBe listOf("red", "red")
            w.asked("workflow.rerun") shouldBe listOf("kp-toy")
            w.stage() shouldBe "building"
            w.watch()
            w.reported("whole.run") shouldBe listOf("red", "red")
        }
    }

    "KP S6.7 T8: a start of the whole check GitHub did not make is reported not_started once, by its stage, with run ''; the rule asks it again" {
        val failed = listOf(
            """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"requested","cause":"m-panda-900006","with":{"stage":"$STAGE","workflow":"check-full.yml","purpose":"whole"}}""",
            """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"failed","cause":"m-panda-900006","reason":"GitHub answered 500"}""")
        val project = Watched(state = "ready_for_review", more = failed).use { w ->
            w.start()
            w.watch()
            w.reported("whole.run") shouldBe listOf("not_started")
            w.again() shouldBe 1
            w.watch()
            w.reported("whole.run") shouldBe listOf("not_started")
            w.project
        }
        // Restarted, the daemon reads from the log that the failed start was reported: not again.
        Watched(project).use { w ->
            w.start()
            w.watch()
            w.reported("whole.run") shouldBe listOf("not_started")
        }
    }

    "the nightly's integration run red: QA's robot tells the TeamLead and an issue is asked on the repository; a spec taken out that passed apart: its result is asked onto its issue; each once" {
        Watched().use { w ->
            w.nightly = "red"
            w.takenOut = "green"
            w.start()
            w.watch()
            w.reported("nightly.run") shouldBe listOf("red")
            w.reported("nightly.taken_out") shouldBe listOf("green")
            w.delivered("nightly-red") shouldBe listOf("teamlead")
            w.asked("issue.file") shouldBe listOf("kp-toy")
            w.asked("issue.comment") shouldBe listOf("kp-toy #7 lib:AClockSpec passed")
        }
    }

    "master red after the merge is a hold on the repository whose release is the TeamLead's; green later releases it; a pending check reports nothing" {
        Watched().use { w ->
            w.master = "pending"
            w.start()
            w.reported("master.check") shouldBe emptyList()
            w.master = "red"
            w.watch()
            w.watch()
            w.reported("master.check") shouldBe listOf("red")
            w.holds() shouldBe listOf("held kp-toy T-124 teamlead")
            w.master = "green"
            w.watch()
            w.reported("master.check") shouldBe listOf("red", "green")
            w.holds() shouldBe listOf("held kp-toy T-124 teamlead", "released kp-toy")
        }
    }
})

private const val STAGE = "TOY/P0/S0.9"
private const val COMMIT = "4fa12ab0c0ffee00000000000000000000000001"
private const val AT = "2027-01-01T08:00:00Z"

/**
 * The office of [TheRunsWatchedSpec] on [project] — a new one with its log seeded, or one a closed [Watched] left — with the
 * checkout's rules; GitHub answers [gate] for the gate's run and [master] for master's check.
 */
private class Watched(project: Path? = null, state: String? = null, more: List<String> = emptyList()) : AutoCloseable {
    @Volatile var gate: String = "pending"
    @Volatile var master: String = "green"
    @Volatile var nightly: String = "pending"
    @Volatile var takenOut: String = "pending"
    /** KP S6.7: the whole check the office started beside the stage's review — GitHub's `check-full.yml`, run 19930. */
    @Volatile var whole: String = "pending"
    /** KP S6.7 T8: how many times the office asked the whole check again, as `whole.again` answers it. */
    @Volatile var again: Int = 0
    /** KP S6.7 T8: the attempt of run 19930 GitHub shows. */
    @Volatile var attempt: Int = 1
    val project: Path = project ?: repository(Files.createTempDirectory(checkout.resolve("build").createDirectories(), "runs-").resolve("project")).also { dir ->
        write(dir, "README.md", "the runs' project\n")
        git(dir, "add", "-A")
        git(dir, "commit", "--quiet", "-m", "a project")
        seeded(dir, state, more)
    }
    private val root: Path = TestOffice.copyOfTheRules()
    private val github: (kp.engine.FactRef, String?) -> Observation? = { fact, _ ->
        when (fact.name) {
            "gate.run" -> Observation.Value(gate, "the case's run 19911: $gate")
            "run.commit" -> Observation.Value(COMMIT, "the case's run 19911")
            "master.check" -> Observation.Value(master, "the case's master: $master")
            "nightly.run" -> Observation.Value(nightly, "the case's nightly run 19920: $nightly")
            "nightly.taken_out" -> Observation.Value(takenOut, "the case's run 19921 of a spec taken out: $takenOut")
            // T8: as GitHub shows it, a run whose failed jobs were asked again is pending until [attempt] reaches the attempt asked.
            "whole.run" -> if (attempt < 1 + office.counted().filterIsInstance<Op>().count { it.op == "workflow.rerun" && it.phase == "ok" }) Observation.Value("pending", "run 19930: attempt $attempt")
                else Observation.Value(whole, "the case's whole check, run 19930: $whole")
            "whole.again" -> Observation.Value(again, "the case's asks again: $again")
            "whole.red_cases" -> Observation.Value("job full: failure", "the case's run 19930")
            "pr.head" -> Observation.Value(COMMIT, "the case's head")
            "pr.whole_check" -> Observation.Value(whole, "the case's whole check on the head: $whole")
            else -> null
        }
    }
    private val office: Office = Office.start("panda", this.project, root,
        FactSource { fact, stage -> (github(fact, stage) as? Observation.Value)?.let { Datum.of(it.value) } },
        // KP S6.7 T8: a run again names its run, as GitHubOperations' does; every other operation ends ok with nothing.
        Operations { request, done -> done(if (request.operation == "workflow.rerun") OperationResult.Ok(request.with) else OperationResult.Ok()) }, NoSeats, Clock { Instant.parse(AT) })
    private val reports = Reports(office, null, kp.daemon.seats.PoolFacts("panda") { }, journal = { }, github = github).also { office.reports = it }

    fun start() {
        reports.started()
        reports.seated()
    }

    fun watch() = reports.watched()

    /** The operations the office asked, ended and judged. */
    fun settle() = check(office.settle()) { "the office's operations did not settle" }

    fun stage(): String? = office.state.machine("stage", STAGE)?.state

    /** KP S6.7 T8: the starts of the whole check asked again (T-129). */
    fun again(): Int = office.counted().filterIsInstance<Op>().count { it.op == "workflow.dispatch" && it.phase == "requested" && (it.with?.get("again") as? JsonPrimitive)?.contentOrNull == "not_started" }

    /** KP S6.7 T7: what `kp status` prints, as the office's commands print it. */
    fun status(): List<String> = ArrayList<String>().also { lines -> KpCommands(office, FactSource { _, _ -> null }).run(Request("status", emptyList(), tty = false), Peer("bora")) { lines += it } }

    /** A time of the log as `kp status` prints it. */
    fun time(at: String): String = Views(office, FactSource { _, _ -> null }).time(at)

    /** The values of [fact] reported, in order. */
    fun reported(fact: String): List<String> = office.counted().filterIsInstance<Fact>().filter { it.fact == fact }.map { (it.value as JsonPrimitive).content }

    /** Each `gate.status` asked: its state and commit. */
    fun statuses(): List<String> = office.counted().filterIsInstance<Op>().filter { it.op == "gate.status" && it.phase == "requested" }.map { op ->
        "${(op.with?.get("state") as? JsonPrimitive)?.contentOrNull} ${(op.with?.get("sha") as? JsonPrimitive)?.contentOrNull}"
    }

    /** To whom each message of [kind] was delivered. */
    fun delivered(kind: String): List<String> = office.counted().filterIsInstance<kp.model.Message>()
        .filter { it.kind == kind && office.state.delivered.containsKey(it.id.value) }.map { it.to.value }

    /** Each [operation] asked: its repository, and for a comment its issue, its spec and the outcome. */
    fun asked(operation: String): List<String> = office.counted().filterIsInstance<Op>().filter { it.op == operation && it.phase == "requested" }.map { op ->
        fun text(key: String) = (op.with?.get(key) as? JsonPrimitive)?.contentOrNull
        listOfNotNull(text("repo"), text("issue")?.let { "#$it" }, text("spec"), text("outcome")).joinToString(" ")
    }

    /** The `held` and `released` records, in order: what, by which rule and whose the release is. */
    fun holds(): List<String> = office.counted().mapNotNull { line ->
        val json = Json.parseToJsonElement(line.json.toString()).jsonObject
        fun text(key: String) = (json[key] as? JsonPrimitive)?.contentOrNull
        when (text("event")) {
            "held" -> "held ${text("id")} ${text("by")} ${text("release")}"
            "released" -> "released ${text("id")}"
            else -> null
        }
    }

    override fun close() {
        office.close()
        Judgements.check(project)
    }

    companion object {
        /** The stage's worktree made in kp-toy, its gate's run dispatched, and its merge: the log as a start reads it. */
        fun seeded(project: Path, state: String? = null, more: List<String> = emptyList()) {
            LogWriter.open(project, OfficeId("panda")).use { log ->
                val judgement = log.judgement()
                listOf(
                    """{"v":1,"at":"$AT","event":"op","op":"worktree.create","phase":"requested","cause":"m-panda-900001","with":{"stage":"$STAGE"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"worktree.create","phase":"ok","cause":"m-panda-900001","result":{"repository":"kp-toy","branch":"feat/toy-s0.9","worktree":"/w"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"requested","cause":"m-panda-900002","with":{"stage":"$STAGE","workflow":"gate.yml","purpose":"gate"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"ok","cause":"m-panda-900002","result":{"run":"19911","url":"","repo":"kp-toy","purpose":"gate","stage":"$STAGE"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"requested","cause":"m-panda-900004","with":{"repo":"kp-toy","workflow":"nightly.yml","purpose":"nightly"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"ok","cause":"m-panda-900004","result":{"run":"19920","url":"","repo":"kp-toy","purpose":"nightly","runs":"19921","specs":"lib:AClockSpec#7"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"requested","cause":"m-panda-900005","with":{"stage":"$STAGE","workflow":"check-full.yml","purpose":"whole"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"workflow.dispatch","phase":"ok","cause":"m-panda-900005","result":{"run":"19930","url":"","repo":"kp-toy","purpose":"whole","stage":"$STAGE"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"git.merge","phase":"requested","cause":"m-panda-900003","with":{"stage":"$STAGE"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"git.merge","phase":"ok","cause":"m-panda-900003","result":{"sha":"$COMMIT"}}""",
                ).plus(listOfNotNull(state?.let { """{"v":1,"at":"$AT","event":"transition","machine":"stage","subject":"$STAGE","from":"planned","to":"$it","cause":"fixture"}""" }))
                    .plus(more).forEach { judgement.add(Json.parseToJsonElement(it).jsonObject, StageId(STAGE)) }
                judgement.close(AT)
            }
        }
    }
}
