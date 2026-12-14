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
        val stage = (request.with.fields[STAGE] as? Datum.Text)?.value ?: office.state.delivered[request.cause]?.stage
            ?: return failed(request, "neither the request nor its cause ${request.cause} names a stage")
        val where = when (val located = GitHubFacts.located(OfficeLog().also { it.office = office }, GitHub(block.organization, api), stage)) {
            is Located.At -> StageOnGitHub(stage, located.repository, located.branch)
            is Located.Unknown -> return failed(request, "where $stage acts on GitHub is unknown: ${located.missing}")
        }
        val apps = GitHubApps(Roots.of(entry.roots).secrets.resolve("apps"), api)
        val merger = App(MERGER, ids.app, ids.installation)
        return when (request.operation) {
            GIT_MERGE -> GitMerge(apps, merger, api).perform(where, request.cause, office.observedHead(request.cause))
            PR_CLOSE -> PrClose(apps, merger, api).perform(where)
            TAG_CREATE -> office.counted().let { counted -> TagCreate(apps, merger, api).perform(where, lastOk(counted, stage, GIT_MERGE, SHA), lastOk(counted, stage, RELEASE_BUILD, TAG)) }
            else -> filedOnce(office, request, stage) { fresh -> IssueFile(apps, merger, api).perform(where, request.cause, fresh) }
                ?: return failed(request, "its follow_ups are not texts, nor is its found")
        }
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
        private val PERFORMED = setOf(GIT_MERGE, PR_CLOSE, ISSUE_FILE, TAG_CREATE)
        private const val STAGE = "stage"
        private const val FOUND = "found"
        private const val FOLLOW_UPS = "follow_ups"
        /** `issue.file`'s result: the issues' numbers, in the order of its items (Amendment 37). */
        private const val NUMBERS = "numbers"
        private const val OK = "ok"
        private const val REQUESTED = "requested"
        private val WHITESPACE = Regex("\\s+")

        /** The operations on GitHub of [office]; [other] performs the rest; [say] is the journal. */
        fun of(office: String, other: Operations, api: URI = GitHubApps.GITHUB, say: (String) -> Unit = Journal::say): GitHubOperations =
            GitHubOperations(office, api, other, say)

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
    return last
}
