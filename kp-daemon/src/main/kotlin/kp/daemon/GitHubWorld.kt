package kp.daemon

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kp.engine.Datum
import kp.engine.FactRef
import kp.engine.State
import kp.daemon.seats.Roots
import kp.daemon.seats.Seats
import kp.facts.Checkouts
import kp.facts.GitHub
import kp.facts.GitHubAccess
import kp.facts.GitHubFacts
import kp.facts.Handed
import kp.facts.MadeWorktree
import kp.facts.RecordedSections
import kp.facts.Observation
import kp.facts.StageState
import kp.facts.WhatTheLogKnows
import kp.mailroom.FactSource
import kp.model.Envelope
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import kp.model.Record
import kp.ops.App
import kp.ops.Asked
import kp.ops.GitHubApps
import kp.ops.Minted
import java.net.URI
import java.nio.file.Path

/**
 * GitHub's facts for the service (contracts.md §4.4, Amendment 33; S3.2): `kp-facts` reads the stage's pull request and
 * the check runs of a sha with a token `kp-ops` mints as `kp-merger`, narrowed to the stage's repository and to reading
 * (`contents`, `pull_requests`, `checks`: read), and with the name GitHub shows for the reviewer's App. The block
 * `github:`, the office's checkouts and its secrets folder are those of the rules in force, read at each ask; nothing is
 * kept from one ask for the next. A parameter the rules leave out is the message's stage's; the rules write `ci.state`'s
 * sha as `of:`. An unknown fact is answered null and its reason goes to the journal — never a token. [api] is GitHub's
 * REST root.
 */
