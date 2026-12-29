package kp.daemon.carried

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kp.daemon.FakeSeating
import kp.daemon.MovingClock
import kp.daemon.Office
import kp.daemon.Ran
import kp.daemon.Rehearsal
import kp.daemon.SimulatedPeers
import kp.daemon.checkout
import kp.daemon.seats.Seated
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.model.Envelope
import kp.model.Message
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** The walk S3.5 writes, in the checkout's `rules/walks/`. */
val FIRST_CARRIED_STAGE: Path = checkout.resolve("rules/walks/first-carried-stage.yaml")

/**
 * `just rehearse first-carried-stage --seats fake --world office` on S3.5's fixture office ([FixtureOffice]), as T1's specs
 * play it: the real mailroom, seat API, driver, facts and operations; S2.1's fake agent as both seats, following
 * [coder]'s and [reviewer]'s scripts — by default [FakeScripts]' — Bora's approval the real `kp approve` on the daemon's
 * socket, as root. [clock] is the wall clock, moved on as a spec lets time pass. A rehearsal is started with [start] and
 * may be started again on the same office: each start is one run of the command. A spec's [hold] is told what the office
 * performs before it begins (S3.17, review-042): [Holding].
 */
class Carried(
    val office: FixtureOffice = FixtureOffice(),
    coder: String? = null,
    reviewer: String? = null,
    val walk: Path = FIRST_CARRIED_STAGE,
    private val hold: Holding? = null,
) : AutoCloseable {
    val clock = MovingClock()
    val peers = SimulatedPeers()
    val said = CopyOnWriteArrayList<String>()
    val markers: Path = office.folder.resolve("markers").createDirectories()
    val evidence: Path = office.folder.resolve("evidence")
    private val scripts = mapOf(
        "coder-1" to (coder ?: FakeScripts.coder(office, markers)),
        "reviewer-1" to (reviewer ?: FakeScripts.reviewer(office, markers)),
    )
    private val started = CopyOnWriteArrayList<Rehearsal>()
    val rehearsal: Rehearsal get() = started.last()

    /** One run of the command on the office, cut after [cutAfter] when the spec says; Bora answers each step of his. */
    fun start(cutAfter: Int? = null): Rehearsal {
        val seating = FakeSeating(System.getProperty("kp.driver.fake.classpath"), tmux = office.tmux.toString(), panes = "kp-carried", scripts = scripts, evidence = evidence, hold = hold)
        return Rehearsal.onTheOffice(office.root, walk, FIXTURE_OFFICE, office.project, office.socket, peers, seating, api = office.apps.api, clock = clock, cutAfter = cutAfter,
            // S4.31: the fixture's repositories' remotes are folders, not the pool's GitHub addresses — their keys are judged alone.
            git = kp.ops.GitCommand()) { said += it }
            .also { started += it; bora(it) }
    }

    /** Plays the walk, cut after [cutAfter] when the spec says, to its end; the daemon is then closed. Whether it passed. */
    fun play(cutAfter: Int? = null, seconds: Long = 120): Boolean? {
        val rehearsal = start(cutAfter)
        check(rehearsal.awaitPlayed(seconds * 1000)) { "the walk was not played in ${seconds}s:\n" + said.joinToString("\n") }
        val passed = rehearsal.passed
        rehearsal.close()
        followTheirRenders()
        return passed
    }

    /** Bora at the command line, on a thread of his own: each time the walk waits for him, `sudo kp approve <ticket>`. */
    private fun bora(rehearsal: Rehearsal) {
        Thread.ofPlatform().daemon(true).name("kp-carried-bora").start {
            runCatching {
                while (true) {
                    val kind = rehearsal.awaitBora(600_000) ?: break
                    check(kind == "approval") { "the walk waits for Bora's $kind" }
                    val ticket = rehearsal.office.state.openTickets().keys.max()
                    kp("approve", ticket.toString(), root = true)
                }
            }
        }
    }

    /** `scripts/kp` with [args] on the daemon's socket; with [root], as `sudo kp …`, simulated. */
    fun kp(vararg args: String, root: Boolean = false): Ran {
        synchronized(peers) {
            peers.root = root
            try {
                val process = ProcessBuilder(listOf(checkout.resolve("scripts/kp").toString()) + args).redirectErrorStream(true)
                    .apply { environment()["KP_SOCKET"] = office.socket.toString() }.start()
                val text = process.inputStream.bufferedReader().readText()
                check(process.waitFor(60, TimeUnit.SECONDS)) { "kp ${args.joinToString(" ")} did not end" }
                return Ran(process.exitValue(), text)
            } finally {
                peers.root = false
            }
        }
    }

    /** The office's log as it counts, read from disk. */
    fun lines(): List<Envelope> = kp.daemon.OnTheOffice.lines(office.project, FIXTURE_OFFICE)

    val daemonOffice: Office get() = rehearsal.office

    /**
     * Every fact the judgements of the stage's messages and of its operations' results observed — `<fact>(<params>) = <value>`
     * as the record writes it — with the rules each judgement fired (its transitions', or the refusal's rule).
     */
    fun observedOnTheWay(): Map<String, List<String>> {
        val lines = lines()
        val ours = lines.filterIsInstance<Message>().filter { it.stage?.value == CARRIED }.map { it.id.value }.toSet()
        val read = java.util.TreeMap<String, MutableList<String>>()
        lines.filterIsInstance<kp.model.Record>().forEach { record ->
            val id = (record.json["id"] as? JsonPrimitive)?.content ?: (record.json["cause"] as? JsonPrimitive)?.content ?: return@forEach
            if (id !in ours) return@forEach
            val observed = record.json["observed"] as? JsonObject ?: return@forEach
            val fired = lines.filterIsInstance<kp.model.Transition>().filter { it.cause == id }.mapNotNull { it.rule }.ifEmpty { listOfNotNull((record.json["rule"] as? JsonPrimitive)?.content) }
            observed.forEach { (fact, value) -> read.getOrPut("$fact = $value") { ArrayList() }.addAll(fired.ifEmpty { listOf(record.json["event"].toString()) }) }
        }
        return read.mapValues { it.value.distinct() }
    }

    /** What the office's renders name (S4.9 T3): made from its rules once a spec first asks. */
    private val renders by lazy { Renders(office.root) }
    @Volatile private var refusedOnce = false

    /** Each message of a seat on the log that its render does not name — the role, the kind and the argument (S4.9 T3). */
    fun refusedByTheirRenders(): List<String> = renders.refusals(lines().filterIsInstance<Message>())

    /** The fixture refuses a fake's message its render does not name (S4.9 T3): red at once, when the spec waits or ends, naming each. */
    fun followTheirRenders() {
        if (refusedOnce || !office.project.resolve("mail").toFile().exists()) return
        val refused = refusedByTheirRenders().ifEmpty { return }
        refusedOnce = true
        error("a fake seat sent what its render does not name:\n" + refused.joinToString("\n") { "  $it" })
    }

    override fun close() {
        hold?.release()
        started.forEach { runCatching { it.close() } }
        office.close()
        followTheirRenders()
    }
}

/**
 * A spec's hand on what the fixture office performs (S3.17, review-042; [Seated.Hold]): the first operation [operations]
 * picks, or the first wake of a seat [wakes] picks, while [armed], is held on its lane until [release] — a re-seat or a
 * wake on its way, as a real adapter's start takes seconds — or, with [fails], ends `failed` with that reason. Everything
 * else begins at once. S4.27 T4: the result of each operation [results] picks, while [armed], is held [resultFor]
 * before the mailroom judges it — a judgement that takes its time ([resultsHeld] counts them).
 */
class Holding(
    private val fails: String? = null,
    private val operations: (OperationRequest) -> Boolean = { false },
    private val wakes: (seat: String, message: Message) -> Boolean = { _, _ -> false },
    private val results: (OperationRequest) -> Boolean = { false },
    private val resultFor: java.time.Duration = java.time.Duration.ofSeconds(8),
) : Seated.Hold {
    @Volatile var armed = true
    private val taken = AtomicBoolean(false)
    private val came = CountDownLatch(1)
    private val released = CountDownLatch(1)

    override fun operation(request: OperationRequest): String? = if (operations(request)) held() else null

    override fun wake(seat: String, message: Message): String? = if (wakes(seat, message)) held() else null

    private val held = java.util.concurrent.atomic.AtomicInteger()

    /** How many results [results] picked, each held. */
    val resultsHeld: Int get() = held.get()

    override fun result(request: OperationRequest) {
        if (armed && results(request)) held.incrementAndGet().also { Thread.sleep(resultFor.toMillis()) }
    }

    /** The one picked, held until released, or failed. */
    private fun held(): String? {
        if (!armed || !taken.compareAndSet(false, true)) return null
        came.countDown()
        fails?.let { return it }
        check(released.await(5, TimeUnit.MINUTES)) { "the spec never let it go" }
        return null
    }

    /** Waits until what it holds has come, at most a minute. */
    fun awaitCome() = check(came.await(60, TimeUnit.SECONDS)) { "nothing the spec holds came in 60s" }

    fun release() = released.countDown()

    companion object {
        /** [request] is an operation of [operation] for [seat]. */
        fun of(request: OperationRequest, operation: String, seat: String): Boolean =
            request.operation == operation && request.with.fields["seat"] == Datum.Text(seat)
    }
}

