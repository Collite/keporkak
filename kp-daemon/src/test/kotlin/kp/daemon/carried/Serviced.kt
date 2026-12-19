package kp.daemon.carried

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kp.daemon.MovingClock
import kp.daemon.Ran
import kp.daemon.Service
import kp.daemon.SimulatedPeers
import kp.daemon.checkout
import kp.driver.Answer
import kp.driver.PermissionRequest
import kp.driver.home.CompiledAnswerer
import kp.daemon.seats.FakeAgents
import kp.daemon.seats.Panes
import kp.engine.State
import kp.facts.OwnInstall
import kp.model.Envelope
import kp.model.Message
import kp.model.SeatId
import kp.seatapi.Binding
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * S4.0's seam (T1): S3.5's fixture office ([FixtureOffice]) started as the service starts — `just run`: [Service] behind
 * the real mailroom, seat API, driver, facts and operations, the fixture's remotes and local GitHub the world — with S2.1's
 * fake agent as every seat: the office's standing seats and the stage's, each following its script, by default
 * [FakeScripts]' ([given] replaces one by its seat). No line of the log is sent by a script. Bora is at the command line
 * on a thread of his own: he approves each assignment-proposal his inbox holds, with `sudo kp approve <ticket>`; what
 * else he types, a spec types itself ([kp]). [start] is `just run`, [stop] `just stop`; started again on the same
 * office, it is the service started again. A spec's [hold] is told what the office performs before it begins.
 */
