package kp.facts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.FileSystems
import java.nio.file.Path
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * One observation of GitHub (Amendment 33): the stage's repository and pull request, read with the token handed over
 * for it. The repository and the branch are those of the stage's `worktree.create` record (Amendment 40), never its
 * list's first line. What it reads is read once, here, and kept nowhere after.
 */
internal class GitHubReading(
    private val reading: Reading, private val github: GitHub, private val access: GitHubAccess, private val http: HttpClient,
    /** KP S5.11: the repository a fact names by its key in `repos:` — a run's, master's — else the stage's. */
    private val named: String? = null,
) {
    private val asked: Asked get() = reading.asked
    private val stage: StageId by lazy { reading.stage() }
    private val made: MadeWorktree by lazy { reading.made(stage) }

    /** `<organization>/<repo>`: the repository its worktree was made in (Amendment 40), in the organization of §9's block. */
    private val repository: String by lazy { repositoryOf(named ?: made.repository, github) }

    /** Where the stage acts on GitHub (Amendments 37, 40): its repository, and its branch — the head of its pull request. */
    fun located(): Located = Located.At(repository, made.branch)

    private val authorization: String by lazy {
        when (val handed = access.token(repository)) {
            is Handed.Over -> handed.text
            is Handed.Withheld -> throw Missing("no token to read $repository: ${handed.reason}")
        }
    }

    /** The stage's pull request — the one whose head is the stage's branch: the open one, else the one made last — or null when there is none. */
    private val pull: PullRequest? by lazy {
        val branch = made.branch
        val path = "repos/$repository/pulls"
        val all = pages(path, mapOf("head" to "${github.organization}:$branch", "state" to "all")).map { PullRequest.of(it, path) }
        val open = all.filter { it.state == "open" }
        when {
            open.size > 1 -> throw Ambiguous("$repository holds ${open.size} open pull requests whose head is $branch: ${open.joinToString(", ") { "#${it.number}" }}")
            open.size == 1 -> open.single()
            else -> all.maxWithOrNull(compareBy<PullRequest> { it.created }.thenBy { it.number })
        }
    }

    private fun none(): String = "$repository holds no pull request whose head is ${made.branch}"

    private fun pullRequest(): PullRequest = pull ?: throw Missing(none())

    fun ready(): Observation = pull?.let { Observation.Value(it.state == "open" && !it.draft, it.evidence(repository)) } ?: Observation.Value(false, none())

    fun closed(): Observation = pull?.let { Observation.Value(it.state == "closed" && it.mergedAt == null, it.evidence(repository)) } ?: Observation.Value(false, none())

    fun merged(): Observation = pull?.let { Observation.Value(it.mergedAt != null, it.evidence(repository)) } ?: Observation.Value(false, none())

    /**
     * KP S5.10 T11: `pr.merge_commit` — the commit GitHub merged the stage's pull request as, its `merge_commit_sha`: what the exit's
     * build and the retro's page read of a merge the office did not ask — the Admin's by hand — as of one it did. Unknown until merged.
     */
    fun mergeCommit(): Observation {
        val merged = pull?.takeIf { it.mergedAt != null } ?: throw Missing("the stage's pull request is not merged: it has no merge commit")
        val commit = merged.mergeCommit ?: throw Missing("GitHub's pull request ${merged.number} names no merge_commit_sha")
        return Observation.Value(commit, merged.evidence(repository) + ", merged as ${commit.take(SHORT)}")
    }

    fun head(): Observation = pullRequest().let { Observation.Value(it.head, it.evidence(repository)) }

    /**
     * `ci.state` of a sha, from its check runs: none — there is none; pending — one is not completed; red — all are
     * completed and one ended otherwise than success, neutral or skipped; green — all are completed and each ended so.
     */
    fun ciState(): Observation = checksOf(sha("sha"))

    /** The check runs of [sha], read as `ci.state` reads them. */
    private fun checksOf(sha: String): Observation.Value {
        val path = "repos/$repository/commits/$sha/check-runs"
        val runs = pages(path, emptyMap(), "check_runs").map { run ->
            Run(run.text("name") ?: "a check run", run.text("status") ?: throw Missing("a check run of $sha in GitHub's answer to GET $path has no status"), run.text("conclusion"))
        }
        val value = when {
            runs.isEmpty() -> "none"
            runs.any { it.status != "completed" } -> "pending"
            runs.any { it.conclusion !in PASSING } -> "red"
            else -> "green"
        }
        val listed = runs.joinToString("; ") { "${it.name}: ${it.status}${it.conclusion?.let { c -> " $c" }.orEmpty()}" }
        return Observation.Value(value, "$repository ${sha.take(SHORT)}: ${runs.size} check ${if (runs.size == 1) "run" else "runs"}${if (runs.isEmpty()) "" else " — $listed"}")
    }

    /**
     * KP S5.11 T5 (D-443): the conclusion of a run the office dispatched — `gate.run`, `nightly.run`, `nightly.taken_out` — `pending` while GitHub has not completed it, `green` when
     * it ended success, `red` when it ended otherwise — from GitHub's run itself, never from a check of a commit.
     */
    fun runConclusion(): Observation = run().let { (json, path) ->
        val status = json.text("status") ?: throw Missing("GitHub's answer to GET $path has no status")
        val conclusion = json.text("conclusion")
        val value = when {
            status != "completed" -> "pending"
            conclusion == "success" -> "green"
            else -> "red"
        }
        Observation.Value(value, "$repository run ${asked.text("run")}: $status${conclusion?.let { " $it" }.orEmpty()} on ${json.text("head_sha")?.take(SHORT) ?: "no commit"}")
    }

    /** KP S5.11 T5: `run.commit` — the commit the run ran on, GitHub's `head_sha`: where `kp/gate` is written. */
    fun runCommit(): Observation = run().let { (json, path) ->
        val sha = json.text("head_sha")?.takeIf { SHA.matches(it) } ?: throw Missing("GitHub's answer to GET $path has no head_sha")
        Observation.Value(sha, "$repository run ${asked.text("run")}: on ${json.text("head_branch") ?: "no branch"} at ${sha.take(SHORT)}")
    }

    /**
     * KP S6.7 T6, T8 (contracts.md §7 "For S6.7", Amendment 138): `whole.run` — the whole check the office started on the repository
     * that builds it, by its id: `pending` while GitHub has not completed it, `green` success, `cancelled` when GitHub cancelled it,
     * `red` when it ended otherwise — GitHub's run and its own verdict; the office writes no status of it (D-450).
     */
    fun wholeRun(): Observation {
        // KP S6.7 T8: run '' is a start GitHub did not make — read from the log: the stage's last start of its whole check failed.
        if (asked.text("run").isEmpty()) return unstarted()
        val (json, path) = run()
        val status = json.text("status") ?: throw Missing("GitHub's answer to GET $path has no status")
        val conclusion = json.text("conclusion")
        // A run whose failed jobs the office asked again is pending until GitHub shows the attempt that asking made: the end of the
        // attempt before it is not this one's.
        val attempt = json.number("run_attempt") ?: 1L
        val owed = 1L + ops(RERUN).count { it.phase == OK_PHASE && text(it.result, RUN_KEY) == asked.text("run") }
        val value = if (attempt < owed) "pending" else whole(status, conclusion)
        return Observation.Value(value, "$repository run ${asked.text("run")} (attempt $attempt${if (attempt < owed) ", of $owed asked" else ""}): " +
            "$status${conclusion?.let { " $it" }.orEmpty()} on ${json.text("head_sha")?.take(SHORT) ?: "no commit"}")
    }

    /** `whole.run` of run '': `not_started` when the stage's last start of its whole check failed; else what was missing. */
    private fun unstarted(): Observation {
        val starts = starts()
        val last = starts.lastOrNull() ?: throw Missing("the log holds no whole check the office asked to start for ${asked.text("stage")}")
        if (last.second != FAILED_PHASE) throw Missing("the last whole check the office asked for ${asked.text("stage")} was started (${last.second}): it has a run")
        return Observation.Value(NOT_STARTED, "the office asked GitHub to start the whole check of ${asked.text("stage")}; the start failed: ${last.third}")
    }

    /**
     * KP S6.7 T8: `whole.again` — how many times the office asked the whole check again: for a run, the runs of its failed jobs it
     * asked (each `workflow.rerun` requested for it); for run '', the starts it asked again for the stage (a start whose request
     * says `again`) since its last start from a review. Read from the log alone.
     */
    fun wholeAgain(): Observation {
        val run = asked.text("run")
        if (run.isNotEmpty()) {
            val reruns = ops(RERUN).count { it.phase == REQUESTED_PHASE && text(it.with, RUN_KEY) == run }
            return Observation.Value(reruns, "the office asked run $run's failed jobs again $reruns time(s)")
        }
        val again = starts().map { it.first }.takeLastWhile { it }.size
        return Observation.Value(again, "the office asked the whole check of ${asked.text("stage")} to start again $again time(s) since its last start from a review")
    }

    /**
     * KP S6.7 T8: `whole.red_cases` — what is red in the run's latest attempt, as GitHub's API says it: each job that did not pass, its
     * failed steps, and each annotation GitHub wrote on it; then the run's page, where its log names each case. Cut at [CASES] characters.
     */
    fun wholeRedCases(): Observation {
        val run = asked.text("run").also { if (!RUN_ID.matches(it)) throw Missing("the parameter 'run' is '$it', which is no run's id") }
        val path = "repos/$repository/actions/runs/$run/jobs"
        val jobs = pages(path, emptyMap(), field = "jobs").filter { it.text("conclusion") !in PASSING && it.text("status") == "completed" }
        val lines = jobs.flatMap { job ->
            val steps = (job["steps"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { it.text("conclusion") == "failure" }.mapNotNull { it.text("name") }
            val id = (job["id"] as? JsonPrimitive)?.content
            val notes = id?.takeIf { RUN_ID.matches(it) }?.let { checkRun ->
                val at = "repos/$repository/check-runs/$checkRun/annotations"
                pages(at, emptyMap()).filter { it.text("annotation_level") == "failure" }.map { note ->
                    listOfNotNull(note.text("path")?.takeIf { it != ".github" }, note.text("title"), note.text("message")).filter { it.isNotBlank() }.joinToString(": ")
                }
            }.orEmpty()
            listOf("job ${job.text("name") ?: id}: ${job.text("conclusion")}" + if (steps.isEmpty()) "" else " at ${steps.joinToString(", ")}") + notes.map { "  $it" }
        }
        val page = "https://github.com/$repository/actions/runs/$run"
        val said = (lines.ifEmpty { listOf("no job of the run's latest attempt failed") } + "the log: $page").joinToString("\n")
        return Observation.Value(if (said.length <= CASES) said else said.take(CASES - 1) + "…", "$repository run $run: ${jobs.size} job(s) not passed")
    }

    /** The office's starts of the stage's whole check, in order: whether each was asked again, how it ended, and why it failed. */
    private fun starts(): List<Triple<Boolean, String, String>> {
        val stage = asked.text("stage")
        val all = ops(DISPATCH)
        val requests = all.filter { it.phase == REQUESTED_PHASE && text(it.with, PURPOSE) == WHOLE && text(it.with, STAGE_KEY) == stage }
        return requests.map { request ->
            val after = all.drop(all.indexOf(request) + 1).firstOrNull { it.cause == request.cause && it.phase != REQUESTED_PHASE }
            Triple(text(request.with, AGAIN) != null, after?.phase ?: "in flight", after?.reason ?: "")
        }
    }

    private fun ops(name: String): List<kp.model.Op> = reading.log.counted().filterIsInstance<kp.model.Op>().filter { it.op == name }

    private fun text(json: JsonObject?, key: String): String? = (json?.get(key) as? JsonPrimitive)?.content

    /**
     * KP S6.7 T6, T7 (Amendment 138): `pr.whole_check` on a sha — the whole check on that head, found by its head and its workflow
     * (`check-full.yml`), never by its time: GitHub's newest run of it on that commit, as [wholeRun] words it; `none` when the office
     * asked it for the stage — whether the start ended ok, failed or is in flight — and GitHub holds no run on this head; `not_asked`
     * when the log holds no whole check the office asked to start for the stage — a stage under the rules before S6.7's, which nobody started one for. Two heads in a row are two runs.
     */
    fun wholeCheck(): Observation {
        val sha = sha("sha")
        // KP S6.7 review-098 B2: a start asked is a start, however it ended — one that failed, or is still in flight, reads `none`
        // on a head with no run, and holds the merge; only a stage the office never asked one for is `not_asked`.
        val started = reading.log.counted().filterIsInstance<kp.model.Op>().any { op ->
            val said = if (op.phase == REQUESTED_PHASE) op.with else op.result
            op.op == DISPATCH && (said?.get(PURPOSE) as? JsonPrimitive)?.content == WHOLE && (said?.get(STAGE_KEY) as? JsonPrimitive)?.content == stage.id
        }
        if (!started) return Observation.Value(NOT_ASKED, "the log holds no whole check the office asked to start for ${stage.id}")
        val path = "repos/$repository/actions/workflows/$WHOLE_WORKFLOW/runs"
        val runs = pages(path, mapOf("head_sha" to sha), field = "workflow_runs")
        val newest = runs.maxByOrNull { (it["id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L }
            ?: return Observation.Value(NONE, "$repository ${sha.take(SHORT)}: no run of $WHOLE_WORKFLOW on this head")
        val status = newest.text("status") ?: throw Missing("GitHub's answer to GET $path lists a run with no status")
        val conclusion = newest.text("conclusion")
        return Observation.Value(whole(status, conclusion), ("$repository ${sha.take(SHORT)}: $WHOLE_WORKFLOW run ${newest["id"]} (attempt " +
            "${newest.number("run_attempt") ?: 1}, of ${runs.size} on this head) $status${conclusion?.let { " $it" }.orEmpty()}, started " +
            (newest.text("run_started_at") ?: newest.text("created_at") ?: "")).trimEnd())
    }

    private fun whole(status: String, conclusion: String?): String = when {
        status != "completed" -> "pending"
        conclusion == "success" -> "green"
        conclusion == "cancelled" -> "cancelled"
        else -> "red"
    }

    /** The run the parameter `run` names — its number — and the path it was read at. */
    private fun run(): Pair<JsonObject, String> {
        val run = asked.text("run").also { if (!RUN_ID.matches(it)) throw Missing("the parameter 'run' is '$it', which is no run's id") }
        val path = "repos/$repository/actions/runs/$run"
        return single(path, emptyMap()) to path
    }

    /**
     * KP S5.11 T7 (D-443): `pr.gate` on a sha — the last status `kp/gate` on that commit written by `kp-merger`, as GitHub lists a
     * commit's statuses, newest first: `green` for success, `red` for failure or error, `pending`; `none` when it wrote none. A
     * status of that context written by anyone else is not read: only `kp-merger`'s counts, as the ruleset requires it.
     */
    fun gateOn(): Observation {
        val sha = sha("sha")
        val path = "repos/$repository/commits/$sha/statuses"
        val ours = pages(path, emptyMap()).filter { it.text("context") == GATE_CONTEXT && (it["creator"] as? JsonObject)?.text("login") == MERGER_LOGIN }
        val last = ours.firstOrNull() ?: return Observation.Value("none", "$repository ${sha.take(SHORT)}: no $GATE_CONTEXT by $MERGER_LOGIN")
        val value = when (last.text("state")) {
            "success" -> "green"
            "failure", "error" -> "red"
            "pending" -> "pending"
            else -> throw Missing("$repository ${sha.take(SHORT)}: $MERGER_LOGIN's $GATE_CONTEXT is '${last.text("state")}', no state of a status")
        }
        return Observation.Value(value, "$repository ${sha.take(SHORT)}: $GATE_CONTEXT ${last.text("state")} by $MERGER_LOGIN, ${last.text("updated_at") ?: ""}".trimEnd())
    }

    /**
     * KP S5.11 T10: `master.check` — master's whole check: the check runs of the head of the repository's default branch, read as
     * `ci.state` reads a sha's; GitHub's own push trigger runs it after every merge (architecture.md §10.8, G2).
     */
    fun masterCheck(): Observation {
        val about = single("repos/$repository", emptyMap())
        val branch = about.text("default_branch") ?: throw Missing("GitHub's answer to GET repos/$repository names no default_branch")
        val head = single("repos/$repository/commits/$branch", emptyMap()).text("sha")?.takeIf { SHA.matches(it) }
            ?: throw Missing("GitHub's answer to GET repos/$repository/commits/$branch names no sha")
        val read = checksOf(head)
        return Observation.Value(read.value, "$branch at ${head.take(SHORT)}: ${read.evidence}")
    }

    /**
     * `pr.review_on` a sha: the state of the last review submitted on that commit by the App that §9 gives the reviewer's
     * role, under the name GitHub shows for it; none when it left none there. A review by anyone else is not read.
     */
    fun reviewOn(): Observation {
        val sha = sha("sha")
        val pull = pullRequest()
        val name = when (val handed = access.reviewer()) {
            is Handed.Over -> handed.text
            is Handed.Withheld -> throw Missing("the name GitHub shows for the reviewer's App is not known: ${handed.reason}")
        }
        val login = "$name[bot]"
        val path = "repos/$repository/pulls/${pull.number}/reviews"
        val reviews = pages(path, emptyMap()).filter { review ->
            (review["user"] as? JsonObject)?.text("login") == login && review.text("commit_id") == sha && review.text("submitted_at") != null
        }
        // Every review's time is read, the last's and the others': one in another shape is unknown, whichever it is.
        val last = reviews.map { it to time(it.text("submitted_at").orEmpty(), "a review's submitted_at", path) }.maxByOrNull { it.second }?.first
            ?: return Observation.Value("none", "$repository#${pull.number}: no review by $login on ${sha.take(SHORT)}")
        val state = last.text("state")
        val value = REVIEW_STATES[state]
            ?: throw Missing("$repository#${pull.number}: $login's last review on ${sha.take(SHORT)} is '$state', a state Amendment 33 does not give")
        return Observation.Value(value, "$repository#${pull.number}: $login's last review on ${sha.take(SHORT)}, submitted ${last.text("submitted_at")}, of ${reviews.size}")
    }

    /**
     * `pr.commits_since` a message: the commits the head now holds that the head its judgement observed did not — GitHub's
     * comparison of the two, `ahead_by`. A message whose judgement observed no head, or a head GitHub no longer knows: unknown.
     */
    fun commitsSince(): Observation {
        val message = asked.text("message")
        val then = reading.log.observedHead(message) ?: throw Missing("the judgement of $message observed no pr.head")
        if (!SHA.matches(then)) throw Missing("the judgement of $message observed '$then', which is no sha")
        val pull = pullRequest()
        val path = "repos/$repository/compare/$then...${pull.head}"
        val compared = try {
            single(path, emptyMap())
        } catch (missing: Missing) {
            throw Missing("GitHub does not compare the head $message observed, ${then.take(SHORT)}, with ${pull.head.take(SHORT)} — ${missing.message}")
        }
        val ahead = (compared["ahead_by"] as? JsonPrimitive)?.intOrNull ?: throw Missing("GitHub's answer to GET $path holds no ahead_by")
        return Observation.Value(ahead, "$repository ${then.take(SHORT)}...${pull.head.take(SHORT)}: ahead by $ahead (observed by the judgement of $message)")
    }

    /**
     * `pr.blocker_responses` for ids: those for which a comment on the pull request, written by its author after the stage's
     * last `verdict` or `re-verdict` was delivered, holds a line that begins with the id — or with a list marker and then
     * the id (Amendment 38): `- `, `* `, `+ `, `1. ` — and is followed by something that is neither a letter nor a digit.
     */
    fun blockerResponses(): Observation {
        val ids = asked.texts("ids")
        val since = reading.log.lastDelivered(stage.id, VERDICTS) ?: throw Missing("no verdict or re-verdict of ${stage.id} is delivered on the log")
        val after = try {
            Instant.parse(since)
        } catch (_: DateTimeParseException) {
            throw Missing("the log dates ${stage.id}'s last verdict '$since', which is no time")
        }
        val pull = pullRequest()
        val path = "repos/$repository/issues/${pull.number}/comments"
        val comments = pages(path, emptyMap()).filter { comment ->
            (comment["user"] as? JsonObject)?.text("login") == pull.author &&
                comment.text("created_at")?.let { time(it, "a comment's created_at", path).isAfter(after) } == true
        }
        val lines = comments.flatMap { (it.text("body") ?: "").lines() }
        val answered = ids.filter { id -> lines.any { line -> answers(line, id) } }
        return Observation.Value(answered, "$repository#${pull.number}: ${comments.size} ${if (comments.size == 1) "comment" else "comments"} by ${pull.author} after $since")
    }

    /** `pr.evidence_present`: the description holds the six headings of the hand-off (EV-1), and text under `## Verified`. */
    fun evidencePresent(): Observation {
        val pull = pullRequest()
        val lines = pull.body.lines()
        val missing = HEADINGS.filter { heading -> lines.none { it.startsWith(heading) } }
        val verified = lines.indexOfFirst { it.startsWith(VERIFIED) }
        val under = if (verified < 0) emptyList() else lines.drop(verified + 1).takeWhile { !it.startsWith("## ") }
        val present = missing.isEmpty() && under.any { it.isNotBlank() }
        val evidence = when {
            missing.isNotEmpty() -> "the description of $repository#${pull.number} has no ${missing.joinToString(", ")}"
            !present -> "the description of $repository#${pull.number} has no text under $VERIFIED"
            else -> "the description of $repository#${pull.number}: the six headings, and ${under.count { it.isNotBlank() }} lines under $VERIFIED"
        }
        return Observation.Value(present, evidence)
    }

    /**
     * `git.pin_files_touched` (contracts.md §4.4, Amendment 118): the pull request's changed files among the `pin_files` of
     * its effort's profile, each a glob as a glob — a file's name, or the one it had before a rename; every page read. No
     * pull request is 0. An effort no profile names has none; the profiles not handed over is what was missing.
     */
    fun pinFilesTouched(): Observation {
        val pins = reading.where.pins ?: throw Missing("the profiles' pin files were not handed to this reader")
        val globs = pins.files[stage.effort].orEmpty()
        val pull = pull ?: return Observation.Value(0, none())
        val path = "repos/$repository/pulls/${pull.number}/files"
        val files = pages(path, emptyMap()).flatMap { file ->
            listOfNotNull(file.text("filename") ?: throw Missing("a file in GitHub's answer to GET $path has no filename"), file.text("previous_filename"))
        }.distinct()
        val matchers = globs.map { FileSystems.getDefault().getPathMatcher("glob:$it") }
        val touched = files.filter { file -> runCatching { Path.of(file) }.getOrNull()?.let { name -> matchers.any { it.matches(name) } } == true }
        val profile = if (globs.isEmpty()) "no pin file in the profile of ${stage.effort}" else "pin files ${globs.joinToString(", ")}"
        return Observation.Value(touched.size, "$repository#${pull.number}: ${files.size} changed ${if (files.size == 1) "file" else "files"}; $profile" +
            if (touched.isEmpty()) "; none touched" else "; touched: ${touched.joinToString(", ")}")
    }

    /** Whether [line] answers [id]: it begins with the id, after a list marker or with none, and no letter or digit follows the id. */
    private fun answers(line: String, id: String): Boolean {
        val rest = LIST_MARKER.find(line)?.let { line.substring(it.range.last + 1) } ?: line
        return rest.length > id.length && rest.startsWith(id) && !rest[id.length].isLetterOrDigit()
    }

    /** A time GitHub gives — ISO 8601, in UTC — [what] in its answer to GET [path]; in any other shape what was missing (Amendment 38). */
    private fun time(text: String, what: String, path: String): Instant = try {
        Instant.parse(text)
    } catch (_: DateTimeParseException) {
        throw Missing("$what in GitHub's answer to GET $path is '$text', which is no time in the shape GitHub gives")
    }

    private fun sha(name: String): String = asked.text(name).also { if (!SHA.matches(it)) throw Missing("the parameter '$name' is '$it', which is no sha") }

    /** One answer of GitHub: the JSON object at [path] with [query]. */
    private fun single(path: String, query: Map<String, String>): JsonObject =
        get(url(path, query), path).json as? JsonObject ?: throw Missing("GitHub's answer to GET $path is no JSON object")

    /**
     * Every item of the list at [path] — the answer itself, or its field [field] — on every page GitHub gives: the next
     * page is the `Link` header's `rel="next"`, and it is followed only on GitHub's own [GitHub.api].
     */
    private fun pages(path: String, query: Map<String, String>, field: String? = null): List<JsonObject> {
        val items = ArrayList<JsonObject>()
        var next: URI? = url(path, query + ("per_page" to PER_PAGE))
        while (next != null) {
            val page = get(next, path)
            val list = (if (field == null) page.json else (page.json as? JsonObject)?.get(field)) as? JsonArray
                ?: throw Missing("GitHub's answer to GET $path is no list${field?.let { " in '$it'" }.orEmpty()}")
            items += list.map { it as? JsonObject ?: throw Missing("GitHub's answer to GET $path lists what is no object") }
            next = page.next?.let { link ->
                val target = URI.create(link)
                if (!target.toString().startsWith(github.api.toString())) throw Missing("GitHub's next page of GET $path is not under ${github.api}")
                target
            }
        }
        return items
    }

    private class Page(val json: JsonElement, val next: String?)

    /** One request, made once; a failure is what was missing — GitHub's reason, never the token. */
    private fun get(url: URI, path: String): Page {
        val request = HttpRequest.newBuilder(url).timeout(GitHubFacts.TIMEOUT).GET()
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", API_VERSION)
            .header("Authorization", authorization)
            .build()
        val response = try {
            http.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (error: IOException) {
            throw Missing("GitHub did not answer GET $path: ${error.javaClass.simpleName}${error.message?.let { ": $it" }.orEmpty()}")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Missing("interrupted while asking GitHub GET $path")
        }
        val json = try {
            Json.parseToJsonElement(response.body())
        } catch (_: IllegalArgumentException) {
            null
        }
        if (response.statusCode() !in 200..299) throw Missing(refused(response, path, json))
        return Page(json ?: throw Missing("GitHub's answer to GET $path is not JSON"), next(response.headers().firstValue("link").orElse(null)))
    }

    /** GitHub's reason: the status and its `message`; a limit says so, with when it lifts. */
    private fun refused(response: HttpResponse<String>, path: String, json: JsonElement?): String {
        val message = (json as? JsonObject)?.text("message")
        val said = "GitHub answered ${response.statusCode()} to GET $path" + (message?.let { ": $it" } ?: "")
        val headers = response.headers()
        val remaining = headers.firstValue("x-ratelimit-remaining").orElse(null)
        val retry = headers.firstValue("retry-after").orElse(null)
        val limited = response.statusCode() == TOO_MANY || (response.statusCode() == FORBIDDEN && (remaining == "0" || retry != null))
        if (!limited) return said
        val reset = headers.firstValue("x-ratelimit-reset").orElse(null)?.toLongOrNull()?.let { Instant.ofEpochSecond(it).toString() }
        val lifts = listOfNotNull(remaining?.let { "x-ratelimit-remaining $it" }, reset?.let { "resets $it" }, retry?.let { "retry-after ${it}s" }).joinToString(", ")
        return "GitHub limits: $said${if (lifts.isEmpty()) "" else " ($lifts)"}"
    }

    private fun url(path: String, query: Map<String, String>): URI {
        val encoded = query.entries.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }
        return URI.create(github.api.toString().removeSuffix("/") + "/" + path + if (encoded.isEmpty()) "" else "?$encoded")
    }

    private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8)

    /** A stage's pull request as GitHub lists it: the fields Amendment 33 reads. */
    private class PullRequest(
        val number: Int,
        val state: String,
        val draft: Boolean,
        val mergedAt: String?,
        val head: String,
        val author: String,
        val body: String,
        val created: String,
        /** KP S5.10 T11: the commit it was merged as; null when GitHub names none. */
        val mergeCommit: String? = null,
    ) {
        fun evidence(repository: String): String =
            "$repository#$number: $state${if (draft) ", a draft" else ""}${mergedAt?.let { ", merged $it" } ?: ""}, head ${head.take(SHORT)}"

        companion object {
            fun of(json: JsonObject, path: String): PullRequest {
                fun lacks(field: String): Nothing = throw Missing("a pull request in GitHub's answer to GET $path has no $field")
                return PullRequest(
                    number = (json["number"] as? JsonPrimitive)?.intOrNull ?: lacks("number"),
                    state = json.text("state") ?: lacks("state"),
                    draft = (json["draft"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull() ?: lacks("draft"),
                    mergedAt = json["merged_at"].let { if (it == null) lacks("merged_at") else (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull && p.isString }?.content },
                    head = ((json["head"] as? JsonObject)?.text("sha"))?.takeIf { SHA.matches(it) } ?: lacks("head.sha"),
                    author = ((json["user"] as? JsonObject)?.text("login")) ?: lacks("user.login"),
                    body = json.text("body") ?: "",
                    created = json.text("created_at") ?: lacks("created_at"),
                    mergeCommit = json.text("merge_commit_sha")?.takeIf { SHA.matches(it) },
                )
            }
        }
    }

    private class Run(val name: String, val status: String, val conclusion: String?)

    companion object {
        /** The REST API's version every request names: GitHub's default, which it still serves. */
        const val API_VERSION = "2022-11-28"
        private const val PER_PAGE = "100"
        private const val SHORT = 7
        private const val FORBIDDEN = 403
        private const val TOO_MANY = 429
        private val NAME = Regex("[A-Za-z0-9._-]+")
        private val SHA = Regex("[0-9a-fA-F]{7,40}")
        private val RUN_ID = Regex("[0-9]{1,20}")
        /** KP S6.7 T6: the whole check — the workflow, the purpose its start names in the log, and what `pr.whole_check` answers apart. */
        const val WHOLE_WORKFLOW = "check-full.yml"
        const val WHOLE = "whole"
        private const val NOT_ASKED = "not_asked"
        private const val NONE = "none"
        private const val DISPATCH = "workflow.dispatch"
        /** KP S6.7 T8: a run's failed jobs asked again; a start asked again; a start GitHub did not make; the red cases' length. */
        private const val RERUN = "workflow.rerun"
        private const val AGAIN = "again"
        private const val NOT_STARTED = "not_started"
        private const val REQUESTED_PHASE = "requested"
        private const val FAILED_PHASE = "failed"
        private const val RUN_KEY = "run"
        private const val CASES = 1500
        private const val OK_PHASE = "ok"
        private const val PURPOSE = "purpose"
        private const val STAGE_KEY = "stage"
        /** KP S5.11: the status the office writes (D-443), and the login GitHub shows for the App that writes it. */
        const val GATE_CONTEXT = "kp/gate"
        const val MERGER_LOGIN = "kp-merger[bot]"
        private val PASSING = setOf("success", "neutral", "skipped")
        private val REVIEW_STATES = mapOf("APPROVED" to "approved", "CHANGES_REQUESTED" to "changes_requested", "COMMENTED" to "commented")
        private val VERDICTS = setOf("verdict", "re-verdict")
        private const val VERIFIED = "## Verified"
        private val HEADINGS = listOf("## Stage", "## What landed", "## DONE line", VERIFIED, "## Not in this stage", "## Found while doing")
        private val LINK_NEXT = Regex("<([^>]+)>;\\s*rel=\"next\"")
        /** A list marker at a line's beginning: a dash, a star or a plus, or a number and a dot — then a space or more (Amendment 38). */
        private val LIST_MARKER = Regex("^(?:[-*+]|[0-9]+\\.)\\s+")

        private fun next(link: String?): String? = link?.let { LINK_NEXT.find(it)?.groupValues?.get(1) }

        /** `<organization>/<repo>` for the repository [repo] — its key in `repos:` — in [github]'s organization; what is wrong when GitHub gives no such name. */
        fun repositoryOf(repo: String, github: GitHub): String {
            if (!NAME.matches(repo) || !NAME.matches(github.organization)) throw Missing("'${github.organization}/$repo' is no repository name GitHub gives")
            return "${github.organization}/$repo"
        }

        private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.number(name: String): Long? = (this[name] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
    }
}