class GitHubWorld private constructor(
    private val office: String,
    private val project: Path,
    private val api: URI,
    private val say: (String) -> Unit,
    /** The office's checkout of its own repository, whose profiles the pin facts read (S4.5); none — they say so, and a stage that touches a pin file is not merged. */
    private val root: Path?,
) : FactSource {
    @Volatile private var rules: () -> InForceRules? = { null }
    @Volatile private var log: WhatTheLogKnows = OfficeLog()

    /** Reads [office]'s fold and its rules in force from now on: until then, every GitHub fact is unknown. */
    fun reading(office: Office) = reading({ office.rules }, OfficeLog().also { it.office = office })

    /** Reads with the rules [rules] hands over and what [log] knows, from now on: the daemon's office's, or a reading of its log. */
    fun reading(rules: () -> InForceRules?, log: WhatTheLogKnows) {
        this.rules = rules
        this.log = log
    }

    override fun observe(fact: FactRef, stage: String?): Datum? = read(fact, stage).value

    /** KP S6.7 T1: the answer, and when it is unknown, why — what the journal says too. */
    override fun read(fact: FactRef, stage: String?): kp.engine.FactAnswer = when (val answer = observation(fact, stage)) {
        null -> kp.engine.FactAnswer(null)
        is Observation.Value -> kp.engine.FactAnswer(Datum.of(answer.value).also {
            // A pull request that touches a pin file its list did not announce is not merged (S4.5, Amendment 118): which files, or
            // why they could not be read, the journal says beside the refusal, which names the requirement only.
            if (fact.name == PIN_UNANNOUNCED && answer.value == true) say("facts: $fact for ${stage ?: "no stage"} is true — ${answer.evidence}")
        })
        is Observation.Unknown -> kp.engine.FactAnswer(null, answer.missing).also { say("facts: $fact for ${stage ?: "no stage"} is unknown — ${answer.missing}") }
    }

    /** A view's ask — `kp inbox`: the same answer, and no journal line (Amendment 34). */
    val view: FactSource = FactSource { fact, stage -> (observation(fact, stage) as? Observation.Value)?.let { Datum.of(it.value) } }

    /** [fact]'s answer for a judgement about [stage], with its evidence: a value, or unknown and why; null when the fact is not GitHub's. */
    fun observation(fact: FactRef, stage: String?): Observation? {
        val known = GitHubFacts.ANSWERED[fact.name] ?: return null
        val ruleSet = rules()?.ruleSet ?: return Observation.Unknown("the daemon has not read its rules yet")
        val rules = ruleSet.pool
        val block = rules.github ?: return Observation.Unknown("pool/offices.yaml has no block github:")
        val entry = rules.offices[office] ?: return Observation.Unknown("pool/offices.yaml names no office '$office'")
        val apps = GitHubApps(Roots.of(entry.roots).secrets.resolve("apps"), api)
        val access = Access(block, apps)
        val checkouts = Checkouts(office, project, entry.project.efforts, entry.repos.toSortedMap().mapValues { (_, checkout) -> Seats.home(checkout) },
            pins = root?.let { PinsOfTheOffice.read(it, ruleSet) })
        val params = fact.params.mapValues { (_, value) -> plain(value) }.toMutableMap()
        if (fact.name == CI_STATE && SHA !in params) params.remove(OF)?.let { params[SHA] = it }
        known.params.filterNot { it in params }.forEach { name -> if (name == STAGE && stage != null) params[STAGE] = stage }
        return try {
            GitHubFacts(checkouts, log, GitHub(block.organization, api), access).observe(fact.name, params)
        } catch (error: Exception) {
            Observation.Unknown(error.toString())
        }
    }

    /** What `kp-facts` is handed: a token minted as `kp-merger` for one repository and reading; the reviewer's App's name. */
    private class Access(private val block: kp.rules.GitHub, private val apps: GitHubApps) : GitHubAccess {
        override fun token(repository: String): Handed {
            val merger = block.apps[MERGER] ?: return Handed.Withheld("github.apps holds no App $MERGER")
            return when (val minted = apps.mint(App(MERGER, merger.app, merger.installation), listOf(repository.substringAfter('/')), GitHubApps.READING)) {
                is Minted.Ok -> Handed.Over(minted.token.authorization())
                is Minted.Failed -> Handed.Withheld(minted.reason)
            }
        }

        override fun reviewer(): Handed {
            val seat = block.seats[REVIEWER] ?: return Handed.Withheld("github.seats gives the role $REVIEWER no App")
            val ids = block.apps[seat.app] ?: return Handed.Withheld("github.apps holds no App ${seat.app}")
            return when (val name = apps.name(App(seat.app, ids.app, ids.installation))) {
                is Asked.Ok -> Handed.Over(name.value)
                is Asked.Failed -> Handed.Withheld(name.reason)
            }
        }
    }

    companion object {
        /** The identity the daemon reads GitHub as (Amendment 33). */
        const val MERGER = "kp-merger"
        private const val REVIEWER = "reviewer"
        private const val CI_STATE = "ci.state"
        private const val SHA = "sha"
        private const val OF = "of"
        private const val STAGE = "stage"

        private const val PIN_UNANNOUNCED = "stage.pin_unannounced"

        /**
         * The GitHub world of [office], on the project checkout [project] the daemon runs on; [say] is the journal; [root] the
         * office's checkout of its own repository, whose profiles the pin facts read (S4.5).
         */
        fun of(office: String, project: Path, api: URI = GitHubApps.GITHUB, root: Path? = null, say: (String) -> Unit = Journal::say): GitHubWorld =
            GitHubWorld(office, project, api, say, root)

        /** A parameter's value as `kp-facts` takes it: a text, or a list of texts. */
        private fun plain(value: Datum): Any = when (value) {
            is Datum.Text -> value.value
            is Datum.Items -> value.items.map { (it as? Datum.Text)?.value ?: it.json() }
            is Datum.Number -> value.value.toPlainString()
            else -> value.json()
        }
    }
}

/**
 * The service's world (S3.1, S3.2, S3.13): the project's and git's facts ([ProjectWorld]), GitHub's ([GitHubWorld]) and the
 * pool's and the budgets' ([kp.daemon.seats.PoolFacts] — read with the daemon's seats, so the caller hands it its fold), each
 * fact asked of the one that holds it. S4.1: the live target's ([LiveWorld]), where the service has one.
 */
class ServiceWorld(val project: ProjectWorld, val github: GitHubWorld, val pool: kp.daemon.seats.PoolFacts? = null, val live: LiveWorld? = null) : FactSource {
    /** Reads [office]'s fold from now on — handed over as the office is made, before its start carries a judgement again (S3.8). */
    fun reading(office: Office) {
        project.reading(office)
        github.reading(office)
        live?.reading(office)
    }

    override fun observe(fact: FactRef, stage: String?): Datum? = read(fact, stage).value

