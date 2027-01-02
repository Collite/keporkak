package kp.ops

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kp.ops.GitHubRest.Companion.text
import java.net.URI
import java.net.http.HttpClient

/**
 * A run the office dispatches (KP S5.11 T4; contracts.md §7 "For S5.11", Amendment 133; architecture.md §10.8): the [workflow] —
 * its file's name — of [repository] (`<organization>/<repo>`), on [ref], with [inputs], the tests named among them. Never on the
 * repository that builds the office: there the required check stays GitHub's own (D-450) — the rules' fact refuses it before.
 */
data class Dispatch(val repository: String, val workflow: String, val ref: String, val inputs: Map<String, String>)

/**
 * `workflow.dispatch` (KP S5.11 T4): as `kp-merger`, with a token minted for the repository and for [PERMISSIONS] alone, GitHub is
 * asked once to start the workflow, and to say the run it started (`return_run_details`). `ok(run, url)`: the run's id — what the
 * `op` record keeps, and what the daemon watches until its status is reported, a start included — and its page. `failed`: GitHub
 * refused, was not reached, or named no run — then nothing is watched. A performer retries nothing by itself.
 */
class WorkflowDispatch(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    fun perform(dispatch: Dispatch): Performed {
        if (dispatch.ref.isBlank()) return Performed.Failed("no ref is named to run ${dispatch.workflow} on — GitHub was asked nothing")
        val token = when (val minted = apps.mint(merger, listOf(dispatch.repository.substringAfter('/')), PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed(minted.reason)
        }
        val path = "/repos/${dispatch.repository}/actions/workflows/${dispatch.workflow}/dispatches"
        val body = buildJsonObject {
            put("ref", dispatch.ref)
            putJsonObject("inputs") { dispatch.inputs.forEach { (name, value) -> put(name, value) } }
            put("return_run_details", true)
        }
        val reply = when (val sent = rest.send("POST", path, token, body)) {
            is GitHubRest.Sent.Answered -> sent.reply
            is GitHubRest.Sent.NotReached -> return Performed.Failed(sent.reason)
        }
        if (reply.status != GitHubRest.OK) return Performed.Failed(rest.refused("POST", path, reply))
        val json = reply.json as? JsonObject
        val run = (json?.get("workflow_run_id") as? JsonPrimitive)?.longOrNull
            ?: return Performed.Failed("GitHub's answer to POST $path names no workflow_run_id: the run cannot be watched")
        return Performed.Ok(mapOf(RUN to run.toString(), URL to (json.text("html_url") ?: "")))
    }

    companion object {
        /** What dispatching asks of a token: Actions, to write (architecture.md §10.8: `kp-merger` needs Actions: write). */
        val PERMISSIONS: Map<String, String> = mapOf("actions" to "write")
        const val RUN = "run"
        const val URL = "url"
    }
}

/**
 * `workflow.rerun` (KP S6.7 T8; D-496): as `kp-merger`, with a token for [WorkflowDispatch.PERMISSIONS] alone, GitHub is asked once
 * to run the failed jobs of run [run] of [repository] again — its cancelled ones among them: the same run, its next attempt.
 * `ok(run)`, else `failed` with GitHub's reason. A run that is no number asks GitHub nothing; nothing is retried here.
 */
class WorkflowRerun(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    fun perform(repository: String, run: String): Performed {
        if (!RUN_ID.matches(run)) return Performed.Failed("'$run' is no run's id — GitHub was asked nothing")
        val token = when (val minted = apps.mint(merger, listOf(repository.substringAfter('/')), WorkflowDispatch.PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed(minted.reason)
        }
        val path = "/repos/$repository/actions/runs/$run/rerun-failed-jobs"
        val reply = when (val sent = rest.send("POST", path, token, buildJsonObject {})) {
            is GitHubRest.Sent.Answered -> sent.reply
            is GitHubRest.Sent.NotReached -> return Performed.Failed(sent.reason)
        }
        return if (reply.status == GitHubRest.CREATED) Performed.Ok(mapOf(WorkflowDispatch.RUN to run))
        else Performed.Failed(rest.refused("POST", path, reply))
    }

    private companion object {
        val RUN_ID = Regex("^[0-9]{1,20}$")
    }
}

/**
 * The status `kp/gate` (KP S5.11 T5; D-443): GitHub does not count a dispatched run for a pull request's required check, so
 * `kp-merger` writes a commit status on the commit the run ran on, and the ruleset requires that status from that App. [state]
 * is the run's conclusion as GitHub's statuses say it: `success`, `failure`, `error` or `pending`.
 */
data class GateStatus(val repository: String, val sha: String, val state: String, val description: String, val target: String?)

/**
 * `gate.status` (KP S5.11 T5): as `kp-merger`, with a token for [PERMISSIONS] alone, the status is written once. A status written
 * twice is harmless — GitHub keeps the last of a context, and the same state again changes nothing. `ok(state, sha)`, else
 * `failed` with GitHub's reason; a state GitHub does not take is refused before it is asked.
 */
class GateStatusWrite(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    fun perform(status: GateStatus): Performed {
        if (status.state !in STATES) return Performed.Failed("'${status.state}' is no state of a commit status (${STATES.joinToString()}) — GitHub was asked nothing")
        if (!SHA.matches(status.sha)) return Performed.Failed("'${status.sha}' is no commit — GitHub was asked nothing")
        val token = when (val minted = apps.mint(merger, listOf(status.repository.substringAfter('/')), PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed(minted.reason)
        }
        val path = "/repos/${status.repository}/statuses/${status.sha}"
        val body = buildJsonObject {
            put("state", status.state)
            put("context", CONTEXT)
            put("description", status.description.take(DESCRIPTION))
            status.target?.takeIf { it.startsWith("https://") }?.let { put("target_url", it) }
        }
        val reply = when (val sent = rest.send("POST", path, token, body)) {
            is GitHubRest.Sent.Answered -> sent.reply
            is GitHubRest.Sent.NotReached -> return Performed.Failed(sent.reason)
        }
        return if (reply.status == GitHubRest.CREATED) Performed.Ok(mapOf(STATE to status.state, SHA_KEY to status.sha))
        else Performed.Failed(rest.refused("POST", path, reply))
    }

    companion object {
        /** The status's context: what the ruleset on a code repository requires, from `kp-merger` (D-443). */
        const val CONTEXT = "kp/gate"
        /** What writing a status asks of a token: Commit statuses, to write (architecture.md §10.8). */
        val PERMISSIONS: Map<String, String> = mapOf("statuses" to "write")
        val STATES = listOf("success", "failure", "error", "pending")
        private const val STATE = "state"
        private const val SHA_KEY = "sha"
        /** GitHub cuts a status's description at 140 characters. */
        private const val DESCRIPTION = 140
        private val SHA = Regex("^[0-9a-f]{40}$")
    }
}

/**
 * `issue.comment` (KP S5.11 T8; D-384): as `kp-merger`, with a token for [PERMISSIONS] alone, [body] is written once as a comment on
 * issue [number] of [repository] — a spec taken out ran apart in the nightly, and its result is written to the issue its mark
 * names. `ok(comment)`: the comment's id; else `failed` with GitHub's reason. A number that is none asks GitHub nothing.
 */
class IssueComment(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    fun perform(repository: String, number: String, body: String): Performed {
        if (!NUMBER.matches(number)) return Performed.Failed("'$number' is no issue's number — GitHub was asked nothing")
        val token = when (val minted = apps.mint(merger, listOf(repository.substringAfter('/')), PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed(minted.reason)
        }
        val path = "/repos/$repository/issues/$number/comments"
        val reply = when (val sent = rest.send("POST", path, token, buildJsonObject { put("body", body) })) {
            is GitHubRest.Sent.Answered -> sent.reply
            is GitHubRest.Sent.NotReached -> return Performed.Failed(sent.reason)
        }
        val id = ((reply.json as? JsonObject)?.get("id") as? JsonPrimitive)?.longOrNull
        return when {
            reply.status != GitHubRest.CREATED -> Performed.Failed(rest.refused("POST", path, reply))
            id == null -> Performed.Failed("GitHub's answer to POST $path names no comment")
            else -> Performed.Ok(mapOf(COMMENT to id.toString()))
        }
    }

    companion object {
        /** What commenting asks of a token: issues, to write. */
        val PERMISSIONS: Map<String, String> = mapOf("issues" to "write")
        private const val COMMENT = "comment"
        private val NUMBER = Regex("^[0-9]{1,10}$")
    }
}
