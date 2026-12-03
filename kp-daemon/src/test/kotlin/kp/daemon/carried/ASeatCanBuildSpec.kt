package kp.daemon.carried

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.daemon.AsSeat
import kp.daemon.InForceRules
import kp.daemon.RuleFiles
import kp.daemon.TestOffice
import kp.daemon.WalkFailure
import kp.daemon.checkRules
import kp.daemon.checkout
import kp.daemon.daemonLoad
import kp.daemon.hero.Hero
import kp.daemon.rewrite
import kp.daemon.seats.ClaudeAgent
import kp.daemon.seats.SeatEnvironment
import kp.engine.Datum
import kp.model.Delivered
import kp.model.Message
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P3/S3.17 T1 — a seat can build (D-134, D-135; contracts.md §9 "A seat's tools" and §12 "From a seat's side" and
 * "Corrections for S3.17", Amendment 54). Bora reads these. The seams: S3.5's fixture office ([FixtureOffice]) with fake
 * seats behind the real mailroom, facts and operations — `just rehearse first-carried-stage --seats fake --world office`
 * as [Carried] plays it, a re-seat or a wake held on its lane, or a wake failed, by the spec's hand on what the office
 * performs ([Holding], review-042); the two validators, `scripts/check-rules.py --pool` and the daemon's load, on pool
 * files a spec writes; a seat's environment as `Seats.kt` builds it; `just as-seat` as the daemon runs it ([AsSeat]).
 * Each case names, above it, what it reaches.
 */
