package kp.daemon

import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.ops.Performed
import kp.rules.Allotted
import kp.rules.COMPANY_SETTINGS
import kp.rules.DELEGATIONS
import kp.rules.Loaded
import kp.rules.Moved
import kp.rules.PROJECT_SETTINGS
import kp.rules.Rules
import kp.rules.ScopeSettings
import java.nio.file.Files
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * KP S5.8 T7, T8, T10 (D-406, D-422, D-449; architecture.md §10.1, §10.4; contracts.md §4 "For S5.8", Amendment 132): the operation
 * `settings.write` — the Admin's signed `gauge-move` or `budget-set` carried out. The settings file of the scope is the one the commit in
 * force holds with the move made: a gauge's position at the company, the project or a phase — with who moved it, when, and whether
 * it was said `--now` — or a budget's starting allotment; the company's zone stays as it is, the machine's when none is written.
 *
 * The file is first put through the loader with the rest of the set in force: one it refuses — a gauge the rules do not name, a
 * position its table does not build, a budget only counted — is not written, and the operation fails with the loader's words: the set
 * in force stays. A file it takes is written, committed and pushed as the project is ([commitPush], `kp-merger`), and the commit that
 * holds it is the operation's `ok`: the scope and the commit — the switch the office reads the rules at from then on (T2). A push
 * that is refused — another office pushed first — leaves the commit in force here, `pushed: false` with the reason: the office's next
 * push of the project takes it. A file the commit does not hold as written fails, and the working file is put back.
 *
 * It decides nothing: which position, which budget and how many units are the Admin's words, and whether they load is the loader's.
 */
