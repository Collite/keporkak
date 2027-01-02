package kp.facts

import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Path

/**
 * What an observer answers (contracts.md §4.4, Amendment 32): a value with its evidence — the file and its lines, or the
 * ref or commit read — or unknown, with what was missing. An observer compares nothing with a cap: the rules do.
 */
sealed interface Observation {
    val evidence: String

    /** [value] is a [Boolean], an [Int], a [String], a [List] of strings — a set, in its order — or a [Map] of strings by name. */
    data class Value(val value: Any, override val evidence: String) : Observation

    data class Unknown(val missing: String) : Observation {
        override val evidence: String get() = missing
    }
}

/**
 * What the log knows, as the daemon hands it over from its fold (Amendment 32): a stage's state or that it has none — and
 * since when, which is the time of its exit when it is `exited` — and, with the states the rules call active, the stages
 * in an active state. The daemon hands the values over and compares none; `kp-facts` depends on `kp-model` alone, so this
 * is all it reads of the log.
 */
interface WhatTheLogKnows {
    /** [stage]'s state in the log and since when; null when the log holds no record of it — a stage carried by hand. */
    fun state(stage: String): StageState?

    /** Every stage the log knows, with its state. */
    fun stages(): Map<String, StageState>

    /** The states the rules call active (`active_states`, `rules/stage-lifecycle.yaml`). */
    fun activeStates(): Set<String>

    /**
     * The `pr.head` the judgement of [message] observed (contracts.md §2.2: its `observed`), which `pr.commits_since` counts
     * from (Amendment 33); null when that judgement observed none, or the log holds no judgement of [message].
     */
    fun observedHead(message: String): String?

    /** When the last message of [stage] whose kind is one of [kinds] was delivered (RFC 3339), as the log dates it; null when none was. */
    fun lastDelivered(stage: String, kinds: Set<String>): String?

    /**
     * Where [stage]'s worktree was made (contracts.md §4.4, §7; Amendments 40, 43): its last `worktree.create` that ended
     * `ok`, as that record names the repository, the branch and the worktree; null when the log holds none — one that
     * `failed` is none. The one reading of a stage's repository and branch: no reader takes them from the list again.
     */
    fun worktree(stage: String): MadeWorktree?

    /** The id of [stage]'s last delivered message of [kind]; null when none was (S4.10, Amendment 62). */
    fun lastDeliveredId(stage: String, kind: String): String?

    /** The `list.sections` record the delivery of [message] wrote (S4.10, Amendment 62); null when the log holds none. */
    fun sections(message: String): RecordedSections?

    /**
     * Each end of [stage]'s [operation] — `ok` or `failed`, with what an `ok` gave back — in the log's order (S4.26,
     * Amendment 104): the stage being the one its request named (`with.stage`), else its cause's. None by default.
     */
    fun ended(stage: String, operation: String): List<Ended> = emptyList()

    /**
     * S5.4 T13 (D-483): the log's lines as they count, in their order — what `plan.unproposed_for` reads, as the daemon's watch
     * reads it — so that an ask through the world answers it too.
     */
    fun counted(): List<kp.model.Envelope>

    /** S5.4 T13: the office's clock, now — the time `plan.unproposed_for` counts to. */
    fun now(): java.time.Instant
}

/** An operation's end as the log records it (S4.26): [ok] or not, what an `ok` gave back, its `seq`, and the record as evidence cites it. */
data class Ended(val ok: Boolean, val result: Map<String, String>, val seq: Long, val record: String)

/**
 * A list's sections as the log recorded them with a delivery (contracts.md §2.2, Amendment 62): the [stage] whose list it
 * was, each section's digest by its name, and the [record] as evidence names it.
 */
data class RecordedSections(val stage: String, val sections: Map<String, String>, val record: String)

/**
 * A stage's worktree as its `worktree.create` record names it (Amendment 40): the [repository] by its key in the office's
 * `repos:`, the [branch], the [worktree]'s path — and the record itself, as evidence cites it ([record]).
 */
data class MadeWorktree(val repository: String, val branch: String, val worktree: String, val record: String)

/** What every reader of a stage's repository and branch says when [stage] has no `worktree.create` record (Amendments 40, 43). */
fun noWorktreeRecord(stage: String): String =
    "$stage has no worktree.create that ended ok: no repository and no branch are fixed for it (contracts.md §4.4, Amendment 40)"

/** A stage's state in the log, and the time it entered it (RFC 3339), as the log dates it. */
data class StageState(val state: String, val since: String)