class ASeatCanBuildSpec : StringSpec({
    // [Seats.open → SeatEnvironment · the fixture's pool/offices.yaml, the fake coder's shell; ClaudeAgent's environment]
    "an office's seat_path is in a seat's PATH after its own programs and before node's folder and the system's, in its order, `~/` the office user's home" {
        val office = FixtureOffice(seatPath = """["~/kp-tools-a", "/opt/kp-tools-b"]""")
        val path = office.folder.resolve("coder-path")
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), path = path)).use { carried ->
            carried.play(cutAfter = 13) shouldBe null
            path.readText() shouldBe "${office.seats}/coder-1/bin:$HOME/kp-tools-a:/opt/kp-tools-b:/usr/local/bin:/usr/bin:/bin"
        }
        // A Claude seat's agent gives node's folder, then the system's: the office's folders come before both.
        val claude = ClaudeAgent(checkout.resolve("office/adapter")).environment("coder-1")
        val node = claude.getValue("PATH").substringBefore(':')
        val home = office.folder.resolve("a-claude-seat").createDirectories()
        SeatEnvironment.of(claude, home, "kp-coder", listOf(Path.of("$HOME/kp-tools-a"), Path.of("/opt/kp-tools-b"))).getValue("PATH") shouldBe
            "$home/bin:$HOME/kp-tools-a:/opt/kp-tools-b:$node:/usr/local/bin:/usr/bin:/bin"
    }

    // [Seats.open → SeatEnvironment · the fixture's pool/offices.yaml without seat_path]
    "without the key the PATH is master's" {
        val office = FixtureOffice()
        val path = office.folder.resolve("coder-path")
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), path = path)).use { carried ->
            carried.play(cutAfter = 13) shouldBe null
            path.readText() shouldBe "${office.seats}/coder-1/bin:/usr/local/bin:/usr/bin:/bin"
        }
    }

    // [check-rules.py check_offices · the daemon's load, ReadPool.readOffices · a copy of the checkout's pool]
    "both validators refuse a seat_path that is no list, a folder neither absolute nor `~/…`, or one that holds `:`, naming the office and the key" {
        bothSay(seatPath("""["~/.local/share/mise/shims", "/opt/tools"]""")).shouldBeEmpty()
        bothSay(seatPath(""""~/.local/share/mise/shims"""")) shouldBe twice("pool/offices.yaml: dsk: seat_path must be a list of folders")
        bothSay(seatPath("""["mise/shims"]""")) shouldBe twice("pool/offices.yaml: dsk: seat_path: 'mise/shims' is neither absolute nor ~/…")
        bothSay(seatPath("""["~/a:/b"]""")) shouldBe twice("pool/offices.yaml: dsk: seat_path: '~/a:/b' holds ':'")
    }

    // [Player.await on the office · the fake coder's turn, the seat's turn in flight, its operations and unread mail]
    "on the office a seat that ends its turn without its step ends the run as failed at once, naming the step, the seat and its transcript" {
        val office = FixtureOffice()
        // Re-seated after its planned death, the coder works, pushes and ends its turn without sending its review-request.
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), step = null)).use { carried ->
            val began = carried.clock.now()
            carried.play() shouldBe false
            Duration.between(began, carried.clock.now()) shouldBeLessThan Duration.ofMinutes(2)
            carried.stopped() shouldContain Regex("^the walk stops here: walk first-carried-stage step 18 \\(review-request · coder-1 · review-request\\): " +
                "coder-1 ended its turn without review-request — its transcript: .*/transcripts/coder-1\\.log$")
        }
    }

    // [Player.await on the office · a turn in flight; the seat's process ended in it, POOL-1, its seat.reseat held on its lane (Holding)]
    "a seat whose turn is in flight or whose re-seat is on its way is waited for: ended in its turn, its re-seat held, it is re-seated and sends its step" {
        val office = FixtureOffice()
        // S4.8: the `re-seated` copy to the coder is quiet and wakes it no more (Amendment 61); the Player's wait around a wake
        // is played on the rules but that, where the copy still wakes the coder.
        office.withCopiesWaking("re-seated")
        val markers = office.folder.resolve("markers").createDirectories()
        // The coder sends its step in a turn the `re-seated` copy wakes it for; the first such turn holds until its process is
        // ended. The re-seat after that death is held until the spec lets it go: the coder has no live session meanwhile, no
        // unread mail and no wake — only the re-seat on its way.
        val hold = Holding(operations = { Holding.of(it, "seat.reseat", "coder-1") }).apply { armed = false }
        Carried(office, coder = FakeScripts.coder(office, markers, holds = FakeScripts.RE_SEATED_MAIL, sendsIn = FakeScripts.RE_SEATED_MAIL), hold = hold).use { carried ->
            val rehearsal = carried.start()
            carried.until { markers.resolve("held").exists() && rehearsal.playing?.awaiting == "coder-1" }
            carried.after(2) shouldBe "awaiting coder-1"
            hold.armed = true
            rehearsal.fake!!.die("coder-1") shouldBe true
            hold.awaitCome()
            carried.daemonOffice.unread("coder-1").shouldBeEmpty()
            carried.after(3) shouldBe "awaiting coder-1"

            hold.release()
            rehearsal.awaitPlayed(120_000) shouldBe true
            rehearsal.passed shouldBe true
            carried.lines().filterIsInstance<Message>().count { it.kind == "seat-gone" } shouldBe 2
            carried.end() shouldBe UNCUT_END
        }
    }

    // [Player.await on the office · the coder idle, its seat.wake for the `re-seated` copy held on its lane (Holding), the copy unread]
    "a seat about to be woken — a wake of its own on its way, its mail unread — is waited for: woken, it sends its step" {
        val office = FixtureOffice()
        // S4.8: the `re-seated` copy to the coder is quiet and wakes it no more (Amendment 61); the Player's wait around a wake
        // is played on the rules but that, where the copy still wakes the coder.
        office.withCopiesWaking("re-seated")
        val markers = office.folder.resolve("markers").createDirectories()
        val release = markers.resolve("release")
        // Re-seated, the coder holds its turn until the walk waits for its step, then ends it without the step: the `re-seated`
        // copy that came meanwhile is unread, and the wake it asks for is held. In the turn that wake begins it sends its step.
        val hold = Holding(wakes = { seat, message -> seat == "coder-1" && message.kind == "re-seated" })
        Carried(office, coder = FakeScripts.coder(office, markers, holds = FakeScripts.RE_SEATED, release = release, sendsIn = FakeScripts.RE_SEATED_MAIL), hold = hold).use { carried ->
            val rehearsal = carried.start()
            carried.until { markers.resolve("held").exists() && rehearsal.playing?.awaiting == "coder-1" }
            release.createFile()
            hold.awaitCome()
            carried.daemonOffice.unread("coder-1").map { it.kind } shouldBe listOf("re-seated")
            carried.after(3) shouldBe "awaiting coder-1"

            hold.release()
            rehearsal.awaitPlayed(120_000) shouldBe true
            rehearsal.passed shouldBe true
            carried.end() shouldBe UNCUT_END
        }
    }

    // [Player.await on the office · the coder idle, the `re-seated` copy unread, its seat.wake failed (Holding): no wake, no operation of its own]
    "a seat idle with mail unread has not ended its turn: when the wake for it fails, the run ends naming that seat.wake" {
        val office = FixtureOffice()
        // S4.8: the `re-seated` copy to the coder is quiet and wakes it no more (Amendment 61); the Player's wait around a wake
        // is played on the rules but that, where the copy still wakes the coder.
        office.withCopiesWaking("re-seated")
        val markers = office.folder.resolve("markers").createDirectories()
        val release = markers.resolve("release")
        // As above, but the wake's prompt fails: the copy waits in the coder's inbox, and nothing is on its way to wake it.
        val hold = Holding(fails = "the fixture did not prompt it", wakes = { seat, message -> seat == "coder-1" && message.kind == "re-seated" })
        Carried(office, coder = FakeScripts.coder(office, markers, holds = FakeScripts.RE_SEATED, release = release, sendsIn = FakeScripts.RE_SEATED_MAIL), hold = hold).use { carried ->
            val rehearsal = carried.start()
            carried.until { markers.resolve("held").exists() && rehearsal.playing?.awaiting == "coder-1" }
            release.createFile()
            hold.awaitCome()
            rehearsal.awaitPlayed(120_000) shouldBe true
            rehearsal.passed shouldBe false
            carried.stopped() shouldContain Regex("^the walk stops here: walk first-carried-stage step 17 \\(re-seated · pool · re-seated\\): " +
                "seat\\.wake for m-panda-[0-9]+ ended failed — the fixture did not prompt it$")
        }
    }

    // [Player.await · a seat's message of another kind than the step's]
    "a seat that sends another kind than its step's ends the run as on master" {
        val office = FixtureOffice()
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), step = "stop")).use { carried ->
            carried.play() shouldBe false
            carried.stopped() shouldStartWith "the walk stops here: walk first-carried-stage step 18 (review-request · coder-1 · review-request): coder-1 sent stop, not review-request — its transcript: "
        }
    }

    // [Player.send on the office before merge · list.found_untriaged as the service reads it; T-13's found-batch]
    "with a Found line in the stage's list the found-batch is delivered and ends nothing, the run waits before merge and sends nothing, and the line gone it goes on to exited with both seats retired" {
        val office = FixtureOffice()
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), found = FOUND)).use { carried ->
            val rehearsal = carried.start()
            carried.awaitSaid("waiting for the Principal's triage: 1 Found lines in toy/tasks-p0-s0.2-smoke.md")
            val batch = carried.lines().filterIsInstance<Message>().single { it.kind == "found-batch" }.id.value
            carried.lines().any { it is Delivered && it.id == batch } shouldBe true
            carried.lines().filterIsInstance<Message>().filter { it.kind == "merge" }.shouldBeEmpty()

            office.list.rewrite { it.replace("$FOUND\n", "-\n") }
            rehearsal.awaitPlayed(120_000) shouldBe true
            rehearsal.passed shouldBe true
            carried.end() shouldBe "exited; coder-1 retired, reviewer-1 retired; in use 0; each of the walk's messages once"
        }
    }

    // [Player.send on the office before merge · the walk's wait on the office's clock]
    "a Found line never triaged ends the run as failed after the walk's wait, naming the wait" {
        val office = FixtureOffice()
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), found = FOUND)).use { carried ->
            val rehearsal = carried.start()
            carried.awaitSaid("waiting for the Principal's triage: 1 Found lines in toy/tasks-p0-s0.2-smoke.md")
            carried.clock.pass(Duration.ofMinutes(60).plusSeconds(1))
            rehearsal.awaitPlayed(60_000) shouldBe true
            rehearsal.passed shouldBe false
            carried.stopped() shouldBe "the walk stops here: walk first-carried-stage step 21 (merge · teamlead · merge): " +
                "the Principal's triage did not come in 60m: 1 Found lines in toy/tasks-p0-s0.2-smoke.md"
        }
    }

    // [Player.send on the office before stage-exit · a run stopped after the merge and started again]
    "a Found line written after the merge holds the stage-exit the same way" {
        Carried().use { carried ->
            carried.play(cutAfter = 22) shouldBe null
            carried.office.list.rewrite { it.replace(FOUND_SECTION, "$FOUND_SECTION$FOUND\n").replaceFirst("$FOUND\n-\n", "$FOUND\n") }
            val rehearsal = carried.start()
            carried.awaitSaid("waiting for the Principal's triage: 1 Found lines in toy/tasks-p0-s0.2-smoke.md")
            carried.lines().filterIsInstance<Message>().filter { it.kind == "stage-exit" }.shouldBeEmpty()

            carried.office.list.rewrite { it.replace("$FOUND\n", "-\n") }
            rehearsal.awaitPlayed(120_000) shouldBe true
            rehearsal.passed shouldBe true
            carried.end() shouldBe "exited; coder-1 retired, reviewer-1 retired; in use 0; each of the walk's messages once"
        }
    }

    // [Player.send off the office · H-1′ with its table: a Found line left at the merge]
    "off the office nothing waits: the merge is sent at once, and refused" {
        Hero("h1-prime", amend = { walk ->
            walk.withSteps(walk.steps.map { step -> if (step.id == "merge") step.with("facts", Datum.Fields(mapOf("list.found_untriaged" to Datum.of(1)))) else step })
        }).use { hero ->
            shouldThrow<WalkFailure> { hero.player.through("merge") }.message!! shouldContain "(merge · teamlead · merge): expected outcome delivered, found refused"
            hero.said.filter { "waiting for the Principal's triage" in it }.shouldBeEmpty()
        }
    }

    // [`just as-seat` → AsSeat.run · SeatEnvironment as Seats.open builds it for a Claude seat of the office dsk]
    "`just as-seat`'s environment is the one a seat is started with, but for its home: the role's App, the office's seat_path, no token, a home thrown away" {
        val folder = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "as-seat-")
        val written = folder.resolve("environment")
        val said = ArrayList<String>()

        AsSeat.run(checkout, "dsk", "coder", folder, listOf("sh", "-c", "env > '$written'; exit 3")) { said += it } shouldBe 3

        val ran = written.readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') } - setOf("PWD", "OLDPWD", "SHLVL", "_")
        val home = Path.of(ran.getValue("PATH").substringBefore(':')).parent
        val node = ClaudeAgent(checkout.resolve("office/adapter")).environment("coder").getValue("PATH").substringBefore(':')
        ran.getValue("PATH") shouldBe "$home/bin:$HOME/.local/share/mise/shims:$node:/usr/local/bin:/usr/bin:/bin"
        said shouldBe listOf("as a seat of coder (kp-coder) in $folder — PATH ${ran.getValue("PATH")}")
        ran.keys.filter { it.startsWith("KP_") || it.startsWith("CLAUDE") || it.endsWith("_TOKEN") }.shouldBeEmpty()
        home.exists() shouldBe false
        // But for its home, the environment Seats.open gives a Claude seat of the role on the office.
        val seat = folder.resolve("a-seat").createDirectories()
        val pool = InForceRules.of(RuleFiles(checkout).read()).first!!.ruleSet.pool
        ran.mapValues { it.value.replace(home.toString(), seat.toString()) } shouldBe
            SeatEnvironment.forRole(ClaudeAgent(checkout.resolve("office/adapter")).environment("coder"), seat, "coder", pool, "dsk")
    }

    // [Carried.cut, as GoingOnAfterAStopSpec and TheCarriedStageEndsCleanSpec cut · the fixture's log and the run's journal]
    "a cut that ends otherwise than the uncut run names its cut and shows the log's last lines and the journal" {
        val office = FixtureOffice()
        // The coder leaves a file of no commit in the worktree: the run started again after the cut ends at worktree.remove.
        Carried(office, coder = FakeScripts.coder(office, office.folder.resolve("markers").createDirectories(), leaves = "notes.md")).use { carried ->
            val told = carried.cut(13)
            told shouldStartWith "after step 13: the walk stops here: walk first-carried-stage step 24 (removed · worktree.remove): worktree.remove for m-panda-"
            told shouldContain "\nthe log's last lines:\n"
            told shouldContain Regex(" worktree\\.remove failed for m-panda-[0-9]+ — ")
            told shouldContain "\nthe journal:\n"
            told shouldContain "\n  the walk stops here: "
        }
    }
})

