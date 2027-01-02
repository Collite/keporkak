package kp.facts

import java.io.IOException
import java.io.UncheckedIOException
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

/**
 * GitHub as `kp-facts` reads it (contracts.md §9, the block `github:`; §4.4, Amendment 33): the [organization] a stage's
 * repository is in, and the root of GitHub's REST [api].
 */
data class GitHub(val organization: String, val api: URI = URI.create("https://api.github.com/"))

/**
 * What `kp-facts` is handed to read GitHub with (Amendment 33): `kp-ops` mints, `kp-facts` is handed a token and reads.
 * The daemon asks for each observation afresh: nothing is kept from one judgement for the next.
 */
interface GitHubAccess {
    /** The `Authorization` value of a token narrowed to [repository] — `<organization>/<repo>` — and to reading; or why there is none. */
    fun token(repository: String): Handed

    /** The name GitHub shows for the App that `github.seats` gives the reviewer's role (§9); or why it is not known. */
    fun reviewer(): Handed
}

/** What [GitHubAccess] hands over: a text, or why there is none. */
sealed interface Handed {
    /** The text handed over. It is not shown: [toString] hides it, as a token's must be. */
    class Over(val text: String) : Handed {
        override fun toString(): String = "Handed.Over(…)"
    }

    data class Withheld(val reason: String) : Handed
}

/**
 * Where a stage acts on GitHub (contracts.md §4.4, Amendments 33, 40; §7, Amendment 37): the stage's repository,
 * `<organization>/<repo>`, and its branch, whose pull request is the stage's — each as its `worktree.create` record names
 * it; or what was missing to tell.
 */
sealed interface Located {
    data class At(val repository: String, val branch: String) : Located
    data class Unknown(val missing: String) : Located
}

/**
 * The observers of GitHub (contracts.md §4.4, Amendment 33): a stage's pull request — the one whose head is its branch, in
 * its repository, both as its `worktree.create` record names them (Amendment 40) — and the check runs of a sha. They read with the token they are
 * handed and write nothing; a list GitHub gives in pages is read to its end; a request that fails makes the fact unknown,
 * with the reason, and nothing is tried again or kept. Amendment 32's reading of the list, of a parameter left out and of
 * unknown holds here too.
 */
