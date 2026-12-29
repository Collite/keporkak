@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package kp.daemon.carried

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.daemon.checkout
import kp.daemon.rewrite
import kp.facts.OwnInstall
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import kp.ops.git
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.26 T6 — the office does its own chores, the whole way (contracts.md §7 "For S4.26", Amendment 104). The seam: S3.5's
 * fixture office started as the service starts ([Serviced]) — the real mailroom, seats, facts and operations, S2.1's fake agent
 * as every seat — whose own install ([OwnInstall]) is the toy's main checkout and a data home under the fixture's folder: the
 * toy's stage is then a stage that builds the office. On the seats' path the chores' fakes ([Chores]): a `just` whose `grab`
 * writes the run's folder, whose `launcher` builds a launcher or fails, whose `office-check` says one line; and a `systemctl`
 * that notes how it was called — the machine's is never reached. The swap's helper is the real `scripts/office-swap.py`, run by
 * the spec as its unit would run it, on the fixture's folders; the start after it is the service started again.
 */
class TheOfficeDoesItsOwnChoresSpec : StringSpec({
    // [T-104 run.keep + office.build · T-106 office.swap · the start records ok(sha, rules) · T-108 · TL-1 silent while office.install_owed · TL-1 after, on plan.proposable reported again]
    "a stage that builds the office exits: its run kept, the launcher built, the swap made, the start records it and pushes; the install is no longer owed, and only then is the TeamLead woken to propose".config(timeout = 10.minutes) {
        Chores().use { c ->
            val s = c.serviced
            s.start()
            c.ownedWhileMerged()
            c.exitNow()
            c.swapped()
            c.helper() shouldBe 0
            s.start()
            s.until("the swap's result recorded at the start") { c.ended("office.swap").isNotEmpty() }
            s.until("the TeamLead woken to propose after the swap's result") { c.ended("office.swap").singleOrNull()?.let { swap -> c.proposalWakes(after = swap.seq.toLong()).isNotEmpty() } == true }

            c.ops("run.keep").map { it.phase } shouldBe listOf("requested", "ok")
            c.office.project.resolve("rehearsals/s0.2-run/run.txt").readText() shouldContain "the run of $CARRIED"
            val built = c.ended("office.build").single()
            built.phase shouldBe "ok"
            val merged = c.merged()
            built.text("sha") shouldBe merged
            val swap = c.ended("office.swap").single()
            (swap.phase to swap.text("sha")) shouldBe ("ok" to merged)
            swap.text("rules") shouldBe s.running!!.office.rules.hash
            s.lines().filterIsInstance<kp.model.Transition>().filter { it.cause == swap.cause }.map { it.rule } shouldContain "T-108"
            git(c.office.toy, "rev-parse", "HEAD").trim() shouldBe merged
            c.own.runs() shouldBe merged
            c.own.previous.resolve("bin/kp-daemon").readText() shouldContain "the old daemon"
            c.owed() shouldBe false
            s.until("the start's push of the swap's result") { s.said.any { "office.swap for ${swap.cause}: its result is pushed" in it } }
            // TL-1 held its wake while the install was owed: no wake to propose between the exit and the swap's record.
            withClue("a wake to propose before the swap's result") { c.proposalWakes(after = c.owedSince()).filter { it.seq.toLong() < swap.seq.toLong() }.shouldBeEmpty() }
            // S4.27 (Amendment 106): one wake when the install ends — swapped — and no second.
            withClue("the wakes to propose since the install was owed") { c.proposalWakes(after = c.owedSince()).size shouldBe 1 }
            withClue("the plan held a stage to propose while the install was owed") { c.reported("plan.proposable").any { it.seq.toLong() < swap.seq.toLong() && it.value.toString() == "1" } shouldBe true }
            c.calls() shouldBe listOf("--user start --no-block keporkak-swap.service", "--user is-active keporkak.service", "--user start --no-block keporkak.service")
        }
    }

    // [T-104 · office.build failed · T-107 · office.install_owed ends · TL-1, on plan.proposable reported again · one wake]
    "the build fails: the office runs on, the TeamLead is told (T-107), the install is no longer owed and the TeamLead is woken to propose".config(timeout = 10.minutes) {
        Chores(launcherFails = true).use { c ->
            val s = c.serviced
            s.start()
            c.ownedWhileMerged()
            c.exitNow()
            s.until("T-107's nudge to the TeamLead") { s.messages().any { it.kind == "nudge" && it.arg("rule") == "T-107" } }
            s.until("the TeamLead woken to propose after the build") { c.ended("office.build").singleOrNull()?.let { build -> c.proposalWakes(after = build.seq.toLong()).isNotEmpty() } == true }

            val build = c.ended("office.build").single()
            build.phase shouldBe "failed"
            build.reason!! shouldContain "e: Office.kt:12: unresolved reference"
            c.ops("office.swap").shouldBeEmpty()
            c.calls().shouldBeEmpty()
            c.owed() shouldBe false
            s.said shouldNotContain "the service ended, exit 0"
            // Held while the install was owed — from the merge until the build failed — and woken once it ended.
            withClue("a wake to propose while the install was owed") { c.proposalWakes(after = c.owedSince()).filter { it.seq.toLong() < build.seq.toLong() }.shouldBeEmpty() }
            // S4.27 (Amendment 106): one wake when the install ends — the build failed — and no second.
            withClue("the wakes to propose since the install was owed") { c.proposalWakes(after = c.owedSince()).size shouldBe 1 }
            git(c.office.toy, "rev-parse", "HEAD").trim() shouldBe c.before
        }
    }

    // [T-106 · office.swap held past its wait · T-109 · one wake to propose · the TeamLead's ruling-request · kp rule swap · T-110 · the start records it · T-111]
    "the swap is held back past its wait: T-109, the TeamLead asks Bora, his ruling swap asks it again (T-110), and the start after it records the swap (T-111)".config(timeout = 10.minutes) {
        Chores(grabHolds = true, swapWait = Duration.ofSeconds(20)).use { c ->
            val s = c.serviced
            s.start()
            c.ownedWhileMerged()
            c.exitNow()
            s.until("the TeamLead's ruling-request about the swap") { s.messages().any { it.kind == "ruling-request" && it.arg("citation") == "T-109" } }

            val held = c.ended("office.swap").single()
            held.phase shouldBe "failed"
            held.reason!! shouldContain "held back past PT20S by run.keep for"
            c.calls().shouldBeEmpty()
            // S4.27 (Amendment 106): the swap failed while the daemon runs — the install no longer owed, the TeamLead woken
            // once, and not while it was owed.
            s.until("the TeamLead woken to propose after the held swap") { c.proposalWakes(after = held.seq.toLong()).isNotEmpty() }
            c.owed() shouldBe false
            withClue("the wakes to propose since the install was owed") { c.proposalWakes(after = c.owedSince()).map { it.seq.toLong() > held.seq.toLong() } shouldBe listOf(true) }
            c.tools.resolve(GRAB_GOES_ON).writeText("")
            s.until("the run kept") { c.ended("run.keep").isNotEmpty() }
            val request = s.messages().single { it.kind == "ruling-request" && it.arg("citation") == "T-109" }
            val ticket = s.fold().tickets.entries.single { it.value.item == request.id.value }.key
            s.kp("rule", ticket.toString(), "swap", "nothing", "is", "in", "flight", "now", root = true).text shouldContain "delivered"
            c.swapped()
            c.helper() shouldBe 0
            s.start()
            s.until("the swap Bora ruled recorded at the start") { c.ended("office.swap").size == 2 }

            val ruling = s.messages().single { it.kind == "ruling" && it.arg("outcome") == "swap" }
            val again = c.ended("office.swap").last()
            (again.cause to again.phase) shouldBe (ruling.id.value to "ok")
            s.lines().filterIsInstance<kp.model.Transition>().filter { it.cause == ruling.id.value && it.machine == "stage" }.map { it.rule } shouldBe listOf("T-110", "T-111")
            c.own.runs() shouldBe c.merged()
        }
    }

    // [office.swap · the helper refuses a checkout with changes of its own · the old daemon started · the start records failed · T-109 · one wake to propose]
    "the helper cannot fast-forward the checkout: the old daemon is started, and the start records the swap failed with the helper's reason".config(timeout = 10.minutes) {
        Chores().use { c ->
            val s = c.serviced
            s.start()
            c.ownedWhileMerged()
            c.exitNow()
            c.swapped()
            c.office.toy.resolve("NOTES.md").writeText("a note of the office's own\n")
            c.helper() shouldBe 1
            s.start()
            s.until("the swap's result recorded at the start") { c.ended("office.swap").isNotEmpty() }
            s.until("T-109's nudge to the TeamLead") { s.messages().any { it.kind == "nudge" && it.arg("rule") == "T-109" } }

            val swap = c.ended("office.swap").single()
            swap.phase shouldBe "failed"
            swap.reason!! shouldContain "has changes of its own (?? NOTES.md): it is not moved"
            git(c.office.toy, "rev-parse", "HEAD").trim() shouldBe c.before
            c.own.runs() shouldBe c.before
            c.own.daemon.resolve("bin/kp-daemon").readText() shouldContain "the old daemon"
            c.calls().last() shouldBe "--user start --no-block keporkak.service"
            c.owed() shouldBe false
            // S4.27 (Amendment 106): the swap failed, recorded at the start — the TeamLead woken once, and not while it was owed.
            s.until("the TeamLead woken to propose after the swap's result") { c.proposalWakes(after = swap.seq.toLong()).isNotEmpty() }
            withClue("the wakes to propose since the install was owed") { c.proposalWakes(after = c.owedSince()).map { it.seq.toLong() > swap.seq.toLong() } shouldBe listOf(true) }
        }
    }

    // [S4.27 #150 · Service.start gives the swap's performer its ending before the start · SwapEnding: asked during the start, it ends the daemon once the start has returned]
    // Taken out on Bora's word (D-312): it fails by chance in CI. Collite/keporkak#182 names it and what puts it back.
    "a swap performed while the daemon's start is under way ends the daemon once the start has returned, and once".config(enabled = false, timeout = 10.minutes) {
        val armed = AtomicBoolean(false)
        val held = CountDownLatch(1)
        val going = CountDownLatch(1)
        // The second start is held once it has asked the live seats' re-seats: the mailroom judges and performs, the start has not returned.
        val hold: (String) -> Unit = { line ->
            if (armed.get() && line.startsWith("start: plan.proposable and office.install_owed first read")) { held.countDown(); going.await(5, TimeUnit.MINUTES) }
        }
        // T-36's nudge, which makes the TeamLead exit, is not prompted in the first run: it waits unread, and the TeamLead's
        // re-seat in the second start replays it — the exit, and the swap after it, come while that start is held.
        val unprompted = Holding(fails = "the spec keeps T-36's nudge for the next start", wakes = { seat, message ->
            seat == "teamlead-1" && message.kind == "nudge" && (message.args?.get("rule") as? JsonPrimitive)?.contentOrNull == "T-36"
        })
        Chores(heard = hold, hold = unprompted).use { c ->
            val s = c.serviced
            c.exitNow()
            s.start()
            c.ownedWhileMerged()
            unprompted.awaitCome()
            s.stop()
            armed.set(true)
            val starting = Thread { s.start() }.apply { start() }
            held.await(2, TimeUnit.MINUTES) shouldBe true
            // The TeamLead, re-seated, exits the stage; the run kept, the launcher built, the swap starts the helper's unit and asks the daemon to end.
            s.until("the swap's unit started while the start is held", seconds = 300) { "--user start --no-block keporkak-swap.service" in c.calls() }
            // The performer asks the daemon to end right after the unit's start; a moment for it.
            Thread.sleep(2_000)
            withClue("the daemon ended before its start returned") { s.said shouldNotContain "the service ended, exit 0" }
            s.said.filter { "the daemon has no way to end itself here" in it }.shouldBeEmpty()
            starting.isAlive shouldBe true

            going.countDown()
            starting.join(120_000)
            s.until("the service ended") { "the service ended, exit 0" in s.said }
            s.ended()
            Thread.sleep(1_000)
            s.said.count { it == "the service ended, exit 0" } shouldBe 1
            s.said.indexOf("the service ended, exit 0") shouldBeGreaterThan s.said.indexOfLast { it.startsWith("start: up in ") }
        }
    }

    // [T-104's conditions: office.keeps_runs false · stage.builds_the_office false — neither operation asked]
    "an office with no keep_runs, and a stage of a repository the daemon is not installed from: neither the run's keep nor the build is asked".config(timeout = 10.minutes) {
        Chores(keepsRuns = false, buildsTheOffice = false).use { c ->
            val s = c.serviced
            c.exitNow()
            s.start()
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.until("every operation asked has its result") { s.fold().operations.isEmpty() }

            c.ops("run.keep").shouldBeEmpty()
            c.ops("office.build").shouldBeEmpty()
            c.ops("office.swap").shouldBeEmpty()
            c.calls().shouldBeEmpty()
            c.owed() shouldBe false
            c.own.next.exists() shouldBe false
        }
    }

    // KP/P4/S4.28 T4 (contracts.md §2 "For S4.28", Amendment 108): a nudge an arrow emits on an operation's result `failed`
    // carries that operation's reason as its body — the TeamLead reads why the run was not kept.
    // [run.keep failed · T-105 · the nudge's body is the operation's reason]
    "the run is not kept: T-105 tells the TeamLead, and its nudge says why — the run.keep's reason as its body".config(timeout = 10.minutes) {
        Chores(buildsTheOffice = false, grabFails = true).use { c ->
            val s = c.serviced
            c.exitNow()
            s.start()
            s.until("T-105's nudge to the TeamLead", seconds = 300) { s.messages().any { it.kind == "nudge" && it.arg("rule") == "T-105" } }

            val kept = c.ended("run.keep").single()
            kept.phase shouldBe "failed"
            kept.reason!! shouldContain "the transcripts of coder-1 could not be read"
            val nudge = s.messages().single { it.kind == "nudge" && it.arg("rule") == "T-105" }
            nudge.body shouldBe kept.reason
        }
    }

    // KP/P4/S4.28 T7 (#153; contracts.md §7 "For S4.27", "For S4.28", Amendments 106, 108): one push at a time — while a
    // `run.keep` is in flight, the watch's push when Bora is asked gives way; the run's own push carries the ticket, and the
    // watch after it finds origin holding it and pushes nothing.
    // [OfficeOperations.pushAsked · run.keep in flight · gives way · no push of its own]
    "while a run.keep is in flight the watch's push when Bora is asked gives way; the run's push carries the ticket".config(timeout = 10.minutes) {
        Chores(buildsTheOffice = false, grabHolds = true, originEvery = "2m").use { c ->
            val s = c.serviced
            c.exitNow()
            s.start()
            s.until("the run.keep in flight, its grab holding", seconds = 300) { s.fold().operations.any { it.op == "run.keep" } && c.tools.resolve("grab-held").exists() }
            val input = """{"kind": "ruling-request", "to": "bora", "subject": "a question for Bora", "body": "the spec asks", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": "contracts.md §7"}}"""
            s.running!!.office.submit(kp.mailroom.Sender.Seat("teamlead-1"), kotlinx.serialization.json.Json.parseToJsonElement(input) as kotlinx.serialization.json.JsonObject)
            val asked = s.messages().last { it.kind == "ruling-request" }.id.value
            s.until("the ruling-request delivered") { s.lines().any { it is kp.model.Delivered && it.id == asked } }

            repeat(2) { s.clock.pass(Duration.ofMinutes(2)); Thread.sleep(3000) }
            s.fold().operations.any { it.op == "run.keep" } shouldBe true
            c.watchPushes().shouldBeEmpty()
            c.originHolds(asked) shouldBe false

            c.tools.resolve(GRAB_GOES_ON).writeText("")
            s.until("the run kept") { c.ended("run.keep").isNotEmpty() }
            c.ended("run.keep").single().phase shouldBe "ok"
            c.originHolds(asked) shouldBe true
            repeat(2) { s.clock.pass(Duration.ofMinutes(2)); Thread.sleep(3000) }
            c.watchPushes().shouldBeEmpty()
        }
    }

    // KP/P4/S4.29 T6 (review-066 F1; contracts.md §7 "For S4.28", Amendment 108): the other half of #153 — while the exit's own
    // `project.commit_push` is in flight, held at origin by a `pre-receive` hook of the fixture's, the push when Bora is asked
    // gives way too. On the watch the follow takes the project's lock first and waits out the exit's push, so the give-way is
    // asked of `pushAsked` itself, by performers beside the service's reading its office — with their own lock: one that did
    // not give way would push, and wait at origin's hook. The mutant: GIVES_WAY_TO without PROJECT_COMMIT_PUSH.
    // [OfficeOperations.pushAsked · project.commit_push in flight · gives way · no push of its own]
    "while the exit's project.commit_push is in flight the watch's push when Bora is asked gives way".config(timeout = 10.minutes) {
        Chores(buildsTheOffice = false, originEvery = "2m").use { c ->
            val s = c.serviced
            c.office.projectRemote.dir.resolve("hooks/pre-receive").apply {
                writeText("#!/bin/sh\nif [ ! -e '${c.tools}/$PUSH_GOES_ON' ]; then touch '${c.tools}/push-held'; while [ ! -e '${c.tools}/$PUSH_GOES_ON' ]; do sleep 0.2; done; fi\nexit 0\n")
                toFile().setExecutable(true)
            }
            c.exitNow()
            s.start()
            s.until("the exit's project.commit_push in flight, held at origin", seconds = 300) {
                s.fold().operations.any { it.op == "project.commit_push" } && c.tools.resolve("push-held").exists()
            }
            val input = """{"kind": "ruling-request", "to": "bora", "subject": "a question for Bora", "body": "the spec asks", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": "contracts.md §7"}}"""
            s.running!!.office.submit(kp.mailroom.Sender.Seat("teamlead-1"), kotlinx.serialization.json.Json.parseToJsonElement(input) as kotlinx.serialization.json.JsonObject)
            val asked = s.messages().last { it.kind == "ruling-request" }.id.value
            s.until("the ruling-request delivered") { s.lines().any { it is kp.model.Delivered && it.id == asked } }

            val said = java.util.concurrent.CopyOnWriteArrayList<String>()
            val beside = kp.daemon.OfficeOperations(c.office.root, FIXTURE_OFFICE, c.office.project, git = kp.ops.GitCommand(), api = java.net.URI("http://127.0.0.1:9"), own = c.own) { said += it }
                .also { it.reading(s.running!!.office) }
            s.fold().operations.any { it.op == "project.commit_push" } shouldBe true
            val asking = Thread { beside.pushAsked() }.apply { isDaemon = true; start() }
            asking.join(5000)
            asking.isAlive shouldBe false
            said.shouldBeEmpty()

            c.tools.resolve(PUSH_GOES_ON).writeText("")
            s.until("the exit's push ended") { c.ended("project.commit_push").isNotEmpty() }
            c.ended("project.commit_push").first().phase shouldBe "ok"
        }
    }
})

