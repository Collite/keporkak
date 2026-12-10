package kp.daemon

import kp.daemon.seats.Seats
import kp.engine.Datum
import kp.engine.FactRef
import kp.facts.ClusterTool
import kp.facts.LiveFacts
import kp.facts.LiveTarget
import kp.facts.Observation
import kp.mailroom.FactSource
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The live target's facts for the service (contracts.md §4.4, §2.2 "For S4.1", Amendment 85; S4.1 T5): `live.namespace_absent`
 * read through one reader of the target ([LiveTarget]) — the cluster tool asked with the office's `qa.kubeconfig` and its
 * live target's name as the context — and `live.rollout_complete`, unknown until S4.2. The office's entry is the pool's in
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
) : FactSource {
    @Volatile private var pool: () -> kp.rules.Pool? = { null }

    /** Reads the pool of [office]'s rules in force from now on: until then, every live fact is unknown. */
    fun reading(office: Office) = reading { office.rules.ruleSet.pool }

    /** Reads the pool [pool] hands over from now on. */
    fun reading(pool: () -> kp.rules.Pool?) {
        this.pool = pool
    }

    override fun observe(fact: FactRef, stage: String?): Datum? = when (val answer = observation(fact, stage)) {
        null -> null
        is Observation.Value -> Datum.of(answer.value)
        is Observation.Unknown -> null.also { say("facts: $fact for ${stage ?: "no stage"} is unknown — ${answer.missing}") }
    }

    /** A view's ask — `kp inbox`: the same answer, and no journal line (Amendment 34). */
    val view: FactSource = FactSource { fact, stage -> (observation(fact, stage) as? Observation.Value)?.let { Datum.of(it.value) } }

    /** [fact]'s answer for a judgement about [stage], with its evidence: a value, or unknown and why; null when the fact is not the live target's. */
    fun observation(fact: FactRef, stage: String?): Observation? {
        if (fact.name !in LiveFacts.ANSWERED) return null
        val params: Map<String, Any> = fact.params.mapNotNull { (name, value) -> (value as? Datum.Text)?.let { name to it.value } }.toMap()
            .let { given -> if (given.keys.none { it in setOf(NAME, STAGE) } && stage != null) given + (STAGE to stage) else given }
        if (fact.name != LiveFacts.NAMESPACE_ABSENT) return LiveFacts { error("not asked") }.observe(fact.name, params)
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

    companion object {
        private const val NAME = "name"
        private const val STAGE = "stage"
        /** The cluster tool's name on a path. */
        private const val TOOL = "kube" + "ctl"

        /** The live world of [office], its cluster tool looked up on its `seat_path`, then on [path]; [say] is the journal. */
        fun of(office: String, path: String? = System.getenv("PATH"), say: (String) -> Unit = Journal::say,
               reader: (Path?, Path, String) -> LiveTarget = { tool, kubeconfig, context -> ClusterTool(tool, kubeconfig, context) }): LiveWorld =
            LiveWorld(office, path, say, reader)
    }
}