/**
 * The fake seats of S3.5's fixture (S2.1's agent): what a coder and a reviewer do on the toy's S0.2 — their work done by a
 * shell script of their own in the fixture, each part of it once however often it runs, and each message sent once, so a
 * seat re-seated, or started again with the daemon, goes on where it was: each turn does what is left, once the seat was
 * told to work — the coder by its `assign`, the reviewer by its `review-bind`, in a prompt or replayed. The coder sends
 * `started`, works for [pause] seconds — the time its seat may be ended in — then commits and pushes on the stage's
 * branch, ticks its list with the commit, opens the pull request as its App and sends `review-request`. The reviewer
 * approves the pull request's head on GitHub as its App and sends `verdict` PASS on that head, through the seat API's
 * `send`. Every turn uses [usage].
 *
 * What a spec of S3.16 makes a seat do besides: the coder [leaves] a file of no commit in the stage's worktree with its
 * work; its turn woken by the stage-exit takes [onTheExit]'s seconds and uses its tokens; the reviewer's PASS carries
 * [followUps].
 *
 * What a spec of S3.17 makes the coder do besides: its first turn writes the `PATH` it runs with to [path]; its work
 * writes [found] — one line — under "Found while doing" in its list, once; it sends [step] where it would send its
 * `review-request` — another kind (`stop`, with SC-9), or nothing at all, ending its turn without it — and only in a turn
 * whose prompt holds [sendsIn], when given; and the first turn whose prompt holds [holds] holds, once, after its work,
 * until the file [release] exists — or, without one, until its process is ended.
 *
 * What a spec of S4.0 makes them do besides: the coder [refusedOnce] sends its first `review-request` without what it
 * attests — refused, as on dsk on 2026-12-01 — and then again with it; a coder that [repairs], woken by a `verdict` that
 * asks a fix, commits and pushes a repair and sends `repair-done` naming that verdict; a coder that [attests] nothing sends
 * its `review-request` without it, and only so, as dsk's coder did; the reviewer whose verdict is
 * [fixFirst] first asks a fix — `FIX FIRST`, blocker B1, the head's changes requested — and, woken by `repair-done`,
 * approves the new head and sends `re-verdict` PASS. The standing seats — the Pool Manager's, the TeamLead, the
 * Principal — are [standing]'s.
 *
 * What a spec of S4.10 makes them do besides: the coder that stops is [resumed] by the Principal's triage and sends its
 * `review-request` in the turn the triage wakes it for; the TeamLead's every turn reports the vendor's seven-day window
 * at [rateLimit] — the fraction as the adapter gives it — as the pinned adapter passes the vendor's words on.
 */
object FakeScripts {
    private const val TURNS = 8
    /** What the prompt of a turn the stage-exit woke holds: the kind and its sender. */
    private const val STAGE_EXIT = "stage-exit from teamlead"
    /** What the prompt of a turn the Principal's triage woke holds: the kind and its sender. */
    private const val TRIAGED = "triage from principal"
    /** What the prompt of a re-seat's one turn holds (contracts.md §4.4, Amendment 22). */
    const val RE_SEATED = "re-seated: your session was lost"
    /** What the prompt of the turn the `re-seated` copy wakes the seat for holds (POOL-14 sends it to the TeamLead, the seat in cc). */
    const val RE_SEATED_MAIL = "re-seated from pool"

    fun coder(
        office: FixtureOffice, markers: Path, pause: Int = 3, usage: Long = 1100, leaves: String? = null, onTheExit: Pair<Int, Long>? = null,
        path: Path? = null, found: String? = null, step: String? = "review-request", holds: String? = null, release: Path? = null, sendsIn: String? = null,
        refusedOnce: Boolean = false, repairs: Boolean = false, attests: Boolean = true, resumed: Boolean = false,
    ): String {
        val work = office.folder.resolve("coder-work.sh").apply { writeText(coderWork(office, leaves, found?.let { it to markers.resolve("found") })) }
        val assigned = markers.resolve("assigned")
        val turn = buildJsonArray {
            path?.let { add(buildJsonObject { put("do", "shell"); put("command", "printf '%s' \"\$PATH\" > '$it'"); put("once", markers.resolve("path").toString()) }) }
            add(told("assign from teamlead", assigned))
            addAll(send(office, markers.resolve("started"), "started", buildJsonObject {}, assigned))
            add(buildJsonObject { put("do", "run"); put("seconds", pause); put("once", markers.resolve("pause").toString()); put("if_file", assigned.toString()) })
            add(buildJsonObject { put("do", "shell"); put("command", "sh '$work'"); put("if_file", assigned.toString()) })
            holds?.let { prompt ->
                add(buildJsonObject {
                    put("do", "hold"); put("until", (release ?: markers.resolve("never")).toString()); put("if_prompt", prompt); put("once", markers.resolve("held").toString())
                })
            }
            when (step) {
                null -> Unit
                "review-request" -> {
                    if (refusedOnce) addAll(send(office, markers.resolve("review-request-bare"), "review-request", buildJsonObject {}, assigned, sendsIn))
                    if (attests) addAll(send(office, markers.resolve("review-request"), "review-request", buildJsonObject { put("attest", buildJsonArray { add(JsonPrimitive("done_lines_hold")) }) }, assigned, sendsIn))
                    else addAll(send(office, markers.resolve("review-request-bare"), "review-request", buildJsonObject {}, assigned, sendsIn))
                }
                // S4.1: QA is asked to verify the list's [QA] DONE item, D5 — and once QA's seat has the candidate up, asked
                // again, which QA's queue holds while the first job's namespace stands (QA-6).
                "qa-request" -> {
                    val first = markers.resolve("qa-request-1")
                    val up = markers.resolve("qa-1").createDirectories().resolve("first")
                    addAll(send(office, first, "qa-request", qaRequest("a hello pod of the candidate comes up in its qa namespace"), assigned, sendsIn))
                    add(buildJsonObject { put("do", "hold"); put("until", up.toString()); put("if_file", first.toString()); put("once", markers.resolve("waited-for-qa").toString()) })
                    addAll(send(office, markers.resolve("qa-request-2"), "qa-request", qaRequest("the hello pod is dropped with its namespace"), up, sendsIn))
                }
                "stop" -> {
                    addAll(send(office, markers.resolve("stop"), "stop", buildJsonObject { put("sc", "SC-9") }, assigned, sendsIn))
                    // S4.10: resumed by the Principal's triage, it goes on and sends its review-request in the turn the triage wakes it for.
                    if (resumed) addAll(send(office, markers.resolve("review-request"), "review-request",
                        buildJsonObject { put("attest", buildJsonArray { add(JsonPrimitive("done_lines_hold")) }) }, assigned, TRIAGED))
                }
                else -> error("the fake coder sends review-request, stop or nothing, not $step")
            }
            if (repairs) {
                val repair = office.folder.resolve("coder-repair.sh").apply { writeText(coderRepair(office, markers)) }
                add(buildJsonObject { put("do", "shell"); put("command", "sh '$repair'"); put("if_prompt", "verdict from reviewer") })
            }
            onTheExit?.let { (seconds, used) ->
                add(buildJsonObject { put("do", "run"); put("seconds", seconds); put("if_prompt", STAGE_EXIT) })
                add(end(used).let { JsonObject(it + ("if_prompt" to JsonPrimitive(STAGE_EXIT))) })
            }
            add(end(usage))
        }
        return script(turn, usage)
    }

    /**
     * S4.23 (D-252): the coder of a live stage that asks QA as its persona now says — last, once its work is pushed, the commit's
     * whole sha in `verify`; a `fail` that comes back is asked again; [plan] says what it does on a pass:
     * - `building` — nothing more: the first pass moves the stage (`T-15`);
     * - `second-item` — a second `[QA]` item is asked after the first pass, again after its `fail`, and once more after its
     *   pass: that fourth request of the stage is past the cap;
     * - `fix-round` — `review-request`; woken by a `FIX FIRST`, it repairs — one commit pushed, B1 answered on the pull request —
     *   and asks QA again on the mended head, again after a `fail`, and sends `repair-done`
     *   after the pass.
     * Each message is sent once, through the seat API's `send`; its id kept in `coder-1/sent` of [markers].
     */
    fun coderAsksQa(office: FixtureOffice, markers: Path, plan: String, usage: Long = 1100): String {
        check(plan in setOf("building", "second-item", "fix-round")) { "the coder asks QA in building, second-item or fix-round, not $plan" }
        val work = office.folder.resolve("coder-work.sh").apply { writeText(coderWork(office, null)) }
        val program = office.folder.resolve("coder-qa.py").apply { writeText(CODER_QA) }
        val assigned = markers.resolve("assigned")
        val command = listOf(checkout.resolve("build/python/bin/python").toString(), program.toString(), plan, markers.toString(), office.apps.api, CARRIED_BRANCH)
            .joinToString(" ") { "'$it'" }
        val turn = buildJsonArray {
            add(told("assign from teamlead", assigned))
            addAll(send(office, markers.resolve("started"), "started", buildJsonObject {}, assigned))
            add(buildJsonObject { put("do", "shell"); put("command", "sh '$work'"); put("if_file", assigned.toString()) })
            add(buildJsonObject { put("do", "shell"); put("command", command); put("if_file", assigned.toString()) })
            add(end(usage))
        }
        val turns = JsonArray(List(QA_TURNS) { turn })
        return buildJsonObject { put("turns", turns); put("loaded_turns", turns) }.toString()
    }

    /** How many turns the coder that asks QA holds: one per mail that wakes it, for as long as a spec plays. */
    private const val QA_TURNS = 40

