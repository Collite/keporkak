package kp.daemon

import kotlinx.serialization.json.JsonPrimitive
import kp.daemon.seats.Roots
import kp.engine.Datum
import kp.facts.GitHub
import kp.facts.GitHubFacts
import kp.facts.Located
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Envelope
import kp.model.Message
import kp.model.Op
import kp.ops.App
import kp.ops.Dispatch
import kp.ops.GateStatus
import kp.ops.GateStatusWrite
import kp.ops.IssueComment
import kp.ops.WorkflowDispatch
import kp.ops.WorkflowRerun
import kp.ops.GitHubApps
import kp.ops.GitMerge
import kp.ops.Issue
import kp.ops.IssueFile
import kp.ops.Performed
import kp.ops.PrClose
import kp.ops.StageOnGitHub
import kp.ops.TagCreate
import java.math.BigDecimal
import java.net.URI
import java.util.concurrent.Executors

/**
 * The service's operations on GitHub (contracts.md §7, Amendments 37, 97; S3.9, S4.24): `git.merge`, `pr.close`, `issue.file`
 * and `tag.create`,
 * each performed once by `kp-ops` as `kp-merger`, on a thread of its own — the mailroom judges the result when it comes,
 * and holds no lock meanwhile. The stage is the request's `with.stage`, else its cause's; its repository and branch are
 * those of its `worktree.create` record, as the facts read them (Amendment 40) — with none, the operation `failed`; the
 * block `github:` and the office's secrets folder are those of the rules in force. A merge's head is the `pr.head` the judgement of its `merge` observed, read from
 * the log ([observedHead]) and never from GitHub; a tag's commit is the `sha` of the stage's merge that ended `ok`, its name
 * the `tag` of the stage's last build that ended `ok`, both read from the log the same way ([lastOk]). A request with no result at a start is the mailroom's to end
 * `failed: interrupted`: nothing here is performed again. Every other operation is [other]'s. [say] is the journal: it
 * hears each failure's reason, never a token — no token reaches this class. S4.27 (#151): every member of [Operations] it does
 * not answer itself is [other]'s by delegation — a new member with a default reaches the performers behind it.
 */
