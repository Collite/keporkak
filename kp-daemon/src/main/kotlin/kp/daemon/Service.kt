package kp.daemon

import kp.daemon.seats.Agent
import kp.daemon.seats.ClaudeAgent
import kp.daemon.seats.Panes
import kp.daemon.seats.PoolFacts
import kp.daemon.seats.Roots
import kp.daemon.seats.Seated
import kp.daemon.seats.Seats
import kp.driver.claude.ClaudeAdapter
import kp.driver.home.CompiledAnswerer
import kp.mailroom.Clock
import kp.mailroom.Operations
import kp.ops.GitHubApps
import java.net.URI
import java.nio.file.Path

/**
 * The office's daemon (S2.4 T8): the mailroom on the project's log, the seats in front of the driver — the Claude
 * adapter `just adapter` installed under the checkout's `office/adapter` — the seat API on `listen.mcp`, the watch every
 * `watch.every`, and the panes. Its world is `kp-facts` over the project checkout it runs on and the office's main
 * checkouts, with the fold (S3.1, [ProjectWorld]), and GitHub read as `kp-merger` (S3.2, [GitHubWorld]) — both handed
 * the fold before the start carries any judgement again, and a view's ask writing no journal line (S3.8, Amendment 34);
 * beside it, Bora's presence. The seats perform `token.mint` and answer a seat's ask for a GitHub token as its role's
 * App (S3.7, Amendment 35); and the pool's facts and the budgets' are the seats' and the pool's (S3.13, [PoolFacts]). It acts on GitHub as `kp-merger` — `git.merge`, `pr.close`, `issue.file` (S3.9,
 * [GitHubOperations]), handed the fold as the world is. Its other performers (S3.3, [OfficeOperations]) make and remove
 * a stage's worktree, rebuild the register and commit and push the project, outside the mailroom's lock (Amendment 36);
 * they end `notify.bora` at once — the inbox is the notification, and `kp inbox --follow` raises it — and every other
 * operation that is not a seat's `failed`, saying no performer exists for it yet.
 *
 * S4.0: what `kp-daemon run` starts, made here so that a spec starts the same on the fixture office — the agent its
 * seats run, GitHub's REST root, the clock, the panes, who is at the socket's other end and where the journal goes are
 * the caller's; the service gives the office's own. A fixture's [hold] is told what the office performs ([Seated.Hold]).
 * S4.18: [end] is how the process ends when the log's writer is spent ([Daemon.spent]) — a fixture's never ends its JVM.
 */
object Service {
    /** The service as it runs: its daemon, and the seats it drives. Closing it stops the daemon cleanly. */
    class Running(val daemon: Daemon, val seated: Seated) : AutoCloseable {
        val office: Office get() = daemon.office

        override fun close() = daemon.close()
    }