    /**
     * The coder's asking of QA ([coderAsksQa]): it reads the mail of its turn's prompt as the standing seats do, and keeps what
     * it sent under `coder-1` of the markers. Run in the stage's worktree.
     */
    private val CODER_QA = """
        import json, os, pathlib, re, subprocess, sys, urllib.request

        plan, marks, api, branch = sys.argv[1], pathlib.Path(sys.argv[2]), sys.argv[3], sys.argv[4]
        own = marks / "coder-1"
        own.mkdir(parents=True, exist_ok=True)
        lines = os.environ.get("FAKE_PROMPT", "").split("\n")
        mails = []
        for at, line in enumerate(lines):
            if re.match(r"^Mail m-[a-z0-9]+-[0-9]+: [a-z-]+ from ", line) and at + 1 < len(lines):
                try:
                    mails.append(json.loads(lines[at + 1]))
                except ValueError:
                    pass

        def post(url, data, headers):
            asked = urllib.request.Request(url, data=json.dumps(data).encode() if data is not None else b"", headers=headers, method="POST")
            with urllib.request.urlopen(asked, timeout=60) as answer:
                return answer.read().decode()

        def send(kind, args):
            body = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "send", "arguments": {"kind": kind, "subject": kind, "args": args}}}
            text = post(os.environ["KP_HOOK_URL"] + "/mcp", body, {"Authorization": "Bearer " + os.environ["KP_SESSION_TOKEN"],
                "Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
            data = next((line[5:].strip() for line in text.splitlines() if line.startswith("data:")), text)
            said = json.loads(data)["result"]["content"][0]["text"]
            print("send", kind, "->", said)
            sent = next(iter(re.findall(r"m-[a-z0-9]+-[0-9]+", said)), None)
            if sent:
                with (own / "sent").open("a") as kept:
                    kept.write(sent + "\n")

        def once(mark, act):
            if (own / mark).exists():
                return
            act()
            (own / mark).touch()

        def git(*args):
            return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout.strip()

        def asked():
            return len(list(own.glob("qa-request-*")))

        def ask(what):
            # The commit's whole sha in `verify`, beside what is to be verified (agents/coder/AGENT.md, D-252). No `attest`:
            # the persona asks `introduced_by_fix` in a fix round, but the coder's render names no `attest` for qa-request,
            # and the fixture refuses a fake that sends what its render does not name (S4.23's Found line).
            args = {"task": "T1", "done": "D5", "verify": what + ", at commit " + git("rev-parse", "HEAD")}
            once("qa-request-" + str(asked() + 1), lambda: send("qa-request", args))

        def repaired():
            return (own / "repaired").exists()

        def repair(verdict):
            # One commit more, pushed; B1 answered on the pull request; the verdict kept for repair-done.
            if not (own / "committed").exists():
                with open("gradle.properties", "a") as properties:
                    properties.write("repaired=B1\n")
                git("add", "gradle.properties")
                git("commit", "-q", "-m", "B1: the version, said once again")
                git("push", "-q", "origin", "HEAD:refs/heads/" + branch)
                (own / "committed").touch()
            token = json.loads(post(os.environ["KP_HOOK_URL"] + "/hook/github-token", None, {"Authorization": "Bearer " + os.environ["KP_SESSION_TOKEN"]}))["token"]
            pulls = json.loads(urllib.request.urlopen(urllib.request.Request(api + "repos/Collite/kp-toy/pulls?head=Collite:" + branch + "&state=open",
                headers={"Authorization": "Bearer " + token}), timeout=60).read().decode())
            post(api + "repos/Collite/kp-toy/issues/" + str(pulls[0]["number"]) + "/comments", {"body": "B1: the version is said once again, in " + git("rev-parse", "--short", "HEAD")},
                {"Authorization": "Bearer " + token, "Content-Type": "application/json"})
            (own / "verdict").write_text(verdict)
            (own / "repaired").touch()

        def reported(outcome):
            if outcome == "fail":
                ask("the hello pod comes up again after the mend")
            elif plan == "second-item" and asked() in (1, 3):
                ask("the second [QA] item: the hello pod is dropped with its namespace")
            elif plan == "fix-round" and not repaired():
                once("review-request", lambda: send("review-request", {"attest": ["done_lines_hold"]}))
            elif plan == "fix-round":
                once("repair-done", lambda: send("repair-done", {"verdict": (own / "verdict").read_text()}))

        # Asked last: once the work is pushed (this turn's work script ran before), the first request.
        if asked() == 0:
            ask("a hello pod of the candidate comes up in its qa namespace")
        for mail in mails:
            args = mail.get("args") or {}
            if mail["kind"] == "qa-report":
                once("read-" + mail["id"], lambda args=args: reported(args.get("outcome")))
            elif mail["kind"] == "verdict" and args.get("verdict") == "FIX FIRST" and plan == "fix-round":
                once("repair-" + mail["id"], lambda mail=mail: (repair(mail["id"]), ask("the hello pod comes up on the mended head")))
    """.trimIndent() + "\n"

    /**
     * The fake reviewer; with [records] (S4.8), it writes its record through its seat's deny hook before each verdict — what the
     * service's fixture plays ([Serviced]); a rehearsal's reviewer writes none, its walk's project checkout clean at each start.
     */
    fun reviewer(
        office: FixtureOffice, markers: Path, usage: Long = 1100, followUps: List<String> = emptyList(), fixFirst: Boolean = false, records: Boolean = false,
        wrongForms: Boolean = false,
    ): String {
        val work = office.folder.resolve("reviewer-work.sh").apply { writeText(reviewerWork(office, markers.resolve("verdict"), followUps, fixFirst, records, wrongForms)) }
        val bound = markers.resolve("bound")
        val turn = buildJsonArray {
            add(told("review-bind from teamlead", bound))
            add(buildJsonObject { put("do", "shell"); put("command", "sh '$work'"); put("if_file", bound.toString()) })
            add(end(usage))
        }
        return script(turn, usage)
    }

    /** A script whose every turn — of a process started, and of one whose session was loaded — is [turn]: what is left of the work. */
    private fun script(turn: JsonArray, @Suppress("UNUSED_PARAMETER") usage: Long): String {
        val turns = JsonArray(List(TURNS) { turn })
        return buildJsonObject { put("turns", turns); put("loaded_turns", turns) }.toString()
    }

    /** What a seat keeps of being told [mail] — the kind and sender a prompt names it by — in [marker]: once told, it works. */
    private fun told(mail: String, marker: Path) = buildJsonObject {
        put("do", "shell"); put("command", "touch '$marker'"); put("if_prompt", mail)
    }

    /**
     * The coder's message of [kind] with [args], sent once (S4.0 T7): its [marker] is made when the call is answered with the
     * tool's result, or — first — when the stage's log already holds the coder's message of that kind with those args: a
     * process ended while its message was on its way neither loses it nor sends it twice.
     */
    private fun send(office: FixtureOffice, marker: Path, kind: String, args: JsonObject, when_: Path, inPrompt: String? = null): List<JsonObject> {
        val log = office.project.resolve("mail/TOY/p0-s0.2.jsonl")
        // No args: none written, or `{}` — no line whose args hold a field.
        val same = if (args.isEmpty()) "grep -vF '\"args\":{\"' | grep -q ." else "grep -qF '\"args\":$args'"
        val logged = "grep -sF '\"from\":\"coder-1\",' '$log' | grep -F '\"kind\":\"$kind\",' | grep -F '\"by\":\"seat:coder-1\"' | $same"
        return listOf(
            buildJsonObject {
                put("do", "shell"); put("command", "[ -e '$marker' ] || ! { $logged; } || touch '$marker'"); put("if_file", when_.toString())
                inPrompt?.let { put("if_prompt", it) }
            },
            buildJsonObject {
                put("do", "mcp"); put("tool", "send"); put("sent", marker.toString()); put("if_file", when_.toString())
                inPrompt?.let { put("if_prompt", it) }
                put("arguments", buildJsonObject { put("kind", kind); put("subject", kind); put("args", args) })
            },
        )
    }

    /** A `qa-request` for the toy's [QA] DONE item, D5, of task T1, asking QA to verify [what] — never a command (P-5). */
    private fun qaRequest(what: String) = buildJsonObject { put("task", "T1"); put("done", "D5"); put("verify", what) }

    private fun end(usage: Long) = buildJsonObject {
        put("do", "end"); put("usage", buildJsonObject { put("input", usage - usage / 11); put("output", usage / 11); put("total", usage) })
    }

    /** The pull request's description: the six headings of the hand-off and a line under each (EV-1). */
    private const val BODY = "## Stage\\nTOY/P0/S0.2 Smoke\\n## What landed\\nthe version, said once\\n## DONE line\\n- the version is the build's\\n" +
        "## Verified\\nthe fixture's check run: green on the head\\n## Not in this stage\\nparsing and formatting\\n## Found while doing\\n-"

    private fun coderWork(office: FixtureOffice, leaves: String?, found: Pair<String, Path>? = null) = """
        #!/bin/sh
        # The fake coder's work on TOY/P0/S0.2 (S3.5's fixture): one commit on the stage's branch, pushed; the list ticked with it;
        # the pull request opened as the coder's App. Each part is done once, however often this runs.
        set -eu
        branch=${'$'}(git rev-parse --abbrev-ref HEAD)
        if [ -z "${'$'}(git log --format=%H origin/master..HEAD)" ]; then
          printf 'version=0.1.0\n' >> gradle.properties
          git add gradle.properties
          git commit -q -m 'S0.2: the version, said once, in gradle.properties'
        fi
        git push -q origin "HEAD:refs/heads/${'$'}branch"
        sha=${'$'}(git rev-parse HEAD)
        sed -i -e 's/^- \[ \] \(T[0-9]\)/- [x] \1/' -e "s/^      done${'$'}/      done ${'$'}sha/" '${office.list}'
        token=${'$'}(curl -sf -X POST -H "Authorization: Bearer ${'$'}KP_SESSION_TOKEN" "${'$'}KP_HOOK_URL/hook/github-token" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
        if ! curl -sf -H "Authorization: Bearer ${'$'}token" "${office.apps.api}repos/Collite/kp-toy/pulls?head=Collite:${'$'}branch&state=all" | grep -q '"number"'; then
          curl -sf -X POST -H "Authorization: Bearer ${'$'}token" -H 'Content-Type: application/json' '${office.apps.api}repos/Collite/kp-toy/pulls' \
            -d "{\"title\":\"S0.2 Smoke\",\"head\":\"${'$'}branch\",\"base\":\"master\",\"body\":\"$BODY\"}" > /dev/null
        fi
        ${leaves?.let { "printf 'a note of no commit\\n' > '$it'" } ?: ":"}
        ${found?.let { (line, marker) -> "[ -e '$marker' ] || { sed -i '/^## Found while doing/{n;s/^-${'$'}/$line/}' '${office.list}'; touch '$marker'; }" } ?: ":"}
        echo "the work of S0.2 is pushed at ${'$'}sha and its pull request is open"
    """.trimIndent() + "\n"