    /** KP S6.7 T1: each world's answer with its cause, asked of the one that holds the fact. */
    override fun read(fact: FactRef, stage: String?): kp.engine.FactAnswer = when {
        fact.name in GitHubFacts.ANSWERED -> github.read(fact, stage)
        pool != null && fact.name in kp.daemon.seats.PoolFacts.ANSWERED -> pool.read(fact, stage)
        live != null && fact.name in kp.facts.LiveFacts.ANSWERED -> live.read(fact, stage)
        else -> project.read(fact, stage)
    }

    /** A view's ask — `kp inbox`: each world's view, writing no journal line (Amendment 34). */
    val view: FactSource = FactSource { fact, stage ->
        when {
            fact.name in GitHubFacts.ANSWERED -> github.view.observe(fact, stage)
            pool != null && fact.name in kp.daemon.seats.PoolFacts.ANSWERED -> pool.view.observe(fact, stage)
            live != null && fact.name in kp.facts.LiveFacts.ANSWERED -> live.view.observe(fact, stage)
            else -> project.view.observe(fact, stage)
        }
    }
}

/**
 * What the log knows, as the daemon hands it to `kp-facts` (contracts.md §4.4, Amendments 32 and 33): from [office]'s
 * fold, a stage's state and since when, the stages, and the states the rules call active; and GitHub's two questions
 * ([observedHead], [lastDelivered]). It hands values over and compares none.
 */
class OfficeLog : WhatTheLogKnows {
    /** The office whose fold and log are read; until it is set, nothing is. */
    @Volatile var office: Office? = null

    private fun folded(): Office = office ?: error("the fold is not read yet")

    override fun state(stage: String): StageState? = folded().state.machine(STAGE, stage)?.let { StageState(it.state, it.since) }

    override fun stages(): Map<String, StageState> = folded().state.machines[STAGE].orEmpty().mapValues { (_, machine) -> StageState(machine.state, machine.since) }

    override fun activeStates(): Set<String> = folded().rules.ruleSet.lifecycle.activeStates.toSet()

    override fun observedHead(message: String): String? = folded().observedHead(message)

    override fun lastDelivered(stage: String, kinds: Set<String>): String? = folded().lastDelivered(stage, kinds)

    override fun worktree(stage: String): MadeWorktree? = worktreeOf(folded().counted(), stage)

    override fun lastDeliveredId(stage: String, kind: String): String? = folded().state.lastDeliveredId(stage, kind)

    // S5.4 T13: what `plan.unproposed_for` reads — the lines as they count, and the office's clock.
    override fun counted(): List<kp.model.Envelope> = folded().counted()

    override fun now(): java.time.Instant = folded().clock.now()

    override fun sections(message: String): RecordedSections? = sectionsOf(folded().counted(), message)

    override fun ended(stage: String, operation: String): List<kp.facts.Ended> = endsOf(folded().counted(), stage, operation)

    private companion object {
        const val STAGE = "stage"
    }
}

/**
 * Where [stage]'s worktree was made, from the log's lines as they count, [counted] (contracts.md §4.4, §7; Amendments 40,
 * 43): its last `worktree.create` that ended `ok` — the stage being the one its request named (`with.stage`), else its
 * cause's — as that record names the repository, the branch and the worktree; null when there is none. One that `failed`
 * is none; the fold does not keep a result, so the log is read back, as for [observedHead].
 */