    fun start(
        root: Path, office: String, project: Path, socket: Path, listening: String? = null,
        agent: Agent = ClaudeAgent(root.resolve("office/adapter")), api: URI = GitHubApps.GITHUB, clock: Clock = serviceClock,
        panes: Panes = Panes(say = Journal::say), peers: PeerReader = SoPeerCred, say: (String) -> Unit = Journal::say, hold: Seated.Hold? = null,
        end: (Int) -> Unit = { Runtime.getRuntime().halt(it) },
        /**
         * S4.26 (Amendment 104): the office's own install — the checkout the daemon reads its rules from and the data home
         * `scripts/install.py` installs it under — the one reading the facts and performers of the office's chores take.
         */
        own: kp.facts.OwnInstall = kp.facts.OwnInstall.of(root),
        /** S4.26: the environment the office's chores run in — the grab, the build, the swap's `systemctl` — the process's own. */
        environment: Map<String, String> = System.getenv(),
        /** S4.26: how long `office.swap` waits for nothing in flight — an hour; a fixture's shorter. */
        swapWait: java.time.Duration = kp.ops.OfficeSwap.WAIT,
        /**
         * S4.31: the git the office's performers run; null — the office's own, which judges a repository's address against the
         * pool's (Amendment 113). A fixture whose repositories' remotes are folders hands one that judges their keys alone.
         */
        git: kp.ops.GitCommand? = null,
        /**
         * S4.4: where the board listens — `listen.board` of the office, unless a spec gives its own: here, or as [BOARD_LISTEN] in
         * [environment] (a launched daemon's, which `kp-daemon run` has no option for). Unset on an office.
         */
        board: String? = null,
        /** S4.4: told on the board's thread as each run begins — a spec holds a run there. */
        boardRunning: () -> Unit = {},
    ): Running {
        // S4.27 T3 (Amendment 106): one journal line a phase of the start, with its seconds — for the people who read the journal.
        val phases = StartPhases(say)
        // S4.27 T7: while the daemon starts, `kp` is told that the office is starting and since when, not that no daemon answers.
        val starting = Starting.open(office, socket, peers, clock)
        val performers = OfficeOperations(root, office, project, git = git, api = api, say = say, own = own, socket = socket, environment = environment, swapWait = swapWait)
        // S4.27 (#150): how the daemon ends once office.swap has started the helper's unit — given before the start, so that a
        // swap performed while the start is under way waits for it, and then ends the daemon as any other.
        val swapEnding = SwapEnding(end).also { performers.ending = it::ask }
        // S4.26 (Amendment 104): the one result a start writes for an operation it did not perform, `office.swap`'s, is the
        // office's performers' to tell — through GitHub's operations by delegation (S4.27, #151).
        val github = GitHubOperations.of(office, performers, api, own = own.checkout)
        val operations: Operations = github
        val (rules, loaded) = InForceRules.of(RuleFiles(root).read())
        val entry = rules?.ruleSet?.pool?.offices?.get(office)
            ?: throw starting.closed(Refused(if (rules == null) "the rules are not valid:\n" + loaded.problems.joinToString("\n") else "pool/offices.yaml names no office '$office'"))
        val roots = Roots.of(entry.roots)
        val listen = listening ?: entry.listen["mcp"] ?: throw starting.closed(Refused("pool/offices.yaml gives office '$office' no listen.mcp"))
        val pool = PoolFacts(office, say)
        // S4.1: the live target's facts, read with the office's qa.kubeconfig and its live target's context (Amendment 85).
        val world = ServiceWorld(ProjectWorld.of(checkNotNull(rules), office, project, own = own, say = say), GitHubWorld.of(office, project, api, root = root), pool, LiveWorld.of(office, say = say))
        var driving: Seats? = null
        val seated = try { phases.timed("the log read, the rules in force, the seats' API open") { Seated.start(office, project, root, world, operations, clock, listen,
            folded = { folded -> world.reading(folded); pool.reading(folded, driving); github.reading(folded); performers.reading(folded) }, hold = hold,
            journal = say) { starting ->
            Seats(root, office, project, roots, agent, clock, panes, say, starting, github = api, opened = { seat, office -> hold?.opened(seat, office) },
                reseated = { seat, office -> hold?.reseated(seat, office) }) { listener, time ->
                ClaudeAdapter.driver(roots.secrets.resolve("claude-token"), roots.seats, time, CompiledAnswerer(roots.seats), listener)
            }.also { driving = it }
        } } } catch (error: Exception) {
            throw starting.closed(error)
        }
        say(world.project.reads)
        // S4.26 (Amendment 104): a start that recorded a swap's result pushes the project once, beside the start.
        Thread({ performers.pushRecorded() }, "kp-swap-push").apply { isDaemon = true }.start()
        try {
            // The four facts reported when they change (Amendment 45): once each as they read at the start, then as they change.
            val reports = Reports(seated.office, world.project, pool, journal = say, quiet = { stage -> driving?.quiet(stage) },
                github = { fact, stage -> world.github.observation(fact, stage) }).also { seated.office.reports = it }
            phases.timed("the facts first read") { reports.started() }
            // Each seat the log holds live is re-seated from here, its own line with its seconds as it ends ([Seats]).
            phases.timed("the seats the log holds live reported gone, their re-seats asked") { seated.start() }
            phases.timed("plan.proposable and office.install_owed first read") { reports.seated() }
            // The office's project follows its origin (Amendment 73): no rule asks it, and no message is sent. S4.27 (Amendment
            // 106): after it, on an office that keeps runs, the project is pushed when Bora has been asked.
            seated.follow { performers.follow(); performers.pushAsked() }
        } catch (error: Exception) {
            seated.close()
            seated.office.close()
            throw starting.closed(error)
        }
        say("seats: the seat API listens on ${seated.listen}; seats' homes under ${roots.seats}")
        starting.close()
        val transcripts = roots.seats.resolve("_transcripts")
        // S4.4 T6, T7 (Amendment 117): the board — its runs and its listener — never what the office stands on: whatever of it
        // fails says one line and leaves the start as it was. It is closed before the seats, as what runs beside the mailroom.
        val shown = boardOf(seated.office, world.view, transcripts, own.keporkak.resolve("board"), board ?: environment[BOARD_LISTEN] ?: entry.listen["board"], say, boardRunning,
            bound = { seat -> driving?.binding(seat)?.let { it.model to it.effort } }, reports = { driving?.reports().orEmpty() })
        val daemon = phases.timed("the socket open") { Daemon.start(seated.office, world.view, socket, peers, beside = shown + listOf(seated), say = say, transcripts = transcripts, end = end,
            own = own, environment = environment) }
        phases.done()
        return Running(daemon, seated).also(swapEnding::started)
    }