    private fun reviewerWork(office: FixtureOffice, sent: Path, followUps: List<String>, fixFirst: Boolean, records: Boolean, wrongForms: Boolean = false) = """
        #!/bin/sh
        # The fake reviewer's work on TOY/P0/S0.2 (S3.5's fixture): the pull request's head approved on GitHub as the reviewer's
        # App, then `verdict` PASS on that head through the seat API's `send` — each once, however often this runs. S4.0: with
        # a fix first, its first verdict asks one — the head's changes requested, `FIX FIRST` with blocker B1 — and, woken by
        # the coder's `repair-done`, it approves the new head and sends `re-verdict` PASS, B1 reviewed. S4.8: before each
        # verdict it writes its record, the effort's next `review-<n>.md`, through the seat's deny hook (Amendment 61).
        set -eu
        folder='${office.project.resolve("toy")}'
        recorded='$sent-record'
        record() {
          ${if (records) ":" else "return 0"}
          [ -e "${'$'}recorded" ] || { n=${'$'}(ls "${'$'}folder" | sed -n 's/^review-\([0-9]*\)\.md${'$'}//p' | sort -n | tail -1); printf '%s/review-%03d.md' "${'$'}folder" ${'$'}(( ${'$'}{n:-0} + 1 )) > "${'$'}recorded"; }
          file=${'$'}(cat "${'$'}recorded")
          said=${'$'}(printf '{"tool_name":"Write","tool_input":{"file_path":"%s","content":""}}' "${'$'}file" | /bin/sh '${checkout.resolve("hooks/deny")}' "${'$'}CLAUDE_CONFIG_DIR/permissions.json")
          [ -z "${'$'}said" ] || { echo "the record ${'$'}file is refused: ${'$'}said"; return 1; }
          printf '%s\n' "${'$'}1" >> "${'$'}file"
        }
        api='${office.apps.api}repos/Collite/kp-toy'
        token=${'$'}(curl -sf -X POST -H "Authorization: Bearer ${'$'}KP_SESSION_TOKEN" "${'$'}KP_HOOK_URL/hook/github-token" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
        pulls=${'$'}(curl -sf -H "Authorization: Bearer ${'$'}token" "${'$'}api/pulls?head=Collite:$CARRIED_BRANCH&state=open")
        number=${'$'}(printf '%s' "${'$'}pulls" | sed -n 's/^\[{"number":\([0-9]*\).*/\1/p')
        head=${'$'}(printf '%s' "${'$'}pulls" | sed -n 's/.*"head":{"ref":"[^"]*","sha":"\([0-9a-f]*\)".*/\1/p')
        [ -n "${'$'}number" ] && [ -n "${'$'}head" ] || { echo "no open pull request of $CARRIED_BRANCH"; exit 1; }
        review() {
          case "${'$'}(curl -sf -H "Authorization: Bearer ${'$'}token" "${'$'}api/pulls/${'$'}number/reviews")" in
            *"\"commit_id\":\"${'$'}head\",\"state\":\"${'$'}2\""*) ;;
            *) curl -sf -X POST -H "Authorization: Bearer ${'$'}token" -H 'Content-Type: application/json' "${'$'}api/pulls/${'$'}number/reviews" \
                 -d "{\"commit_id\":\"${'$'}head\",\"event\":\"${'$'}1\",\"body\":\"${'$'}3\"}" > /dev/null ;;
          esac
        }
        send() {
          # S4.9: the id of each message it sent, kept — what tells its own from one a spec sent in its name.
          mkdir -p '${sent.parent.resolve("reviewer-1")}'
          curl -sf -X POST -H "Authorization: Bearer ${'$'}KP_SESSION_TOKEN" -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' "${'$'}KP_HOOK_URL/mcp" \
            -d "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"send\",\"arguments\":{\"kind\":\"${'$'}1\",\"subject\":\"${'$'}1\",\"args\":${'$'}2}}}" \
            | grep -o 'm-[a-z0-9]*-[0-9][0-9]*' | head -1 >> '${sent.parent.resolve("reviewer-1/sent")}'
        }
        # S4.12: with wrong forms, it sends FIX FIRST three times with its blockers as strings — each refused, the third
        # pausing the seat — and, woken by its resume, sends nothing more.
        if ${if (wrongForms) "true" else "false"}; then
          [ -e '$sent-wrong' ] || { for n in 1 2 3; do send verdict "{\"verdict\":\"FIX FIRST\",\"sha\":\"${'$'}head\",\"blockers\":[\"B1\"]}"; done; touch '$sent-wrong'; }
          echo "FIX FIRST on ${'$'}head of #${'$'}number, sent in the wrong form"
          exit 0
        fi
        if ${if (fixFirst) "true" else "false"} && [ ! -e '$sent' ]; then
          review REQUEST_CHANGES CHANGES_REQUESTED 'FIX FIRST: B1'
          record "FIX FIRST on ${'$'}head of #${'$'}number: B1"
          send verdict "{\"verdict\":\"FIX FIRST\",\"sha\":\"${'$'}head\",\"blockers\":[{\"id\":\"B1\",\"text\":\"the version is said twice\"}],\"follow_ups\":[]}"
          touch '$sent'
          echo "FIX FIRST on ${'$'}head of #${'$'}number"
          exit 0
        fi
        if ${if (fixFirst) "true" else "false"}; then
          case "${'$'}FAKE_PROMPT" in *"repair-done from coder"*) ;; *) echo "waiting for the repair"; exit 0 ;; esac
          review APPROVE APPROVED PASS
          [ -e '$sent-again' ] || record "PASS on ${'$'}head of #${'$'}number, B1 reviewed"
          [ -e '$sent-again' ] || { send re-verdict "{\"verdict\":\"PASS\",\"sha\":\"${'$'}head\",\"blockers\":[],\"reviewed\":[\"B1\"],\"follow_ups\":[]}"; touch '$sent-again'; }
          echo "PASS on ${'$'}head of #${'$'}number, B1 reviewed"
          exit 0
        fi
        review APPROVE APPROVED PASS
        if [ ! -e '$sent' ]; then
          record "PASS on ${'$'}head of #${'$'}number"
          send verdict "{\"verdict\":\"PASS\",\"sha\":\"${'$'}head\",\"blockers\":[],\"follow_ups\":[${followUps.joinToString(",") { "\\\"$it\\\"" }}]}"
          touch '$sent'
        fi
        echo "PASS on ${'$'}head of #${'$'}number"
    """.trimIndent() + "\n"

    private fun coderRepair(office: FixtureOffice, markers: Path) = """
        #!/bin/sh
        # The fake coder's repair on TOY/P0/S0.2 (S4.0's fixture), woken by a verdict that asks a fix: one commit more on the
        # stage's branch, pushed, then `repair-done` naming that verdict through the seat API's `send` — each once.
        set -eu
        case "${'$'}FAKE_PROMPT" in *'"FIX FIRST"'*) ;; *) exit 0 ;; esac
        verdict=${'$'}(printf '%s\n' "${'$'}FAKE_PROMPT" | sed -n 's/^Mail \(m-[a-z0-9]*-[0-9]*\): verdict from .*/\1/p' | head -1)
        [ -n "${'$'}verdict" ] || { echo "no verdict in the prompt"; exit 1; }
        if [ ! -e '${markers.resolve("repaired")}' ]; then
          printf 'repaired=B1\n' >> gradle.properties
          git add gradle.properties
          git commit -q -m 'B1: the version, said once again'
          git push -q origin "HEAD:refs/heads/${'$'}(git rev-parse --abbrev-ref HEAD)"
          touch '${markers.resolve("repaired")}'
        fi
        if [ ! -e '${markers.resolve("answered")}' ]; then
          api='${office.apps.api}repos/Collite/kp-toy'
          token=${'$'}(curl -sf -X POST -H "Authorization: Bearer ${'$'}KP_SESSION_TOKEN" "${'$'}KP_HOOK_URL/hook/github-token" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
          number=${'$'}(curl -sf -H "Authorization: Bearer ${'$'}token" "${'$'}api/pulls?head=Collite:$CARRIED_BRANCH&state=open" | sed -n 's/^\[{"number":\([0-9]*\).*/\1/p')
          curl -sf -X POST -H "Authorization: Bearer ${'$'}token" -H 'Content-Type: application/json' "${'$'}api/issues/${'$'}number/comments" \
            -d "{\"body\":\"B1: the version is said once again, in ${'$'}(git rev-parse --short HEAD)\"}" > /dev/null
          touch '${markers.resolve("answered")}'
        fi
        if [ ! -e '${markers.resolve("repair-done")}' ]; then
          # S4.9: the id of the message it sent, kept — what tells its own from one a spec sent in its name.
          mkdir -p '${markers.resolve("coder-1")}'
          curl -sf -X POST -H "Authorization: Bearer ${'$'}KP_SESSION_TOKEN" -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' "${'$'}KP_HOOK_URL/mcp" \
            -d "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"send\",\"arguments\":{\"kind\":\"repair-done\",\"subject\":\"repair-done\",\"args\":{\"verdict\":\"${'$'}verdict\"}}}}" \
            | grep -o 'm-[a-z0-9]*-[0-9][0-9]*' | head -1 >> '${markers.resolve("coder-1/sent")}'
          touch '${markers.resolve("repair-done")}'
        fi
        echo "B1 repaired at ${'$'}(git rev-parse HEAD); repair-done for ${'$'}verdict"
    """.trimIndent() + "\n"

    // ---- The standing seats (S4.0 T5): the Pool Manager's, the TeamLead, the Principal

    /** A turn's report of the vendor's seven-day window at `{utilization}`, which resets in 2100, as the pinned adapter passes it on (S3.13). */
    private const val RATE_LIMIT = """{"do": "usage", "used": 1000, "size": 200000, "rate_limit": {"status": "allowed_warning", "rateLimitType": "seven_day", "utilization": {utilization}, "resetsAt": 4102444800}}"""

    /** How many turns a standing seat's script holds: one per mail, for as long as a spec plays. */
    private const val STANDING_TURNS = 120

    /**
     * The office's standing seats' scripts, by seat ([STANDING]): each answers its mail as its persona says, and no more
     * (contracts.md §12, Amendment 58) — the Pool Manager's seat [pool], the TeamLead [teamlead], the Principal [principal].
     */
    fun standing(office: FixtureOffice, markers: Path): Map<String, String> = mapOf(
        "pool-1" to pool(office, markers), "teamlead-1" to teamlead(office, markers), "principal-1" to principal(office, markers),
    )