/** The office user's home: what `~/` names in pool/offices.yaml (contracts.md §9). */
private val HOME: String = System.getProperty("user.home")

/** A Found line, as a coder writes one under "Found while doing" (EX-7). */
private const val FOUND = "- choice: the version is said once, in gradle.properties"

/** The heading of the toy's list's "Found while doing", with its line break. */
private const val FOUND_SECTION = "## Found while doing (one line each; the Principal triages — the executor never acts on these here)\n"

/** A copy of the checkout's rules, robots, pool and personas whose office dsk's `seat_path` is [value], as the file writes it. */
private fun seatPath(value: String): Path = TestOffice.copyOfTheRules().also { rules ->
    rules.resolve("pool/offices.yaml").rewrite { text ->
        check(SEAT_PATH in text) { "pool/offices.yaml has no line '$SEAT_PATH'" }
        text.replace(SEAT_PATH, "    seat_path: $value")
    }
}

/** dsk's `seat_path` as master's pool writes it (D-135). */
private const val SEAT_PATH = "    seat_path: [\"~/.local/share/mise/shims\"]"

/** What check-rules.py says of [rules], then what the daemon's load says. */
private fun bothSay(rules: Path): List<String> = checkRules(rules) + daemonLoad(rules)

private fun twice(problem: String) = listOf(problem, problem)
