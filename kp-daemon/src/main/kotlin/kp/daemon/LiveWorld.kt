package kp.daemon

import kp.daemon.seats.Seats
import kp.engine.Datum
import kp.engine.FactRef
import kotlinx.serialization.json.JsonPrimitive
import kp.daemon.seats.Roots
import kp.facts.ClusterTool
import kp.facts.LiveFacts
import kp.facts.LiveTarget
import kp.facts.Observation
import kp.facts.Rollout
import kp.facts.RolloutAnswer
import kp.mailroom.FactSource
import kp.model.Envelope
import kp.model.Op
import kp.ops.Behind
import kp.ops.DetachedWorktree
import kp.ops.GitCommand
import kp.ops.Recipe
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * The live target's facts for the service (contracts.md §4.4, §2.2 "For S4.1", Amendment 85; S4.1 T5): `live.namespace_absent`
 * read through one reader of the target ([LiveTarget]) — the cluster tool asked with the office's `qa.kubeconfig` and its
 * live target's name as the context — and `live.rollout_complete` (S4.2, Amendment 99) read through [Rollout]: the last
 * `gitops.roll` with the pin that ended `ok` on the target's GitOps repository, from the log — none, false, and nothing is
 * run — then that repository's `just verify-deploy <target> <pin>` through the one runner ([Recipe]), in a detached worktree at
 * that roll's commit, `<roots.worktrees>/<repository>-<the stage's worktree name>-rollout`, removed on every path, with the way
 * to the target a live fact has — `KUBECONFIG` the office's `qa.kubeconfig`, `KP_LIVE_TARGET` the target — and within a live
 * fact's [limit]; one an interrupted reading left is removed by the next. The office's entry is the pool's in
 * force, read at each ask; nothing is kept from one ask for the next. The target is the office's only live target; an
 * office with none or several, or with no `qa.kubeconfig`, answers unknown, as does a target that cannot be asked — never
 * true or false. The cluster tool is the first on the office's `seat_path`, then on the daemon's own [path]: the one a QA
 * seat runs. The daemon reads no kubeconfig: it hands its path to the tool. A parameter the rules leave out is the
 * message's stage. An unknown fact is answered null and its reason goes to the journal.
 */
class LiveWorld private constructor(
    private val office: String,
    private val path: String?,
    private val say: (String) -> Unit,
    /** The reader of a target, by the tool found, the kubeconfig and the context: the cluster tool, but in a spec of the reader's own. */
    private val reader: (Path?, Path, String) -> LiveTarget,
    private val git: GitCommand,
    private val environment: Map<String, String>,
    /** How long a rollout's recipe may run: a live fact's limit. */
    private val limit: Duration,
) : FactSource {
    @Volatile private var pool: () -> kp.rules.Pool? = { null }
    @Volatile private var log: () -> List<Envelope> = { emptyList() }

    /** Reads the pool of [office]'s rules in force, and its log as it counts, from now on: until then, every live fact is unknown. */
    fun reading(office: Office) = reading({ office.rules.ruleSet.pool }, { office.counted() })

    /** Reads the pool [pool] hands over from now on. */
    fun reading(pool: () -> kp.rules.Pool?) {
        this.pool = pool
    }

    /** Reads the pool [pool] hands over from now on, and the log's lines as [log] hands them. */
    fun reading(pool: () -> kp.rules.Pool?, log: () -> List<Envelope>) {
        this.pool = pool
        this.log = log
    }

    override fun observe(fact: FactRef, stage: String?): Datum? = read(fact, stage).value

    /** KP S6.7 T1: the answer, and when it is unknown, why — what the journal says too. */
    override fun read(fact: FactRef, stage: String?): kp.engine.FactAnswer = when (val answer = observation(fact, stage)) {
        null -> kp.engine.FactAnswer(null)
        is Observation.Value -> kp.engine.FactAnswer(Datum.of(answer.value))
        is Observation.Unknown -> kp.engine.FactAnswer(null, answer.missing).also { say("facts: $fact for ${stage ?: "no stage"} is unknown — ${answer.missing}") }
    }

    /** A view's ask — `kp inbox`: the same answer, and no journal line (Amendment 34). */
    val view: FactSource = FactSource { fact, stage -> (observation(fact, stage) as? Observation.Value)?.let { Datum.of(it.value) } }

    /** [fact]'s answer for a judgement about [stage], with its evidence: a value, or unknown and why; null when the fact is not the live target's. */
    fun observation(fact: FactRef, stage: String?): Observation? {
        if (fact.name !in LiveFacts.ANSWERED) return null
        val params: Map<String, Any> = fact.params.mapNotNull { (name, value) -> (value as? Datum.Text)?.let { name to it.value } }.toMap()
            .let { given -> if (given.keys.none { it in setOf(NAME, STAGE) } && stage != null) given + (STAGE to stage) else given }
        if (fact.name == LiveFacts.ROLLOUT_COMPLETE) {
            val entry = pool()?.offices?.get(office) ?: return Observation.Unknown("the daemon has not read the pool's office '$office' yet")
            return LiveFacts(LiveTarget { error("not asked") }, rollout(entry, params[STAGE] as? String)).observe(fact.name, params)
        }
        if (fact.name != LiveFacts.NAMESPACE_ABSENT) return LiveFacts(LiveTarget { error("not asked") }).observe(fact.name, params)
        val entry = pool()?.offices?.get(office) ?: return Observation.Unknown("the daemon has not read the pool's office '$office' yet")
        val kubeconfig = entry.qaKubeconfig ?: return Observation.Unknown("pool/offices.yaml gives office '$office' no qa.kubeconfig")
        val target = entry.liveTargets.singleOrNull()
            ?: return Observation.Unknown("office '$office' names ${entry.liveTargets.size} live targets: which one is asked would be a guess")
        val tool = (entry.seatPath.map(Seats::home) + path.orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() }.map { Path.of(it) })
            .map { it.resolve(TOOL) }.firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
        return try {
            LiveFacts(reader(tool, Seats.home(kubeconfig), target)).observe(fact.name, params)
        } catch (error: Exception) {
            Observation.Unknown(error.toString())
        }
    }

    /** The reader of a rollout on [entry]'s GitOps repositories, for a judgement about [stage] (Amendment 99). */
    private fun rollout(entry: kp.rules.Office, stage: String?): Rollout = Rollout { target, pin ->
        val named = entry.gitops[target] ?: return@Rollout RolloutAnswer.Failed("pool/offices.yaml names no gitops entry for the live target $target of office $office")
        val commit = lastRoll(log(), target, pin, named.repo)
            ?: return@Rollout RolloutAnswer.NotComplete("no gitops.roll of $pin on $target ended ok in ${named.repo}: nothing was rolled, and the target is not asked")
        val main = entry.repos[named.repo]?.let(Seats::home) ?: return@Rollout RolloutAnswer.Failed("the office holds no repository '${named.repo}'")
        val name = stage?.let(Seats::worktree) ?: ROLLOUT
        val worktree = DetachedWorktree(git, main, Roots.of(entry.roots).worktrees.resolve("${named.repo}-$name-$ROLLOUT"))
        worktree.removed()?.let { return@Rollout RolloutAnswer.Failed("the worktree an interrupted reading left could not be removed: $it") }
        worktree.add(commit)?.let { return@Rollout RolloutAnswer.Failed("the worktree at the roll's commit $commit could not be made: $it") }
        try {
            val given = listOfNotNull(entry.qaKubeconfig?.let { KUBECONFIG to Seats.home(it).toString() }, LIVE_TARGET to target).toMap()
            val handed = Behind(checkout = main, handed = listOfNotNull(entry.qaKubeconfig?.let(Seats::home)))
            val ran = Recipe(environment, fenceOf(entry, environment)).run(worktree.path, listOf(VERIFY_DEPLOY, target, pin), entry.seatPath.map(Seats::home), limit, given, behind = handed)
            ran.refused?.let { return@Rollout RolloutAnswer.Failed("just $VERIFY_DEPLOY $target $pin at ${commit.take(12)} of ${named.repo} was not run: $it") }
            RolloutAnswer.of(ran.exit, "just $VERIFY_DEPLOY $target $pin at ${commit.take(12)} of ${named.repo}", ran.last)
        } finally {
            worktree.removed()?.let { say("facts: the rollout's worktree ${worktree.path} could not be removed: $it — the next reading removes it") }
        }
    }

    companion object {
        private const val ROLLOUT = "rollout"
        /** The GitOps repository's own recipe the fact runs, `just verify-deploy` (Amendment 99): the repository's word. */
        private const val VERIFY_DEPLOY = "verify-deploy"
        private const val KUBECONFIG = "KUBECONFIG"
        private const val LIVE_TARGET = "KP_LIVE_TARGET"
        private const val NAME = "name"
        private const val STAGE = "stage"
        /** The cluster tool's name on a path. */
        private const val TOOL = "kube" + "ctl"

        /** The live world of [office], its cluster tool looked up on its `seat_path`, then on [path]; [say] is the journal. */
        fun of(office: String, path: String? = System.getenv("PATH"), say: (String) -> Unit = Journal::say, git: GitCommand = GitCommand(),
               environment: Map<String, String> = System.getenv(), limit: Duration = ClusterTool.LIMIT,
               reader: (Path?, Path, String) -> LiveTarget = { tool, kubeconfig, context -> ClusterTool(tool, kubeconfig, context) }): LiveWorld =
            LiveWorld(office, path, say, reader, git, environment, limit)
    }
}

/**
 * The commit of the last `gitops.roll` that ended `ok` rolling [pin] on [target] in the GitOps repository [repository], from the
 * log's lines as they count, [counted] (Amendment 99) — whatever the stage; null when none did. The roll's own result names
 * them: what a roll pushed is read back, as [lastOk] reads a merge's `sha`.
 */
internal fun lastRoll(counted: List<Envelope>, target: String, pin: String, repository: String): String? =
    counted.filterIsInstance<Op>().lastOrNull { op ->
        op.op == "gitops.roll" && op.phase == "ok" && text(op, "target") == target && text(op, "pin") == pin && text(op, "repository") == repository
    }?.let { text(it, "sha") }

private fun text(op: Op, field: String): String? = (op.result?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content