    /**
     * The Pool Manager's seat (`agents/pool`, `provision`): each `session-request` that asks to add a seat answered with its
     * `session-report` — the seat and the role the request names. A request to remove one is the robot's (POOL-8).
     */
    fun pool(office: FixtureOffice, markers: Path, usage: Long = 300): String = seat(office, markers, "pool-1", "pool", usage)

    /**
     * S4.6: a scheduled seat of dsk's three ([SCHEDULED]) — the Retro sends its `retro-report` on a wake in `stage-retro`; the
     * Reaper its `attack-plan` to Bora on a wake in `scan` or on Bora's `tell`; the Deputy one `shadow-ruling` in the thread
     * of the held message its wake in `shadow` names — each once, through the seat API, as its persona says.
     */
    fun scheduled(office: FixtureOffice, markers: Path, seat: String, usage: Long = 400, hangsOnce: Path? = null): String =
        seat(office, markers, seat, SCHEDULED.toMap().getValue(seat), usage, hangsOnce = hangsOnce)

    /**
     * The TeamLead (`agents/teamlead`): it [proposes] the toy's stage on its first turn, and when Bora approves asks the Pool
     * Manager for a coder's seat and a reviewer's; it sends `assign` on the `nudge` that names `SEAT-02` for the coder's seat
     * — or, one that does not [waits], on the coder's `session-report` alone; `review-bind` on a `review-request`, once a
     * reviewer's seat it asked for is ready; `merge` on a `verdict` or `re-verdict` PASS — refused, again on a `triage`'s copy
     * after it (S4.10: a Found line not yet triaged), once it holds the copy of a triage for each Found line the Principal
     * moved for the batch (S4.21, #130) — and again on `T-37`'s nudge; on
     * `T-36`'s, the STATUS entry and `stage-exit`; on `T-45`'s, `T-49`'s or `T-52`'s, a request to remove each of the stage's
     * seats (Amendment 58); on `T-93`'s, `T-94`'s or `T-95`'s, a `ruling-request` to Bora naming the failed operation and its
     * reason, and on his `ruling` `stage-exit` once more (S4.21). One that [attests] (S4.9) puts `attest` in its proposal, which its render names none for.
     * S4.24: one that [releases] a stage that rolls sends `release` on `T-36`'s nudge in place of the exit — the first at once,
     * each later one when the spec has made the file `release-<n>` under its folder of the markers ([releaseAgain]).
     * S4.2: one that [deploys] sends `deploy-request` to QA — the pin its release tagged, the smoke `smoke` — on `T-42`'s
     * nudge, the stage released (S4.25); on `deploy-done` it exits the stage; on `T-102`'s nudge it asks Bora, default `revert`,
     * with what the nudge said. It reads no log to know its turn. S4.26: on `T-109`'s or `T-112`'s nudge — a swap that did not
     * happen — it asks Bora, default `wait`, with what the nudge said.
     */
    fun teamlead(
        office: FixtureOffice, markers: Path, usage: Long = 600, waits: Boolean = true, proposes: Boolean = true, rateLimit: String? = null, attests: Boolean = false,
        exitsWhenTold: Boolean = false, releases: Int = 0, deploys: Boolean = false,
    ): String = seat(office, markers, "teamlead-1", "teamlead", usage,
        listOfNotNull("no-wait".takeUnless { waits }, "proposes".takeIf { proposes }, "attests".takeIf { attests }, "exits-when-told".takeIf { exitsWhenTold },
            "releases=$releases".takeIf { releases > 0 }, "deploys".takeIf { deploys }), rateLimit)

    /** S4.24: the marker under the TeamLead's folder that has it send its [n]-th `release`. */
    fun releaseAgain(n: Int) = "release-$n"

    /**
     * S4.23: a TeamLead that [FakeScripts.teamlead] `exitsWhenTold` sends its `stage-exit` only once the spec has made the file
     * [EXIT_FIRST] under its folder of the markers, and — refused — once more when the spec has made [EXIT_AGAIN]: what lets
     * a spec move the pull request's head between them, as a push would.
     */
    const val EXIT_FIRST = "exit-first"
    const val EXIT_AGAIN = "exit-again"

    /**
     * The Principal (`agents/principal`, `## triage`; S4.10): a `found-batch` or a `stop` — each once — is triaged: the Found
     * lines of the stage's list moved to the effort's `_closed/` through its seat's border, then a `triage` for each, its
     * `since` the message it answers — `drop` for a Found line, `resume` for a stop. It answers nothing else.
     */
    fun principal(office: FixtureOffice, markers: Path, usage: Long = 900): String = seat(office, markers, "principal-1", "principal", usage)

    /**
     * The QA seat (`agents/qa`, `## verify`; S4.1): each `qa-request` once — the candidate brought up with `kp-qa up` on the
     * office's faked cluster, its `qa-report` sent while the namespace stands, the namespace dropped with `kp-qa down`, the
     * report sent again. On its first job it waits, the namespace standing, until QA's queue holds the coder's second request
     * (QA-6). Its reports say `pass`; a second job sends none — the first's pass moved the stage on (T-15), and the rules give
     * a `qa-report` no arrow from there. What `kp-qa` said is kept in its folder, `kp-qa.log`. S4.18: one that is not
     * [answers] answers no `qa-request` (#120: the request's expiry); one whose fixture is [missing] names a file the project
     * does not hold (#121: `fixture.exists`). S4.22: before it reports, it writes its fixture under `fixtures` of the toy's
     * folder, `toy/fixtures/<the stage's id in lower case>/hello.txt`, and names that path from the project's root.
     * S4.23 (D-252): one given [outcomes] works each job as its persona now says — the job's outcome the n-th of [outcomes]
     * (`pass` past them), its fixture `job-<n>.txt` beside, the namespace dropped before its one report, whose `sha` is the
     * commit the request's `verify` names; on job [refusing] it first sends the two reports that are refused — one while the
     * namespace stands, one naming a fixture the project does not hold.
     * S4.2: one that [deploys] works a `deploy-request` as its persona now says (`## verify`, the worked edit): `roll` forward;
     * S4.25: each next step on the nudge that tells it, delivered — no log read. On `T-71`'s, the roll made, the smoke through its
     * tool: a pass — `deploy-done`, sent again once the spec has made [DEPLOY_AGAIN] when it was refused; a fail — `roll` revert.
     * On `T-73`'s, the revert made, `deploy-failed`. On `T-101`'s, a failed roll, it rolls forward once more, twice in all — one
     * that [triesAThird] first sends a third, which the rules refuse — then reverts. On `T-102`'s, a failed revert, nothing; on
     * `T-103`'s, Bora's ruling `revert`, it reverts again.
     */
    fun qa(
        office: FixtureOffice, markers: Path, usage: Long = 500, answers: Boolean = true, missing: Boolean = false, outcomes: List<String>? = null, refusing: Int = 0,
        deploys: Boolean = false, triesAThird: Boolean = false,
    ): String = seat(office, markers, "qa-1", "qa", usage, listOfNotNull("silent".takeUnless { answers }, "missing-fixture".takeIf { missing },
        outcomes?.let { "outcomes=" + it.joinToString(",") }, "refusing=$refusing".takeIf { refusing > 0 }, "deploys".takeIf { deploys }, "third-roll".takeIf { triesAThird }))

    /** S4.2: the marker under QA's folder that has it send a refused `deploy-done` again. */
    const val DEPLOY_AGAIN = "deploy-again"

    /** A standing seat's script: every turn runs [STANDING_SEAT] as [role] on the mail its prompt holds, then ends. */
    private fun seat(office: FixtureOffice, markers: Path, seat: String, role: String, usage: Long, options: List<String> = emptyList(), rateLimit: String? = null,
        /** S4.6 (review-076 B2): its first turn — of any session — makes [hangsOnce] and waits, before it answers, for the spec to end it. */
        hangsOnce: Path? = null): String {
        val program = office.folder.resolve("standing-seat.py").apply { writeText(STANDING_SEAT) }
        val own = markers.resolve(seat).createDirectories()
        val command = (listOf(checkout.resolve("build/python/bin/python").toString(), program.toString(), role, own.toString(), CARRIED, office.project.toString()) + options)
            .joinToString(" ") { "'$it'" }
        val turn = buildJsonArray {
            hangsOnce?.let { mark -> add(buildJsonObject { put("do", "shell"); put("command", "if [ ! -e '$mark' ]; then touch '$mark'; sleep 600; fi") }) }
            add(buildJsonObject { put("do", "shell"); put("command", command) })
            rateLimit?.let { add(Json.parseToJsonElement(RATE_LIMIT.replace("{utilization}", it))) }
            add(end(usage))
        }
        val turns = JsonArray(List(STANDING_TURNS) { turn })
        return buildJsonObject { put("turns", turns); put("loaded_turns", turns) }.toString()
    }

