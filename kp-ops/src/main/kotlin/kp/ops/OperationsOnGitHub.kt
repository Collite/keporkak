package kp.ops

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kp.ops.GitHubRest.Companion.text
import java.net.URI
import java.net.http.HttpClient

/**
 * What a performer answers (architecture.md §2, `kp-ops`): `ok`, with what the operation gives back — each value a text
 * or a list of numbers — or `failed`, with the reason. A performer retries nothing by itself.
 */
sealed interface Performed {
    data class Ok(val result: Map<String, Any> = emptyMap()) : Performed
    data class Failed(val reason: String) : Performed
}

/**
 * Where an operation on GitHub acts for [stage] (contracts.md §4.4, Amendment 33; §7, Amendment 37): its [repository] —
 * `<organization>/<repo>`, the `<repo>` of its list's title — and its [branch], the one its list's first line names: the
 * stage's pull request is the one whose head it is.
 */
data class StageOnGitHub(val stage: String, val repository: String, val branch: String)

/**
 * `git.merge` (contracts.md §7, Amendment 37): as `kp-merger`, with a token minted for the stage's repository and for
 * [PERMISSIONS] alone, it asks GitHub once to merge the stage's pull request with a merge commit, on the condition that
 * its head is still the head the `merge` message's judgement observed. `ok` carries the merge commit's sha;
 * `failed(stale-ci)` — the head is no longer that sha; `failed(conflict)` — the pull request cannot be merged as it
 * stands; `failed(refused)` — anything else, with GitHub's reason. The reason begins with the failure's name.
 */