/** When [stage] exited, as the log dates it: the time it entered `exited`; null when it is not exited. */
fun WhatTheLogKnows.exitedAt(stage: String): String? = state(stage)?.takeIf { it.state == "exited" }?.since

/** The stages in an active state. */
fun WhatTheLogKnows.active(): Set<String> = activeStates().let { active -> stages().filterValues { it.state in active }.keys }

/**
 * Where the facts are read (contracts.md §9): the office [office]'s project checkout, each effort's folder relative to it,
 * and its main checkouts by repository. The project checkout is not a main checkout: the daemon and the seats write there.
 */
data class Checkouts(
    val office: String, val project: Path, val efforts: Map<String, String>, val repos: Map<String, Path>,
    /** The office's `keep_runs` in the pool (contracts.md §9, Amendment 104): false when it leaves the key out. */
    val keepsRuns: Boolean = false,
    /** The office's own install (S4.26): its repository's checkout, the commit it runs, its data home; null — none is known. */
    val own: OwnInstall? = null,
    /** What the pin facts read (S4.5, Amendment 118), handed over by the daemon; null — not handed, and what reads them says so. */
    val pins: Pins? = null,
    /**
     * The effort the office's pool names under `installs` (S4.34, Amendment 121): only its stages build the office and leave an
     * install owed; null — the office names none, and the repository alone decides.
     */
    val installs: String? = null,
    /**
     * KP S5.9 T2: the gauges of the rules in force and the positions each table builds (`rules/engagement.yaml:gauges`), handed
     * over by the daemon as `kp-facts` reads no YAML — what `handover.passes` holds a hand-over's positions against; null — not
     * handed, and it says so.
     */
    val gauges: Map<String, Set<String>>? = null,
)

/**
 * What the pin facts read (contracts.md §4.4, §7 "For S4.5", Amendment 118), handed over by the daemon at each ask, as
 * `kp-facts` reads no YAML: [files] — by effort, its profile's `pin_files` (`docs/profiles/<name>.md`), each relative to a
 * repository's root and a glob as a glob; an effort no profile names has none — and [adapters], the names the roster
 * gives the vendors' adapters (`pool/roster.yaml`, `vendors.<vendor>.adapter`).
 */
data class Pins(val files: Map<String, List<String>>, val adapters: Set<String>)

/**
 * A fact `kp-facts` answers: its name, its parameters as the rules name them, and whether it reads the log as well. S4.34: with
 * [judged], the asker hands over the stage the judgement is about, apart from the parameters, as [JUDGED] — `office.swap_owed`
 * leaves out the stage whose exit is judged, still `merged` or `released` while its exit's facts are read.
 */
data class Fact(val name: String, val params: List<String>, val readsTheLog: Boolean = false, val judged: Boolean = false) {
    companion object {
        /** The key under which the stage a judgement is about is handed over to a fact that reads it ([judged]). */
        const val JUDGED = "judged"
    }
}

/**
 * The observers of the project and git (contracts.md §4.4, Amendment 32). They read the working tree as it stands and the
 * checkouts' history through [git]; they write nothing, fetch nothing and reach no network.
 */