    /**
     * The standing seats' one program (S4.0 T5): it reads the mail of its turn's prompt (`FAKE_PROMPT`) — each `Mail <id>:
     * <kind> from <sender>` with its message on the next line — and sends what the role's persona says through the seat
     * API, as a seat's `send`, `reply` and `thread` do. Each answer is sent once: its mark, under the seat's own folder, is
     * made once the tool has answered.
     */
    private val STANDING_SEAT = """
        import datetime, json, os, pathlib, re, subprocess, sys, time, urllib.request

        role, marks, stage, project, options = sys.argv[1], pathlib.Path(sys.argv[2]), sys.argv[3], pathlib.Path(sys.argv[4]), set(sys.argv[5:])
        lines = os.environ.get("FAKE_PROMPT", "").split("\n")
        mails = []
        for at, line in enumerate(lines):
            if re.match(r"^Mail m-[a-z0-9]+-[0-9]+: [a-z-]+ from ", line) and at + 1 < len(lines):
                try:
                    mails.append(json.loads(lines[at + 1]))
                except ValueError:
                    pass
        # A robot's wake of the seat (S4.10, Amendment 62): its rule and mode, and what triggered it.
        wakes = []
        for at, line in enumerate(lines):
            woken = re.match(r"^Wake ([A-Z]+-[0-9]+): your mode ([a-z-]+)\.$", line)
            if woken:
                trigger = next((later[len("Triggered by: "):] for later in lines[at:] if later.startswith("Triggered by: ")), "")
                wakes.append((woken.group(1), woken.group(2), trigger))

        def tool(name, arguments):
            body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": arguments}}).encode()
            asked = urllib.request.Request(os.environ["KP_HOOK_URL"] + "/mcp", data=body, headers={"Authorization": "Bearer " + os.environ["KP_SESSION_TOKEN"],
                "Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
            with urllib.request.urlopen(asked, timeout=60) as answer:
                text = answer.read().decode()
            data = next((line[5:].strip() for line in text.splitlines() if line.startswith("data:")), text)
            result = json.loads(data)["result"]
            said = result["content"][0]["text"]
            print(name, arguments.get("kind", arguments.get("id")), "->", said)
            answered = json.loads(said) if not result.get("isError") else {"error": said}
            # S4.9: each message the seat itself sent, by its id — what tells its own from one a spec sent in its name. A
            # refused one is on the log too, its id in the answer the tool gives as an error.
            sent_id = answered.get("id") or next(iter(re.findall(r"m-[a-z0-9]+-[0-9]+", said)), None)
            if name in ("send", "reply") and sent_id:
                with (marks / "sent").open("a") as sent:
                    sent.write(sent_id + "\n")
            return answered

        def once(mark, act):
            if (marks / mark).exists():
                return
            act()
            (marks / mark).touch()

        def nudges(*rules):
            # S4.25 T1, T2: the one place a fake seat of the tail learns its turn — the nudges of [rules] its turn's prompt holds,
            # each a message delivered to the seat, read when it is delivered and not when the rules emit it. No seat of the
            # tail reads the stage's log; a later stage's tail is scripted through this helper the same way.
            return [mail for mail in mails if mail["kind"] == "nudge" and (mail.get("args") or {}).get("rule") in rules]

        def send(kind, args, body=None):
            message = {"kind": kind, "stage": stage, "subject": kind, "args": args}
            if body:
                message["body"] = body
            return tool("send", message)

        def reply(to, kind, args, body=None):
            message = {"re": to, "kind": kind, "args": args}
            if body:
                message["body"] = body
            return tool("reply", message)

        def pool():
            for mail in mails:
                args = mail.get("args") or {}
                if mail["kind"] == "session-request" and args.get("action") == "add":
                    once("report-" + mail["id"], lambda mail=mail, args=args: reply(mail["id"], "session-report", {"seat": args["seat"], "role": args["role"]}))
            # Its robot's wakes (S4.10): `report` warns Bora with the numbers — a budget's by budget-warning (POOL-7), a seat's
            # by a status-report (POOL-9); `provision` says what can be done, never stretching a limit (POOL-16).
            for rule, mode, trigger in wakes:
                said = re.match(r"^budget\.consumption\(subscription=([^,)]+)[^)]*\) = ([0-9.]+)", trigger)
                if rule == "POOL-7" and said:
                    send("budget-warning", {"subscription": said.group(1), "threshold": said.group(2)}, "The subscription " + said.group(1) + " is at " + said.group(2) + " of its window.")
                elif mode == "report":
                    send("status-report", {"doing_now": "watching the seats: " + trigger, "bora_now": "nothing", "after_approval": "report again if it lasts"})
                elif mode == "provision":
                    send("status-report", {"doing_now": "holding the slots: " + trigger, "bora_now": "retire an idle seat, or raise the cap",
                        "after_approval": "provision within the cap"})

        def triage(mail):
            # The Principal's triage (agents/principal `## triage`, S4.10): the Found lines of the stage's list moved out of its
            # Found section into the effort's `_closed/`, each with its outcome, through the seat's border, and nothing else of
            # the list changed; then one `triage` per line, its `since` the message it answers — for a stop with none, one.
            listed = project / "toy/tasks-p0-s0.2-smoke.md"
            closed = project / "toy/_closed" / (listed.stem + "-found.md")
            outcome = "resume" if mail["kind"] == "stop" else "drop"
            for path in (listed, closed):
                refused = border(path)
                if refused:
                    send("status-report", {"doing_now": "the triage of " + mail["id"], "bora_now": "triage it: " + refused, "after_approval": "nothing"})
                    return
            text = listed.read_text().split("\n")
            start = next(at for at, line in enumerate(text) if line.startswith("## Found while doing"))
            end = next((at for at in range(start + 1, len(text)) if text[at].startswith("## ")), len(text))
            body = text[start + 1:end]
            # A Found line in every form the count takes (S4.19 T3, `StageList.ITEM`): its mark — `-`, `*`, or a number and `.`
            # or `)` — and a space at the line's start, and words after it (S4.18 T6; S4.19's Found line 8).
            item = re.compile(r"(?:[-*]|[0-9]+[.)]) ")
            found = [line for line in body if item.match(line) and line[item.match(line).end():].strip()]
            if found:
                kept = [line for line in body if line not in found]
                if "-" not in kept:
                    kept.insert(body.index(found[0]), "-")
                closed.parent.mkdir(parents=True, exist_ok=True)
                with closed.open("a") as notes:
                    notes.writelines(line + " — " + outcome + " (" + mail["id"] + ")\n" for line in found)
                listed.write_text("\n".join(text[:start + 1] + kept + text[end:]))
            for number, line in enumerate(found, 1):
                reply(mail["id"], "triage", {"outcome": outcome, "found": str(number), "since": mail["id"]}, "Triaged: " + line[item.match(line).end():])
            if not found and mail["kind"] == "stop":
                reply(mail["id"], "triage", {"outcome": outcome, "since": mail["id"]}, "Resume: assume what the stop says.")

        def principal():
            # It answers a Found line and a stop, and nothing else (S4.10).
            for mail in mails:
                if mail["kind"] in ("found-batch", "stop"):
                    once("triaged-" + mail["id"], lambda mail=mail: triage(mail))

        def asked_for(thread):
            # The seat the TeamLead's own session-request in [thread] asked for: what a SEAT-02 nudge's thread says.
            messages = tool("thread", {"id": thread}).get("messages", [])
            return next(((message.get("args") or {}).get("seat") for message in messages if message.get("kind") == "session-request"), None)

        def assign():
            send("assign", {"seat": "coder-1"}, "Your stage is " + stage + ". Its list: " + str(project / "toy/tasks-p0-s0.2-smoke.md") +
                ". STATUS: " + str(project / "toy/STATUS.md") + ". Your working directory is the stage's worktree.")

        def bind(request):
            once("bound-" + request, lambda: reply(request, "review-bind", {"reviewer": "reviewer-1"}, "Review " + stage + "'s pull request."))

        def border(path):
            # The seat's PreToolUse hook, as its home's settings.json registers it and Claude Code runs it before a Write
            # (contracts.md §10, §11; S4.8): None when it lets the write through, else the border's words.
            settings = json.loads((pathlib.Path(os.environ["CLAUDE_CONFIG_DIR"]) / "settings.json").read_text())
            command = next(hook["command"] for entry in settings["hooks"]["PreToolUse"] for hook in entry["hooks"])
            call = json.dumps({"tool_name": "Write", "tool_input": {"file_path": str(path), "content": ""}})
            said = subprocess.run(["/bin/sh", "-c", command], input=call, capture_output=True, text=True).stdout.strip()
            return json.loads(said)["hookSpecificOutput"]["permissionDecisionReason"] if said else None

        def exit_():
            # The TeamLead writes the STATUS entry itself, through the border a seat's writes pass (S4.8, Amendment 61).
            status = project / "toy/STATUS.md"
            refused = border(status)
            if refused:
                send("status-report", {"doing_now": "the STATUS entry of " + stage, "bora_now": "write it: " + refused, "after_approval": "stage-exit"})
                return
            entry = "- **" + datetime.datetime.now(datetime.timezone.utc).date().isoformat() + " — S0.2 exited.** Carried on the office by its roles' own seats (KP S4.0)."
            if entry not in status.read_text():
                status.write_text(status.read_text().rstrip("\n") + "\n" + entry + "\n")
            if "exits-when-told" in options:
                # S4.23: the spec moves the pull request's head before each exit, as a push would; a refused exit is sent again.
                told("$EXIT_FIRST")
                if send("stage-exit", {}).get("status") == "refused":
                    told("$EXIT_AGAIN")
                    send("stage-exit", {})
                return
            send("stage-exit", {})

        def release_():
            # S4.24: a stage that rolls is released, not exited (T-40); each later release once the spec says so.
            count = next((int(option.split("=")[1]) for option in options if option.startswith("releases=")), 0)
            send("release", {})
            for n in range(2, count + 1):
                told("release-" + str(n))
                send("release", {})

        def deploy_request():
            # S4.2, S4.25: the deploy is asked when T-42's nudge says the stage is released: the pin the release tagged, the smoke.
            send("deploy-request", {"pin": "v0.2.0", "smoke": "smoke"}, "Deploy v0.2.0 of " + stage + "; its smoke is `just smoke`.")

        def ask_bora_of_the_revert(mail):
            # S4.2 (T-102): a revert failed — Bora is asked, default revert, with what the nudge said (S4.25: a seat reads no log,
            # and no mail names the operation's reason); nothing on the office is mended here.
            said = (mail.get("args") or {}).get("failed_guard", "")
            send("ruling-request", {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "revert", "citation": "T-102"},
                 "A revert of " + stage + " failed (T-102): the live target may stand on a pin nobody verified. The daemon said: " + said)

        def told(name):
            for _ in range(3000):
                if (marks / name).exists():
                    return
                time.sleep(0.1)
            raise SystemExit("the spec never made " + name)

        def every_line_triaged(mail):
            # S4.21 T5 (#130): the merge waits for the triage of every Found line of the batch, not for the first triage's copy.
            # The Principal moves all of a batch's lines out of the list before its first triage, each noted in `_closed/`
            # with the batch's id: from then on list.found_untriaged is 0, and a merge on the first copy went through before
            # the last triage (CI 48778125628). A triage of a stop names no Found line: it waits for nothing.
            args = mail.get("args") or {}
            batch, number = args.get("since"), args.get("found")
            if not batch or not number:
                return True
            (marks / ("triage-" + batch + "-" + number)).touch()
            closed = project / "toy/_closed/tasks-p0-s0.2-smoke-found.md"
            moved = sum(1 for line in closed.read_text().splitlines() if line.endswith("(" + batch + ")")) if closed.exists() else 0
            return len(list(marks.glob("triage-" + batch + "-*"))) >= moved

        def ask_bora(rule):
            # The failed operation of the stage-exit's tail and its reason, as the stage's log records them.
            log = project / "mail/TOY/p0-s0.2.jsonl"
            records = [json.loads(line) for line in log.read_text().splitlines() if line.strip()] if log.exists() else []
            failed = [r for r in records if r.get("op") in ("worktree.remove", "register.rebuild") and r.get("phase") == "failed"]
            said = (failed[-1]["op"] + " failed: " + failed[-1].get("reason", "")) if failed else "a step of the exit's tail failed"
            asked = send("ruling-request", {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "mend the cause; I send stage-exit once more", "citation": rule},
                "The exit of " + stage + " is not done: " + said)
            if asked.get("id"):
                (marks / ("exit-asked-" + asked["id"])).touch()

        def merge():
            # A merge refused while a Found line waits for its triage is sent again when the triage's copy comes (S4.10).
            if (marks / "merge").exists():
                return
            if send("merge", {}).get("status") != "refused":
                (marks / "merge").touch()

        def teamlead():
            # S4.25: the deploy is asked on T-42's nudge — the stage released — and on no reading of the log.
            if "deploys" in options:
                for mail in nudges("T-42"):
                    once("deploy-requested", deploy_request)
            if "proposes" in options:
                # S4.9: a TeamLead that attests what its render names no attestation for — a fake the fixture refuses.
                attest = {"attest": ["done_lines_hold"]} if "attests" in options else {}
                once("proposed", lambda: send("assignment-proposal", {"role": "coder", "level": "senior S", "seat": "coder-1", **attest}))
            for mail in mails:
                kind, args = mail["kind"], mail.get("args") or {}
                if kind == "approval":
                    once("asked-coder-1", lambda: send("session-request", {"action": "add", "role": "coder", "level": "senior S", "seat": "coder-1"}))
                    once("asked-reviewer-1", lambda: send("session-request", {"action": "add", "role": "reviewer", "level": "senior S", "seat": "reviewer-1"}))
                elif kind == "session-report" and "no-wait" in options and args.get("seat") == "coder-1":
                    once("assigned", assign)
                elif kind == "nudge" and args.get("rule") == "SEAT-02":
                    seat = asked_for(mail["thread"])
                    if seat:
                        (marks / ("ready-" + seat)).touch()
                    if seat == "coder-1":
                        once("assigned", assign)
                    if seat == "reviewer-1" and (marks / "bind-waiting").exists():
                        bind((marks / "bind-waiting").read_text())
                elif kind == "review-request":
                    (marks / "bind-waiting").write_text(mail["id"])
                    if not (marks / "asked-reviewer-1").exists() or (marks / "ready-reviewer-1").exists():
                        bind(mail["id"])
                elif kind in ("verdict", "re-verdict") and args.get("verdict") == "PASS":
                    (marks / "passed").touch()
                    merge()
                elif kind == "triage" and (marks / "passed").exists():
                    if every_line_triaged(mail):
                        merge()
                elif kind == "nudge" and args.get("rule") == "T-37":
                    once("merge-again-" + mail["id"], lambda: send("merge", {}))
                elif kind == "nudge" and args.get("rule") == "T-36" and any(option.startswith("releases=") for option in options):
                    once("released", release_)
                elif kind == "deploy-done" and "deploys" in options:
                    once("exited", exit_)
                elif kind == "nudge" and args.get("rule") == "T-102":
                    once("asked-bora-" + mail["id"], lambda mail=mail: ask_bora_of_the_revert(mail))
                elif kind == "nudge" and args.get("rule") == "T-36":
                    once("exited", exit_)
                elif kind == "nudge" and args.get("rule") in ("T-93", "T-94", "T-95"):
                    # S4.21 (D-241): a step of the exit's tail failed before the push — Bora is asked at once, with the
                    # operation and the reason its record gives; nothing on the office is mended by the TeamLead itself.
                    once("asked-bora-" + mail["id"], lambda args=args: ask_bora(args.get("rule")))
                elif kind == "ruling" and mail.get("re") and (marks / ("exit-asked-" + mail["re"])).exists():
                    once("exit-again-" + mail["id"], lambda: send("stage-exit", {}))
                elif kind == "nudge" and args.get("rule") in ("T-109", "T-112"):
                    # S4.26 (Amendment 104): the swap to the office's new daemon did not happen — Bora is asked, default wait,
                    # with what the nudge said; his ruling `swap` asks it again (T-110). Nothing is mended by the TeamLead.
                    once("swap-asked-" + mail["id"], lambda args=args: send("ruling-request", {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "wait", "citation": args.get("rule")},
                        "The office did not swap to its new daemon after " + stage + ": " + args.get("failed_guard", "")))
                elif kind == "nudge" and args.get("rule") in ("T-45", "T-49", "T-52"):
                    for seat in ("coder-1", "reviewer-1"):
                        once("removed-" + seat, lambda seat=seat: send("session-request", {"action": "remove", "seat": seat}))

        def kp_qa(*args):
            # kp-qa as a QA seat runs it: found on the seat's PATH, with the seat's KUBECONFIG and KP_LIVE_TARGET (S4.1).
            ran = subprocess.run(["kp-qa", *args], capture_output=True, text=True, timeout=120)
            with (marks / "kp-qa.log").open("a") as log:
                log.write(json.dumps({"args": list(args), "exit": ran.returncode, "stdout": ran.stdout, "stderr": ran.stderr}) + "\n")
            return ran.returncode

        def verify(mail):
            asked = mail.get("stage") or stage
            kp_qa("up", asked, "registry.example/hello:1", "--ttl", "30m")
            first = not (marks / "first").exists()
            (marks / "first").touch()
            if first:
                # The first job waits, its namespace standing, until QA's queue holds the coder's second request (QA-6).
                log = project / "mail/TOY/p0-s0.2.jsonl"
                def held_another():
                    lines = log.read_text().splitlines() if log.exists() else []
                    records = [json.loads(line) for line in lines if line.strip()]
                    return any(r.get("event") == "held" and r.get("by") == "robot:QA-6" and r.get("id") != mail["id"] for r in records)
                for _ in range(1200):
                    if held_another():
                        break
                    time.sleep(0.1)
            if "missing-fixture" in options:
                fixture = "toy/fixtures/s0.2-missing.txt"
            else:
                # S4.22 (Amendment 93): the seat writes its fixture itself, under `fixtures` of the effort's folder, named by
                # the stage's id in lower case — what the check answered, nothing else — and reports its path from the
                # project's root. A script writes it, not the agent's Write tool: no border judges this write.
                fixture = "toy/fixtures/" + asked.lower() + "/hello.txt"
                written = project / fixture
                written.parent.mkdir(parents=True, exist_ok=True)
                written.write_text("hello: 1 pod ready, 0 restarts\n")
            report = {"outcome": "pass", "fixture": fixture, "command": "kp-qa up, then the list's check",
                      "counts": {"pods": 1, "ready": 1}, "sha": "0" * 40}
            # Its report sent while the namespace stands: one refusal, of the three a seat may have in a day (POOL-4).
            if first:
                reply(mail["id"], "qa-report", report)
            kp_qa("down", asked)
            # A second job's report is not sent: the first's pass moved the stage on (T-15), and the rules give a
            # qa-report no arrow from there — S4.1's Found line.
            if first:
                reply(mail["id"], "qa-report", report)

        def planned(mail, outcomes, refusing):
            # S4.23 (D-252): a job as the QA persona now does it — the outcome the spec plans for this job, the job's own fixture
            # written either way, the namespace dropped before the report, and the report's `sha` the commit the request's
            # `verify` names, else `unknown`. On the job [refusing] it first reports while the namespace stands, then with a
            # fixture the project does not hold: each refused, two of a seat's three in a day.
            asked = mail.get("stage") or stage
            job = len(list(marks.glob("verified-*"))) + 1
            outcome = outcomes[job - 1] if job <= len(outcomes) else "pass"
            named = re.search(r"\b[0-9a-f]{40}\b", (mail.get("args") or {}).get("verify", ""))
            kp_qa("up", asked, "registry.example/hello:1", "--ttl", "30m")
            fixture = "toy/fixtures/" + asked.lower() + "/job-" + str(job) + ".txt"
            written = project / fixture
            written.parent.mkdir(parents=True, exist_ok=True)
            written.write_text("hello: 1 pod ready, 0 restarts\n" if outcome == "pass" else "hello: 0 pods ready, CrashLoopBackOff\n")
            report = {"outcome": outcome, "fixture": fixture, "command": "kp-qa up, then the list's check",
                      "counts": {"pods": 1, "ready": 1 if outcome == "pass" else 0}, "sha": named.group(0) if named else "unknown"}
            if job == refusing:
                reply(mail["id"], "qa-report", report)
            kp_qa("down", asked)
            if job == refusing:
                reply(mail["id"], "qa-report", dict(report, fixture="toy/fixtures/s0.2-missing.txt"))
            reply(mail["id"], "qa-report", report)

        def deploy_args(outcome):
            fixture = "toy/fixtures/" + stage.lower() + "/smoke.txt"
            written = project / fixture
            written.parent.mkdir(parents=True, exist_ok=True)
            written.write_text("smoke: " + outcome + "\n")
            return {"fixture": fixture, "command": "kp-qa smoke " + stage + " smoke", "counts": {"smoke": 1, "passed": 1 if outcome == "pass" else 0}}

        def requested():
            return (marks / "deploy-request").read_text().split("\n")

        def roll(operation):
            # The roll sent, and the turn goes on: what the daemon made of it comes as a nudge — T-71, T-73, T-101 or T-102.
            request, pin = requested()
            answered = send("roll", {"operation": operation, "pin": pin})
            if answered.get("status") == "refused" or "error" in answered:
                return "refused"
            if operation == "forward":
                with (marks / "forwards").open("a") as forwards:
                    forwards.write(pin + "\n")
            return "sent"

        def forwards():
            return len((marks / "forwards").read_text().splitlines()) if (marks / "forwards").exists() else 0

        def smoked():
            # T-71: the roll is made — the smoke, then deploy-done; a fail is reverted.
            request, pin = requested()
            if kp_qa("smoke", stage, "smoke") == 0:
                done = dict(deploy_args("pass"), pin=pin, smoke="pass")
                answered = reply(request, "deploy-done", done)
                if answered.get("status") == "refused" or "error" in answered:
                    told("$DEPLOY_AGAIN")
                    reply(request, "deploy-done", done)
            else:
                roll("revert")

        def failed():
            # T-73: the revert is made, or there was nothing to revert — deploy-failed.
            request, pin = requested()
            reply(request, "deploy-failed", dict(deploy_args("fail"), outcome="fail", rollback="ok"), "Rolled back: the revert ended ok.")

        def again():
            # T-101: the roll failed — forward once more, twice in all; then the revert.
            if forwards() < 2:
                roll("forward")
            else:
                if "third-roll" in options:
                    roll("forward")
                roll("revert")

        def deploy():
            # S4.25: each step on the nudge that tells it, through [nudges]; T-102's tells QA to report nothing and wait.
            for mail in mails:
                if mail["kind"] == "deploy-request":
                    (marks / "deploy-request").write_text(mail["id"] + "\n" + (mail.get("args") or {}).get("pin", ""))
                    once("deployed-" + mail["id"], lambda: roll("forward"))
            for mail in nudges("T-71"):
                once("told-" + mail["id"], smoked)
            for mail in nudges("T-101"):
                once("told-" + mail["id"], again)
            for mail in nudges("T-73"):
                once("told-" + mail["id"], failed)
            for mail in nudges("T-103"):
                once("told-" + mail["id"], lambda: roll("revert"))

        def qa():
            # S4.18 (#120): a QA seat that answers nothing, so that the request's deadline passes.
            if "silent" in options:
                return
            if "deploys" in options:
                return deploy()
            outcomes = next((o[len("outcomes="):].split(",") for o in options if o.startswith("outcomes=")), None)
            refusing = next((int(o[len("refusing="):]) for o in options if o.startswith("refusing=")), 0)
            for mail in mails:
                if mail["kind"] == "qa-request":
                    if outcomes is not None:
                        once("verified-" + mail["id"], lambda mail=mail: planned(mail, outcomes, refusing))
                    else:
                        once("verified-" + mail["id"], lambda mail=mail: verify(mail))

        # S4.6: the three scheduled seats (agents/retro, agents/reaper, agents/deputy), each answering the job it was started for —
        # a robot's wake of its role, or Bora's word — once, by the wake's trigger or the mail's id.
        def retro():
            for rule, mode, trigger in wakes:
                if mode == "stage-retro":
                    once("retro-" + rule + "-" + trigger.split(",")[0], lambda: send("retro-report", {"mode": "stage-retro", "report": "the fake retro of " + stage,
                        "candidates": []}, "Triggered by " + trigger))

        def reaper():
            def plan(why):
                return tool("send", {"kind": "attack-plan", "subject": "attack-plan", "args": {"attention_budget": "five minutes", "items": []}, "body": why})
            for rule, mode, trigger in wakes:
                if mode == "scan":
                    once("scan-" + re.sub(r"[^A-Za-z0-9-]+", "_", trigger)[:80], lambda trigger=trigger: plan("the fake scan, woken by " + trigger))
            for mail in mails:
                if mail["kind"] == "tell" and mail["from"] == "bora":
                    once("told-" + mail["id"], lambda mail=mail: plan("the fake scan, at Bora's word " + mail["id"]))

        def deputy():
            for rule, mode, trigger in wakes:
                held = trigger.split(",")[0].rstrip(".")
                if mode == "shadow" and re.match(r"^m-[a-z0-9]+-[0-9]+$", held):
                    once("shadow-" + held, lambda held=held: reply(held, "shadow-ruling", {"would_rule": "approve", "reason": "the fake deputy's reading",
                        "uncertain": "nothing"}))

        {"pool": pool, "teamlead": teamlead, "principal": principal, "qa": qa, "retro": retro, "reaper": reaper, "deputy": deputy}.get(role, lambda: None)()
    """.trimIndent() + "\n"
}