internal fun worktreeOf(counted: List<Envelope>, stage: String): MadeWorktree? {
    val about = HashMap<String, String>()
    counted.filterIsInstance<Message>().forEach { message -> message.stage?.let { about[message.id.value] = it.value } }
    var made: MadeWorktree? = null
    for (op in counted.filterIsInstance<Op>()) {
        if (op.op != WORKTREE_CREATE) continue
        if (op.phase == REQUESTED) (op.with?.get(STAGE_FIELD) as? JsonPrimitive)?.takeIf { it.isString }?.let { about[op.cause] = it.content }
        if (op.phase != OK || about[op.cause] != stage) continue
        fun text(name: String) = (op.result?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
        val repository = text(REPOSITORY) ?: continue
        val branch = text(BRANCH) ?: continue
        made = MadeWorktree(repository, branch, text(WORKTREE).orEmpty(),
            "the log's worktree.create of $stage, ok at ${op.at.value} (asked by ${op.cause}): $repository, $branch")
    }
    return made
}

/**
 * Each end of [stage]'s [operation], in the log's order, from the log's lines as they count, [counted] (S4.26, Amendment
 * 104): `ok` with the texts it gave back, or `failed` — the stage being the one its request named (`with.stage`), else its
 * cause's. The fold keeps no result: the log is read back, as for [worktreeOf].
 */
internal fun endsOf(counted: List<Envelope>, stage: String, operation: String): List<kp.facts.Ended> {
    val about = HashMap<String, String>()
    counted.filterIsInstance<Message>().forEach { message -> message.stage?.let { about[message.id.value] = it.value } }
    val ends = ArrayList<kp.facts.Ended>()
    for (op in counted.filterIsInstance<Op>()) {
        if (op.op != operation) continue
        if (op.phase == REQUESTED) (op.with?.get(STAGE_FIELD) as? JsonPrimitive)?.takeIf { it.isString }?.let { about[op.cause] = it.content }
        if (op.phase == REQUESTED || about[op.cause] != stage) continue
        val result = op.result.orEmpty().mapNotNull { (name, value) -> (value as? JsonPrimitive)?.takeIf { it.isString }?.let { name to it.content } }.toMap()
        ends += kp.facts.Ended(op.phase == OK, result, op.seq.toLong(),
            "the log's $operation of $stage, ${op.phase} at ${op.at.value} (seq ${op.seq}, asked by ${op.cause})" + (op.reason?.let { ": $it" } ?: ""))
    }
    return ends
}

private const val WORKTREE_CREATE = "worktree.create"
private const val REQUESTED = "requested"
private const val OK = "ok"
private const val STAGE_FIELD = "stage"
private const val REPOSITORY = "repository"
private const val BRANCH = "branch"
private const val WORKTREE = "worktree"

/**
 * The `pr.head` the judgement of [message] observed: the `observed` of the record that judged it — `delivered` or
 * `refused` — read back from the log, which the fold does not keep (contracts.md §2.2); null when it observed none.
 */
internal fun Office.observedHead(message: String): String? = observedHead(counted(), message)

/** The `pr.head` the judgement of [message] observed, from the log's lines as they count, [counted]; null when it observed none. */
internal fun observedHead(counted: List<Envelope>, message: String): String? {
    val judged = counted.filterIsInstance<Record>().lastOrNull { record ->
        record.json["id"]?.jsonPrimitive?.contentOrNull == message && record.json["event"]?.jsonPrimitive?.contentOrNull in JUDGED
    } ?: return null
    return ((judged.json["observed"] as? JsonObject)?.get(HEAD) as? JsonPrimitive)?.takeIf { it.isString }?.content
}

/** When [stage]'s last message of one of [kinds] was delivered, as the fold dates it; null when none was. */
internal fun Office.lastDelivered(stage: String, kinds: Set<String>): String? = state.lastDelivered(stage, kinds)

/** When [stage]'s last message of one of [kinds] was delivered, as this fold dates it; null when none was. */
internal fun State.lastDelivered(stage: String, kinds: Set<String>): String? = delivered.values.lastOrNull { it.stage == stage && it.kind in kinds }?.at

/** The id of [stage]'s last delivered message of [kind], as this fold has it; null when none was (Amendment 62). */
internal fun State.lastDeliveredId(stage: String, kind: String): String? = delivered.values.lastOrNull { it.stage == stage && it.kind == kind }?.id

/**
 * The `list.sections` record the delivery of [message] wrote (contracts.md §2.2, Amendment 62), from the log's lines as they
 * count, [counted] — the fold does not keep a fact: its stage, each section's digest, and where it stands; null when the
 * log holds none, or one not in that shape.
 */
internal fun sectionsOf(counted: List<Envelope>, message: String): RecordedSections? {
    val record = counted.filterIsInstance<Fact>().lastOrNull { it.fact == LIST_SECTIONS && it.cause == message } ?: return null
    val stage = record.stage ?: (record.params?.get(STAGE_FIELD) as? JsonPrimitive)?.contentOrNull ?: return null
    val sections = (record.value as? JsonObject)?.mapValues { (_, digest) -> (digest as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null } ?: return null
    return RecordedSections(stage, sections, "the log's record of list.sections of $stage at seq ${record.seq}, with the delivery of $message")
}

private const val LIST_SECTIONS = "list.sections"
private const val HEAD = "pr.head"
private val JUDGED = setOf("delivered", "refused")