class ProjectFacts(private val where: Checkouts, private val log: WhatTheLogKnows, private val git: Git) {
    /**
     * The one entry: [fact] with its [params] — each a text, or a list of texts — answered with a value and its evidence,
     * or unknown with what was missing. A parameter the fact does not take is not read. Nothing is thrown for what the
     * world lacks: a file that is not there, a shape the amendment does not give, a git command that fails.
     */
    fun observe(fact: String, params: Map<String, Any> = emptyMap()): Observation {
        NOT_READ_YET[fact]?.let { return Observation.Unknown(it) }
        val read = READERS[fact] ?: return Observation.Unknown("kp-facts does not read '$fact'")
        return try {
            Reading(where, log, git, Asked(params)).read()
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
    }

    companion object {
        /** The facts answered, as Amendment 32 reads them; the parameters are those of `rules/vocabulary.yaml`. */
        val ANSWERED: Map<String, Fact> = listOf(
            Fact("plan.predecessors_exited", listOf("stage"), readsTheLog = true),
            Fact("plan.stage_has_list", listOf("stage")),
            Fact("plan.last_stage_exited", listOf("phase"), readsTheLog = true),
            Fact("plan.in_current_wave", listOf("stage"), readsTheLog = true),
            Fact("plan.wave_of", listOf("stage"), readsTheLog = true),
            Fact("plan.chart_fresh", listOf("phase"), readsTheLog = true),
            Fact("plan.proposable", listOf("effort"), readsTheLog = true),
            // S5.4 T13 (D-483): what the daemon's watch reports, answered through the world as well.
            Fact("plan.unproposed_for", listOf("effort"), readsTheLog = true),
            Fact("list.fence_complete", listOf("stage")),
            Fact("list.stop_conditions", listOf("stage")),
            Fact("list.tasks_open", listOf("stage")),
            Fact("list.tasks_total", listOf("stage")),
            Fact("list.task_exists", listOf("stage", "id")),
            Fact("list.done_item_exists", listOf("stage", "id")),
            Fact("list.found_untriaged", listOf("stage")),
            // S5.17 T5 (Bora's yes, m-dsk-031140): a coder's `STUCK:` lines, which TL-2 hears.
            Fact("list.found_stuck", listOf("stage")),
            Fact("list.lines", listOf("stage")),
            Fact("list.sections", listOf("stage")),
            Fact("list.sections_changed", listOf("stage", "since"), readsTheLog = true),
            Fact("stage.rolls", listOf("stage")),
            Fact("stage.live", listOf("stage")),
            Fact("stage.touches", listOf("stage")),
            Fact("stage.cut_at", listOf("stage")),
            Fact("status.entry_present", listOf("stage")),
            Fact("status.entries", listOf("effort")),
            Fact("register.fresh", emptyList()),
            Fact("project.clean_and_pushed", emptyList()),
            Fact("project.proof_files", listOf("stage")),
            Fact("git.branch_exists", listOf("repo", "stage"), readsTheLog = true),
            Fact("git.stray_changes", listOf("office")),
            // S4.1 (Amendment 85): a qa-report's fixture.
            Fact("fixture.exists", listOf("pointer")),
            // S4.26 (Amendment 104): the office's own chores.
            Fact("office.keeps_runs", emptyList()),
            Fact("office.install_owed", emptyList(), readsTheLog = true),
            Fact("stage.builds_the_office", listOf("stage"), readsTheLog = true),
            // KP S5.11 T6, T7: the office's gate on a stage's repository — never the one that builds the office (D-450).
            Fact("stage.office_gate", listOf("stage", "repos"), readsTheLog = true),
            // KP S5.10 T1, T11: the stage's repository — what a delegation's pattern and the reserve of the Admin's merge read.
            Fact("stage.repository", listOf("stage"), readsTheLog = true),
            // KP S5.11 T8, T11: the specs a repository's checkout takes a case of out, by its mark naming its issue.
            Fact("specs.taken_out", listOf("repo")),
            // S4.34 (Amendment 121): the swap a kept daemon is owed. `office.work_in_flight` is the engine's (its source is L alone);
            // so is S5.6's `office.operations_in_flight` (Amendment 130), the swap's other `wait:`.
            Fact("office.swap_owed", emptyList(), readsTheLog = true, judged = true),
            // S4.5 (Amendment 118): the list's head says whether its stage moves a pin, and whether that pin is the adapter's.
            Fact("list.moves_pin", listOf("stage")),
            Fact("stage.moves_the_adapter", listOf("stage")),
            // S5.6 T14 (Amendment 130, RET-3): the phase's row of the plan says open-ended — a lane, whose phase retro comes once.
            Fact("plan.open_ended", listOf("phase")),
            // KP S5.9 T1 (Amendment 136): a phase's hand-over, `phase-p<n>.md` in its effort's folder, as the office reads its front matter.
            Fact("handover.goal", listOf("phase")),
            Fact("handover.done", listOf("phase")),
            Fact("handover.stages", listOf("phase")),
            Fact("handover.border", listOf("phase")),
            Fact("handover.checks", listOf("phase")),
            Fact("handover.budget", listOf("phase")),
            Fact("handover.positions", listOf("phase")),
            Fact("handover.planned_under", listOf("phase")),
            // KP S5.9 T2, T3: the hand-over passes its check — what the hand-over's guard asks, as `just handover-check` reads it.
            Fact("handover.passes", listOf("phase")),
            // KP S5.9 T10: what a re-plan changes of the done sentences, the stage's and its phase's, against the last commit.
            Fact("done.changed", listOf("stage")),
            Fact("done.before", listOf("stage")),
            Fact("done.after", listOf("stage")),
            // KP S5.9 T11, T12: a list's kind; the phase's testing stage exited; the hand-over's done sentences answered.
            Fact("list.kind", listOf("stage")),
            Fact("plan.testing_exited", listOf("phase"), readsTheLog = true),
            Fact("handover.done_answered", listOf("phase", "ids")),
            // KP S5.9 T13: the level of each test a list names, and the tests of its gate.
            Fact("list.tests_without_level", listOf("stage")),
            Fact("list.gate_tests", listOf("stage")),
        ).associateBy { it.name }

        /**
         * The facts Amendment 32 leaves unknown for now, each with its reason; `list.sections_changed` is read since S4.10
         * (Amendment 62), `git.pin_files_touched` since S4.5 (Amendment 118), from GitHub ([GitHubFacts]). None is left.
         */
        val NOT_READ_YET: Map<String, String> = emptyMap()

        /** Each answered fact's reader. */
        private val READERS: Map<String, Reading.() -> Observation> = mapOf(
            "plan.predecessors_exited" to Reading::predecessorsExited,
            "plan.stage_has_list" to Reading::stageHasList,
            "plan.last_stage_exited" to Reading::lastStageExited,
            "plan.open_ended" to Reading::openEnded,
            "plan.in_current_wave" to Reading::inCurrentWave,
            "plan.wave_of" to Reading::waveOf,
            "plan.chart_fresh" to Reading::chartFresh,
            "plan.proposable" to Reading::proposable,
            "plan.unproposed_for" to Reading::unproposed,
            "list.fence_complete" to Reading::fenceComplete,
            "list.stop_conditions" to Reading::stopConditions,
            "list.tasks_open" to Reading::tasksOpen,
            "list.tasks_total" to Reading::tasksTotal,
            "list.task_exists" to Reading::taskExists,
            "list.done_item_exists" to Reading::doneItemExists,
            "list.found_untriaged" to Reading::foundUntriaged,
            "list.found_stuck" to Reading::foundStuck,
            "list.lines" to Reading::listLines,
            "list.sections" to Reading::listSections,
            "list.sections_changed" to Reading::sectionsChanged,
            "stage.rolls" to { headerValue("rolls") },
            "stage.live" to { headerValue("live") },
            "stage.touches" to { headerValue("touches") },
            "stage.cut_at" to Reading::cutAt,
            "status.entry_present" to Reading::statusEntryPresent,
            "status.entries" to Reading::statusEntries,
            "register.fresh" to Reading::registerFresh,
            "project.clean_and_pushed" to Reading::cleanAndPushed,
            "project.proof_files" to Reading::proofFiles,
            "git.branch_exists" to Reading::branchExists,
            "git.stray_changes" to Reading::strayChanges,
            "fixture.exists" to Reading::fixtureExists,
            "office.keeps_runs" to Reading::keepsRuns,
            "office.install_owed" to Reading::installOwed,
            "stage.builds_the_office" to Reading::buildsTheOffice,
            "stage.office_gate" to Reading::officeGate,
            "stage.repository" to Reading::stageRepository,
            "specs.taken_out" to Reading::specsTakenOut,
            "office.swap_owed" to Reading::swapOwed,
            "list.moves_pin" to Reading::movesPin,
            "stage.moves_the_adapter" to Reading::movesTheAdapter,
            "handover.goal" to Reading::handOverGoal,
            "handover.done" to Reading::handOverDone,
            "handover.stages" to Reading::handOverStages,
            "handover.border" to Reading::handOverBorder,
            "handover.checks" to Reading::handOverChecks,
            "handover.budget" to Reading::handOverBudget,
            "handover.positions" to Reading::handOverPositions,
            "handover.planned_under" to Reading::handOverPlannedUnder,
            "handover.passes" to Reading::handOverPasses,
            "done.changed" to Reading::doneChanged,
            "done.before" to Reading::doneBefore,
            "done.after" to Reading::doneAfter,
            "list.kind" to Reading::listKind,
            "plan.testing_exited" to Reading::testingExited,
            "handover.done_answered" to Reading::doneAnswered,
            "list.tests_without_level" to Reading::testsWithoutLevel,
            "list.gate_tests" to Reading::gateTests,
        )
    }
}

/** What was missing for a fact to be read: it is then unknown, and this is its evidence. */
internal class Missing(override val message: String) : Exception(message, null, false, false)

/**
 * The [digits] of [id] as a number, when it is small enough to hold — at most 2147483647; one larger is not in the shape a
 * fact reads, which is then unknown, [where] it stands and the number named (review-025's follow-up, Collite/keporkak#52).
 */
internal fun held(digits: String, id: String, where: String): Int =
    digits.toIntOrNull() ?: throw TooLarge("$where: the number $digits of $id is too large to hold")

/**
 * A number of an id in what a fact reads is too large to hold ([held]): the fact is unknown, [message] naming it. Not a
 * [Missing], so a reader that answers false for a missing part does not answer false for this.
 */
internal class TooLarge(override val message: String) : Exception(message, null, false, false)

/**
 * What a fact reads is in the file more than once — two sections of one name, two `rolls:` lines — so which one counts
 * would be a guess, and nothing is guessed (Amendment 32): the fact is unknown, [message] citing each. Not a [Missing],
 * so a reader that answers false for a missing part does not answer false for this.
 */
internal class Ambiguous(override val message: String) : Exception(message, null, false, false)

/** A fact's parameters as they were given: a text, or a list of texts. */
internal class Asked(private val params: Map<String, Any>) {
    fun text(name: String): String = optionalText(name) ?: throw Missing("no parameter '$name'")