internal class SettingsWrite(
    /** The rule set's texts in force — the product's files and the settings as their commits hold them. */
    private val inForce: () -> InForceRules?,
    /** The files of the rule set: where each scope's settings file is. */
    private val files: RuleFiles,
    /** The project's commit and push (`project.commit_push`'s): it commits every changed path as `kp-merger` and pushes. */
    private val commitPush: (cause: String) -> Performed,
    /** The commit a repository's HEAD is at. */
    private val head: (java.nio.file.Path) -> String?,
    private val now: () -> Instant = Instant::now,
    private val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    fun perform(request: OperationRequest): OperationResult {
        val rules = inForce() ?: return OperationResult.Failed("no rule set is in force")
        fun text(name: String) = (request.with.fields[name] as? Datum.Text)?.value
        // KP S5.10 T3: a delegation's file, written or taken out — in the company's delegations, beside its settings.
        text(DELEGATION)?.let { id -> return delegation(rules, id, text(TEXT), (request.with.fields[TAKEN_OUT] as? Datum.Bool)?.value == true, request.cause) }
        val budget = text(BUDGET)
        val scope = if (budget != null) COMPANY else when (text(SCOPE)) { null, COMPANY -> COMPANY; PROJECT, PHASE -> PROJECT; else -> return OperationResult.Failed("scope ${text(SCOPE)}: company, project or phase") }
        val file = files.settingsFile(scope) ?: return OperationResult.Failed("the office names no place for the $scope's settings: pool/offices.yaml, its company")
        val repository = file.repository ?: return OperationResult.Failed("${file.path.parent} is in no git repository: the $scope's settings are not written")
        val at = now().truncatedTo(ChronoUnit.SECONDS).toString()
        val settings = rules.ruleSet.settings
        val before = (if (scope == COMPANY) settings.company else settings.project) ?: ScopeSettings()
        val after = when {
            budget != null -> {
                val units = (request.with.fields[UNITS] as? Datum.Number)?.value?.toInt() ?: return OperationResult.Failed("units: a whole number")
                before.copy(allotments = before.allotments + (budget to Allotted(units, BORA, at)))
            }
            else -> {
                val gauge = text(GAUGE) ?: return OperationResult.Failed("gauge: a name of engagement.yaml:gauges")
                val position = text(POSITION) ?: return OperationResult.Failed("position: a column of the gauge's table")
                val moved = Moved(position, BORA, at, (request.with.fields[NOW] as? Datum.Bool)?.value == true)
                when (text(SCOPE)) {
                    PHASE -> {
                        val phase = text(PHASE) ?: return OperationResult.Failed("phase: the phase a phase's position is for, KP/P5")
                        // review-095 B1 (D-455): a move said --now is the phase's position in force, and takes the place of one that waited;
                        // one said without it waits for the phase's next hand-over, and the position in force stays.
                        val waited = before.waiting[phase].orEmpty() - gauge
                        if (moved.now) before.copy(phases = before.phases + (phase to (before.phases[phase].orEmpty() + (gauge to moved))),
                            waiting = if (waited.isEmpty()) before.waiting - phase else before.waiting + (phase to waited))
                        else before.copy(waiting = before.waiting + (phase to (waited + (gauge to moved))))
                    }
                    else -> before.copy(gauges = before.gauges + (gauge to moved))
                }
            }
        }.let { if (scope == COMPANY && it.zone == null) it.copy(zone = zone.id) else it }
        val written = render(scope, after)
        // The file as it would be, with the rest of the set in force: refused, nothing is written.
        val name = if (scope == COMPANY) COMPANY_SETTINGS else PROJECT_SETTINGS
        (Rules.load(rules.texts + (name to written)) as? Loaded.Invalid)?.let { invalid ->
            return OperationResult.Failed("the $scope's settings would not load, and nothing was written: ${invalid.problems.joinToString("; ")}")
        }
        val previous = file.path.takeIf { Files.isRegularFile(it) }?.let(Files::readString)
        Files.createDirectories(file.path.parent)
        Files.writeString(file.path, written)
        val pushed = commitPush(request.cause)
        val commit = head(repository)
        // The commit is the switch: it must hold the file as written, or nothing is in force of it — the working file is put back.
        if (commit == null || file.atOrNull(commit) != written) {
            if (previous == null) Files.deleteIfExists(file.path) else Files.writeString(file.path, previous)
            return OperationResult.Failed("the $scope's settings were not committed: ${(pushed as? Performed.Failed)?.reason ?: "the commit does not hold them"}")
        }
        return OperationResult.Ok(Datum.Fields(listOfNotNull(
            SCOPE to Datum.Text(scope), COMMIT to Datum.Text(commit), PUSHED to Datum.Bool(pushed is Performed.Ok),
            (pushed as? Performed.Failed)?.let { REASON to Datum.Text(it.reason) },
        ).toMap()))
    }

    /**
     * KP S5.10 T3 (D-367, D-430; contracts.md §4 "For S5.10", Amendment 137): the Admin's `delegate` — [text], the file as he wrote it,
     * written as `delegations/<id>.yaml` of the company's folder — or his `undelegate` — the file taken out. The set as it would be is
     * first put through the loader: a delegation it refuses — a field its pattern may not read, a reserved kind it could admit — is not
     * written, and the operation fails with the loader's words. Then as any settings write: committed and pushed, and the commit that
     * holds it is the `ok`, the company's scope's — the commit the office reads the delegations at from then on.
     */
    private fun delegation(rules: InForceRules, id: String, text: String?, remove: Boolean, cause: String): OperationResult {
        if (!ID.matches(id)) return OperationResult.Failed("delegation: '$id' is no id — small letters, digits and dashes")
        val settings = files.settingsFile(COMPANY) ?: return OperationResult.Failed("the office names no place for the company's settings: pool/offices.yaml, its company")
        val repository = settings.repository ?: return OperationResult.Failed("${settings.path.parent} is in no git repository: the delegation is not written")
        val file = settings.delegations.resolve("$id.yaml")
        val name = "$DELEGATIONS$id.yaml"
        // The company's settings file is what its commit is read at (S5.8 T2): a company with none yet gets it, its zone the machine's.
        val company = if (COMPANY_SETTINGS in rules.texts) null else render(COMPANY, ScopeSettings(zone = zone.id))
        val after = (if (remove) rules.texts - name else rules.texts + (name to (text ?: return OperationResult.Failed("delegation $id: no text"))))
            .let { texts -> company?.let { texts + (COMPANY_SETTINGS to it) } ?: texts }
        if (remove && name !in rules.texts) return OperationResult.Failed("delegation $id: none is in force, and nothing was taken out")
        (Rules.load(after) as? Loaded.Invalid)?.let { invalid ->
            return OperationResult.Failed("the delegation $id would not load, and nothing was written: ${invalid.problems.joinToString("; ")}")
        }
        val previous = file.takeIf { Files.isRegularFile(it) }?.let(Files::readString)
        if (company != null && !Files.isRegularFile(settings.path)) { Files.createDirectories(settings.path.parent); Files.writeString(settings.path, company) }
        if (remove) Files.deleteIfExists(file) else { Files.createDirectories(file.parent); Files.writeString(file, text) }
        val pushed = commitPush(cause)
        val commit = head(repository)
        val held = commit?.let { settings.delegationsAt(it)[id] }
        if (commit == null || (if (remove) held != null else held != text)) {
            if (previous == null) Files.deleteIfExists(file) else Files.writeString(file, previous)
            return OperationResult.Failed("the delegation $id was not committed: ${(pushed as? Performed.Failed)?.reason ?: "the commit does not hold it as written"}")
        }
        return OperationResult.Ok(Datum.Fields(listOfNotNull(
            SCOPE to Datum.Text(COMPANY), COMMIT to Datum.Text(commit), PUSHED to Datum.Bool(pushed is Performed.Ok), DELEGATION to Datum.Text(id),
            (pushed as? Performed.Failed)?.let { REASON to Datum.Text(it.reason) },
        ).toMap()))
    }

    companion object {
        /**
         * A scope's settings file as the office writes it: its header, `version: 1`, then what it holds — the zone, each gauge's
         * position, each allotment, each phase's positions — in the order of the names, one entry a line.
         */
        fun render(scope: String, settings: ScopeSettings): String = buildString {
            append("# The $scope's settings (KP S5.8; architecture.md §10.1, §10.4): written by the office on the Admin's signed command and\n")
            append("# read at the commit that wrote them, which the log names. An edit by hand changes nothing and is reported as a stray change.\n")
            append("version: 1\n")
            settings.zone?.let { append("zone: ${quoted(it)}\n") }
            if (settings.gauges.isNotEmpty()) {
                append("gauges:\n")
                settings.gauges.toSortedMap().forEach { (gauge, moved) -> append("  $gauge: ${moved(moved)}\n") }
            }
            if (settings.allotments.isNotEmpty()) {
                append("allotments:\n")
                settings.allotments.toSortedMap().forEach { (budget, allotted) ->
                    append("  $budget: {units: ${allotted.units}${allotted.by?.let { ", by: ${quoted(it)}" }.orEmpty()}${allotted.at?.let { ", at: ${quoted(it)}" }.orEmpty()}}\n")
                }
            }
            for ((key, byPhase) in listOf("phases" to settings.phases, "waiting" to settings.waiting)) if (byPhase.isNotEmpty()) {
                if (key == "waiting") append("# a phase's moves said without --now: each waits for the phase's next hand-over (D-455)\n")
                append("$key:\n")
                byPhase.toSortedMap().forEach { (phase, gauges) ->
                    append("  $phase:\n")
                    gauges.toSortedMap().forEach { (gauge, moved) -> append("    $gauge: ${moved(moved)}\n") }
                }
            }
        }

        private fun moved(moved: Moved): String =
            "{position: ${quoted(moved.position)}${moved.by?.let { ", by: ${quoted(it)}" }.orEmpty()}${moved.at?.let { ", at: ${quoted(it)}" }.orEmpty()}${if (moved.now) ", now: true" else ""}}"

        /** A text in single quotes, a quote in it doubled: read back as the same text, never as a number or a boolean. */
        private fun quoted(text: String): String = "'" + text.replace("'", "''") + "'"

        private const val BORA = "bora"
        private const val BUDGET = "budget"
        private const val UNITS = "units"
        private const val GAUGE = "gauge"
        private const val POSITION = "position"
        private const val SCOPE = "scope"
        private const val PHASE = "phase"
        private const val NOW = "now"
        private const val COMMIT = "commit"
        private const val PUSHED = "pushed"
        private const val REASON = "reason"
        private const val DELEGATION = "delegation"
        private const val TEXT = "text"
        private const val TAKEN_OUT = "taken_out"
        private val ID = Regex("[a-z0-9][a-z0-9-]*")
    }
}
