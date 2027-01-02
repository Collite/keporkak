package kp.daemon

import kp.daemon.seats.Roots
import kp.daemon.seats.Seats
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.ops.App
import kp.ops.Fence
import kp.ops.GitCommand
import kp.ops.GitHubApps
import kp.ops.GitOps
import kp.ops.Minted
import kp.ops.Performed
import kp.ops.ProjectPush
import kp.ops.Register
import kp.ops.ReleaseBuild
import kp.ops.StageRelease
import kp.ops.StageRevert
import kp.ops.StageRoll
import kp.ops.StageWorktree
import kp.ops.Worktrees
import kp.facts.OwnInstall
import kp.facts.noWorktreeRecord
import kp.ops.OfficeBuild
import kp.ops.OfficeConformance
import kp.ops.Conformed
import kp.ops.ContainerEngine
import kp.ops.ContainerRun
import kp.ops.ContainersAsked
import kp.ops.OfficeLauncher
import kp.ops.OfficeSwap
import kp.ops.Swap
import kp.ops.Swapped
import kp.ops.RunKeep
import kp.ops.StageRun
import kp.rules.Office as OfficeEntry
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.toJavaDuration
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * The office's performers (architecture.md §2, `kp-ops`; contracts.md §7, Amendment 36): `worktree.create`,
 * `worktree.remove`, `register.rebuild` and `project.commit_push`, each on the checkout the rules in force name for the
 * office [office] — the project checkout [project], the main checkout of the stage's repository, its worktree.
 * `worktree.create` reads a stage's repository and branch from its list's title ([listTitle]), as the list Bora approved
 * names them now, and its record names them (Amendment 40); every later operation takes them from that record —
 * `worktree.remove` removes what it names. Its default branch is the profile's. `release.build` (Amendment 97) builds in a
 * release worktree of the repository that record names, at the `sha` of the stage's merge that ended `ok`, read from the log
 * ([lastOk]), with the office's `seat_path` first on the recipe's path, within the `release` kind's `deadline`. `gitops.roll` and
 * `gitops.revert` (Amendment 99) work in the GitOps repository the pool's `gitops` names for the stage's live target — its list's
 * `live:` — a roll running `just pin` there for what its list's `rolls:` names, within the `roll` kind's `deadline`, a revert
 * reverting the stage's last roll that ended `ok`. `notify.bora` ends `ok` at once: the inbox is the notification. Every other
 * operation without a performer answers `failed`, naming itself. [keporkak] is the checkout whose `scripts/` and
 * `docs/profiles/` it reads; [api] is GitHub's REST root; [say] is the journal.
 */