    fun optionalText(name: String): String? = when (val value = params[name]) {
        null -> null
        is String -> value
        else -> throw Missing("the parameter '$name' is not a text")
    }

    /** One text or a list of them. */
    fun texts(name: String): List<String> = when (val value = params[name]) {
        null -> throw Missing("no parameter '$name'")
        is String -> listOf(value)
        is List<*> -> value.map { it as? String ?: throw Missing("the parameter '$name' holds what is not a text") }
        else -> throw Missing("the parameter '$name' is not a text or a list of texts")
    }
}

/** A stage `<EFFORT>/P<n>/S<n.m>` (contracts.md §1): its effort, the `n` its phase and its id share, and its `m`. */
internal data class StageId(val effort: String, val n: String, val m: String) {
    /** The stage as its plan writes it: `S<n.m>`. */
    val local: String get() = "S$n.$m"
    val id: String get() = "$effort/P$n/$local"
    val phase: PhaseId get() = PhaseId(effort, n)

    companion object {
        private val FORM = Regex("^([A-Z][A-Z0-9-]*)/P([0-9]+)/S([0-9]+)\\.([0-9]+)$")

        fun of(text: String): StageId {
            val (effort, phase, n, m) = FORM.matchEntire(text)?.destructured ?: throw Missing("'$text' is no stage id <EFFORT>/P<n>/S<n.m>")
            listOf(phase, n, m).forEach { held(it, text, "the stage") }
            if (phase.toInt() != n.toInt()) throw Missing("'$text' names the phase P$phase for a stage S$n.$m")
            return StageId(effort, n, m)
        }
    }
}

/** A phase `<EFFORT>/P<n>`. */
internal data class PhaseId(val effort: String, val n: String) {
    val id: String get() = "$effort/P$n"