class GitHubOperations private constructor(
    private val office: String,
    private val api: URI,
    private val other: Operations,
    private val say: (String) -> Unit,
    /** KP S5.11 T6 (D-450): the checkout the daemon is installed from — the office's gate is never run on its repository. */
    private val own: java.nio.file.Path?,
) : Operations by other {
    @Volatile private var reading: Office? = null
    private val work = Executors.newCachedThreadPool { Thread(it, "kp-github-operations").apply { isDaemon = true } }

    /** Reads [office]'s fold, its log and its rules in force from now on: until then, an operation on GitHub fails. */
    fun reading(office: Office) {
        reading = office
    }

    /**
     * What an operation works on, its lane (Amendment 36): one on GitHub works on no checkout of the office's, and runs on
     * its own; the rest, as [other] says.
     */
    override fun on(request: OperationRequest): String? = if (request.operation in PERFORMED) null else other.on(request)

    /** What an interrupted operation left: one on GitHub leaves nothing on the office's disk; the rest, as [other] says. */
    override fun left(request: OperationRequest): String? = if (request.operation in PERFORMED) null else other.left(request)

    override fun perform(request: OperationRequest, done: (OperationResult) -> Unit) {
        if (request.operation !in PERFORMED) return other.perform(request, done)
        work.execute {
            val performed = try {
                performed(request)
            } catch (error: Exception) {
                failed(request, "${error.javaClass.simpleName}${error.message?.let { ": $it" }.orEmpty()}")
            }
            if (performed is Performed.Failed) say("github: ${request.operation} for ${request.cause} failed — ${performed.reason}")
            done(performed.result())
        }
    }

    private fun performed(request: OperationRequest): Performed {
        val office = reading ?: return failed(request, "the daemon has not read its log yet")
        val pool = office.rules.ruleSet.pool
        val block = pool.github ?: return failed(request, "pool/offices.yaml has no block github:")
        val entry = pool.offices[this.office] ?: return failed(request, "pool/offices.yaml names no office '${this.office}'")
        val ids = block.apps[MERGER] ?: return failed(request, "github.apps holds no App $MERGER")
        val apps = GitHubApps(Roots.of(entry.roots).secrets.resolve("apps"), api)
        val merger = App(MERGER, ids.app, ids.installation)
        // KP S5.11 T4, T5, T8, T9: the gate's dispatch and its status, the nightly's issue and its comments — on a repository the
        // request names (the nightly's), else its stage's.
        if (request.operation in THE_GATE || (request.operation == ISSUE_FILE && request.with.fields[REPO] != null)) return gate(request, office, block.organization, entry.repos, apps, merger)
        val stage = (request.with.fields[STAGE] as? Datum.Text)?.value ?: office.state.delivered[request.cause]?.stage
            ?: return failed(request, "neither the request nor its cause ${request.cause} names a stage")
        val where = when (val located = GitHubFacts.located(OfficeLog().also { it.office = office }, GitHub(block.organization, api), stage)) {
            is Located.At -> StageOnGitHub(stage, located.repository, located.branch)
            is Located.Unknown -> return failed(request, "where $stage acts on GitHub is unknown: ${located.missing}")
        }
        return when (request.operation) {
            GIT_MERGE -> GitMerge(apps, merger, api).perform(where, request.cause, office.observedHead(request.cause))
            PR_CLOSE -> PrClose(apps, merger, api).perform(where)
            TAG_CREATE -> office.counted().let { counted -> TagCreate(apps, merger, api).perform(where, lastOk(counted, stage, GIT_MERGE, SHA), lastOk(counted, stage, RELEASE_BUILD, TAG)) }
            else -> filedOnce(office, request, stage) { fresh -> IssueFile(apps, merger, api).perform(where, request.cause, fresh) }
                ?: return failed(request, "its follow_ups are not texts, nor is its found")
        }
    }

    /**
     * KP S5.11 T4, T5 (contracts.md §7 "For S5.11", Amendment 133; D-443, D-450): the office's gate on a code repository — the
     * repository the request names in `with.repo` (the nightly run's), else its stage's, as the facts locate it. `workflow.dispatch`
     * starts `with.workflow` on `with.ref` — the stage's branch where none is named — with `with.tests` as the input `tests`, and its
     * `ok` names the run, the repository, the stage and `with.purpose`: what the watch reads, a start included. `gate.status` writes
     * `kp/gate` on `with.sha` with `with.state`, the run's conclusion as the facts observed it. **Never on the repository the daemon is
     * installed from**: there the required check stays GitHub's own (D-450), and the request fails, asking GitHub nothing.
     */
    private fun gate(request: OperationRequest, office: Office, organization: String, repos: Map<String, String>, apps: GitHubApps, merger: App): Performed {
        fun text(key: String) = (request.with.fields[key] as? Datum.Text)?.value?.takeIf { it.isNotBlank() }
        val named = text(REPO)
        val stage = text(STAGE) ?: office.state.delivered[request.cause]?.stage?.takeIf { named == null }
        val (repository, branch) = when {
            named != null -> "$organization/$named" to null
            stage != null -> when (val located = GitHubFacts.located(OfficeLog().also { it.office = office }, GitHub(organization, api), stage)) {
                is Located.At -> located.repository to located.branch
                is Located.Unknown -> return Performed.Failed("where $stage acts on GitHub is unknown: ${located.missing}")
            }
            else -> return Performed.Failed("the request names no repository and no stage: there is no repository to act on")
        }
        val repo = repository.substringAfter('/')
        val checkout = repos[repo]?.let { kp.daemon.seats.Seats.home(it) }
        val installed = own
        // KP S6.7 T6 (Amendment 138, amending 133): on the repository that builds the office the office starts one thing — GitHub's own
        // whole check, `check-full.yml`, beside a review; the run and its verdict stay GitHub's, and no status is written (D-450).
        // KP S6.7 T8: and the run of its failed jobs again — the same run, asked once by T-128.
        val whole = (request.operation == WORKFLOW_DISPATCH && text(PURPOSE) == WHOLE && text(WORKFLOW) == WHOLE_WORKFLOW) ||
            (request.operation == WORKFLOW_RERUN && text(PURPOSE) == WHOLE)
        if (!whole && installed != null && checkout != null && runCatching { checkout.toRealPath() == installed.toRealPath() }.getOrDefault(checkout == installed))
            return Performed.Failed("$repo builds the office: its required check stays GitHub's own and the office's gate is never run there (D-450) — GitHub was asked nothing")
        return when (request.operation) {
            WORKFLOW_DISPATCH -> {
                val workflow = text(WORKFLOW) ?: return Performed.Failed("the request names no workflow — GitHub was asked nothing")
                val ref = text(REF) ?: branch ?: return Performed.Failed("the request names no ref and no stage's branch — GitHub was asked nothing")
                val purpose = text(PURPOSE) ?: GATE
                val dispatch = WorkflowDispatch(apps, merger, api)
                // The whole check takes no input: GitHub refuses one the workflow does not declare.
                val inputs = if (whole) emptyMap() else mapOf(TESTS to texts(request, TESTS))
                when (val done = dispatch.perform(Dispatch(repository, workflow, ref, inputs))) {
                    is Performed.Ok -> if (purpose == NIGHTLY_PURPOSE) takenOut(request, dispatch, repository, workflow, ref, done.result + mapOf(REPO to repo, PURPOSE to purpose))
                        else Performed.Ok(done.result + mapOf(REPO to repo, PURPOSE to purpose) + listOfNotNull(stage?.let { STAGE to it }))
                    is Performed.Failed -> done
                }
            }
            WORKFLOW_RERUN -> when (val done = WorkflowRerun(apps, merger, api).perform(repository, text(RUN) ?: "")) {
                is Performed.Ok -> Performed.Ok(done.result + mapOf(REPO to repo, PURPOSE to WHOLE) + listOfNotNull(stage?.let { STAGE to it }))
                is Performed.Failed -> done
            }
            ISSUE_COMMENT -> IssueComment(apps, merger, api).perform(repository, text(ISSUE) ?: "",
                "The office's nightly ran `${text(SPEC) ?: "the spec"}` apart, as a spec taken out (D-384): **${text(OUTCOME) ?: "no outcome"}** — run ${text(RUN) ?: "unknown"}. It blocks nothing.")
            ISSUE_FILE -> IssueFile(apps, merger, api).perform(StageOnGitHub(NIGHTLY, repository, ""), request.cause,
                listOf(Issue.found((text(FOUND) ?: "The nightly run is red") + (text(RUN)?.let { " — run $it" } ?: ""))))
            else -> GateStatusWrite(apps, merger, api).perform(GateStatus(repository, text(SHA) ?: "", text(STATE) ?: "",
                text(DESCRIPTION) ?: "the office's gate", text(URL)))
        }
    }

    /** What a dispatch names under [key]: a text, or a list of texts — the specs taken out — apart by spaces. */
    private fun texts(request: OperationRequest, key: String): String = when (val value = request.with.fields[key]) {
        is Datum.Text -> value.value
        is Datum.Items -> value.items.mapNotNull { (it as? Datum.Text)?.value }.joinToString(" ")
        else -> ""
    }

    /**
     * KP S5.11 T8 (D-384): the nightly's apart part, after its integration run ([integration]) — one run a spec taken out, each
     * `<module>:<SpecClass>#<issue>` of `with.taken_out`, the spec as the input `tests`; `ok` names the integration run and, in
     * order, each run apart (`runs`) and its spec (`specs`): what the watch reports each by. A dispatch apart that fails fails the
     * whole, naming what was dispatched before it.
     */
    private fun takenOut(request: OperationRequest, dispatch: WorkflowDispatch, repository: String, workflow: String, ref: String, integration: Map<String, Any>): Performed {
        val specs = texts(request, TAKEN_OUT_FIELD).split(' ').filter { it.isNotBlank() }
        val runs = ArrayList<String>()
        for (spec in specs) {
            when (val done = dispatch.perform(Dispatch(repository, workflow, ref, mapOf(TESTS to spec.substringBefore('#'))))) {
                is Performed.Ok -> runs += done.result.getValue(kp.ops.WorkflowDispatch.RUN).toString()
                is Performed.Failed -> return Performed.Failed("${done.reason} — the integration run ${integration[kp.ops.WorkflowDispatch.RUN]} and ${runs.size} apart were dispatched before it: ${runs.joinToString().ifEmpty { "none" }}")
            }
        }
        return Performed.Ok(integration + mapOf(RUNS to runs.joinToString(" "), SPECS to specs.joinToString(" ")))
    }

    /**
     * A follow-up is filed once (contracts.md §7, Amendment 81): of [request]'s issues, [file] files those no earlier
     * `issue.file` of [stage] filed for an item of `follow_ups` that is the same follow-up ([earlier]), and the result gives,
     * in each other item's place, the number filed for it before. What was filed is read from the log: each earlier request's
     * `follow_ups` and the numbers of its `ok`, item by item. A `found` is filed as it is. Null when an item is no text.
     */
    private fun filedOnce(office: Office, request: OperationRequest, stage: String, file: (List<Issue>) -> Performed): Performed? {
        val issues = issues(request) ?: return null
        val items = followUps(request.with.fields[FOLLOW_UPS]) ?: return file(issues)
        val before = filedBefore(office, stage, request.cause)
        val numbersBefore = items.map { earlier(it, before) }
        val fresh = items.indices.filter { numbersBefore[it] == null }
        val performed = file(fresh.map { issues[it] })
        val filed = ((performed as? Performed.Ok)?.result?.get(NUMBERS) as? List<*>) ?: return performed
        val numbers = fresh.zip(filed).toMap()
        return Performed.Ok(performed.result + (NUMBERS to items.indices.map { numbers[it] ?: numbersBefore[it] }))
    }

    /**
     * The number filed before for [item], or null (S4.21 T6, #129 = #128): an item filed earlier is the same follow-up when it
     * equals [item], begins with it, or is its beginning — each compared with every run of whitespace as one space, its ends
     * trimmed, and without a final full stop. Of several, the first filed.
     */
    private fun earlier(item: String, before: Map<String, Any>): Any? {
        val said = comparable(item).ifEmpty { return null }
        return before.entries.firstOrNull { (filed, _) -> comparable(filed).let { it.isNotEmpty() && (said.startsWith(it) || it.startsWith(said)) } }?.value
    }

    /** [text] as follow-ups are compared: each run of whitespace one space, its ends trimmed, without a final full stop. */
    private fun comparable(text: String): String = text.replace(WHITESPACE, " ").trim().removeSuffix(".").trimEnd()

    /** Each item of `follow_ups` an earlier `issue.file` of [stage] — asked by another message than [cause] — filed, with its number. */
    private fun filedBefore(office: Office, stage: String, cause: String): Map<String, Any> {
        val lines = office.counted()
        val stages = lines.filterIsInstance<kp.model.Message>().associate { it.id.value to it.stage?.value }
        val ops = lines.filterIsInstance<kp.model.Op>().filter { it.op == ISSUE_FILE }
        val numbers = ops.filter { it.phase == OK }.associate { it.cause to it.result?.get(NUMBERS) as? kotlinx.serialization.json.JsonArray }
        return ops.filter { it.phase == REQUESTED && it.cause != cause && stages[it.cause] == stage }.flatMap { asked ->
            val items = (asked.with?.get(FOLLOW_UPS) as? kotlinx.serialization.json.JsonArray)?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
            val filed = numbers[asked.cause]?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() }.orEmpty()
            items.zip(filed).mapNotNull { (item, number) -> if (item != null && number != null) item to number else null }
        }.toMap()
    }

    /** The texts of a request's `follow_ups`; null when it has none, or one is no text. */
    private fun followUps(value: Datum?): List<String>? = (value as? Datum.Items)?.items?.map { (it as? Datum.Text)?.value ?: return null }

    /** The issues [request] asks for (Amendment 37): one per item of `follow_ups`, or one for a `found`; null when one is no text. */
    private fun issues(request: OperationRequest): List<Issue>? {
        val with = request.with.fields
        (with[FOUND] as? Datum.Text)?.let { return listOf(Issue.found(it.value)) }
        val items = (with[FOLLOW_UPS] as? Datum.Items)?.items ?: return if (with[FOLLOW_UPS] == null) emptyList() else null
        return items.map { (it as? Datum.Text)?.value?.let(Issue::followUp) ?: return null }
    }

    /** A failure before GitHub is asked: for a merge, `refused` — a merge's failures are three (Amendment 37). */
    private fun failed(request: OperationRequest, reason: String) =
        Performed.Failed(if (request.operation == GIT_MERGE) "${GitMerge.REFUSED}: $reason" else reason)

    companion object {
        /** The identity the daemon acts on GitHub as (Amendment 37). */
        const val MERGER = "kp-merger"
        private const val GIT_MERGE = "git.merge"
        private const val PR_CLOSE = "pr.close"
        private const val ISSUE_FILE = "issue.file"
        private const val TAG_CREATE = "tag.create"
        private const val RELEASE_BUILD = "release.build"
        private const val SHA = "sha"
        private const val TAG = "tag"
        /** KP S5.11 T4, T5: the office's gate — the run dispatched, and the status `kp/gate` written. */
        private const val WORKFLOW_DISPATCH = "workflow.dispatch"
        private const val GATE_STATUS = "gate.status"
        private const val ISSUE_COMMENT = "issue.comment"
        /** KP S6.7 T8: a whole check's failed jobs run again. */
        private const val WORKFLOW_RERUN = "workflow.rerun"
        private val THE_GATE = setOf(WORKFLOW_DISPATCH, WORKFLOW_RERUN, GATE_STATUS, ISSUE_COMMENT)
        private val PERFORMED = setOf(GIT_MERGE, PR_CLOSE, ISSUE_FILE, TAG_CREATE) + THE_GATE
        private const val NIGHTLY_PURPOSE = "nightly"
        /** KP S6.7 T6: the purpose of the whole check the office starts beside a review, and its workflow — GitHub's own. */
        private const val WHOLE = "whole"
        private const val WHOLE_WORKFLOW = "check-full.yml"
        private const val TAKEN_OUT_FIELD = "taken_out"
        private const val NIGHTLY = "the nightly run"
        private const val RUNS = "runs"
        private const val SPECS = "specs"
        private const val ISSUE = "issue"
        private const val SPEC = "spec"
        private const val RUN = "run"
        private const val OUTCOME = "outcome"
        private const val REPO = "repo"
        private const val REF = "ref"
        private const val WORKFLOW = "workflow"
        private const val TESTS = "tests"
        private const val PURPOSE = "purpose"
        private const val GATE = "gate"
        private const val STATE = "state"
        private const val DESCRIPTION = "description"
        private const val URL = "url"
        private const val STAGE = "stage"
        private const val FOUND = "found"
        private const val FOLLOW_UPS = "follow_ups"
        /** `issue.file`'s result: the issues' numbers, in the order of its items (Amendment 37). */
        private const val NUMBERS = "numbers"
        private const val OK = "ok"
        private const val REQUESTED = "requested"
        private val WHITESPACE = Regex("\\s+")

        /** The operations on GitHub of [office]; [other] performs the rest; [say] is the journal. */
        fun of(office: String, other: Operations, api: URI = GitHubApps.GITHUB, own: java.nio.file.Path? = null, say: (String) -> Unit = Journal::say): GitHubOperations =
            GitHubOperations(office, api, other, say, own)

        /** A performer's answer as the mailroom records it: a text, or a list of numbers, per field of the result. */
        private fun Performed.result(): OperationResult = when (this) {
            is Performed.Failed -> OperationResult.Failed(reason)
            is Performed.Ok -> OperationResult.Ok(Datum.Fields(result.mapValues { (_, value) ->
                when (value) {
                    is List<*> -> Datum.Items(value.map { Datum.Number(BigDecimal(it.toString())) })
                    else -> Datum.Text(value.toString())
                }
            }))
        }
    }
}

