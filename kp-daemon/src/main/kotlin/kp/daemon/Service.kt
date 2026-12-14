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
    ): Running {
        val performers = OfficeOperations(root, office, project, api = api, say = say, own = own, socket = socket, environment = environment, swapWait = swapWait)
        val github = GitHubOperations.of(office, performers, api)
        // S4.26 (Amendment 104): the one result a start writes for an operation it did not perform, `office.swap`'s, is the
        // office's performers' to tell; GitHub's operations tell none.
        val operations: Operations = object : Operations by github {
            override fun ended(request: kp.mailroom.OperationRequest): kp.mailroom.OperationResult? = performers.ended(request)
        }
        val (rules, loaded) = InForceRules.of(RuleFiles(root).read())
        val entry = rules?.ruleSet?.pool?.offices?.get(office)
            ?: throw Refused(if (rules == null) "the rules are not valid:\n" + loaded.problems.joinToString("\n") else "pool/offices.yaml names no office '$office'")
        val roots = Roots.of(entry.roots)
        val listen = listening ?: entry.listen["mcp"] ?: throw Refused("pool/offices.yaml gives office '$office' no listen.mcp")
        val pool = PoolFacts(office, say)
        // S4.1: the live target's facts, read with the office's qa.kubeconfig and its live target's context (Amendment 85).
        val world = ServiceWorld(ProjectWorld.of(checkNotNull(rules), office, project, own = own), GitHubWorld.of(office, project, api), pool, LiveWorld.of(office, say = say))
        var driving: Seats? = null
        val seated = Seated.start(office, project, root, world, operations, clock, listen,
            folded = { folded -> world.reading(folded); pool.reading(folded, driving); github.reading(folded); performers.reading(folded) }, hold = hold,
            journal = say) { starting ->
            Seats(root, office, project, roots, agent, clock, panes, say, starting, github = api, opened = { seat, office -> hold?.opened(seat, office) },
                reseated = { seat, office -> hold?.reseated(seat, office) }) { listener, time ->
                ClaudeAdapter.driver(roots.secrets.resolve("claude-token"), roots.seats, time, CompiledAnswerer(roots.seats), listener)
            }.also { driving = it }
        }
        say(world.project.reads)
        // S4.26 (Amendment 104): a start that recorded a swap's result pushes the project once, beside the start.
        Thread({ performers.pushRecorded() }, "kp-swap-push").apply { isDaemon = true }.start()
        try {
            // The four facts reported when they change (Amendment 45): once each as they read at the start, then as they change.
            val reports = Reports(seated.office, world.project, pool, journal = say, quiet = { stage -> driving?.quiet(stage) }).also { seated.office.reports = it }
            reports.started()
            seated.start()
            reports.seated()
            // The office's project follows its origin (Amendment 73): no rule asks it, and no message is sent.
            seated.follow { performers.follow() }
        } catch (error: Exception) {
            seated.close()
            seated.office.close()
            throw error
        }
        say("seats: the seat API listens on ${seated.listen}; seats' homes under ${roots.seats}")
        return Running(Daemon.start(seated.office, world.view, socket, peers, beside = listOf(seated), say = say, transcripts = roots.seats.resolve("_transcripts"), end = end), seated).also { running ->
            // S4.26 (Amendment 104): once office.swap has started the helper's unit, the daemon ends clean — on a thread of its
            // own, for the swap's performer is one of the operations a close waits for.
            performers.ending = { Thread({ running.close(); end(0) }, "kp-swap-end").start() }
        }
    }

    /** What keeps the service from starting on the office as it is: the rules, or the office's entry in them. */
    class Refused(message: String) : RuntimeException(message)
}