// ---- What a spec reads of a run on the fixture office (moved here from TheCarriedStageEndsCleanSpec in S3.17)

/** What the last run said when its walk stopped. */
fun Carried.stopped(): String = said.lastOrNull { it.startsWith("the walk stops here") || it.startsWith("the rehearsal stopped") } ?: "it did not stop: ${said.lastOrNull()}"

/** The line `just facts` prints of [fact] for the carried stage, as the service reads the office now. */
fun Carried.fact(fact: String): String {
    val rules = kp.daemon.InForceRules.of(kp.daemon.RuleFiles(office.root).read()).first!!
    return kp.daemon.StageFacts.lines(rules, FIXTURE_OFFICE, office.project, CARRIED, api = office.apps.api).single { it.startsWith("$fact ") }
}

/** How the walk ended on the office: the stage, its seats, the office's slots in use, and whether each scripted message is on the log once. */
fun Carried.end(): String {
    val log = kp.engine.fold(lines())
    val seats = listOf("coder-1", "reviewer-1").joinToString(", ") { "$it ${log.machine("seat", it)?.state}" }
    val inUse = Regex("in use ([0-9]+)").find(fact("budget.slot_open(dimension=office)"))?.groupValues?.get(1)
    val played = kp.daemon.Walk.read(walk)
    val sent = played.steps.filter { it.who in setOf("teamlead", "pool") && it.text("by") == null }.map { "${it.who} ${it.kind}" }
    val onTheLog = lines().filterIsInstance<Message>().filter { it.by == "script:first-carried-stage" }.map { "${it.from.value} ${it.kind}" }
    return "${log.stage(CARRIED)}; $seats; in use $inUse; " + if (onTheLog == sent) "each of the walk's messages once" else "the walk's messages on the log: $onTheLog"
}