private const val PUSH_GOES_ON = "push-goes-on"

/** S4.34: when the log before the fixture's start moved a stage it seeds. */
private const val SEEDED_AT = "2026-12-21T09:00:00Z"

private const val GRAB_HOLDS = "grab-holds"
private const val GRAB_GOES_ON = "grab-goes-on"
private const val LAUNCHER_FAILS = "launcher-fails"
private const val GRAB_FAILS = "grab-fails"

/**
 * The chores' fixture: [office], keeping runs unless not [keepsRuns], its seats' path the folder [tools] of the chores' fakes;
 * its own install ([own]) the toy's main checkout — unless not [buildsTheOffice], then the fixture's rules folder — and a data
 * home of the fixture's, where the install the office runs is the old daemon at the toy's commit [before]. The toy's commit
 * holds `scripts/install.py`, a stand-in for the real one: it copies the launcher where the real one does and writes the commit
 * it installed. With [launcherFails], `just launcher` fails; with [grabHolds], `just grab` waits for [GRAB_GOES_ON]; with
 * [grabFails] (S4.28), `just grab` fails. The fake
 * TeamLead exits only once told ([exitNow]).
 */
internal class Chores(
    keepsRuns: Boolean = true, buildsTheOffice: Boolean = true, launcherFails: Boolean = false, grabHolds: Boolean = false, grabFails: Boolean = false,
    /** S4.28 (#153): how often the office follows its project's origin — and pushes when Bora is asked; null, it does not. */
    originEvery: String? = null,
    swapWait: Duration = Duration.ofMinutes(2),
    /** S4.27 (#150): told each line the service says, on the thread that says it — a case may hold the start there ([Serviced]). */
    heard: (String) -> Unit = {},
    hold: kp.daemon.seats.Seated.Hold? = null,
    /** S4.34: the effort the office's pool names under `installs` (Amendment 121); null — none, as panda names none. */
    installs: String? = null,
    /** S4.34: a stage of the KP effort, `building` from the start on — work in flight beside the toy's stage — with its list and STATUS entry. */
    private val inFlight: String? = null,
) : AutoCloseable {
    val tools: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "chores-")
    val office = FixtureOffice(standing = true, keepsRuns = keepsRuns, seatPath = "[\"$tools\"]", watch = "5s", originEvery = originEvery)
    val markers: Path = office.folder.resolve("markers").createDirectories()
    val own = OwnInstall(if (buildsTheOffice) office.toy else office.root, office.folder.resolve("data"))
    val before: String
    val serviced: Serviced

    init {
        tools.resolve("just").apply { writeText(JUST.replace("{tools}", tools.toString())); toFile().setExecutable(true) }
        tools.resolve("systemctl").apply { writeText(SYSTEMCTL.replace("{tools}", tools.toString())); toFile().setExecutable(true) }
        if (launcherFails) tools.resolve(LAUNCHER_FAILS).writeText("")
        if (grabHolds) tools.resolve(GRAB_HOLDS).writeText("")
        if (grabFails) tools.resolve(GRAB_FAILS).writeText("")
        office.toy.resolve("scripts").createDirectories().resolve("install.py").writeText(INSTALL)
        git(office.toy, "add", "-A")
        git(office.toy, "commit", "--quiet", "-m", "the install's stand-in")
        git(office.toy, "push", "--quiet", "origin", "HEAD")
        before = git(office.toy, "rev-parse", "HEAD").trim()
        own.daemon.resolve("bin").createDirectories().resolve("kp-daemon").writeText("#!/bin/sh\necho the old daemon\n")
        own.commit.writeText("$before\n")
        installs?.let { effort ->
            office.root.resolve("pool/offices.yaml").rewrite { text ->
                val project = Regex("(?m)^    project: \\{checkout: \"${Regex.escape(office.project.toString())}\".*$")
                check(project.findAll(text).count() == 1) { "the fixture's pool names its project not once" }
                text.replace(project) { it.value + "\n    installs: $effort" }
            }
        }
        inFlight?.let { stage -> seeded(stage, "planned", "building"); listed(stage) }
        val environment = System.getenv() + ("PATH" to "$tools:${System.getenv("PATH")}")
        serviced = Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, exitsWhenTold = true)), own = own, environment = environment, swapWait = swapWait, heard = heard, hold = hold)
    }

    /** The stage merged, the install owed, and then the next stage's list cut — the plan holds a stage to propose. */
    fun ownedWhileMerged() {
        serviced.until("the toy's stage merged and the install owed", seconds = 300) { serviced.fold().stage(CARRIED) == "merged" && owed() == true }
        // S0.3 follows S0.1, which the overview ticks: its list cut, the plan holds a stage to propose (P1's rows name no `after`).
        office.project.resolve("toy/tasks-p0-s0.3-docs.md").writeText("# TOY-kp-toy-P0 · S0.3 — The docs standard            (PR: feat/toy-kp-toy-p0-s0.3-docs)\nrolls: none  ·  live: none  ·  touches: none\n")
        serviced.until("the plan's stage to propose reported", seconds = 60) { reported("plan.proposable").lastOrNull()?.value?.toString() == "1" }
    }

    /** One `transition` of [stage] from [from] to [to], written on the log as a closed judgement: what a log before would hold. */
    fun seeded(stage: String, from: String, to: String) {
        kp.log.LogWriter.open(office.project, kp.model.OfficeId(FIXTURE_OFFICE)).use { log ->
            val judgement = log.judgement()
            judgement.add(kotlinx.serialization.json.Json.parseToJsonElement(
                """{"v":1,"at":"$SEEDED_AT","event":"transition","machine":"stage","subject":"$stage","from":"$from","to":"$to","cause":"seeded"}""",
            ) as kotlinx.serialization.json.JsonObject, kp.model.StageId(stage))
            judgement.close(SEEDED_AT)
        }
    }

    /** [stage]'s list in the KP folder of the project — the checkout's root — and its STATUS entry, committed and pushed. */
    private fun listed(stage: String) {
        val (phase, number) = Regex("^KP/P([0-9]+)/S([0-9]+\\.[0-9]+)$").matchEntire(stage)!!.destructured
        office.project.resolve("tasks-p$phase-s$number-kept.md").writeText(
            "# KP-keporkak-P$phase · S$number — Beside a kept daemon            (PR: feat/kp-keporkak-p$phase-s$number-kept)\n" +
                "rolls: none  ·  live: none  ·  touches: none\n\n## Scope fence\n- SC-1 another repo must change\n\n## Tasks\n- [x] T1 — built\n      done 1234567\n\n" +
                "## DONE (observable, all required)\n- built\n\n## Found while doing\n\n## Retro notes\n")
        office.project.resolve("STATUS.md").rewrite { it + "- **2026-12-21 — S$number exited.** beside a kept daemon\n" }
        git(office.project, "add", "-A")
        git(office.project, "commit", "--quiet", "-m", "$stage: its list and its STATUS entry")
        git(office.project, "push", "--quiet", "origin", "HEAD")
    }

    /** [stage] merged: the office stopped, its log moved on as a merge would leave it. */
    fun merge(stage: String) = seeded(stage, "building", "merged")

    /** [stage]'s `stage-exit`, sent in the standing TeamLead's name: its id. */
    fun exit(stage: String): String {
        val input = """{"kind": "stage-exit", "stage": "$stage", "subject": "stage-exit of $stage", "args": {}}"""
        serviced.running!!.office.submit(kp.mailroom.Sender.Seat("teamlead-1"), kotlinx.serialization.json.Json.parseToJsonElement(input) as kotlinx.serialization.json.JsonObject)
        val sent = serviced.messages().last { it.kind == "stage-exit" && it.stage?.value == stage }.id.value
        serviced.until("$stage's stage-exit delivered") { serviced.lines().any { it is kp.model.Delivered && it.id == sent } }
        return sent
    }

    /** The fake TeamLead sends its `stage-exit` now. */
    fun exitNow() {
        markers.resolve("teamlead-1").createDirectories().resolve(FakeScripts.EXIT_FIRST).writeText("")
    }

    /** The swap's unit started, and the service ended by itself. */
    fun swapped() {
        serviced.until("the swap's unit started", seconds = 300) { "--user start --no-block keporkak-swap.service" in calls() }
        serviced.until("the service ended") { "the service ended, exit 0" in serviced.said }
        serviced.ended()
    }

    /** `scripts/office-swap.py`, as its unit runs it: the fixture's home and data home, the chores' fakes first on its path. */
    fun helper(): Int {
        val process = ProcessBuilder(checkout.resolve("build/python/bin/python").toString(), checkout.resolve("scripts/office-swap.py").toString(), "--gone-within", "0")
            .redirectErrorStream(true).redirectOutput(office.folder.resolve("helper.log").toFile()).apply {
                environment().apply {
                    clear()
                    putAll(mapOf("HOME" to office.folder.resolve("home").createDirectories().toString(), "XDG_DATA_HOME" to own.dataHome.toString(),
                        "PATH" to "$tools:/usr/bin:/bin", "LANG" to "C.UTF-8"))
                }
            }.start()
        check(process.waitFor(120, TimeUnit.SECONDS)) { "the helper did not end" }
        return process.exitValue()
    }

    fun ops(operation: String): List<Op> = serviced.lines().filterIsInstance<Op>().filter { it.op == operation }
    fun ended(operation: String): List<Op> = ops(operation).filter { it.phase != "requested" }
    fun reported(fact: String): List<Fact> = serviced.lines().filterIsInstance<Fact>().filter { it.fact == fact }
    fun owed(): Boolean? = reported("office.install_owed").lastOrNull()?.value?.toString()?.toBooleanStrictOrNull()
    fun calls(): List<String> = tools.resolve("systemctl-calls").let { if (it.exists()) it.readText().lines().filter(String::isNotBlank) else emptyList() }
    fun merged(): String = ended("git.merge").single { it.phase == "ok" }.text("sha")!!

    /** The journal's lines of the watch's push when Bora is asked (S4.27): pushed, or not. */
    fun watchPushes(): List<String> = serviced.said.filter { it.startsWith("the project is pushed: Bora is asked") || it.startsWith("the project was not pushed for Bora") }

    /** Whether the files of `mail/` at origin's `master` hold [id], as a whole word. */
    fun originHolds(id: String): Boolean = runCatching { git(office.projectRemote.dir, "grep", "-q", "-w", "-F", id, "master", "--", "mail/") }.isSuccess

    /** The TeamLead's wakes to propose — TL-1's, the one rule that proposes (Amendment 106) — as their requests name them. */
    fun proposalWakes(after: Long = 0): List<Op> =
        ops("seat.wake").filter { it.seq.toLong() > after && it.phase == "requested" && (it.with?.get("rule") as? JsonPrimitive)?.contentOrNull == "TL-1" }

    /** The `seq` of the first report that the install is owed. */
    fun owedSince(): Long = reported("office.install_owed").first { it.value.toString() == "true" }.seq.toLong()

    override fun close() {
        serviced.close()
        runCatching { tools.deleteRecursively() }
    }

    companion object {
        val JUST = """
            #!/bin/sh
            case "${'$'}1" in
            grab)
              [ -e '{tools}/$GRAB_FAILS' ] && { echo "grab: reading"; echo "grab: the transcripts of coder-1 could not be read"; exit 3; }
              if [ -e '{tools}/$GRAB_HOLDS' ]; then touch '{tools}/grab-held'; while [ ! -e '{tools}/$GRAB_GOES_ON' ]; do sleep 0.2; done; fi
              mkdir -p "${'$'}KP_PROJECT/rehearsals/s0.2-run" && echo "the run of ${'$'}2" > "${'$'}KP_PROJECT/rehearsals/s0.2-run/run.txt" && echo "grab: kept"; exit 0 ;;
            launcher)
              [ -e '{tools}/$LAUNCHER_FAILS' ] && { echo "compiling"; echo "e: Office.kt:12: unresolved reference"; exit 1; }
              mkdir -p "${'$'}2/bin" && printf '#!/bin/sh\necho the new daemon\n' > "${'$'}2/bin/kp-daemon" && echo "launcher: ${'$'}2/bin/kp-daemon"; exit 0 ;;
            office-check) echo "office-check: 12 ok, 0 to do"; exit 0 ;;
            *) echo "just: the chores' fake has no recipe ${'$'}1"; exit 1 ;;
            esac
        """.trimIndent() + "\n"

        val SYSTEMCTL = """
            #!/bin/sh
            echo "${'$'}@" >> '{tools}/systemctl-calls'
            [ "${'$'}2" = is-active ] && echo inactive
            exit 0
        """.trimIndent() + "\n"

        /** The toy's `scripts/install.py`: what the real one does to the daemon's folder and its commit file, and no more. */
        val INSTALL = """
            import os, shutil, subprocess, sys
            from pathlib import Path
            dist = Path(sys.argv[sys.argv.index("--dist") + 1])
            target = Path(os.environ["XDG_DATA_HOME"]) / "keporkak/daemon"
            shutil.rmtree(target, ignore_errors=True)
            shutil.copytree(dist, target)
            head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, cwd=Path(__file__).resolve().parents[1]).stdout
            (target / "commit").write_text(head)
        """.trimIndent() + "\n"
    }
}

private fun Op.text(name: String): String? = (result?.get(name) as? JsonPrimitive)?.contentOrNull

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