/**
 * The text [field] of the result of [stage]'s last [operation] that ended `ok`, from the log's lines as they count, [counted]
 * (contracts.md §7, Amendment 97): a merge's `sha`, a build's `tag` — the stage being the one its request named
 * (`with.stage`), else its cause's; null when none ended `ok`. The fold keeps no result: the log is read back, as for
 * [observedHead] and [worktreeOf].
 */
internal fun lastOk(counted: List<Envelope>, stage: String, operation: String, field: String): String? {
    val about = HashMap<String, String>()
    counted.filterIsInstance<Message>().forEach { message -> message.stage?.let { about[message.id.value] = it.value } }
    var last: String? = null
    for (op in counted.filterIsInstance<Op>()) {
        if (op.op != operation) continue
        if (op.phase == "requested") (op.with?.get("stage") as? JsonPrimitive)?.takeIf { it.isString }?.let { about[op.cause] = it.content }
        if (op.phase != "ok" || about[op.cause] != stage) continue
        (op.result?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { last = it }
    }
    // KP S5.10 T11: a merge the office did not perform — the Admin's by hand, or his word's whose answer was lost — is found as the
    // merge's commit its judgement observed, `pr.merge_commit`, on the delivery that moved the stage to merged.
    if (last == null && operation == MERGE_OPERATION && field == MERGE_SHA) return mergeObserved(counted, about, stage)
    return last
}

/**
 * KP S5.10 T11: the merge's commit the last judgement about [stage] observed — `pr.merge_commit` among the facts its `delivered` record
 * read: a merge by the Admin's hand (T-126, T-127), or his word's whose answer was lost (ADMIN_MERGE-02). Null when none observed one.
 */
private fun mergeObserved(counted: List<Envelope>, about: Map<String, String>, stage: String): String? =
    counted.filterIsInstance<kp.model.Delivered>().filter { about[it.id] == stage }.mapNotNull { delivered ->
        delivered.observed?.entries?.lastOrNull { (key, _) -> key.startsWith(MERGE_COMMIT_FACT) }?.value?.let { it as? JsonPrimitive }?.takeIf { it.isString }?.content
    }.lastOrNull()

private const val MERGE_OPERATION = "git.merge"
private const val MERGE_SHA = "sha"
private const val MERGE_COMMIT_FACT = "pr.merge_commit"