class GitHubFacts(
    private val where: Checkouts,
    private val log: WhatTheLogKnows,
    private val github: GitHub,
    private val access: GitHubAccess,
    private val http: HttpClient = client(),
) {
    /**
     * `kp-facts`' entry for GitHub's facts: [fact] with its [params] — each a text, or a list of texts — answered with a
     * value and its evidence, or unknown with the reason. Nothing is thrown for what GitHub or the world lacks.
     */
    fun observe(fact: String, params: Map<String, Any> = emptyMap()): Observation {
        if (fact !in ANSWERED) return Observation.Unknown("kp-facts does not read '$fact' from GitHub")
        if (fact == PIN_UNANNOUNCED) return unannounced(params)
        val read = READERS.getValue(fact)
        return try {
            val reading = Reading(where, log, Git(null), Asked(params))
            // KP S5.11: a fact of a repository the rules name — a run's, master's — reads no stage.
            if (fact in OF_A_REPOSITORY) return GitHubReading(reading, github, access, http, named = Asked(params).text(REPO)).read()
            // A stage with no worktree.create record has no repository: that is what is unknown, first (Amendment 43).
            reading.made(reading.stage())
            GitHubReading(reading, github, access, http).read()
        } catch (missing: Missing) {
            Observation.Unknown(missing.message)
        } catch (ambiguous: Ambiguous) {
            Observation.Unknown(ambiguous.message)
        } catch (error: IOException) {
            Observation.Unknown(error.toString())
        } catch (error: UncheckedIOException) {
            Observation.Unknown(error.cause.toString())
        }
    }

    /**
     * `stage.pin_unannounced` (contracts.md §4.4, §7 "For S4.5", Amendment 118): the stage's pull request touches a pin
     * file and its list does not say that it moves a pin. Never unknown for a stage that has a list — the rule reads it
     * under `not` (`T-35`), where an unknown would merge: a list that moves a pin is false, with GitHub not asked; a stage
     * with no `worktree.create` record, or no pull request, is false; a pull request whose files cannot be read is true,
     * and its evidence says why — a refusal, never a merge. So is a list that cannot be read, or whose head line's `Pins:`
     * cannot (two of them, say): what it announces is not known, and it is not merged until it is. Unknown only for a stage
     * with no list at all. Its evidence names the pin files touched.
     */
    private fun unannounced(params: Map<String, Any>): Observation = try {
        val reading = Reading(where, log, Git(null), Asked(params))
        val stage = reading.stage()
        // A stage with no list and no worktree is unknown as GitHub's every fact is: for want of the record (Amendment 43).
        val (list, moves) = try {
            reading.stageList(stage).let { list -> list to list.moves() }
        } catch (missing: Missing) {
            if (log.worktree(stage.id) == null) throw Missing(noWorktreeRecord(stage.id))
            if (missing.message.startsWith(NO_LIST)) throw missing
            return unreadList(missing.message)
        } catch (ambiguous: Ambiguous) {
            return unreadList(ambiguous.message)
        } catch (large: TooLarge) {
            return unreadList(large.message)
        } catch (error: IOException) {
            return unreadList(error.toString())
        } catch (error: UncheckedIOException) {
            return unreadList(error.cause.toString())
        }
        when {
            moves.isNotEmpty() -> Observation.Value(false, "${list.text.path}: its list moves ${moves.joinToString(", ") { "${it.what} ${it.old} → ${it.new}" }}")
            log.worktree(stage.id) == null -> Observation.Value(false, "${noWorktreeRecord(stage.id)}: no pull request yet")
            else -> {
                val touched = try {
                    GitHubReading(reading, github, access, http).pinFilesTouched() as Observation.Value
                } catch (missing: Missing) {
                    unreadable(missing.message)
                } catch (ambiguous: Ambiguous) {
                    unreadable(ambiguous.message)
                } catch (large: TooLarge) {
                    unreadable(large.message)
                } catch (error: IOException) {
                    unreadable(error.toString())
                } catch (error: UncheckedIOException) {
                    unreadable(error.cause.toString())
                }
                if (touched.value is Boolean) touched else Observation.Value((touched.value as Int) > 0, "${list.text.path} moves no pin; ${touched.evidence}")
            }
        }
    } catch (missing: Missing) {
        Observation.Unknown(missing.message)
    } catch (ambiguous: Ambiguous) {
        Observation.Unknown(ambiguous.message)
    } catch (large: TooLarge) {
        Observation.Unknown(large.message)
    } catch (error: IOException) {
        Observation.Unknown(error.toString())
    } catch (error: UncheckedIOException) {
        Observation.Unknown(error.cause.toString())
    }

    /** The stage's list, or its head line's `Pins:`, cannot be read: true — not merged until it can — and why. */
    private fun unreadList(why: String) = Observation.Value(true, "the stage's list cannot be read for what it announces, so it is not merged until it can: $why")

    /** The pull request's files cannot be read: true — not merged until they can — and why. */
    private fun unreadable(why: String) = Observation.Value(true, "the pull request's files cannot be read, so it is not merged until they can: $why")

    /** Where [stage] acts on GitHub, as the facts read it ([located]): GitHub is not asked. */
    fun located(stage: String): Located = located(log, github, stage)

    companion object {
        private const val STAGE = "stage"
        private const val PIN_UNANNOUNCED = "stage.pin_unannounced"

        /**
         * The facts answered from GitHub, as Amendment 33 reads them; the parameters are those of `rules/vocabulary.yaml`, and
         * the stage `ci.state`'s sha is in. Each reads the log: the stage's repository and branch are its record's (Amendment 40).
         */
        val ANSWERED: Map<String, Fact> = listOf(
            Fact("pr.ready", listOf("stage"), readsTheLog = true),
            Fact("pr.closed", listOf("stage"), readsTheLog = true),
            Fact("pr.merged", listOf("stage"), readsTheLog = true),
            // KP S5.10 T11: the commit the stage's pull request was merged as — a merge by the Admin's hand, or his word's.
            Fact("pr.merge_commit", listOf("stage"), readsTheLog = true),
            Fact("pr.head", listOf("stage"), readsTheLog = true),
            Fact("pr.commits_since", listOf("stage", "message"), readsTheLog = true),
            Fact("pr.review_on", listOf("stage", "sha"), readsTheLog = true),
            Fact("pr.blocker_responses", listOf("stage", "ids"), readsTheLog = true),
            Fact("pr.evidence_present", listOf("stage"), readsTheLog = true),
            Fact("ci.state", listOf("sha", "stage"), readsTheLog = true),
            // S4.5 (Amendment 118): the pull request's pin files. The vocabulary's `pr` of git.pin_files_touched is read as the
            // stage whose pull request it is, as every fact here; stage.pin_unannounced reads the list too.
            Fact("git.pin_files_touched", listOf("stage"), readsTheLog = true),
            Fact(PIN_UNANNOUNCED, listOf("stage"), readsTheLog = true),
            // KP S5.11 (Amendment 133): the office's gate — a run it dispatched, the status it wrote, master's whole check.
            // The conclusion of a run the office dispatched, by its purpose — the gate's, the nightly's, a spec's taken out — each
            // reported by the daemon once it ended; the commit it ran on; kp-merger's status on a commit; master's whole check.
            Fact("gate.run", listOf("stage", "repo", "run")),
            Fact("nightly.run", listOf("repo", "run")),
            Fact("nightly.taken_out", listOf("repo", "run", "spec", "issue")),
            Fact("run.commit", listOf("repo", "run")),
            Fact("pr.gate", listOf("stage", "sha"), readsTheLog = true),
            Fact("master.check", listOf("repo")),
            // KP S6.7 T6 to T8 (Amendment 138): the whole check beside the review, on the repository that builds the office — a run the
            // office started, by its id, and the whole check on a head, found by its head and its workflow.
            // T8: a run's end reads the log too — the attempt the office asked last — and so does how many times it asked again.
            Fact("whole.run", listOf("stage", "repo", "run"), readsTheLog = true),
            Fact("whole.again", listOf("stage", "repo", "run"), readsTheLog = true),
            Fact("whole.red_cases", listOf("stage", "repo", "run")),
            Fact("pr.whole_check", listOf("stage", "sha"), readsTheLog = true),
        ).associateBy { it.name }

        /** KP S5.11: the facts of a repository the rules name by its key in `repos:` (`repo`), read without a stage. */
        private val OF_A_REPOSITORY = setOf("gate.run", "nightly.run", "nightly.taken_out", "run.commit", "master.check", "whole.run", "whole.again", "whole.red_cases")
        private const val REPO = "repo"

        private val READERS: Map<String, GitHubReading.() -> Observation> = mapOf(
            "pr.ready" to GitHubReading::ready,
            "pr.closed" to GitHubReading::closed,
            "pr.merged" to GitHubReading::merged,
            "pr.merge_commit" to GitHubReading::mergeCommit,
            "pr.head" to GitHubReading::head,
            "pr.commits_since" to GitHubReading::commitsSince,
            "pr.review_on" to GitHubReading::reviewOn,
            "pr.blocker_responses" to GitHubReading::blockerResponses,
            "pr.evidence_present" to GitHubReading::evidencePresent,
            "ci.state" to GitHubReading::ciState,
            "git.pin_files_touched" to GitHubReading::pinFilesTouched,
            "gate.run" to GitHubReading::runConclusion,
            "nightly.run" to GitHubReading::runConclusion,
            "nightly.taken_out" to GitHubReading::runConclusion,
            "run.commit" to GitHubReading::runCommit,
            "pr.gate" to GitHubReading::gateOn,
            "master.check" to GitHubReading::masterCheck,
            "whole.run" to GitHubReading::wholeRun,
            "whole.again" to GitHubReading::wholeAgain,
            "whole.red_cases" to GitHubReading::wholeRedCases,
            "pr.whole_check" to GitHubReading::wholeCheck,
        )

        /**
         * Where [stage] acts on GitHub (Amendments 37, 40): its repository, `<organization>/<repo>` in [github]'s
         * organization, and its branch — each as its last `worktree.create` that ended `ok` names it in the log [log];
         * or unknown, with what is missing: with no such record, that the stage has none. The one reading of a stage's
         * repository and branch for every reader — the facts, the operations on GitHub, a seat's token (Amendment 35).
         * Neither the list nor GitHub is read.
         */
        fun located(log: WhatTheLogKnows, github: GitHub, stage: String): Located = try {
            val made = log.worktree(StageId.of(stage).id) ?: throw Missing(noWorktreeRecord(stage))
            Located.At(GitHubReading.repositoryOf(made.repository, github), made.branch)
        } catch (missing: Missing) {
            Located.Unknown(missing.message)
        } catch (large: TooLarge) {
            Located.Unknown(large.message)
        }

        /** How long one request may take: a judgement that reads GitHub holds the mailroom's lock meanwhile (Amendment 33). */
        val TIMEOUT: Duration = Duration.ofSeconds(30)

        fun client(): HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()
    }
}