class OfficeOperations(
    private val keporkak: Path,
    private val office: String,
    private val project: Path,
    /**
     * The daemon's git; null — the default — the office's own, which judges a repository's `remote.origin.url` against the address
     * the pool names for it (contracts.md §7 "For S4.31", Amendment 113): `<organization>/<its key in repos:>` on GitHub.
     */
    git: GitCommand? = null,
    private val api: URI = GitHubApps.GITHUB,
    /** S4.26 (Amendment 104): the office's own install — its repository's checkout, the commit it runs, its data home. */
    private val own: OwnInstall = OwnInstall.of(keporkak),
    /** S4.26: the daemon's control socket, which `run.keep`'s grab asks for `kp status` and `kp inbox`; null — the default. */
    private val socket: Path? = null,
    /**
     * S4.26: the environment of what the office's chores run — the grab, the build, the swap's `systemctl`. S4.28 (review-066
     * B1): and of the release's and the roll's recipes, whose fence's `bwrap` is looked for on its `PATH`.
     */
    private val environment: Map<String, String> = System.getenv(),
    /** S4.26: how long `office.swap` waits for nothing else in flight and no stage in an active state or `paused` — an hour. */
    private val swapWait: java.time.Duration = OfficeSwap.WAIT,
    /** S5.11: the office's container engine `tests.containers` hands its socket of — the office user's, by default. */
    private val engine: ContainerEngine = ContainerEngine.of(Path.of(System.getProperty("user.home"))),
    private val say: (String) -> Unit = Journal::say,
) : Operations {
    @Volatile private var reading: Office? = null

    private val git: GitCommand = git ?: GitCommand(addresses = ::addresses, organizations = ::organizations)

    /**
     * The pool's organization, for the project checkout (contracts.md §7 "For S4.32", Amendment 116; #177): its remote is GitHub's
     * `<organization>/<name>` or the daemon's git runs nothing there — no push, no token minted. None before the log is read.
     */
    private fun organizations(): Map<Path, String> =
        reading?.rules?.ruleSet?.pool?.github?.organization?.let { mapOf(project to it) } ?: emptyMap()

    /** The addresses the pool names for each repository of the office, by its main checkout (Amendment 113); none before the log is read. */
    private fun addresses(): Map<Path, Set<String>> {
        val organization = reading?.rules?.ruleSet?.pool?.github?.organization ?: return emptyMap()
        return entry()?.repos.orEmpty().map { (name, checkout) -> Seats.home(checkout) to GitCommand.github("$organization/$name") }.toMap()
    }

    /**
     * How the daemon ends once `office.swap` has started the helper's unit (Amendment 104): clean, so that its unit's
     * `Restart=on-failure` does not start it under the helper's hands. The service's; null — the swap's result is left to the
     * helper, which stops a daemon still running when its time is up.
     */
    @Volatile var ending: (() -> Unit)? = null

    /** Reads [office]'s rules in force and its fold from now on: what a request's stage and checkouts are read from. */
    fun reading(office: Office) {
        reading = office
    }

    override fun perform(request: OperationRequest, done: (OperationResult) -> Unit) {
        if (request.operation == OFFICE_SWAP) return swapped(request, done)
        done(when (request.operation) {
            NOTIFY_BORA -> OperationResult.Ok()
            WORKTREE_CREATE -> worktree(request) { placed -> Worktrees(git).create(placed.worktree).named(placed) }
            WORKTREE_REMOVE -> removed(request)
            RELEASE_BUILD -> built(request)
            GITOPS_ROLL -> rolled(request)
            GITOPS_REVERT -> reverted(request)
            REGISTER_REBUILD -> entry()?.let { entry -> synchronized(onProject) { Register(keporkak.resolve(REGISTER_SCRIPT), say = say).rebuild(project, entry.project.efforts.toList()) }.answer() }
                ?: OperationResult.Failed(noOffice())
            PROJECT_COMMIT_PUSH -> synchronized(onProject) { committing().commitPush(cause(request), files(request, OFFICE), files(request, ORIGIN)) }.answer()
            RUN_KEEP -> kept(request)
            OFFICE_BUILD -> launched(request)
            OFFICE_CONFORMANCE -> conformed(request)
            // KP S5.8 T7, T10 (D-422): the Admin's move of a gauge, or his allotment, written into its settings file, committed and pushed.
            SETTINGS_WRITE -> synchronized(onProject) { settingsWrite.perform(request) }
            // KP S5.9 T7, T8: a re-plan's list committed and pushed; a phase's block of its plan written again.
            PhaseOperations.REPLAN_COMMIT_PUSH -> synchronized(onProject) { phases.replan(request) }
            PhaseOperations.PLAN_REFRESH -> synchronized(onProject) { phases.refresh(request) }
            // KP S5.9 T10: a changed done sentence put back by the Admin's reverse.
            PhaseOperations.DONE_RESTORE -> synchronized(onProject) { phases.restore(request) }
            // KP S5.9 T11: a phase handed over puts its records into the project at its exit.
            PhaseOperations.CLOSE_RECORDS -> synchronized(onProject) { phases.closeRecords(request) { indicatorsNow() } }
            TESTS_CONTAINERS -> contained(request)
            else -> OperationResult.Failed("no performer for ${request.operation} on this office yet")
        })
    }

    /**
     * The follow of origin (contracts.md §7, Amendment 73), on the watch every `watch.origin_every`: the project checkout
     * fast-forwarded to its upstream when it is strictly behind, and nothing else; what it did, or why not, in the journal.
     * One at a time with the project's push and the register's rebuild: they work on the same checkout.
     */
    fun follow() {
        val line = if (entry() == null) "the project checkout did not follow origin: ${noOffice()}" else synchronized(onProject) { push().follow() } ?: return
        // Written when what it says differs from the last line the follow wrote, not at every period (Amendment 81; S4.14's Found line 5).
        if (line == followed) return
        followed = line
        say(line)
    }

    /** The last line the follow wrote in the journal; null before its first. */
    @Volatile private var followed: String? = null

    /**
     * The push when Bora is asked (S4.27; contracts.md §7 "For S4.27", §10, Amendment 106; Bora's choice (a), D-278) — on the
     * follow's watch, after the follow, on an office that keeps runs: when a message that opens a ticket — a message to Bora —
     * has been delivered and origin's log does not hold it ([ProjectPush.lacking]), the project is committed and pushed as
     * `project.commit_push` pushes it: it merges, settles the office's own files, never forces. One journal line a push. A
     * push that fails is said and tried at the next watch; it tells nobody and writes no record the mailroom judges. One push
     * at a time: while an exit's own push or a `run.keep` is in flight it gives way, to the next watch. No rule asks for it,
     * as none asks for the follow (Amendment 73): `build-support/decides-nothing.yaml` says why it decides nothing. A start
     * only reads: a push the daemon's end cut is pushed by the next start's first watch, which finds origin without it.
     */
    fun pushAsked() {
        val office = reading ?: return
        if (entry()?.keepRuns != true) return
        val state = office.state
        // S5.6 T9: an Admin's hold that opened or closed asks a push.
        pushHolds(state)
        val asked = state.tickets.entries.filter { it.value.item !in held }.associate { it.value.item to it.key }
        if (asked.isEmpty()) return
        state.operations.firstOrNull { it.op in GIVES_WAY_TO }?.let { return }
        val line = synchronized(onProject) {
            val push = push()
            when (val origin = push.lacking(asked.keys)) {
                is ProjectPush.Lacking.Failed -> "$NOT_PUSHED for Bora's tickets ${asked.values.joinToString(", ")}: ${origin.reason} — tried at the next watch"
                is ProjectPush.Lacking.Ok -> {
                    held += asked.keys - origin.ids
                    if (origin.ids.isEmpty()) return
                    val tickets = asked.filterKeys { it in origin.ids }.values.joinToString(", ")
                    when (val pushed = push.also { indicateNow() }.commitPush("Bora is asked, ticket $tickets")) {
                        is Performed.Ok -> "the project is pushed: Bora is asked, ticket $tickets (${pushed.result[SHA] ?: "nothing new"})".also { held += origin.ids }
                        is Performed.Failed -> "$NOT_PUSHED for Bora's ticket $tickets: ${pushed.reason} — tried at the next watch"
                    }
                }
            }
        }
        say(line)
    }

    /**
     * S5.6 T9 (contracts.md §6 "For S5.6", Amendment 130; architecture.md §10.9): the holds whose release is the Admin's reach the Mac —
     * one that stands at a watch and is not pushed yet asks a push of the project, as a ticket of his does, `h-<seq>`; so does its close,
     * `h-<seq> closed`, once it was pushed open. One journal line a push; a push that fails is said and tried at the next watch. While an exit's own push or a
     * keep is in flight it gives way, to the next watch. A start pushes once what it finds: what this daemon pushed is kept in memory.
     */
    private fun pushHolds(state: kp.engine.State) {
        // One that stands at a watch, and the close of one pushed open: what opened and closed between two watches is not pushed.
        val admins = state.holds.values.filter { (it.owner ?: ADMIN) == ADMIN }.map { "$HOLD_KEY${it.key}" } +
            state.solved.filter { (it.standing.owner ?: ADMIN) == ADMIN && "$HOLD_KEY${it.standing.key}" in pushedHolds }.map { "$HOLD_KEY${it.standing.key} closed" }
        val fresh = admins.filterNot { it in pushedHolds }
        if (fresh.isEmpty()) return
        state.operations.firstOrNull { it.op in GIVES_WAY_TO }?.let { return }
        val line = synchronized(onProject) {
            when (val pushed = committing().commitPush("the Admin's holds: ${fresh.joinToString(", ")}")) {
                is Performed.Ok -> "the project is pushed: the Admin's holds ${fresh.joinToString(", ")} (${pushed.result[SHA] ?: "nothing new"})".also { pushedHolds += fresh }
                is Performed.Failed -> "$NOT_PUSHED for the Admin's holds ${fresh.joinToString(", ")}: ${pushed.reason} — tried at the next watch"
            }
        }
        say(line)
    }

    /** S5.6 T9: the project's push about to commit — the indicators' file written first, as the log stands: every commit the office makes carries it. */
    private fun committing(): ProjectPush = push().also { indicateNow() }

    /** KP S5.8 T7: the performer of `settings.write` — the project's own push commits and pushes the file, as `kp-merger`. */
    private val settingsWrite by lazy {
        SettingsWrite({ reading?.rules }, RuleFiles(keporkak, office), { cause -> committing().commitPush(cause) }, { repository -> this.git.read(repository, "rev-parse", "HEAD") })
    }

    /** KP S5.9 T7, T8, T11: the operations of a phase handed over, on the project checkout. */
    private val phases by lazy { PhaseOperations(project, { entry()?.project?.efforts }, office, { cause -> committing().commitPush(cause) }, say, { reading?.state }) }

    /** KP S5.9 T11: the indicators' file as it stands now, written first from the fold; null when none could be written. */
    private fun indicatorsNow(): String? {
        indicateNow()
        return project.resolve(INDICATORS_FOLDER).resolve("$office$INDICATORS_SUFFIX").takeIf { Files.isRegularFile(it) }?.let(Files::readString)
    }

    private fun indicateNow() {
        reading?.state?.let(::indicate)
    }

    /** S5.6 T9: the Admin's holds this daemon pushed, opened or closed. */
    private val pushedHolds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * S5.6 T9 (architecture.md §10.9): the indicators' file, `mail/_office/<office>-indicators.json` — the open holds by whose the release
     * is — written, when what it counts has changed, by each commit the office makes ([push]): never between them, so the checkout is
     * left as clean as the commit left it.
     */
    private fun indicate(state: kp.engine.State) {
        val text = indicators(office, state).toString() + "\n"
        val file = project.resolve(INDICATORS_FOLDER).resolve("$office$INDICATORS_SUFFIX")
        if (runCatching { Files.readString(file) }.getOrNull() == text) return
        runCatching { Files.createDirectories(file.parent); Files.writeString(file, text) }.onFailure { say("the indicators' file $file could not be written: ${it.message}") }
    }

    /** The messages that opened a ticket and that origin's log is known to hold: not looked for again. */
    private val held: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Held while the project checkout is worked on: by its push, the register's rebuild and the follow of origin. */
    private val onProject = Any()

    /**
     * The project's push, on the project checkout, with the office's own files read from where the border reads them
     * ([Seats.officeFiles], Amendment 73): a conflict in one is settled for the office's lines.
     */
    private fun push(): ProjectPush {
        val globs = Seats.officeFiles(entry()?.project?.efforts?.values.orEmpty()).map { FileSystems.getDefault().getPathMatcher("glob:$it") }
        return ProjectPush(project, ::mint, git, own = { file -> globs.any { it.matches(Path.of(file)) } }, say = say)
    }

    /** The files [request] names for a side, [key] (Amendment 73): the `stage-exit`'s list, handed on; none when it names none. */
    private fun files(request: OperationRequest, key: String): List<String> =
        (request.with.fields[key] as? Datum.Items)?.items.orEmpty().mapNotNull { (it as? Datum.Text)?.value }

    /**
     * What [request] works on (contracts.md §7, Amendment 36): a stage's worktree operations, the main checkout of its
     * repository — they fetch and add worktrees there — the project's, the project checkout.
     */
    override fun on(request: OperationRequest): String? {
        val stage = stageOf(request)
        val main = stage?.let {
            runCatching {
                when (request.operation) {
                    GITOPS_ROLL, GITOPS_REVERT -> gitops(it).main
                    WORKTREE_REMOVE, RELEASE_BUILD, OFFICE_CONFORMANCE, TESTS_CONTAINERS -> recorded(it)?.worktree?.main
                    OFFICE_BUILD, OFFICE_SWAP -> own.checkout
                    else -> place(it).worktree.main
                }
            }.getOrNull()
        }
        return checkout(request, stage, main)
    }

    /**
     * What [request], interrupted, left on disk — only read: at the stage's worktree's path, or in the project checkout a
     * merge in progress (contracts.md §4.4, §7).
     */
    override fun left(request: OperationRequest): String? = when (request.operation) {
        WORKTREE_CREATE, WORKTREE_REMOVE -> stageOf(request)?.let { stage ->
            val placed = runCatching {
                if (request.operation == WORKTREE_REMOVE) (recorded(stage) ?: return "${noWorktreeRecord(stage)}; nothing touches it").worktree
                else place(stage).worktree
            }.getOrElse { return "${it.message}; nothing touches it" }
            "${Worktrees(git).describe(placed.worktree, placed.main)}; nothing touches it"
        }
        PROJECT_COMMIT_PUSH, RUN_KEEP -> "${ProjectPush(project, ::mint, git).describe()}; nothing touches it"
        RELEASE_BUILD -> stageOf(request)?.let { stage ->
            val placed = runCatching { recorded(stage) }.getOrElse { return "${it.message}; nothing touches it" } ?: return "${noWorktreeRecord(stage)}; nothing touches it"
            ReleaseBuild(git).describe(releaseWorktree(placed, stage))
        }
        OFFICE_BUILD -> stageOf(request)?.let { stage ->
            val at = runCatching { officeWorktree(stage) }.getOrElse { return "${it.message}; nothing touches it" }
            OfficeBuild(git).describe(at)
        }
        GITOPS_ROLL, GITOPS_REVERT -> stageOf(request)?.let { stage ->
            val at = runCatching { gitops(stage).worktree(request.operation) }.getOrElse { return "${it.message}; nothing touches it" }
            if (!Files.exists(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) "nothing is at $at"
            else "$at is a GitOps worktree an interrupted ${request.operation} left: the next one removes it before its own"
        }
        else -> null
    }

    /**
     * The one result a start writes for an operation it did not perform (Amendment 104): `office.swap`'s, from the helper's
     * `<data home>/keporkak/swap/last.json` — only when that file names the request's commit, the one the stage's
     * `office.build` that ended `ok` built — or the kept one, for a stage that built none ([buildFor], S4.34) — and the message
     * that asked it. `ok(sha, rules)`: the commit, and the hash of the
     * rules now in force; `failed`: what the helper says failed. Null — every other operation, and a file that is not there or
     * names another swap: the start records it `interrupted`, as before. A result told here is pushed once the start is done
     * ([pushRecorded]).
     */
    override fun ended(request: OperationRequest): OperationResult? {
        if (request.operation != OFFICE_SWAP) return null
        val stage = stageOf(request) ?: return null
        val office = reading ?: return null
        val (_, to) = buildFor(office.counted(), stage) ?: return null
        val swapped = Swapped.read(own.swap.resolve(Swap.LAST)) ?: return null
        if (swapped.to != to || swapped.cause != request.cause) return null
        recorded = request.cause
        val check = swapped.check?.let { "; the office check: $it" }.orEmpty()
        say("${request.operation} for ${request.cause}: the helper's result, ${own.swap.resolve(Swap.LAST)}, is recorded$check")
        return if (swapped.ok) OperationResult.Ok(Datum.Fields(mapOf(SHA to Datum.Text(to), RULES to Datum.Text(office.rules.hash))))
        else OperationResult.Failed(swapped.failed ?: "the swap's helper wrote no reason")
    }

    /** The message whose `office.swap` result the start recorded from the helper's file; null — none. */
    @Volatile private var recorded: String? = null

    /**
     * After a start that recorded a swap's result ([ended]): the project committed and pushed once, so that origin holds it
     * (Amendment 104). Nothing when it recorded none. What the push did, in the journal.
     */
    fun pushRecorded() {
        val cause = recorded ?: return
        recorded = null
        val pushed = if (entry() == null) Performed.Failed(noOffice()) else synchronized(onProject) { committing().commitPush(cause) }
        say(when (pushed) {
            is Performed.Ok -> "office.swap for $cause: its result is pushed with the project (${pushed.result[SHA] ?: "nothing new"})"
            is Performed.Failed -> "office.swap for $cause: its result is recorded, and the project's push failed — ${pushed.reason}"
        })
    }

    // ---- a stage's places (contracts.md §7, Amendment 36; §4.4, Amendment 32)

    private fun worktree(request: OperationRequest, perform: (Placed) -> Performed): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val place = try {
            place(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed(missing.message)
        }
        return perform(place).answer()
    }

    /**
     * The stage's worktree as the office places it — its repository's main checkout, its branches, its two folders — and
     * its repository as the list's title names it.
     */
    private fun place(stage: String): Placed {
        val entry = entry() ?: throw Missing(noOffice())
        val name = Seats.worktree(stage) ?: throw Missing("$stage is no stage id")
        val (effort, phase, _) = STAGE_FORM.matchEntire(stage)!!.destructured
        val list = list(stage)
        // The title: the first line of the head that begins `# ` — front matter may stand before it (S4.34, Amendment 121).
        val (at, first) = listTitle(Files.readAllLines(list)) ?: throw Missing("${list.name} has no title: no line of its head begins '# '")
        val repo = Regex("^# ${Regex.escape(effort)}-(\\S+)-P$phase(?=\\s|$)").find(first)?.groupValues?.get(1)
            ?: throw Missing("${list.name}:${at + 1} names no repository '# $effort-<repo>-P$phase'")
        val branch = Regex("\\(PR: ([^)\\s]+)\\)").find(first)?.groupValues?.get(1) ?: throw Missing("${list.name}:${at + 1} names no branch '(PR: <branch>)'")
        val main = entry.repos[repo]?.let(Seats::home) ?: throw Missing("the office holds no repository '$repo'")
        val defaultBranch = defaultBranch(effort) ?: throw Missing("no profile in docs/profiles names the effort $effort and its default_branch")
        val roots = Roots.of(entry.roots)
        return Placed(repo, StageWorktree(main, defaultBranch, branch, roots.worktrees.resolve(name), roots.scratch.resolve(name)))
    }

    /** The one list of [stage] in its effort's folder of the project, `tasks-p<n>-s<n.m>-*.md`. */
    private fun list(stage: String): Path {
        val entry = entry() ?: throw Missing(noOffice())
        val (effort, phase, number) = STAGE_FORM.matchEntire(stage)?.destructured ?: throw Missing("$stage is no stage id")
        val folder = entry.project.efforts[effort]?.let(project::resolve) ?: throw Missing("pool/offices.yaml gives the effort $effort no folder")
        val lists = folder.takeIf { it.isDirectory() }?.listDirectoryEntries("tasks-p$phase-s$number-*.md").orEmpty().sortedBy { it.name }
        return lists.singleOrNull() ?: throw Missing(if (lists.isEmpty()) "$stage has no list in $folder" else "$stage has ${lists.size} lists: ${lists.joinToString { it.name }}")
    }

    /**
     * `worktree.remove` (contracts.md §7, Amendments 36, 43): it removes the worktree and the scratch folder the stage's
     * `worktree.create` record names — never what its list names now. With no record nothing was made: there is nothing to
     * remove, and it is `ok`, the journal saying so.
     */
    private fun removed(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val place = try {
            recorded(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed(missing.message)
        } ?: return OperationResult.Ok().also { say("worktree.remove for $stage: ${noWorktreeRecord(stage)} — there is nothing to remove") }
        return Worktrees(git).remove(place.worktree).answer()
    }

    /**
     * The stage's worktree as its `worktree.create` record names it (Amendment 40): the main checkout of the repository it
     * names, its branch, the worktree's path, and the scratch folder of the stage's name; null when the log holds no record.
     */
    private fun recorded(stage: String): Placed? {
        val office = reading ?: throw Missing("the daemon has not read its log yet")
        val made = worktreeOf(office.counted(), stage) ?: return null
        val entry = entry() ?: throw Missing(noOffice())
        val name = Seats.worktree(stage) ?: throw Missing("$stage is no stage id")
        val main = entry.repos[made.repository]?.let(Seats::home) ?: throw Missing("the office holds no repository '${made.repository}'")
        val roots = Roots.of(entry.roots)
        val worktree = made.worktree.takeIf { it.isNotEmpty() }?.let { Path.of(it) } ?: roots.worktrees.resolve(name)
        // A removal fetches nothing: the default branch is the profile's when it names one.
        val effort = stage.substringBefore('/')
        return Placed(made.repository, StageWorktree(main, defaultBranch(effort).orEmpty(), made.branch, worktree, roots.scratch.resolve(name)))
    }

    /**
     * `release.build` (contracts.md §7, Amendment 97): in the release worktree of the repository the stage's `worktree.create`
     * record names, at the commit of its merge that ended `ok`; its failure's reason, the output's last lines, in the journal.
     */
    private fun built(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val office = reading ?: return OperationResult.Failed("the daemon has not read its log yet")
        val placed = try {
            recorded(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed(missing.message)
        } ?: return OperationResult.Failed("${noWorktreeRecord(stage)}: the repository to build is not known")
        val limit = office.rules.ruleSet.kinds[RELEASE]?.deadline?.toJavaDuration()
            ?: return OperationResult.Failed("the rules in force give the kind $RELEASE no deadline: a build would have no end")
        val tools = entry()?.seatPath.orEmpty().map(Seats::home)
        val release = StageRelease(stage, placed.worktree.main, releaseWorktree(placed, stage), lastOk(office.counted(), stage, GIT_MERGE, SHA), tools, limit, fenceOf(entry(), environment))
        return ReleaseBuild(git, environment).perform(release).also { if (it is Performed.Failed) say("release.build for ${request.cause} failed — ${it.reason}") }.answer()
    }

    // ---- the office's own chores (KP/P4/S4.26; contracts.md §7, Amendment 104)

    /**
     * `run.keep`: `just grab <stage> --keep` in the office's own checkout ([own]), given the project, the seats' transcripts,
     * the office and the daemon's socket, with the office's `seat_path` first on its path; then the project's push, as
     * `project.commit_push` makes it, tried whatever the grab's end. Its failure's reason in the journal.
     */
    private fun kept(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val entry = entry() ?: return OperationResult.Failed(noOffice())
        val given = buildMap {
            put("KP_PROJECT", project.toString())
            put("KP_TRANSCRIPTS", Roots.of(entry.roots).seats.resolve("_transcripts").toString())
            put("KP_OFFICE", office)
            socket?.let { put("KP_SOCKET", it.toString()) }
        }
        val run = StageRun(stage, own.checkout, project, entry.seatPath.map(Seats::home), given)
        return RunKeep(environment).perform(run) { synchronized(onProject) { committing().commitPush(cause(request)) } }
            .also { if (it is Performed.Failed) say("${request.operation} for ${request.cause} failed — ${it.reason}") }.answer()
    }

    /**
     * `office.build`: the office's own repository ([own]) built at the commit of the stage's merge that ended `ok`, read from
     * the log, in a detached worktree `<roots.worktrees>/<repository>-<the stage's worktree name>-office`, with the office's
     * `seat_path` first on the recipe's path; the launcher kept under `<data home>/keporkak/next/`. Its failure's reason, the
     * build's last lines, in the journal.
     */
    private fun launched(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val office = reading ?: return OperationResult.Failed("the daemon has not read its log yet")
        val worktree = try {
            officeWorktree(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed("${missing.message} — nothing was run")
        }
        val tools = entry()?.seatPath.orEmpty().map(Seats::home)
        val build = OfficeLauncher(stage, own.checkout, worktree, lastOk(office.counted(), stage, GIT_MERGE, SHA), tools, own.next, fence = fenceOf(entry(), environment))
        return OfficeBuild(git, environment).perform(build).also { if (it is Performed.Failed) say("${request.operation} for ${request.cause} failed — ${it.reason}") }.answer()
    }

    /**
     * `office.swap`: to the launcher the stage's `office.build` that ended `ok` kept, of the commit its result names, read from
     * the log — or, for a stage that built none, the kept one ([buildFor], S4.34): the helper's request names the build's stage
     * and the asking message. KP S5.6 T4: what it waits for is the rules' — the `wait:` of the effect that asks it — and it keeps
     * only its own check for the race ([holding]): another operation in flight now, or a stage in an active state or `paused`,
     * answers `waiting` with on what, at once — no hour of waiting. Else it leaves the helper its request and starts
     * `keporkak-swap.service`, and the daemon ends ([ending]): **no result is given** — the start after the swap records it. A
     * failure is answered, and said in the journal.
     */
    private fun swapped(request: OperationRequest, done: (OperationResult) -> Unit) {
        val stage = stageOf(request) ?: return done(OperationResult.Failed("${request.operation} names no stage"))
        val office = reading ?: return done(OperationResult.Failed("the daemon has not read its log yet"))
        val (built, to) = buildFor(office.counted(), stage)
            ?: return done(OperationResult.Failed("no office.build of $stage or of any stage ended ok: there is no launcher to swap to — nothing was swapped"))
        holding(request)?.let { on ->
            say("${request.operation} for ${request.cause} waits on $on")
            return done(OperationResult.Waiting(on))
        }
        if (built != stage) say("${request.operation} for ${request.cause}: $stage built no daemon of its own — the kept one, $built's of $to, is swapped to")
        val swap = Swap(built, request.cause, own.checkout, to, own.next.resolve(to), own.runs(), own.swap, swapWait)
        // The race is checked above: the performer of kp-ops waits for nothing more.
        when (val performed = OfficeSwap(environment).perform(swap) { null }) {
            is Performed.Failed -> {
                say("${request.operation} for ${request.cause} failed — ${performed.reason}")
                done(OperationResult.Failed(performed.reason))
            }
            is Performed.Ok -> {
                say("${request.operation} for ${request.cause}: ${OfficeSwap.UNIT} is started to swap ${own.checkout} to $to; the daemon ends, and its next start records the swap's result")
                ending?.invoke() ?: say("${request.operation} for ${request.cause}: the daemon has no way to end itself here — the helper stops it")
            }
        }
    }

    /**
     * The robots' wakes in flight that cannot be given now (contracts.md §7 "For S4.34", Amendment 121; D-342): each `seat.wake` of
     * a role the office's pool names a scheduled seat of — a wake that names no seat — while the log does not hold that seat live.
     * It is kept until the seat is started; the start after a swap finds it again (S4.6, `Seats.refound`). A wake of a live seat
     * is not one: a swap under a turn just asked would end the daemon under it (S4.13).
     */
    private fun cannotBeGiven(office: Office): Set<kp.engine.InFlight> {
        val scheduled = entry()?.scheduled?.seats.orEmpty().associate { it.role to it.seat }
        val wakes = office.state.operations.filter { it.op == SEAT_WAKE && it.with.fields[SEAT] == null }
        if (scheduled.isEmpty() || wakes.isEmpty()) return emptySet()
        val live = kp.daemon.seats.SeatLog(office.counted()).live
        return wakes.filter { wake -> (wake.with.fields[ROLE] as? Datum.Text)?.value?.let(scheduled::get)?.let { it !in live } == true }.toSet()
    }

    /**
     * The build a swap asked for [stage] goes to (S4.34, Amendment 121): the stage's own `office.build` that ended `ok`, else the
     * kept one — the last `office.build` of any stage that ended `ok`, as `office.swap_owed` reads it — with the stage that built
     * it; null: none did. A swap asked at another stage's exit, or by Bora's ruling for it, is recorded under the asking message.
     */
    private fun buildFor(counted: List<kp.model.Envelope>, stage: String): Pair<String, String>? =
        lastOk(counted, stage, OFFICE_BUILD, SHA)?.let { stage to it } ?: keptBuild(counted)

    /** The last `office.build` of any stage that ended `ok` with a commit: the stage its request named, and the commit. */
    private fun keptBuild(counted: List<kp.model.Envelope>): Pair<String, String>? = keptBuildOf(counted)?.let { it.stage to it.sha }

    /**
     * What holds a swap back now: another operation in flight — another swap apart, and a robot's wake kept for a scheduled seat the
     * log does not hold live ([cannotBeGiven], S4.34) — or a stage in an active state or `paused`; null: nothing.
     */
    private fun holding(request: OperationRequest): String? {
        val office = reading ?: return "the daemon has not read its log yet"
        val state = office.state
        val notGiven = cannotBeGiven(office)
        state.operations.firstOrNull { it.op != OFFICE_SWAP && !(it.op == request.operation && it.cause == request.cause) && it !in notGiven }
            ?.let { return "${it.op} for ${it.cause}, in flight since ${it.since}" }
        val holding = office.rules.ruleSet.lifecycle.activeStates.toSet() + PAUSED
        return state.machines[STAGE].orEmpty().entries.firstOrNull { it.value.state in holding }?.let { "${it.key}, ${it.value.state}" }
    }

    /**
     * `office.conformance` (S4.5; contracts.md §7 "For S4.5", Amendment 118): the stage's pull request at the head its `merge` was
     * judged on — the `pr.head` that judgement observed, read from the log — in a detached worktree of its repository's main
     * checkout, `<roots.worktrees>/<repository>-<the stage's worktree name>-conformance`; its adapter installed behind the fence
     * into `<roots.scratch>/conformance/<the stage's worktree name>/`; then this office's own checkout's `just conformance`, the
     * office's `seat_path` first on the path. Its failure's reason in the journal; its record names the report.
     */
    private fun conformed(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${OfficeConformance.ERROR} ${request.operation} names no stage")
        val office = reading ?: return OperationResult.Failed("${OfficeConformance.ERROR} the daemon has not read its log yet")
        val entry = entry() ?: return OperationResult.Failed("${OfficeConformance.ERROR} ${noOffice()}")
        val placed = try {
            recorded(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed("${OfficeConformance.ERROR} ${missing.message}")
        } ?: return OperationResult.Failed("${OfficeConformance.ERROR} ${noWorktreeRecord(stage)}: the repository to try is not known")
        val name = Seats.worktree(stage) ?: return OperationResult.Failed("${OfficeConformance.ERROR} $stage is no stage id")
        val roots = Roots.of(entry.roots)
        val tried = Conformed(stage, placed.worktree.main, roots.worktrees.resolve("${placed.worktree.main.fileName}-$name-conformance"),
            observedHead(office.counted(), request.cause), roots.scratch.resolve("conformance").resolve(name), own.checkout, this.office,
            entry.seatPath.map(Seats::home), fence = fenceOf(entry, environment))
        return OfficeConformance(git, environment).perform(tried).also { if (it is Performed.Failed) say("${request.operation} for ${request.cause} failed — ${it.reason}") }.answer()
    }

    /**
     * `tests.containers` (KP S5.11 T2; contracts.md §7 "For S5.11", Amendment 133): the tests the request names (`with.tests`, a
     * text of names apart by spaces) at its commit (`with.sha`), in a detached worktree of the stage's repository's main checkout,
     * `<roots.worktrees>/<repository>-<the stage's worktree name>-containers`, run by [ContainerRun] outside every seat's fence —
     * behind the office's own, handed the office's engine's socket and nothing of its secrets — within the `container-run` kind's
     * `deadline`; the whole output kept at `<roots.scratch>/containers/<the stage's worktree name>/<cause>.log`, which its record
     * names. Its failure's reason in the journal.
     */
    private fun contained(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val office = reading ?: return OperationResult.Failed("the daemon has not read its log yet")
        val entry = entry() ?: return OperationResult.Failed(noOffice())
        val placed = try {
            recorded(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed(missing.message)
        } ?: return OperationResult.Failed("${noWorktreeRecord(stage)}: the repository to run the tests of is not known — nothing was run")
        val name = Seats.worktree(stage) ?: return OperationResult.Failed("$stage is no stage id")
        val limit = office.rules.ruleSet.kinds[CONTAINER_RUN]?.deadline?.toJavaDuration()
            ?: return OperationResult.Failed("the rules in force give the kind $CONTAINER_RUN no deadline: a run would have no end — nothing was run")
        val roots = Roots.of(entry.roots)
        val tests = (request.with.fields[TESTS] as? Datum.Text)?.value.orEmpty().split(' ').filter { it.isNotBlank() }
        val asked = ContainersAsked(stage, placed.worktree.main, roots.worktrees.resolve("${placed.repository}-$name-containers"), (request.with.fields[SHA] as? Datum.Text)?.value,
            tests, roots.scratch.resolve("containers").resolve(name).resolve("${request.cause}.log"), entry.seatPath.map(Seats::home), limit, fenceOf(entry, environment))
        return ContainerRun(engine, git, environment).perform(asked)
            .also { if (it is Performed.Failed) say("${request.operation} for ${request.cause} failed — ${it.reason}") }.answer()
    }

    /** Where [stage]'s `office.build` builds: `<roots.worktrees>/<the own checkout's folder name>-<the stage's worktree name>-office`. */
    private fun officeWorktree(stage: String): Path {
        val entry = entry() ?: throw Missing(noOffice())
        val name = Seats.worktree(stage) ?: throw Missing("$stage is no stage id")
        return Roots.of(entry.roots).worktrees.resolve("${own.checkout.fileName}-$name-office")
    }

    // ---- the roll and its revert (contracts.md §7 "For S4.2", Amendment 99)

    /**
     * `gitops.roll` (Amendment 99): `just pin <target> <what rolls> <pin>` in a worktree of the GitOps repository the pool names
     * for the stage's live target, within the `roll` kind's `deadline`; its failure's reason in the journal.
     */
    private fun rolled(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val office = reading ?: return OperationResult.Failed("the daemon has not read its log yet")
        val pin = (request.with.fields[PIN] as? Datum.Text)?.value ?: return OperationResult.Failed("${request.operation} for $stage names no pin")
        val place = try {
            gitops(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed("${missing.message} — nothing was run").also { say("${request.operation} for ${request.cause} failed — ${it.reason}") }
        }
        val rolls = place.rolls ?: return OperationResult.Failed("the list of $stage rolls nothing: there is no pin to roll — nothing was run")
        val limit = office.rules.ruleSet.kinds[ROLL]?.deadline?.toJavaDuration()
            ?: return OperationResult.Failed("the rules in force give the kind $ROLL no deadline: a roll would have no end")
        val tools = entry()?.seatPath.orEmpty().map(Seats::home)
        val roll = StageRoll(stage, place.target, rolls, pin, place.repository, place.main, place.branch, place.worktree(GITOPS_ROLL), tools, limit, fenceOf(entry(), environment))
        return GitOps(::mint, git, environment).roll(roll).also { if (it is Performed.Failed) say("${request.operation} for ${request.cause} failed — ${it.reason}") }.answer()
    }

    /**
     * `gitops.revert` (Amendment 99): the commit of the stage's last `gitops.roll` that ended `ok`, read from the log, reverted
     * in a worktree of the GitOps repository; none — nothing to revert, and nothing is asked of the repository.
     */
    private fun reverted(request: OperationRequest): OperationResult {
        val stage = stageOf(request) ?: return OperationResult.Failed("${request.operation} names no stage")
        val office = reading ?: return OperationResult.Failed("the daemon has not read its log yet")
        val commit = lastOk(office.counted(), stage, GITOPS_ROLL, SHA) ?: return GitOps.nothingToRevert(stage).answer()
        val place = try {
            gitops(stage)
        } catch (missing: Missing) {
            return OperationResult.Failed("${missing.message} — nothing was run").also { say("${request.operation} for ${request.cause} failed — ${it.reason}") }
        }
        val revert = StageRevert(stage, commit, place.repository, place.main, place.branch, place.worktree(GITOPS_REVERT))
        return GitOps(::mint, git).revert(revert).also { if (it is Performed.Failed) say("${request.operation} for ${request.cause} failed — ${it.reason}") }.answer()
    }

    /**
     * Where [stage]'s roll is made (Amendment 99): its live target — the list's `live:` — and what it rolls — its `rolls:` — as
     * the list names them now; the GitOps repository and branch the pool's `gitops` names for that target, its main checkout,
     * and the worktree of an operation, `<roots.worktrees>/<repository>-<the stage's worktree name>-<roll | revert>`.
     */
    private fun gitops(stage: String): GitOpsPlace {
        val entry = entry() ?: throw Missing(noOffice())
        val target = header(stage, LIVE) ?: throw Missing("the list of $stage is live nowhere: no target to roll on")
        val named = entry.gitops[target] ?: throw Missing("pool/offices.yaml names no gitops entry for the live target $target of office $office")
        val main = entry.repos[named.repo]?.let(Seats::home) ?: throw Missing("the office holds no repository '${named.repo}'")
        val name = Seats.worktree(stage) ?: throw Missing("$stage is no stage id")
        return GitOpsPlace(target, header(stage, ROLLS), named.repo, main, named.branch, Roots.of(entry.roots).worktrees, name)
    }

    /** A stage's roll's places (Amendment 99): its target, what it rolls (null: none), and the GitOps repository's. */
    private class GitOpsPlace(val target: String, val rolls: String?, val repository: String, val main: Path, val branch: String, private val root: Path, private val name: String) {
        fun worktree(operation: String): Path = root.resolve("$repository-$name-${operation.substringAfter('.')}")
    }

    /**
     * The value of [label] on the line of [stage]'s list that begins `rolls:` (contracts.md §2.2, Amendment 32) — `stage.rolls`'
     * and `stage.live`'s reading, up to the next ` · `; null when it is `none` or empty.
     */
    private fun header(stage: String, label: String): String? {
        val line = Files.readAllLines(list(stage)).singleOrNull { it.startsWith("$ROLLS:") } ?: throw Missing("the list of $stage has not one line that begins '$ROLLS:'")
        val value = line.split(" · ").map { it.trim() }.firstOrNull { it.startsWith("$label:") }?.removePrefix("$label:")?.trim()
            ?: throw Missing("the list of $stage names no '$label:'")
        return value.takeIf { it.isNotEmpty() && it != NONE }
    }

    /** The release worktree of [stage] (Amendment 97): `<roots.worktrees>/<repository>-<stage>-release`, the stage as its worktree's name is. */
    private fun releaseWorktree(placed: Placed, stage: String): Path {
        val entry = entry() ?: throw Missing(noOffice())
        val name = Seats.worktree(stage) ?: throw Missing("$stage is no stage id")
        return Roots.of(entry.roots).worktrees.resolve("${placed.repository}-$name-release")
    }

    /** A stage's worktree, placed, and its [repository]: the `<repo>` of its list's title (Amendment 32), or its record's (Amendment 40). */
    private class Placed(val repository: String, val worktree: StageWorktree)

    /**
     * `worktree.create`'s `ok`, naming the repository and the branch as the stage's list named them now, and the worktree's
     * path (contracts.md §4.4, §7; Amendment 40): the record a stage's repository and branch are read from ever after.
     */
    private fun Performed.named(placed: Placed): Performed = when (this) {
        is Performed.Ok -> Performed.Ok(mapOf(REPOSITORY to placed.repository, BRANCH to placed.worktree.branch, WORKTREE to placed.worktree.worktree.toString()))
        is Performed.Failed -> this
    }

    /** The `default_branch` of the profile whose frontmatter names [effort] (contracts.md §10). */
    private fun defaultBranch(effort: String): String? {
        val profiles = keporkak.resolve("docs/profiles").takeIf { it.isDirectory() } ?: return null
        return profiles.listDirectoryEntries("*.md").sortedBy { it.name }.firstNotNullOfOrNull { file ->
            val front = Files.readAllLines(file).drop(1).takeWhile { it.trim() != FENCE }.map(String::trim)
            front.takeIf { "effort: $effort" in it }?.firstOrNull { it.startsWith(DEFAULT_BRANCH) }?.removePrefix(DEFAULT_BRANCH)?.trim()
        }
    }

    /** The stage a request is about: its `with.stage`, else its cause's. */
    private fun stageOf(request: OperationRequest): String? = (request.with.fields[STAGE] as? Datum.Text)?.value
        ?: reading?.state?.let { it.delivered[request.cause]?.stage ?: it.pending[request.cause]?.stage }

    /** What a commit names as its cause: the message, its kind and its stage. */
    private fun cause(request: OperationRequest): String {
        val delivered = reading?.state?.delivered?.get(request.cause)
        return request.cause + (delivered?.let { " (${it.kind}${it.stage?.let { stage -> " of $stage" }.orEmpty()})" }.orEmpty())
    }

    // ---- GitHub (contracts.md §4.4, Amendment 33)

    /** A token of `kp-merger` for [repository], to write its contents: what the project's push is made with. */
    private fun mint(repository: String): Minted {
        val entry = entry() ?: return Minted.Failed(noOffice())
        val block = reading?.rules?.ruleSet?.pool?.github ?: return Minted.Failed("pool/offices.yaml has no block github:")
        val merger = block.apps[MERGER] ?: return Minted.Failed("github.apps holds no App $MERGER")
        return GitHubApps(Roots.of(entry.roots).secrets.resolve("apps"), api).mint(App(MERGER, merger.app, merger.installation), listOf(repository), PUSHING)
    }

    private fun entry(): OfficeEntry? = reading?.rules?.ruleSet?.pool?.offices?.get(office)

    private fun noOffice(): String = if (reading == null) "the daemon has not read its rules yet" else "pool/offices.yaml names no office '$office'"

    private class Missing(override val message: String) : Exception(message)

    companion object {
        private const val NOTIFY_BORA = "notify.bora"
        private const val WORKTREE_CREATE = "worktree.create"
        private const val WORKTREE_REMOVE = "worktree.remove"
        private const val REGISTER_REBUILD = "register.rebuild"
        private const val PROJECT_COMMIT_PUSH = "project.commit_push"
        /** KP S5.8 T7: the operation that writes a settings file. */
        private const val SETTINGS_WRITE = "settings.write"
        private const val BOARD_REGENERATE = "board.regenerate"
        private const val RELEASE_BUILD = "release.build"
        private const val RELEASE = "release"
        private const val GITOPS_ROLL = "gitops.roll"
        private const val GITOPS_REVERT = "gitops.revert"
        private const val RUN_KEEP = "run.keep"
        /**
         * S5.6 T9: what the indicators' file holds — the open holds by whose the release is; KP S5.5 T11 (D-460): and the messages
         * refused at a spent cap, by the budget and the subject they were refused for, as the log's `refused` records name them.
         */
        internal fun indicators(office: String, state: kp.engine.State): kotlinx.serialization.json.JsonObject {
            val counts = state.holds.values.groupingBy { it.owner ?: ADMIN }.eachCount().toSortedMap()
            val refused = state.budgetRefusals.entries.associate { (key, count) -> "${key.first} ${key.second}" to count }.toSortedMap()
            return kotlinx.serialization.json.buildJsonObject {
                put("office", kotlinx.serialization.json.JsonPrimitive(office))
                put("holds_open_by_owner", kotlinx.serialization.json.JsonObject(counts.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
                put("holds_open", kotlinx.serialization.json.JsonPrimitive(state.holds.size))
                put("refused_at_a_spent_cap", kotlinx.serialization.json.JsonObject(refused.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
            }
        }

        /** S5.6 T9: the Admin, as the owner of a hold's release; a hold's key as `kp holds` prints it; the indicators' file. */
        private const val ADMIN = "bora"
        private const val HOLD_KEY = "h-"
        private const val INDICATORS_FOLDER = "mail/_office"
        private const val INDICATORS_SUFFIX = "-indicators.json"
        /** The pushes the watch's push when Bora is asked gives way to (S4.27): an exit's own, and a run's keep. */
        private val GIVES_WAY_TO = setOf(PROJECT_COMMIT_PUSH, RUN_KEEP)
        private const val NOT_PUSHED = "the project was not pushed"
        private const val OFFICE_BUILD = "office.build"
        private const val OFFICE_SWAP = "office.swap"
        private const val OFFICE_CONFORMANCE = "office.conformance"
        /** KP S5.11 T2: the run with containers QA asks by `container-run`, whose deadline bounds it. */
        private const val TESTS_CONTAINERS = "tests.containers"
        private const val CONTAINER_RUN = "container-run"
        private const val TESTS = "tests"
        private const val SEAT_WAKE = "seat.wake"
        private const val SEAT = "seat"
        private const val ROLE = "role"
        private const val RULES = "rules"
        private const val PAUSED = "paused"
        /** The kind whose `deadline` in the rules in force bounds a roll (Amendment 99): read from the rules, never judged here. */
        private const val ROLL = "roll"
        private const val PIN = "pin"
        /** The list's header (Amendment 32): the line that begins `rolls:`, and its value for no target or nothing rolled. */
        private const val ROLLS = "rolls"
        private const val LIVE = "live"
        private const val NONE = "none"
        private const val GIT_MERGE = "git.merge"
        private const val SHA = "sha"
        private const val STAGE = "stage"
        private const val OFFICE = "office"
        private const val ORIGIN = "origin"
        private const val REPOSITORY = "repository"
        private const val BRANCH = "branch"
        private const val WORKTREE = "worktree"
        private const val FENCE = "---"
        private const val DEFAULT_BRANCH = "default_branch:"
        private const val MERGER = "kp-merger"
        private const val REGISTER_SCRIPT = "scripts/build-register.py"
        /** What the project's push asks of `kp-merger`'s token: its repository's contents, to write. */
        private val PUSHING = mapOf("contents" to "write")
        private val STAGE_FORM = Regex("^([A-Z][A-Z0-9-]*)/P([0-9]+)/S([0-9]+\\.[0-9]+)$")

        /**
         * What [request] works on, as the office names it (contracts.md §7, Amendments 36, 97): a stage's worktree operation or its build,
         * the [main] checkout of its repository — or, with none known, the stage's worktree; the project's operations,
         * the project checkout. Null: no checkout another operation works on.
         */
        fun checkout(request: OperationRequest, stage: String?, main: Path?): String? = when (request.operation) {
            WORKTREE_CREATE, WORKTREE_REMOVE, RELEASE_BUILD, GITOPS_ROLL, GITOPS_REVERT, OFFICE_BUILD, OFFICE_SWAP, OFFICE_CONFORMANCE, TESTS_CONTAINERS -> main?.let { "the main checkout $it" } ?: stage?.let { "the worktree of $it" }
            PROJECT_COMMIT_PUSH, REGISTER_REBUILD, BOARD_REGENERATE, RUN_KEEP, SETTINGS_WRITE, PhaseOperations.REPLAN_COMMIT_PUSH, PhaseOperations.PLAN_REFRESH, PhaseOperations.DONE_RESTORE, PhaseOperations.CLOSE_RECORDS -> "the project checkout"
            else -> null
        }
    }
}

/** A daemon built at a stage's exit (S4.34): the [stage] whose `office.build` ended `ok`, its commit [sha], and when it ended ([at], [seq]). */
internal data class KeptBuild(val stage: String, val sha: String, val at: String, val seq: Long)

/**
 * The last `office.build` of any stage that ended `ok` with a commit, read from the log's lines as they count ([counted]) — the
 * stage being the one its request named, else its cause's; null when none did. What a swap asked for a stage with no build of its
 * own goes to, and what the office's status names kept (S4.34, Amendment 121).
 */
internal fun keptBuildOf(counted: List<kp.model.Envelope>): KeptBuild? {
    val about = HashMap<String, String>()
    var last: KeptBuild? = null
    for (line in counted) {
        if (line is kp.model.Message) line.stage?.let { about[line.id.value] = it.value }
        if (line !is kp.model.Op || line.op != "office.build") continue
        if (line.phase == "requested") (line.with?.get("stage") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.let { about[line.cause] = it.content }
        if (line.phase != "ok") continue
        val sha = (line.result?.get("sha") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
        about[line.cause]?.let { last = KeptBuild(it, sha, line.at.value, line.seq.toLong()) }
    }
    return last
}

/**
 * A stage list's title (contracts.md §2.2 "For S4.34", Amendment 121): the first line of its head — the lines before its first
 * `## ` heading — that begins `# `, with its index (from 0); null when the head holds none. Front matter may stand before it: a
 * list cut before S4.34 has it on its first line. What `worktree.create` and the board read the repository and the branch from.
 */
internal fun listTitle(lines: List<String>): IndexedValue<String>? =
    lines.withIndex().takeWhile { !it.value.startsWith("## ") }.firstOrNull { it.value.startsWith("# ") }

/** A performer's answer as the mailroom takes it: what these performers give back is text — a push's `sha`. */
/**
 * The fence of the office [entry] (contracts.md §7 "For S4.28", §9, Amendment 108): its `fence` and its `seat_path`, `~` the
 * office user's home — the daemon's own — and the runtime folder [environment] names; null for an office that names none, whose
 * recipes run as before. What every recipe the daemon runs for a repository is handed — `release.build`, `gitops.roll`,
 * `office.build` and the rollout's reading ([LiveWorld]); not `run.keep`, the office's own.
 */
internal fun fenceOf(entry: OfficeEntry?, environment: Map<String, String>): Fence? =
    entry?.fence?.let { Fence.of(it.reads, it.writes, entry.seatPath, Path.of(System.getProperty("user.home")), environment) }

private fun Performed.answer(): OperationResult = when (this) {
    is Performed.Ok -> OperationResult.Ok(Datum.Fields(result.mapValues { Datum.Text(it.value.toString()) }))
    is Performed.Failed -> OperationResult.Failed(reason)
}