    companion object {
        private val FORM = Regex("^([A-Z][A-Z0-9-]*)/P([0-9]+)$")

        fun of(text: String): PhaseId {
            val (effort, n) = FORM.matchEntire(text)?.destructured ?: throw Missing("'$text' is no phase id <EFFORT>/P<n>")
            held(n, text, "the phase")
            return PhaseId(effort, n)
        }
    }
}

/** One observation: what it reads, and what it has read so far. */
internal class Reading(val where: Checkouts, val log: WhatTheLogKnows, val git: Git, val asked: Asked) {
    val waves = Waves(this)

    fun stage(): StageId = StageId.of(asked.text("stage"))

    fun phase(): PhaseId = PhaseId.of(asked.text("phase"))

    /**
     * KP S5.6 T14: `plan.open_ended(phase)` — the phase's own row of its effort's plan, `| **P<n> …** | …`, says `open-ended`: a lane
     * beside the others (P6, D-470), whose every exit is no last one. A plan with no such row leaves the fact unknown.
     */
    fun openEnded(): Observation {
        val phase = phase()
        val text = waves.plan(phase.effort).text
        val at = text.lines.indexOfFirst { it.trimStart().startsWith("| **P${phase.n} ") }
        if (at < 0) throw Missing("${text.path} has no row of phase P${phase.n}")
        return Observation.Value(OPEN_ENDED in text.lines[at], text.cite(at))
    }

    /** Where [stage]'s worktree was made, from the log's record of it (Amendment 40); with none, what is missing. */
    fun made(stage: StageId): MadeWorktree = log.worktree(stage.id) ?: throw Missing(noWorktreeRecord(stage.id))
}

/** S5.6 T14: what a phase's row of the plan says of a lane with no last stage. */
private const val OPEN_ENDED = "open-ended"