/** A line of the office's log, told as a reader of the hand-off would: what it is and what it is about. */
fun Carried.told(entry: Envelope): String = "seq ${entry.seq} " + when (entry) {
    is Message -> "${entry.kind} ${entry.id.value} ${entry.from.value}→${entry.to.value} (${entry.by})" + (entry.re?.let { " re ${it.value}" } ?: "")
    is kp.model.Expired -> "expired ${entry.id} by ${entry.rule}"
    is kp.model.Op -> "${entry.op} ${entry.phase} for ${entry.cause}" + (entry.reason?.let { " — $it" } ?: "")
    is kp.model.Delivered -> "delivered ${entry.id} to ${entry.to}" + (entry.woke?.let { " woke $it" } ?: "")
    is kp.model.Transition -> "transition ${entry.machine} ${entry.subject} ${entry.from}→${entry.to}" + (entry.rule?.let { " ($it)" } ?: "")
    is kp.model.Fact -> "fact ${entry.fact} ${entry.subject}"
    else -> entry.json["event"]?.toString() ?: "record"
}

/** Waits on the office's log until [done] holds, at most a minute. */
fun Carried.until(done: () -> Boolean) {
    val end = System.nanoTime() + 60_000_000_000
    while (!done()) {
        followTheirRenders()
        check(System.nanoTime() < end) { "it did not happen in 60s:\n" + said.joinToString("\n") }
        Thread.sleep(200)
    }
    followTheirRenders()
}

/**
 * What the run is doing [seconds] from now by the wall clock — `awaiting <seat>`, or how it ended — while the spec holds
 * something back: the walk looks at the office on each change, and at least every second.
 */
fun Carried.after(seconds: Long): String {
    Thread.sleep(seconds * 1000)
    return if (rehearsal.passed == null) "awaiting ${rehearsal.playing?.awaiting}" else "ended: ${stopped()}"
}

/** Waits until the run has said a line holding [text], at most [seconds]; it fails, saying what was said, when the run ends first. */
fun Carried.awaitSaid(text: String, seconds: Long = 120) {
    val end = System.nanoTime() + seconds * 1_000_000_000
    while (said.none { text in it }) {
        check(System.nanoTime() < end && rehearsal.passed == null) { "the run did not say \"$text\":\n" + said.joinToString("\n") }
        Thread.sleep(200)
    }
}

/**
 * One cut (S3.5 T1): the walk played to step [cut] and stopped as a stop there would, then started again to its end —
 * "after step <cut>: same end" when it ends as the uncut run does: [between] the two runs finds nothing wrong, the second
 * passes, and [otherwise] finds nothing that differs. Else it says why (S3.17 T7): the cut, what ended it otherwise, then
 * the fixture's log's last lines and the run's journal — what the rehearsal and its seats said — so that a failing spec's
 * message, which CI prints whole, holds them.
 */
fun Carried.cut(cut: Int, between: Carried.() -> String? = { null }, otherwise: Carried.() -> String? = { end().takeUnless { it == UNCUT_END } }): String {
    val ending = runCatching {
        when {
            play(cutAfter = cut) != null -> "the cut run did not stop after its step — ${stopped()}"
            else -> between() ?: if (play() != true) stopped() else otherwise()
        }
    }.getOrElse { it.message ?: it.toString() }
    return "after step $cut: " + (ending?.let { it + why() } ?: "same end")
}

/** The fixture's log's last lines, told, and the journal's — what a cut that ends otherwise shows (S3.17 T7). */
private fun Carried.why(): String =
    "\nthe log's last lines:\n" + runCatching { lines().takeLast(LOG_TAIL).joinToString("\n") { "  " + told(it) } }.getOrElse { "  the log cannot be read: $it" } +
        "\nthe journal:\n" + said.takeLast(JOURNAL_TAIL).joinToString("\n") { "  $it" }

/** How many of the log's last lines, and of the journal's, a cut that ends otherwise shows. */
private const val LOG_TAIL = 20
private const val JOURNAL_TAIL = 40

/** How the uncut walk ends on the office (S3.16): [end]'s words for it. */
const val UNCUT_END = "exited; coder-1 retired, reviewer-1 retired; in use 0; each of the walk's messages once"