    /**
     * The office's board (S4.4 T6, T7): its runs on their own thread into [folder], and its listener on [listen]. A listener that
     * cannot open — an address refused, its port taken — says one line, and the board is not served; `kp status` says so.
     * Nothing of it throws out of the start. What is open is returned, to be closed with the daemon.
     */
    internal fun boardOf(
        office: Office, world: kp.mailroom.FactSource, transcripts: Path, folder: Path, listen: String?, say: (String) -> Unit, running: () -> Unit,
        bound: (String) -> Pair<String, String>?, reports: () -> List<kp.facts.VendorReport>,
    ): List<AutoCloseable> {
        val runs = try {
            Board(office, folder, world, transcripts, say, bound, reports, running).start()
        } catch (error: Exception) {
            say("board: not written — ${error.javaClass.simpleName}: ${error.message ?: "no message"}")
            null
        }
        val server = when (listen) {
            null -> null.also { "not served — pool/offices.yaml gives office ${office.name} no listen.board".let { Boards.say(office, it); say("board: $it") } }
            else -> try {
                BoardServer.start(listen, folder).also { served ->
                    Boards.say(office, "served on ${served.address.hostString}:${served.address.port}, from $folder")
                    say("board: served on ${served.address.hostString}:${served.address.port}, from $folder")
                }
            } catch (error: Exception) {
                val why = "not served — $listen: ${error.javaClass.simpleName}: ${error.message ?: "no message"}"
                Boards.say(office, why)
                say("board: $why; the office goes on without it")
                null
            }
        }
        return listOfNotNull(server, runs)
    }

    /**
     * The control socket while the daemon starts (S4.27 T7; contracts.md §6, §7 "For S4.27", Amendment 106): every command is
     * answered that the office is starting and since when — `kp status`, `kp inbox` and any other — and none is taken; the
     * exit is [NOT_YET], as `kp`'s own when no daemon answers. It is closed before the daemon opens its own on the same path
     * ([Daemon.start]), and when the start fails. A socket another daemon answers on is not taken: the start goes on, and the
     * daemon's own open refuses it, as before.
     */
    internal class Starting private constructor(private val socket: ControlSocket?) : AutoCloseable {
        override fun close() {
            socket?.close()
        }

        /** [error], once this is closed: what a start that fails throws. */
        fun <E : Throwable> closed(error: E): E = error.also { runCatching(::close) }

        companion object {
            /** `kp`'s exit when no daemon answers (scripts/kp): the office does not answer yet. */
            const val NOT_YET = 4

            fun open(office: String, path: Path, peers: PeerReader, clock: Clock): Starting {
                val since = clock.now()
                val answer = Commands { _, _, out -> out.line("kp: the office $office is starting, since $since — ask again in a moment"); NOT_YET }
                return Starting(runCatching { ControlSocket.open(path, peers, answer) }.getOrNull())
            }
        }
    }

    /**
     * A start's journal (S4.27 T3; contracts.md §7 "For S4.27", Amendment 106): one line a phase, `start: <phase> in <s> s`, and
     * the whole start's last. No fact holds a phase's time, and no rule reads one.
     */
    internal class StartPhases(private val say: (String) -> Unit) {
        private val began = Journal.mark()

        fun <T> timed(phase: String, act: () -> T): T {
            val from = Journal.mark()
            return act().also { say("start: $phase in ${Journal.took(from)} s") }
        }

        fun done() = say("start: up in ${Journal.took(began)} s")
    }

    /**
     * How the daemon ends once `office.swap` has started the helper's unit (S4.26, Amendment 104): clean, on a thread of its own —
     * the swap's performer is one of the operations a close waits for — and once. S4.27 (#150): asked before the daemon's start
     * has returned ([started]), it waits for the start, and then ends the daemon as any other; asked after, at once.
     */
    class SwapEnding(private val end: (Int) -> Unit) {
        private var running: AutoCloseable? = null
        private var asked = false
        private var ending = false

        /** The swap's performer asks the daemon to end. */
        fun ask() = synchronized(this) { asked = true; now() }?.let(::ended) ?: Unit

        /** The daemon's start has returned [running]. */
        fun started(running: AutoCloseable) = synchronized(this) { this.running = running; now() }?.let(::ended) ?: Unit

        /** Under the lock: what is to end now — once asked and started, the first time. */
        private fun now(): AutoCloseable? = running?.takeIf { asked && !ending }?.also { ending = true }

        private fun ended(running: AutoCloseable) {
            Thread({ running.close(); end(0) }, "kp-swap-end").start()
        }
    }

    /** What keeps the service from starting on the office as it is: the rules, or the office's entry in them. */
    class Refused(message: String) : RuntimeException(message)

    /** S4.4 (B1 of review-073): the board's address a launched spec's daemon is given — a port the system gives, never the office's. */
    const val BOARD_LISTEN = "KP_BOARD_LISTEN"
}