class Serviced(
    val office: FixtureOffice = FixtureOffice(standing = true),
    given: Map<String, String> = emptyMap(),
    private val hold: kp.daemon.seats.Seated.Hold? = null,
    /**
     * S4.26: the office's own install — by default the fixture's rules folder and a data home under the fixture's folder: no
     * spec reads or writes the machine's `~/.local/share/keporkak` — the environment the office's chores run in, and how long
     * a swap waits.
     */
    val own: OwnInstall = OwnInstall(office.root, office.folder.resolve("data")),
    private val environment: Map<String, String> = System.getenv(),
    private val swapWait: java.time.Duration = kp.ops.OfficeSwap.WAIT,
    /** S4.27 T7: told each line the service says, on the thread that says it, once it is in [said] — a spec may hold the start there. */
    private val heard: (String) -> Unit = {},
) : AutoCloseable {
    val clock = MovingClock()
    val peers = SimulatedPeers()
    /** What the service said in its journal, every start's. */
    val said = CopyOnWriteArrayList<String>()
    val markers: Path = office.folder.resolve("markers").createDirectories()
    val agents = FakeAgents(System.getProperty("kp.driver.fake.classpath"), office.folder.resolve("fake"))
    /**
     * Each seat's script: the standing seats', the coder's and the reviewer's — as the spec gives them, else [FakeScripts]'
     * default, made only for a seat the spec gives none: a default's work script would overwrite the given one's.
     */
    val scripts: Map<String, String> = (STANDING.map { it.first } + listOf("coder-1", "reviewer-1")).associateWith { seat ->
        given[seat] ?: when (seat) {
            "pool-1" -> FakeScripts.pool(office, markers)
            "teamlead-1" -> FakeScripts.teamlead(office, markers)
            "principal-1" -> FakeScripts.principal(office, markers)
            "coder-1" -> FakeScripts.coder(office, markers)
            else -> FakeScripts.reviewer(office, markers, records = true)
        }
    } + given
    @Volatile var running: Service.Running? = null
        private set
    @Volatile private var closed = false

    /** `just run`: the service started on the fixture office, its seats the fake agents. */
    fun start(): Service.Running {
        check(running == null) { "the service runs already" }
        scripts.forEach { (seat, text) ->
            val script = Json.parseToJsonElement(text) as JsonObject
            val defaults = mapOf("probe" to JsonPrimitive(true), "efforts" to Json.parseToJsonElement("""["low", "medium", "high", "xhigh", "max"]"""))
            agents.folder.createDirectories().resolve("$seat.json").writeText(JsonObject(defaults + script + ("record" to JsonPrimitive(agents.record(seat).toString()))).toString())
        }
        return Service.start(office.root, FIXTURE_OFFICE, office.project, office.socket, agent = agents, api = office.apps.api, clock = clock,
            panes = Panes(office.tmux.toString(), "kp-serviced") { said += it }, peers = peers, say = { said += it; heard(it) }, hold = hold,
            // S4.18 T4: a service whose log's writer is spent ends its process; the fixture's ends, never the JVM that runs it.
            end = { code -> said += "the service ended, exit $code" }, own = own, environment = environment, swapWait = swapWait,
            // S4.31: the fixture's repositories' remotes are folders, not the pool's GitHub addresses — their keys are judged, not
            // their address (TheDaemonsGitObeysNoSeatSpec and OperationsOnTheOfficeSpec's launched daemon judge that).
            git = kp.ops.GitCommand())
            .also { running = it; bora(it) }
    }

    /** S4.26: the service ended by itself — `office.swap` started the helper's unit: it is not running, and nothing more is closed. */
    fun ended() {
        running = null
    }

    /** `just stop`: the service stopped cleanly; its seats die with it. */
    fun stop() {
        running?.close()
        running = null
    }

    /** Bora at the command line, on a thread of his own: each assignment-proposal his inbox holds, `sudo kp approve <ticket>`. */
    private fun bora(service: Service.Running) {
        Thread.ofPlatform().daemon(true).name("kp-serviced-bora").start {
            val approved = HashSet<Long>()
            while (!closed && running === service) {
                runCatching {
                    val state = service.office.state
                    state.openTickets().filter { (ticket, item) -> ticket !in approved && state.delivered[item.item]?.kind == "assignment-proposal" }.keys.forEach { ticket ->
                        approved += ticket
                        kp("approve", ticket.toString(), root = true)
                    }
                }
                Thread.sleep(LOOK_MILLIS)
            }
        }
    }

    /** `scripts/kp` with [args] on the service's socket; with [root], as `sudo kp …`, simulated. */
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

    /** The office's log, folded. */
    fun fold(): State = kp.engine.fold(lines())

    /** The messages of the log, in order. */
    fun messages(): List<Message> = lines().filterIsInstance<Message>()

    /** What [seat]'s session is bound with while the service holds it: role, stage, model and effort. */
    fun binding(seat: String): Binding? = running?.seated?.seats?.binding(seat)

    /** Waits until [done] holds, at most [seconds]; it fails saying [what] and the log's last lines and the journal's. */
    fun until(what: String, seconds: Long = 120, done: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000
        while (!done()) {
            followTheirRenders()
            check(System.nanoTime() < end) { "$what did not happen in ${seconds}s" + why() }
            Thread.sleep(LOOK_MILLIS)
        }
        followTheirRenders()
    }

    /** The log's last lines, told, and the journal's: what a spec that waited in vain shows. */
    fun why(): String =
        "\nthe log's last lines:\n" + runCatching { lines().takeLast(LOG_TAIL).joinToString("\n") { "  " + told(it) } }.getOrElse { "  the log cannot be read: $it" } +
            "\nthe journal:\n" + said.takeLast(JOURNAL_TAIL).joinToString("\n") { "  $it" }

    /** A line of the log, told as a reader of the hand-off would: what it is and what it is about. */
    fun told(entry: Envelope): String = "seq ${entry.seq} " + when (entry) {
        is Message -> "${entry.kind} ${entry.id.value} ${entry.from.value}→${entry.to.value} (${entry.by})" + (entry.stage?.let { " about ${it.value}" } ?: "") + (entry.re?.let { " re ${it.value}" } ?: "")
        is kp.model.Op -> "${entry.op} ${entry.phase} for ${entry.cause}" + (entry.reason?.let { " — $it" } ?: "")
        is kp.model.Delivered -> "delivered ${entry.id} to ${entry.to}" + (entry.woke?.let { " woke $it" } ?: "")
        is kp.model.Refused -> "refused ${entry.id}" + (entry.json["rule"]?.let { " by $it" } ?: "") + (entry.json["failed"]?.let { " — failed $it" } ?: "")
        is kp.model.Transition -> "transition ${entry.machine} ${entry.subject} ${entry.from}→${entry.to}" + (entry.rule?.let { " ($it)" } ?: "")
        is kp.model.Fact -> "fact ${entry.fact} ${entry.subject} = ${entry.value}"
        else -> entry.json["event"]?.toString() ?: "record"
    }

    /** What the office's renders name (S4.9 T3): made from its rules once a spec first asks. */
    private val renders by lazy { Renders(office.root) }
    /** Whether the fixture has said already that a fake sent what its render does not name: it says it once. */
    @Volatile private var refusedOnce = false

    /** Each message of a seat on the log that its render does not name — the role, the kind and the argument (S4.9 T3). */
    fun refusedByTheirRenders(): List<String> = renders.refusals(messages())

    /**
     * The fixture refuses a fake's message its render does not name (S4.9 T3): the spec is red at once, naming each —
     * when it waits ([until]) or ends ([close]) — not at a timeout's end.
     */
    private fun followTheirRenders() {
        if (refusedOnce || !office.project.resolve("mail").toFile().exists()) return
        val refused = refusedByTheirRenders().ifEmpty { return }
        refusedOnce = true
        error("a fake seat sent what its render does not name:\n" + refused.joinToString("\n") { "  $it" })
    }

    /**
     * The messages of the run a seat did not send itself (S4.9 T4; review-045, #91 item 1): each by a script or a hand, and
     * each in a seat's name that its fake did not send. Each fake keeps the id of each message it sent: the standing seats'
     * program and the coder's and reviewer's shell sends under the seat's markers (`<seat>/sent`), and the fake agent, for
     * each `send` or `reply` step of a script, in its own record — the tool's answer, which names the id.
     */
    fun notSentByTheirSeats(): List<Message> {
        val sent = scripts.keys.associateWith { seat ->
            val kept = markers.resolve(seat).resolve("sent").toFile().takeIf { it.exists() }?.readLines().orEmpty()
            val called = agents.received(seat).filter { (it["event"] as? JsonPrimitive)?.content == "mcp" && (it["tool"] as? JsonPrimitive)?.content in setOf("send", "reply") }
                .mapNotNull { (it["result"] as? JsonPrimitive)?.content?.let { said -> ID.find(said)?.value } }
            (kept + called).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
        return messages().filter { message ->
            val by = message.by
            by.startsWith("script:") || by.startsWith("hand:") || sent[by.removePrefix("seat:")]?.let { ids -> message.id.value !in ids } == true
        }
    }

    /**
     * [notSentByTheirSeats] of the messages on the log now, each told, read once every turn that could have sent one has ended
     * (S4.16 T7): a seat's message is on the log before its fake marks it sent — the mark is made once the tool has answered,
     * in the same turn — so a turn in flight, the exit's TeamLead's among them, leaves a message of its own unmarked for a
     * moment (CI 47538578521: a session-request at seq 296). A message the spec or a script sent is never marked, and is told.
     */
    fun notSentByTheirSeatsOnceTheirTurnsEnded(): List<String> {
        val read = messages().map { it.id.value }.toSet()
        until("every turn that could have sent the messages read has ended") { scripts.keys.none { running?.seated?.seats?.busy(it) == true } }
        return notSentByTheirSeats().filter { it.id.value in read }.map(::told)
    }

    override fun close() {
        closed = true
        (hold as? Holding)?.release()
        runCatching { stop() }
        office.close()
        followTheirRenders()
    }

    private companion object {
        const val LOOK_MILLIS = 200L
        /** A message's id, as a tool's answer names it. */
        val ID = Regex("m-[a-z0-9]+-[0-9]+")
        const val LOG_TAIL = 30
        const val JOURNAL_TAIL = 40
    }
}

/**
 * What the packaging's two matchers say of [seat] writing [file] of the project (contracts.md §10, §11): the `deny` hook
 * with the seat's `permissions.json`, as Claude Code runs it before a call, and the driver's answerer, as it answers a
 * permission request — `allowed` when the hook says nothing and the answerer allows, `refused by <border>` when both deny
 * naming it; otherwise what each said. Moved here from S4.8's spec in S4.10, which asks it too.
 */
fun Serviced.asks(seat: String, file: String): String {
    val path = office.project.resolve(file).toString()
    val home = office.seats.resolve(seat)
    val call = buildJsonObject { put("tool_name", "Write"); put("tool_input", buildJsonObject { put("file_path", path); put("content", "x") }) }
    val hook = ProcessBuilder("/bin/sh", checkout.resolve("hooks/deny").toString(), home.resolve("permissions.json").toString()).redirectErrorStream(true).start().run {
        outputStream.use { it.write(call.toString().toByteArray()) }
        inputStream.bufferedReader().readText().also { check(waitFor(30, TimeUnit.SECONDS)) }
    }
    val answered = runBlocking {
        CompiledAnswerer(office.seats).explained(PermissionRequest(SeatId(seat), "write-1", "Write $file", "edit", call["tool_input"], emptyList(), name = "Write"))
    }
    val border = Regex("border ([a-z-]+)").find(hook)?.groupValues?.get(1)
    return when {
        hook.isBlank() && answered.answer == Answer.ALLOW -> "allowed"
        border != null && answered.answer == Answer.DENY && answered.because == "border $border" -> "refused by $border"
        else -> "the hook said '${hook.trim()}', the answerer ${answered.answer} (${answered.because})"
    }
}

/** The line `just facts` prints of [fact] — written with its parameters, as it prints them — for the carried stage, as the service reads the office now. */
fun Serviced.fact(fact: String): String {
    val rules = kp.daemon.InForceRules.of(kp.daemon.RuleFiles(office.root).read()).first!!
    return kp.daemon.StageFacts.lines(rules, FIXTURE_OFFICE, office.project, CARRIED, api = office.apps.api).single { it.startsWith("$fact ") }
}