class GitMerge(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    /**
     * Merges [where]'s pull request on [head] — the `pr.head` the judgement of [cause] observed; null when it observed
     * none, and then GitHub is asked nothing. The pull request is the stage's (Amendment 33): one that is not open is not
     * asked to merge — GitHub would call it unmergeable, which is no conflict.
     */
    fun perform(where: StageOnGitHub, cause: String, head: String?): Performed {
        if (head == null) return refused("the judgement of $cause observed no pr.head: there is no head to merge on")
        val token = when (val minted = apps.mint(merger, listOf(where.repository.substringAfter('/')), PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return refused(minted.reason)
        }
        val pull = when (val looked = rest.stagePull(where, token)) {
            is Looked.Found -> looked.pull
            is Looked.None -> return refused(looked.why)
            is Looked.Failed -> return refused(looked.reason)
        }
        if (pull.state != GitHubRest.OPEN) return refused("${pull.name} is ${if (pull.merged) "merged" else "closed"}: only an open pull request is merged")
        val path = "/repos/${where.repository}/pulls/${pull.number}/merge"
        val body = buildJsonObject {
            put("sha", head)
            put("merge_method", "merge")
        }
        val reply = when (val sent = rest.send("PUT", path, token, body)) {
            is GitHubRest.Sent.Answered -> sent.reply
            is GitHubRest.Sent.NotReached -> return refused(sent.reason)
        }
        return when {
            reply.status == GitHubRest.OK -> (reply.json as? JsonObject)?.takeIf { (it["merged"] as? JsonPrimitive)?.booleanOrNull == true }?.text("sha")
                ?.let { Performed.Ok(mapOf(SHA to it)) } ?: refused("GitHub's answer to PUT $path names no merge commit")
            reply.status == HEAD_MOVED -> Performed.Failed("$STALE_CI: ${rest.refused("PUT", path, reply)}")
            reply.status == NOT_ALLOWED && reply.message in UNMERGEABLE -> Performed.Failed("$CONFLICT: ${rest.refused("PUT", path, reply)}")
            else -> refused(rest.refused("PUT", path, reply))
        }
    }

    private fun refused(reason: String) = Performed.Failed("$REFUSED: $reason")

    companion object {
        /** What merging asks of a token: GitHub's `X-Accepted-GitHub-Permissions` for the merge and for the list of pull requests (S3.9 T1). */
        val PERMISSIONS: Map<String, String> = mapOf("contents" to "write", "pull_requests" to "read")
        /** The three failures of a merge (Amendment 37), each the first word of a reason. */
        const val STALE_CI = "stale-ci"
        const val CONFLICT = "conflict"
        const val REFUSED = "refused"
        private const val SHA = "sha"
        /** GitHub's answer when the head is not the sha the merge names (409, recorded from the toy). */
        private const val HEAD_MOVED = 409
        /** GitHub's answer when a merge cannot be performed (405): a conflict, or a rule of the repository. */
        private const val NOT_ALLOWED = 405
        /**
         * GitHub's messages that say the pull request cannot be merged as it stands: the first recorded from the toy, the
         * second what GitHub answers a pull request whose mergeability says no for another cause. Any other 405 — a rule
         * of the repository among them ("Repository rule violations found …") — is `refused`.
         */
        private val UNMERGEABLE = setOf("Pull Request has merge conflicts", "Pull Request is not mergeable")
    }
}

/**
 * `tag.create` (contracts.md §7, Amendment 97): as `kp-merger`, with a token minted for the stage's repository and for
 * [PERMISSIONS] alone, it makes the tag the stage's last good build named at the merge's commit — a lightweight tag, the
 * ref `refs/tags/<tag>`. A tag there already at that commit is `ok`: what a second `release` after a failed tag finds; one
 * at another commit is `failed`, naming both, and nothing is changed. Without a commit or a tag, or with a tag's name git
 * takes as no ref name, it is `failed` and GitHub is asked nothing. No token is in any result.
 */
class TagCreate(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    /** Tags [commit] — the `sha` of the stage's merge that ended `ok` — in [where]'s repository with [tag], the stage's built one. */
    fun perform(where: StageOnGitHub, commit: String?, tag: String?): Performed {
        if (commit == null) return Performed.Failed("no git.merge of ${where.stage} ended ok: there is no commit to tag — $ASKED_NOTHING")
        if (tag == null) return Performed.Failed("no release.build of ${where.stage} ended ok: there is no tag to make — $ASKED_NOTHING")
        if (!refName("$TAGS$tag")) return Performed.Failed("'$tag' is no ref name git takes as $TAGS$tag — $ASKED_NOTHING")
        val token = when (val minted = apps.mint(merger, listOf(where.repository.substringAfter('/')), PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed(minted.reason)
        }
        val path = "/repos/${where.repository}/git/ref/tags/${segments(tag)}"
        val there = when (val sent = rest.send("GET", path, token)) {
            is GitHubRest.Sent.NotReached -> return Performed.Failed(sent.reason)
            is GitHubRest.Sent.Answered -> sent.reply
        }
        when (there.status) {
            GitHubRest.OK -> {
                val at = when (val pointed = pointedAt(where, there, token)) {
                    is Pointed.At -> pointed.sha
                    is Pointed.Unknown -> return Performed.Failed(pointed.reason)
                }
                return if (at == commit) Performed.Ok(mapOf(TAG to tag))
                else Performed.Failed("the tag $tag of ${where.repository} is at $at, not at the merge's commit $commit")
            }
            NOT_FOUND -> Unit
            else -> return Performed.Failed(rest.refused("GET", path, there))
        }
        val refs = "/repos/${where.repository}/git/refs"
        val made = when (val sent = rest.send("POST", refs, token, buildJsonObject { put("ref", "$TAGS$tag"); put("sha", commit) })) {
            is GitHubRest.Sent.NotReached -> return Performed.Failed("${sent.reason} — GitHub may have made the tag $tag: a second release finds it")
            is GitHubRest.Sent.Answered -> sent.reply
        }
        return if (made.status == GitHubRest.CREATED) Performed.Ok(mapOf(TAG to tag)) else Performed.Failed(rest.refused("POST", refs, made))
    }

    private sealed interface Pointed {
        class At(val sha: String) : Pointed
        class Unknown(val reason: String) : Pointed
    }

    /** The commit a tag's ref points at: its object when a commit, the object of its tag object when annotated. */
    private fun pointedAt(where: StageOnGitHub, reply: GitHubRest.Reply, token: Token): Pointed {
        val target = (reply.json as? JsonObject)?.get("object") as? JsonObject ?: return Pointed.Unknown("GitHub's answer for the tag names no object")
        val sha = target.text("sha") ?: return Pointed.Unknown("GitHub's answer for the tag names no sha")
        if (target.text("type") != ANNOTATED) return Pointed.At(sha)
        val path = "/repos/${where.repository}/git/tags/$sha"
        val tagged = when (val sent = rest.send("GET", path, token)) {
            is GitHubRest.Sent.NotReached -> return Pointed.Unknown(sent.reason)
            is GitHubRest.Sent.Answered -> sent.reply
        }
        if (tagged.status != GitHubRest.OK) return Pointed.Unknown(rest.refused("GET", path, tagged))
        return ((tagged.json as? JsonObject)?.get("object") as? JsonObject)?.text("sha")?.let { Pointed.At(it) }
            ?: Pointed.Unknown("GitHub's answer to GET $path names no object")
    }

    companion object {
        /** What tagging asks of a token: reading and writing the repository's refs. */
        val PERMISSIONS: Map<String, String> = mapOf("contents" to "write")
        private const val TAG = "tag"
        private const val TAGS = "refs/tags/"
        private const val ANNOTATED = "tag"
        private const val NOT_FOUND = 404
        private const val ASKED_NOTHING = "GitHub was asked nothing"

        /** Whether git takes [ref] as a ref's name: `git check-ref-format`, which reads no repository. */
        fun refName(ref: String): Boolean = GitCommand().run(java.nio.file.Path.of("/"), "check-ref-format", ref).ok

        /** A tag's name in a URL's path: each of its parts encoded, the slashes between them kept. */
        private fun segments(tag: String): String = tag.split('/').joinToString("/") { java.net.URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20") }
    }
}

/**
 * `pr.close` (contracts.md §7, Amendment 37): as `kp-merger`, with a token minted for the stage's repository and for
 * [PERMISSIONS] alone, it closes the stage's pull request. One already closed, and none at all, are `ok`: there was
 * nothing to close, and the result says so. A merged one is `failed`.
 */
class PrClose(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    /** Closes [where]'s pull request: `ok` names it, or says why there was nothing to close. */
    fun perform(where: StageOnGitHub): Performed {
        val token = when (val minted = apps.mint(merger, listOf(where.repository.substringAfter('/')), PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed(minted.reason)
        }
        val pull = when (val looked = rest.stagePull(where, token)) {
            is Looked.Found -> looked.pull
            is Looked.None -> return Performed.Ok(mapOf(CLOSED to "$NOTHING: ${looked.why}"))
            is Looked.Failed -> return Performed.Failed(looked.reason)
        }
        if (pull.merged) return Performed.Failed("${pull.name} is merged: a merged pull request is not closed")
        if (pull.state != GitHubRest.OPEN) return Performed.Ok(mapOf(CLOSED to "$NOTHING: ${pull.name} was closed already"))
        val path = "/repos/${where.repository}/pulls/${pull.number}"
        val reply = when (val sent = rest.send("PATCH", path, token, buildJsonObject { put("state", "closed") })) {
            is GitHubRest.Sent.Answered -> sent.reply
            is GitHubRest.Sent.NotReached -> return Performed.Failed(sent.reason)
        }
        val state = (reply.json as? JsonObject)?.text("state")
        return when {
            reply.status != GitHubRest.OK -> Performed.Failed(rest.refused("PATCH", path, reply))
            state != "closed" -> Performed.Failed("GitHub's answer to PATCH $path leaves ${pull.name} ${state ?: "in no state"}")
            else -> Performed.Ok(mapOf(CLOSED to pull.name))
        }
    }

    companion object {
        /** What closing asks of a token: GitHub's `X-Accepted-GitHub-Permissions` for updating a pull request (S3.9 T1). */
        val PERMISSIONS: Map<String, String> = mapOf("pull_requests" to "write")
        private const val CLOSED = "closed"
        private const val NOTHING = "nothing to close"
    }
}

/** One issue to file: its [title] and its [body], before the line that names where it came from. */
data class Issue(val title: String, val body: String) {
    companion object {
        /** How long a title may be, in characters (Amendment 41's correction): GitHub names no limit; a Found line runs to hundreds. */
        const val TITLE = 200

        /** An item of `follow_ups` (Amendments 37, 41): its first line, cut at [TITLE] characters, is the title; its whole text is the body. */
        fun followUp(item: String): Issue = of(item)

        /** A `found` (Amendments 37, 41): its first line, cut at [TITLE] characters, is the title; its whole text is the body. */
        fun found(text: String): Issue = of(text)

        private fun of(text: String): Issue {
            val whole = text.trim()
            val first = whole.substringBefore('\n').trim()
            val cut = if (first.codePointCount(0, first.length) <= TITLE) first else first.substring(0, first.offsetByCodePoints(0, TITLE))
            return Issue(cut, whole)
        }
    }
}

/**
 * `issue.file` (contracts.md §7, Amendment 37): as `kp-merger`, with a token minted for the stage's repository and for
 * [PERMISSIONS] alone, it files each issue in the stage's repository, in order; each body ends with a line that names the
 * stage, the message that asked and the pull request. `ok` carries the issues' numbers, in order; if GitHub refuses one,
 * the operation is `failed`, names the numbers already filed, and files no further one. A request that got no answer —
 * GitHub not reached, or cut off before it answered — is `failed` too, and says that GitHub may have filed that issue:
 * it is not known, and a reader must look before filing it again (Amendment 41's correction).
 */
class IssueFile(private val apps: GitHubApps, private val merger: App, api: URI = GitHubApps.GITHUB, http: HttpClient = GitHubApps.client()) {
    private val rest = GitHubRest(api, http)

    /**
     * Files [issues] in [where]'s repository, in order, for the message [cause]: with none, GitHub is asked nothing. The
     * pull request the last line names is the stage's — `none` when the stage has none; a list GitHub could not give
     * files nothing.
     */
    fun perform(where: StageOnGitHub, cause: String, issues: List<Issue>): Performed {
        if (issues.isEmpty()) return Performed.Ok(mapOf(NUMBERS to emptyList<Int>()))
        val token = when (val minted = apps.mint(merger, listOf(where.repository.substringAfter('/')), PERMISSIONS)) {
            is Minted.Ok -> minted.token
            is Minted.Failed -> return Performed.Failed(minted.reason)
        }
        // KP S5.11 T9: an issue of a repository and no stage — the nightly's — names no pull request: it has no branch to look for one.
        val pull = if (where.branch.isEmpty()) "none" else when (val looked = rest.stagePull(where, token)) {
            is Looked.Found -> looked.pull.name
            is Looked.None -> "none"
            is Looked.Failed -> return Performed.Failed("no issue was filed: ${looked.reason}")
        }
        val last = "Filed for ${where.stage} · asked by $cause · pull request $pull"
        val path = "/repos/${where.repository}/issues"
        val filed = ArrayList<Int>()
        for ((index, issue) in issues.withIndex()) {
            val body = buildJsonObject {
                put("title", issue.title)
                put("body", if (issue.body.isEmpty()) last else "${issue.body}\n\n$last")
            }
            val before = if (filed.isEmpty()) "none" else filed.joinToString(", ") { "#$it" }
            val number = when (val sent = rest.send("POST", path, token, body)) {
                is GitHubRest.Sent.NotReached ->
                    return Performed.Failed("issue ${index + 1} of ${issues.size} got no answer, and GitHub may have filed it — it is not known: ${sent.reason} — filed before it: $before; none was asked for after it")
                is GitHubRest.Sent.Answered -> sent.reply.let { reply ->
                    val number = ((reply.json as? JsonObject)?.get("number") as? JsonPrimitive)?.intOrNull
                    when {
                        reply.status != GitHubRest.CREATED -> null to rest.refused("POST", path, reply)
                        number == null -> null to "GitHub's answer to POST $path names no issue number"
                        else -> number to null
                    }
                }
            }
            val (issued, why) = number
            if (issued == null) {
                return Performed.Failed("issue ${index + 1} of ${issues.size} was not filed, nor any after it: $why — filed: $before")
            }
            filed += issued
        }
        return Performed.Ok(mapOf(NUMBERS to filed.toList()))
    }

    companion object {
        /** What filing asks of a token: creating an issue, and reading the stage's pull request its last line names (S3.9 T1). */
        val PERMISSIONS: Map<String, String> = mapOf("issues" to "write", "pull_requests" to "read")
        private const val NUMBERS = "numbers"
    }
}
