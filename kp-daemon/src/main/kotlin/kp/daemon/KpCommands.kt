package kp.daemon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kp.mailroom.Answer
import kp.mailroom.FactSource
import kp.mailroom.Offer
import kp.mailroom.Sender
import kp.mailroom.Status

/**
 * `kp`'s commands (contracts.md §6), carried for one peer. Every command a root peer sends is a signed command — reads
 * too — and reaches the mailroom as Bora acting before it is carried (§6: "any command may be run with `sudo` and then
 * counts"); an unsigned one moves nothing. Nothing here decides: reads come from the folded state, and Bora's answers
 * are messages the mailroom judges like any other.
 */
class KpCommands(
    private val office: Office, world: FactSource, private val say: (String) -> Unit = Journal::say,
    /** The seats' transcripts, `<roots.seats>/_transcripts` (S4.19): what each seat of a ticket's stage last wrote. */
    transcripts: java.nio.file.Path? = null,
    /** How long Bora's hand on a seat waits for its operation's result before it answers without it (S4.30 T2). */
    private val handWait: java.time.Duration = java.time.Duration.ofMillis(HAND_WAIT_MILLIS),
    /** S5.16 T4: the office's time zone, the daemon's: what an inbox line's and a message's time are written in. */
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    /** S5.16 T9: the feed's beat, and how often at most it writes a view of a kind again. */
    private val beat: java.time.Duration = Feed.BEAT,
    private val pace: java.time.Duration = Feed.PACE,
    /** S5.7 T6–T8: the Admin's hands on the service — none where no daemon runs the office, as in a spec's. */
    private val hands: ServiceHands? = null,
) : Commands {
    private val transcripts = transcripts
    private val views = Views(office, world, transcripts, zone = zone)
    /** S5.16 T2: the table of views, built once for a fold and shared by every command that reads it. */
    private val table = ViewTable(office, views)
    /** S5.16 T10: the feeds and followed transcripts open now; at most [FOLLOWERS] at once. */
    private val following = java.util.concurrent.Semaphore(FOLLOWERS)

    override fun run(request: Request, peer: Peer, out: Out): Int {
        // S5.16 (Amendment 127): the reads of the views are no signal of presence, under sudo too — S5.6's `holds` among them.
        if (peer.root && request.cmd !in VIEWS) office.acted()
        val args = request.args
        return when (request.cmd) {
            "inbox" -> inbox(args, out)
            SEATS -> if (args.isNotEmpty()) usage(out, "kp seats") else print(out, table.view(Views.SEATS)!!.text())
            PLAN -> if (args.isNotEmpty()) usage(out, "kp plan") else print(out, table.view(Views.PLAN)!!.text())
            // S5.6 T8: what waits, as chains, and what was solved in the last day.
            HOLDS -> if (args.isNotEmpty()) usage(out, "kp holds") else print(out, table.view(Views.HOLDS)!!.text())
            // KP S5.5 T10, T7, T8: the budgets; one budget and its last movements; the Admin's top-up and his reset of the day.
            BUDGETS -> if (args.isNotEmpty()) usage(out, "kp budgets") else print(out, table.view(Views.BUDGETS)!!.text())
            Views.BUDGET -> budget(args, peer, out)
            // KP S5.8 T7, T9, T13: a gauge moved, or a dry move; the settings in force.
            GAUGE_COMMAND -> gauge(args, peer, out)
            SETTINGS -> if (args.isNotEmpty()) usage(out, "kp settings") else print(out, table.view(Views.SETTINGS)!!.text())
            // KP S5.9 T3: a phase handed over, or what its hand-over would do.
            HANDOVER -> handover(args, peer, out)
            // KP S5.9 T9: the Admin's re-plan — a list of a phase handed over, or a stage recorded as done by his word.
            REPLAN -> replan(args, peer, out)
            // KP S5.10 T3, T8, T11: a delegation signed, tried dry or taken back; those in force and the ledger; the Admin's merge.
            DELEGATE -> delegate(args, peer, out)
            UNDELEGATE -> args.singleOrNull()?.let { id -> written(out, peer, input(UNDELEGATE, args = mapOf(ID_ARG to JsonPrimitive(id)))) } ?: usage(out, "kp undelegate <id>")
            DELEGATIONS -> if (args.isNotEmpty()) usage(out, "kp delegations") else print(out, views.deputy.delegations())
            ADMIN_MERGE -> adminMerge(args, peer, out)
            MESSAGES -> messages(args, out)
            LOG -> log(args, out)
            TRANSCRIPT -> transcript(args, out)
            VIEW -> view(args, out)
            FEED -> feed(args, out)
            SHOW -> if (args.size != 1) usage(out, "kp show <ticket | message id>")
                // S5.6 T15: a hold's page, as `kp inbox` names it under a hold of the Admin's.
                else (views.holdPage(args.single()) ?: views.show(args.single()))?.let { print(out, it) }
                    ?: NOT_FOUND.also { out.line("kp: the log holds no message for ${printable(args.single())} — kp inbox --all lists the tickets") }
            "seen" -> seen(args, peer, out)
            "status" -> status(args, out)
            "help" -> print(out, HELP)
            "check" -> if (args.isEmpty()) usage(out, "kp check <log…>") else Check(office.rules, office.name).run(args.map { java.nio.file.Path.of(it) }).let { (lines, code) -> code.also { lines.forEach(out::line) } }
            "approve" -> answer(out, peer, args, 1..1, "kp approve <ticket>") { item -> message(APPROVAL, item) }
            "decline" -> answer(out, peer, args, 1..Int.MAX_VALUE, "kp decline <ticket> [reason]") { item -> message(DECLINE, item, body = args.drop(1)) }
            "rule" -> answer(out, peer, args, 2..Int.MAX_VALUE, "kp rule <ticket | message id> <outcome> [key=value …] [text]", byId = true) { item ->
                // Each key=value word after the outcome is one more arg (contracts.md §6, Amendment 23); the words after them are the text.
                val pairs = args.drop(2).takeWhile { KEY_VALUE.matches(it) }
                val extra = pairs.associate { it.substringBefore('=') to JsonPrimitive(it.substringAfter('=')) }
                message(RULING, item, mapOf(OUTCOME to JsonPrimitive(args[1])) + extra.filterKeys { it != OUTCOME }, body = args.drop(2 + pairs.size))
            }
            "reverse" -> reverse(out, peer, args)
            "queue" -> if (args.isEmpty()) usage(out, "kp queue <stage>…")
                else submit(out, peer, input(QUEUE_APPROVAL, args = mapOf(STAGES to JsonArray(args.map(::JsonPrimitive)))))
            "away" -> if (args.isNotEmpty()) usage(out, "kp away") else submit(out, peer, input(AWAY))
            in HANDS -> hand(request.cmd, args, peer, out)
            AS -> speakFor(args, peer, out)
            in SERVICE -> service(request.cmd, args, peer, out)
            else -> usage(out, "no command '${request.cmd}' — kp help")
        }
    }

    /**
     * `kp inbox [--all] [--follow]`: what waits for Bora, each open item with the commands that answer it (Amendment 66);
     * with `--follow`, then every item as it comes — a ticket, or a message told to him (Amendment 62) — each once, with
     * those commands, until kp is interrupted. It writes nothing.
     */
    private fun inbox(args: List<String>, out: Out): Int {
        val unknown = args.filterNot { it in setOf(ALL, FOLLOW) }
        if (unknown.isNotEmpty()) return usage(out, "kp inbox [--all] [--follow]")
        // What is printed and what is noted as printed are read from one state: an item that comes between them is printed once.
        val state = office.state
        val seen = state.tickets.keys.toMutableSet()
        val heard = views.told(state).toMutableSet()
        var version = office.changes.version()
        // S5.16 T2: without --all, the view `inbox` of the table, each row's line and what is printed under it, or its empty line.
        print(out, if (ALL in args) views.inbox(true, state)
            else table.view(Views.INBOX, state)!!.let { view -> if (view.rows.isEmpty()) listOf(view.empty) else view.rows.flatMap { listOf(it.line) + it.under } })
        if (FOLLOW !in args) return OK
        while (!office.closed) {
            version = office.changes.await(version, FOLLOW_MILLIS)
            val fresh = kp.engine.Engine(office.rules.ruleSet).tickets(office.state).keys - seen
            val told = views.told() - heard
            if (fresh.isEmpty() && told.isEmpty()) continue
            seen += fresh
            heard += told
            print(out, views.items(fresh) + views.told(told))
        }
        return OK
    }

    /**
     * `kp status [effort | stage | seat] [--full | --since <duration>]` (contracts.md §6, Amendment 81): what is live; `--since`
     * adds what ended within the duration — a whole number and `m`, `h` or `d` — `--full` everything on the log. The two flags
     * together, a duration in another form or a second word: the usage line.
     */
    private fun status(args: List<String>, out: Out): Int {
        val words = ArrayList<String>()
        var full = false
        var since: kotlin.time.Duration? = null
        val each = args.iterator()
        while (each.hasNext()) {
            when (val word = each.next()) {
                FULL -> if (full) return usage(out, STATUS_FORM) else full = true
                SINCE -> since = since?.let { return usage(out, STATUS_FORM) }
                    ?: each.takeIf { it.hasNext() }?.next()?.takeIf { DURATION.matches(it) }?.let { kp.rules.duration(it) } ?: return usage(out, STATUS_FORM)
                else -> words += word
            }
        }
        if ((full && since != null) || words.size > 1) return usage(out, STATUS_FORM)
        val reach = since?.let(Views.Reach::Since) ?: if (full) Views.Reach.Full else Views.Reach.Live
        return print(out, views.status(words.firstOrNull(), reach))
    }

    /**
     * KP S5.5 T7, T8 (D-415): `kp budget <name> [<stage | seat>]` prints one budget with its last movements; `kp budget <name> +<n>
     * [<stage | seat>]` sends `top-up` — signed under sudo — for the stage or the seat it names, the office's when it names none;
     * `kp budget reset-day` sends `reset-day`. The mailroom judges each as any message: kp builds the message and decides nothing.
     */
    private fun budget(args: List<String>, peer: Peer, out: Out): Int {
        val name = args.firstOrNull() ?: return usage(out, BUDGET_FORM)
        if (name == RESET_DAY) return if (args.drop(1).isEmpty()) submit(out, peer, input(RESET_DAY)) else usage(out, BUDGET_FORM)
        // KP S5.8 T10: `kp budget set <name> <n>` — the kind `budget-set`, the budget's starting allotment from its next window.
        if (name == SET_WORD) {
            val units = args.getOrNull(2)?.takeIf { WHOLE.matches(it) }?.toLong()
            if (args.size != 3 || units == null) return usage(out, BUDGET_FORM)
            return written(out, peer, input(BUDGET_SET, args = mapOf(BUDGET_ARG to JsonPrimitive(args[1]), UNITS_ARG to JsonPrimitive(units))))
        }
        val units = args.getOrNull(1)?.let { UNITS_WORD.matchEntire(it)?.groupValues?.get(1) }
        if (units == null) {
            args.getOrNull(2)?.let { return usage(out, BUDGET_FORM) }
            return views.budgetPage(name, args.getOrNull(1))?.let { print(out, it) }
                ?: NOT_FOUND.also { out.line("kp: the rules name no budget ${printable(name)} — kp budgets lists those spent from") }
        }
        args.getOrNull(3)?.let { return usage(out, BUDGET_FORM) }
        val subject = args.getOrNull(2)
        val stage = subject?.takeIf { STAGE_ID.matches(it) }
        // KP S5.9 T6: a phase's budget is named by its phase, `KP/P7`.
        val phase = subject?.takeIf { PHASE_ID.matches(it) }
        val seat = subject?.takeUnless { STAGE_ID.matches(it) || PHASE_ID.matches(it) }
        val words = mapOf(BUDGET_ARG to JsonPrimitive(name), UNITS_ARG to JsonPrimitive(units.toLong())) + listOfNotNull(seat?.let { SEAT_ARG to JsonPrimitive(it) },
            phase?.let { PHASE_ARG to JsonPrimitive(it) })
        return submit(out, peer, input(TOP_UP, stage = stage, args = words))
    }

    /**
     * KP S5.8 T7, T8, T9 (D-420, D-422, D-455): `kp gauge <name> <position> [--project | --phase <phase>] [--now] [--dry]` — with
     * `--dry`, what the move would change, and nothing sent; without it the kind `gauge-move`, signed under sudo, for the company's settings,
     * the project's, or a phase's in the project's; `--now` reaches a running phase, and without it the move waits for the next
     * hand-over (KP S5.9 T4, D-455). The mailroom judges it as any message, and its
     * answer is followed by what its `settings.write` gave — the commit in force, or why nothing was written. kp decides nothing.
     */
    private fun gauge(args: List<String>, peer: Peer, out: Out): Int {
        val words = ArrayList<String>()
        var scope = COMPANY
        var phase: String? = null
        var now = false
        var dry = false
        val each = args.iterator()
        while (each.hasNext()) when (val word = each.next()) {
            PROJECT_FLAG -> if (scope != COMPANY) return usage(out, GAUGE_FORM) else scope = PROJECT
            PHASE_FLAG -> if (scope != COMPANY || !each.hasNext()) return usage(out, GAUGE_FORM) else { scope = PHASE; phase = each.next() }
            NOW_FLAG -> if (now) return usage(out, GAUGE_FORM) else now = true
            DRY_FLAG -> if (dry) return usage(out, GAUGE_FORM) else dry = true
            else -> words += word
        }
        if (words.size != 2 || phase?.let { PHASE_ID.matches(it) } == false) return usage(out, GAUGE_FORM)
        val (name, position) = words
        if (dry) return views.gaugeDry(name, position, scope, phase)?.let { print(out, it) }
            ?: NOT_FOUND.also { out.line("kp: the rules name no gauge ${printable(name)} — kp settings lists them") }
        val gaugeArgs = listOfNotNull(GAUGE_ARG to JsonPrimitive(name), POSITION_ARG to JsonPrimitive(position), SCOPE_ARG to JsonPrimitive(scope),
            phase?.let { PHASE_ARG to JsonPrimitive(it) }, if (now) NOW_ARG to JsonPrimitive(true) else null).toMap()
        // KP S5.9 T4 (D-455): a move said without --now is written and waits for the next hand-over; kp says so, and decides nothing.
        val waits = if (now) null else "   said without --now: it waits for the next hand-over — a running phase reads what it read"
        return written(out, peer, input(GAUGE_KIND, args = gaugeArgs), waits = waits)
    }

    /**
     * KP S5.9 T3 (D-353, D-383; architecture.md §10.12): `kp handover <file> [--dry]` — [file] the hand-over's path, in the project
     * checkout or from it (`toy/phase-p2.md`), in an effort's folder and named `phase-p<n>.md`. With `--dry`, what the hand-over would
     * do — its check, the phase and the phase before, its budgets and its positions — and nothing sent; without it the kind
     * `hand-over`, signed under sudo, naming the file and the phase. The mailroom judges it as any message: kp decides nothing.
     */
    private fun handover(args: List<String>, peer: Peer, out: Out): Int {
        val dry = DRY_FLAG in args
        if (args.filter { it == DRY_FLAG }.drop(1).isNotEmpty()) return usage(out, HANDOVER_FORM)
        val word = args.filter { it != DRY_FLAG }.singleOrNull() ?: return usage(out, HANDOVER_FORM)
        val (file, phase) = handedOver(word)
            ?: return NOT_FOUND.also { out.line("kp: ${printable(word)} is no hand-over of the project: <an effort's folder>/phase-p<n>.md in ${office.project}") }
        if (dry) return print(out, views.handOverDry(file, phase))
        // KP S5.9 T4, T5: the positions and the budget as the office reads the file now; the guard holds each to the file again.
        val read = listOf(POSITIONS_ARG, BUDGET_ARG).mapNotNull { name -> views.handOverPart(name, phase)?.let { name to Json.parseToJsonElement(it.json()) } }.toMap()
        return submit(out, peer, input(HAND_OVER, args = mapOf(FILE_ARG to JsonPrimitive(file), PHASE_ARG to JsonPrimitive(phase)) + read))
    }

    /**
     * KP S5.9 T9 (D-427): `kp replan <file> --reason <text…> [--completed]` — [file] a list of a phase handed over, in the project
     * checkout or from it: `<effort's folder>/tasks-p<n>-s<n.m>-<name>.md`. The kind `re-plan`, signed under sudo, about the list's stage;
     * with `--completed`, the stage is recorded as done by the Admin's word and the list's guards are skipped — the log holds it so.
     * The mailroom judges it as any message: kp decides nothing.
     */
    private fun replan(args: List<String>, peer: Peer, out: Out): Int {
        val before = args.takeWhile { it != REASON }
        val reason = args.dropWhile { it != REASON }.drop(1).joinToString(" ")
        val completed = COMPLETED_FLAG in before
        if (reason.isBlank() || before.filter { it == COMPLETED_FLAG }.drop(1).isNotEmpty()) return usage(out, REPLAN_FORM)
        val word = before.filter { it != COMPLETED_FLAG }.singleOrNull() ?: return usage(out, REPLAN_FORM)
        val (file, stage) = listed(word)
            ?: return NOT_FOUND.also { out.line("kp: ${printable(word)} is no stage list of the project: <an effort's folder>/tasks-p<n>-s<n.m>-<name>.md in ${office.project}") }
        val replanArgs = listOfNotNull(FILE_ARG to JsonPrimitive(file), REASON_ARG to JsonPrimitive(reason), if (completed) COMPLETED_ARG to JsonPrimitive(true) else null).toMap()
        val answer = submitted(out, peer, input(RE_PLAN, stage = stage, args = replanArgs, body = reason))
        if (answer.status == Status.DELIVERED && completed) out.line("   $stage recorded as done by the Admin's word: the list's guards were skipped, and the log holds his re-plan")
        return if (answer.status == Status.REFUSED) REFUSED else OK
    }

    /** KP S5.9 T9: [word] as a stage's list — its path from the project checkout and the stage its folder and name say; null, none. */
    private fun listed(word: String): Pair<String, String>? {
        val (path, effort) = inAnEffort(word) ?: return null
        val (n, m) = LIST_NAME.matchEntire(path.fileName.toString())?.destructured ?: return null
        val phase = n.toInt().toString()
        if (phase != m.substringBefore('.').toInt().toString()) return null
        return office.project.toAbsolutePath().normalize().relativize(path).toString() to "$effort/P$phase/S$m"
    }

    /** KP S5.9 T3, T9: [word] as a path in the project checkout, in a folder an effort of the office's project names — with that effort. */
    private fun inAnEffort(word: String): Pair<java.nio.file.Path, String>? {
        val given = runCatching { java.nio.file.Path.of(word) }.getOrNull() ?: return null
        val project = office.project.toAbsolutePath().normalize()
        val path = (if (given.isAbsolute) given else project.resolve(given)).normalize()
        if (!path.startsWith(project)) return null
        val folder = project.relativize(path).parent?.toString().orEmpty()
        val efforts = office.rules.ruleSet.pool.offices[office.name]?.project?.efforts.orEmpty()
        val effort = efforts.entries.firstOrNull { (_, named) -> java.nio.file.Path.of(named).normalize().toString().let { if (it == ".") "" else it } == folder }?.key ?: return null
        return path to effort
    }

    /**
     * KP S5.9 T3: [word] as a hand-over's file — its path from the project checkout, and the phase its effort's folder and its name
     * say, `<effort>/P<n>`; null when it is no `phase-p<n>.md` in a folder an effort of the office's project names.
     */
    private fun handedOver(word: String): Pair<String, String>? {
        val (path, effort) = inAnEffort(word) ?: return null
        val n = HANDOVER_NAME.matchEntire(path.fileName.toString())?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return office.project.toAbsolutePath().normalize().relativize(path).toString() to "$effort/P$n"
    }

    /**
     * KP S5.10 T3 (D-367, D-430): `kp delegate <file> [--dry]` — the file the Admin wrote, its path made absolute by the client as for
     * `kp check`, read here. With `--dry`, what it would admit in plain words and which items open now it would have covered, and
     * nothing sent; without it the kind `delegate`, signed under sudo: its `settings.write` puts the file through the loader, and
     * writes, commits and pushes it — or says why nothing was written. kp decides nothing.
     */
    private fun delegate(args: List<String>, peer: Peer, out: Out): Int {
        val flags = args.filter { it == DRY_FLAG }
        val dry = flags.isNotEmpty()
        val file = args.filter { it != DRY_FLAG }.singleOrNull() ?: return usage(out, DELEGATE_FORM)
        if (dry && flags.singleOrNull() == null) return usage(out, DELEGATE_FORM)
        val text = runCatching { java.nio.file.Files.readString(java.nio.file.Path.of(file)) }.getOrNull()
            ?: return NOT_FOUND.also { out.line("kp: ${printable(file)} cannot be read") }
        if (dry) return print(out, views.deputy.dry(text))
        val id = DeputyViews.idOf(text) ?: return NOT_FOUND.also { out.line("kp: the file names no id — 'id: <small letters, digits and dashes>'") }
        return written(out, peer, input(DELEGATE, args = mapOf(ID_ARG to JsonPrimitive(id), TEXT_ARG to JsonPrimitive(text))))
    }

    /**
     * KP S5.10 T11 (D-379, D-462): `kp admin-merge <stage> --reason <text>` — the kind `admin-merge`, signed under sudo, about the
     * stage: the office asks GitHub to merge its pull request by the Admin's word and records what it passed over. The answer is the
     * mailroom's; the merge's own result reaches the stage, which `kp status <stage>` shows. kp decides nothing.
     */
    private fun adminMerge(args: List<String>, peer: Peer, out: Out): Int {
        val each = args.iterator()
        val stage = each.takeIf { it.hasNext() }?.next()?.takeIf { STAGE_ID.matches(it) } ?: return usage(out, ADMIN_MERGE_FORM)
        val flag = each.takeIf { it.hasNext() }?.next()
        val reason = buildList { each.forEachRemaining(::add) }.joinToString(" ")
        if (flag != REASON_FLAG || reason.isBlank()) return usage(out, ADMIN_MERGE_FORM)
        val code = submit(out, peer, input(ADMIN_MERGE, stage = stage, args = mapOf(REASON_ARG to JsonPrimitive(reason))))
        if (code == OK) out.line("   GitHub is asked to merge it: kp status $stage says when the stage is merged, or why it stays")
        return code
    }

    /**
     * KP S5.8 T7, T10: submits [input] — a `gauge-move` or a `budget-set` — in Bora's name, signed under sudo, and answers with the mailroom's
     * answer and, delivered, with what its `settings.write` gave: the scope and the commit in force, and whether it was pushed; or why
     * nothing was written — the loader's words. It waits for the result at most as long as a hand on a seat does.
     */
    private fun written(out: Out, peer: Peer, input: JsonObject, instead: String? = null, waits: String? = null): Int {
        val version = office.changes.version()
        val answer = (office.submit(Sender.Bora(signed = peer.root), input) as? Offer.Answered)?.answer ?: error("kp built input that is no message: $input")
        out.line(said(answer))
        if (answer.status == Status.REFUSED && !peer.root) out.line("   (unsigned: a setting is moved only under sudo — sudo kp …)")
        if (answer.status == Status.REFUSED && peer.root) instead?.let(out::line)
        if (answer.status != Status.DELIVERED) return REFUSED
        var seen = version
        val until = System.nanoTime() + handWait.toNanos()
        while (true) {
            val result = office.counted().filterIsInstance<kp.model.Op>().lastOrNull { it.cause == answer.id && it.op == SETTINGS_WRITE && it.phase != REQUESTED }
            if (result != null) {
                val fields = result.result.orEmpty().mapValues { (it.value as? JsonPrimitive)?.content }
                return if (result.phase == OK_PHASE) OK.also {
                    out.line("   settings.write: the ${fields[SCOPE_ARG]}'s settings at ${fields[COMMIT]?.take(SHA_SHOWN)}, in force from now")
                    waits?.let(out::line)
                    if (fields[PUSHED] != "true") out.line("   its push was refused: ${printable(fields[REASON_FIELD].orEmpty())} — the commit is in force here, and the office's next push of the project takes it")
                } else REFUSED.also { out.line("   settings.write: failed — ${printable(result.reason.orEmpty())}; the set in force stays") }
            }
            if (office.closed || System.nanoTime() > until) return OK.also { out.line("   settings.write: no result yet — still in flight; kp settings says what is in force") }
            seen = office.changes.await(seen, HAND_POLL_MILLIS)
        }
    }

    /** `--before <key>` and `--match <text>`, each at most once, as `kp messages` and `kp view messages` take them; null: not this form. */
    private fun messagesWords(args: List<String>): Pair<String?, String?>? {
        var before: String? = null
        var match: String? = null
        val each = args.iterator()
        while (each.hasNext()) when (each.next()) {
            Views.BEFORE -> if (before != null || !each.hasNext()) return null else before = each.next()
            Views.MATCH -> if (match != null || !each.hasNext()) return null else match = each.next()
            else -> return null
        }
        return before to match
    }

    /** The view `messages` as [messagesWords] ask it: the table's when none is given; null when `--before` names no message. */
    private fun messagesView(before: String?, match: String?): ViewOf? =
        if (before == null && match == null) table.view(Views.MESSAGES) else views.messagesView(office.state, before, match)

    /**
     * S5.16 T6: `kp messages [--before <key>] [--match <text>]` — the view `messages` as text (kb/contracts.md §4's rule). A key no
     * message has: exit 1 with one line.
     */
    private fun messages(args: List<String>, out: Out): Int {
        val (before, match) = messagesWords(args) ?: return usage(out, MESSAGES_FORM)
        val view = messagesView(before, match) ?: return NOT_FOUND.also { out.line("kp: the log holds no message ${printable(before!!)}") }
        return print(out, view.text())
    }

    /**
     * S5.7 T5 (contracts.md §6 "For S5.7", Amendment 134): `kp log [--stage <stage>] [--seat <seat>] [--kind <kind>] [--since <duration>]
     * [--follow]` — the log's messages that match every word given, newest first, one line each as the view `messages` prints a row; a
     * seat matches as sender, addressee, copy or the seat its args name; `--since` as `kp status` takes it, counted back from the office's
     * clock. `--follow` then each message that matches as it is written, until `kp` has gone. Unsigned: it writes nothing.
     */
    private fun log(args: List<String>, out: Out): Int {
        val words = HashMap<String, String>()
        var follow = false
        val each = args.iterator()
        while (each.hasNext()) when (val word = each.next()) {
            FOLLOW -> if (follow) return usage(out, LOG_FORM) else follow = true
            in LOG_WORDS -> if (word in words || !each.hasNext()) return usage(out, LOG_FORM) else words[word] = each.next()
            else -> return usage(out, LOG_FORM)
        }
        val since = words[SINCE]?.let { if (DURATION.matches(it)) kp.rules.duration(it) else return usage(out, LOG_FORM) }
        val from = since?.let { office.clock.now().minusSeconds(it.inWholeSeconds) }
        fun matches(message: kp.model.Message): Boolean {
            val seat = words[SEAT_FLAG]
            return (words[STAGE_FLAG] == null || message.stage?.value == words[STAGE_FLAG]) && (words[KIND_FLAG] == null || message.kind == words[KIND_FLAG]) &&
                (seat == null || seat == message.from.value || seat == message.to.value || message.cc.orEmpty().any { it.value == seat } ||
                    (message.args?.get(SEAT) as? JsonPrimitive)?.content == seat) &&
                (from == null || !java.time.Instant.parse(message.at.value).isBefore(from))
        }
        fun line(message: kp.model.Message): String = listOf(views.time(message.at.value), message.id.value, message.kind, "${message.from.value} → ${message.to.value}",
            message.stage?.value ?: "no stage", message.subject).joinToString(" · ") { printable(it) }
        var version = office.changes.version()
        var all = office.counted().filterIsInstance<kp.model.Message>()
        val found = all.filter(::matches)
        if (found.isEmpty()) out.line("no message on the log matches " + (args.filter { it != FOLLOW }.joinToString(" ").ifEmpty { "— the log holds none" }))
        found.asReversed().forEach { out.line(line(it)) }
        if (!follow) return OK
        return following {
            var seen = all.size
            // A second between looks at whether `kp` is still there (T10: no place kept for a client that has gone); the log read only when it changed.
            while (out.open && !office.closed) {
                val before = version
                version = office.changes.await(version, GONE_MILLIS)
                if (version == before) continue
                all = office.counted().filterIsInstance<kp.model.Message>()
                all.drop(seen).filter(::matches).forEach { out.line(line(it)) }
                seen = all.size
            }
            OK
        } ?: refusedFollower(out)
    }

    /**
     * S5.16 T8: `kp view <name> [<word>…]` — one `view` frame and the end: the five kinds; `item <key>` — what `kp inbox` prints under
     * the item, then `kp show`, as `lines`; `message <id>` — `kp show`'s lines; `messages --before`/`--match` as `kp messages` takes
     * them. No such view or key: exit 1 with one text line.
     */
    private fun view(args: List<String>, out: Out): Int {
        val name = args.firstOrNull() ?: return usage(out, VIEW_FORM)
        val words = args.drop(1)
        val state = office.state
        val view = when (name) {
            Views.ITEM -> words.singleOrNull()?.let { key ->
                views.itemPage(key, state)?.let { ViewOf("$name $key", state.seq, "item $key", "nothing is printed of this item", lines = it) }
                    ?: return NOT_FOUND.also { out.line("kp: no open item ${printable(key)} in the inbox — kp inbox lists them") }
            } ?: return usage(out, VIEW_FORM)
            Views.MESSAGE -> words.singleOrNull()?.let { id ->
                views.show(id)?.takeIf { !id.removePrefix("#").all(Char::isDigit) }?.let { ViewOf("$name $id", state.seq, "message $id", "the message is empty", lines = it) }
                    ?: return NOT_FOUND.also { out.line("kp: the log holds no message ${printable(id)}") }
            } ?: return usage(out, VIEW_FORM)
            Views.HOLD_PAGE -> words.singleOrNull()?.let { key ->
                views.holdPage(key, state)?.let { ViewOf("$name $key", state.seq, "hold $key", "nothing is printed of this hold", lines = it) }
                    ?: return NOT_FOUND.also { out.line("kp: no hold ${printable(key)} stands — kp holds lists them") }
            } ?: return usage(out, VIEW_FORM)
            // KP S5.5 T10: a budget's page, where a row of `budgets` leads.
            Views.BUDGET -> words.takeIf { it.size in BUDGET_PAGE_WORDS }?.let { (budget) ->
                views.budgetPage(budget, words.getOrNull(1), state)?.let { ViewOf("$name ${words.joinToString(" ")}", state.seq, "budget ${words.joinToString(" ")}", "nothing is printed of this budget", lines = it) }
                    ?: return NOT_FOUND.also { out.line("kp: the rules name no budget ${printable(budget)} — kp budgets lists those spent from") }
            } ?: return usage(out, VIEW_FORM)
            Views.MESSAGES -> {
                val (before, match) = messagesWords(words) ?: return usage(out, VIEW_FORM)
                messagesView(before, match) ?: return NOT_FOUND.also { out.line("kp: the log holds no message ${printable(before!!)}") }
            }
            else -> if (words.isNotEmpty() && name in table.kinds) return usage(out, VIEW_FORM)
                else table.view(name, state) ?: return NOT_FOUND.also { out.line("kp: no view ${printable(name)} — the views are ${table.kinds.joinToString(", ")}, item <key>, message <id>, ${Views.HOLD_PAGE} <key>, ${Views.BUDGET} <name> [<subject>]") }
        }
        out.frame(JsonObject(mapOf(Feed.VIEW to view.frame())))
        return OK
    }

    /** S5.16 T9: `kp feed [<view>…]` — the feed of the views named, or of every kind, until `kp` is gone ([Feed]). */
    private fun feed(args: List<String>, out: Out): Int {
        args.firstOrNull { it !in table.kinds }?.let { return NOT_FOUND.also { _ -> out.line("kp: no view ${printable(it)} to feed — the views are ${table.kinds.joinToString(", ")}") } }
        return following { Feed(office, table, out, beat, pace).run(args.distinct()); OK } ?: refusedFollower(out)
    }

    /**
     * S5.16 T7: `kp transcript <seat> [--tail <n>] [--follow]` — the seat's transcript as text, each line escaped as `kp show` escapes;
     * `--tail` the last n lines (500 when `--follow` comes alone); `--follow` then each whole line as it is written, never half of one,
     * until `kp` is gone. No such seat: exit 1 with one line; a seat with no transcript yet, or a retired one, says so in one line.
     */
    private fun transcript(args: List<String>, out: Out): Int {
        val seat = args.firstOrNull()?.takeIf { !it.startsWith("--") } ?: return usage(out, TRANSCRIPT_FORM)
        var tail: Int? = null
        var follow = false
        val each = args.drop(1).iterator()
        while (each.hasNext()) when (each.next()) {
            TAIL -> tail = if (tail != null || !each.hasNext()) return usage(out, TRANSCRIPT_FORM) else each.next().toUIntOrNull()?.toInt() ?: return usage(out, TRANSCRIPT_FORM)
            FOLLOW -> if (follow) return usage(out, TRANSCRIPT_FORM) else follow = true
            else -> return usage(out, TRANSCRIPT_FORM)
        }
        val state = office.state
        val entry = office.rules.ruleSet.pool.offices[office.name]
        val pooled = entry?.let { it.standing.map { s -> s.seat } + it.scheduled?.seats.orEmpty().map { s -> s.seat } }.orEmpty()
        if (state.machine(SEAT, seat) == null && seat !in kp.daemon.seats.SeatLog(office.counted()).known && seat !in pooled)
            return NOT_FOUND.also { out.line("kp: the office holds no seat ${printable(seat)} — kp seats lists those in use") }
        if (state.machine(SEAT, seat)?.state == RETIRED) return OK.also { out.line("seat $seat is retired: its transcript is no longer written") }
        val file = transcripts?.resolve("$seat.log")?.takeIf { java.nio.file.Files.isRegularFile(it) }
            ?: return OK.also { out.line("seat $seat has written no transcript yet") }
        val first = tail ?: if (follow) FOLLOW_TAIL else null
        val (lines, at) = Transcripts.lines(file, first)
        lines.forEach { out.line(printable(it)) }
        if (!follow) return OK
        return following {
            var offset = at
            while (out.open && !office.closed) {
                val (more, next) = Transcripts.after(file, offset)
                more.forEach { out.line(printable(it)) }
                offset = next
                try {
                    Thread.sleep(TRANSCRIPT_POLL_MILLIS)
                } catch (_: InterruptedException) {
                    break
                }
            }
            OK
        } ?: refusedFollower(out)
    }

    /**
     * Runs [body] as one of the connections that stay open (a feed, a followed transcript); null when [FOLLOWERS] are open already and
     * none is given back within [GIVEN_BACK] — KP S6.7 T9: a place whose reader has gone comes back within a pace of its end, and
     * a client ended by kp-tui's guard goes a moment after the next one asks, so the next waits for it rather than being refused.
     */
    private fun following(body: () -> Int): Int? {
        if (!following.tryAcquire(GIVEN_BACK.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) return null
        return try {
            body()
        } finally {
            following.release()
        }
    }

    private fun refusedFollower(out: Out): Int =
        REFUSED.also { out.line("kp: the office serves $FOLLOWERS feeds and followed transcripts at once, and they are all open; try again when one ends") }

    /**
     * `sudo kp seen <message id>… | all` (contracts.md §6, Amendment 62): Bora has seen what was told to him — the messages
     * named, or all of them — and `kp inbox` shows them no more. Signed, as every answer of his: unsigned, it is refused
     * to its caller and marks nothing seen; it sends no message, so no `refused` record stands for it — the daemon's
     * journal has one line of it instead, naming the command, its words and the peer's user (Amendment 64) — each word
     * as a JSON string, so that none can end the line or begin another. Signed, a `read` record of his names them; a
     * name that is no told message sends nothing, and the answer says so.
     */
    private fun seen(args: List<String>, peer: Peer, out: Out): Int {
        if (!peer.root) return REFUSED.also {
            say("${(listOf("kp", "seen") + args.map { JsonPrimitive(it).toString() }).joinToString(" ")}: refused, unsigned — peer user ${peer.user}; nothing is marked seen")
            out.line("kp: seen is Bora's answer and counts only under sudo — sudo kp seen …")
        }
        if (args.isEmpty() || (ALL_WORD in args && args.size > 1)) return usage(out, "sudo kp seen <message id>… | all")
        val told = views.told()
        val named = if (args == listOf(ALL_WORD)) told else args
        named.firstOrNull { it !in told }?.let { return NOT_FOUND.also { out.line("kp: $it is no message told to Bora and not yet seen — kp inbox lists them") } }
        if (named.isEmpty()) return OK.also { out.line("nothing told to Bora is unseen") }
        office.read(BORA, named)
        out.line("seen: ${named.joinToString(", ")}")
        return OK
    }

    /**
     * Bora's hand on a seat (contracts.md §6 "For S4.30", Amendment 111): `sudo kp tell <seat> <text…>`, `sudo kp break <seat>
     * [text…]`, `sudo kp reseat <seat> [text…]`, `sudo kp remove <seat> [text…]` — the kind [command] names, submitted in his
     * name with `args.seat`, the words after the seat as its body, about the seat's stage when the log names one and about none
     * for a standing seat: no ticket, no message id. Unsigned, it is refused to its caller as `seen` is and sends nothing; a seat
     * the office does not hold sends nothing, and the answer says so. Delivered, the answer says what the seat's operation
     * gave ([outcome]).
     */
    private fun hand(command: String, words: List<String>, peer: Peer, out: Out): Int {
        // S5.7 T2: `tell --wait` prints the seat's answer when it comes — `--wait` the first word after `tell`, so that no text loses one.
        val wait = command == TELL && words.firstOrNull() == WAIT
        val args = if (wait) words.drop(1) else words
        val form = "sudo kp $command " + if (command == TELL) "[--wait] <seat> <text…>" else "<seat> [text…]"
        if (!peer.root) return REFUSED.also {
            say("${(listOf("kp", command) + args.map { JsonPrimitive(it).toString() }).joinToString(" ")}: refused, unsigned — peer user ${peer.user}; nothing is sent")
            out.line("kp: $command is Bora's hand on a seat and counts only under sudo — sudo kp $command …")
        }
        if (args.isEmpty() || (command == TELL && args.drop(1).all { it.isBlank() })) return usage(out, form)
        val seat = args.first()
        val state = office.state
        val log = kp.daemon.seats.SeatLog(office.counted())
        // A seat the pool names as standing, or under `scheduled` (S4.6, Amendment 119: a job asked by hand), is held though the log
        // has never started it, and its message is about no stage.
        val standing = office.rules.ruleSet.pool.offices[office.name]?.let { entry -> entry.standing.map { it.seat } + entry.scheduled?.seats.orEmpty().map { it.seat } }.orEmpty()
        if (state.machine(SEAT, seat) == null && seat !in log.known && seat !in standing) return NOT_FOUND.also {
            out.line("kp: the office holds no seat ${printable(seat)}; nothing is sent — kp status lists its seats")
        }
        val stage = log.known[seat]?.stage?.takeIf { seat !in standing }
        val input = input(command, stage = stage, args = mapOf(SEAT to JsonPrimitive(seat)), body = args.drop(1).joinToString(" ").takeIf { it.isNotBlank() })
        val version = office.changes.version()
        val answer = (office.submit(Sender.Bora(signed = true), JsonObject(input + (SUBJECT to JsonPrimitive("$command $seat")))) as? Offer.Answered)?.answer
            ?: error("kp built input that is no message: $input")
        // Bora's ruling B on SEAT-65 (m-dsk-012543): a `remove` of a seat already retired stays refused by the rule, and is
        // answered in one line that names the seat — the refusal is the rules', on the log; `kp` only words it.
        if (answer.status == Status.REFUSED && command == REMOVE && answer.rule == SEAT_65 && office.state.machine(SEAT, seat)?.state == RETIRED)
            return REFUSED.also { out.line("kp: $seat is already retired; nothing changes — ${answer.id}, refused by $SEAT_65") }
        out.line(said(answer))
        if (answer.status != Status.DELIVERED) return REFUSED
        outcome(answer.id, version, effect(command)).forEach { out.line("   $it") }
        if (command == TELL && office.state.machine(SEAT, seat)?.state == RETIRED) out.line("   $seat is retired: it cannot read this — the message is on the log, its wake failed")
        return if (wait) awaitAnswer(answer.id, seat, out) else OK
    }

    /**
     * S5.7 T2 (D-426): what `kp tell --wait` waits for after the tell [id] to [seat] is delivered — read from the log as it changes, never
     * from a clock: the seat's `tell-answer` in reply to it, printed with its body, exit 0; or the tell's deadline passed with none — the hold
     * of the Admin's its expiry wrote (FLAG_THREAD-09), else the wait gone — "no answer" and the hold's line, exit 1. It ends too when
     * `kp` has gone or the office closes. One of the places a feed takes ([FOLLOWERS]).
     */
    private fun awaitAnswer(id: String, seat: String, out: Out): Int = following {
        // Its deadline as its delivery wrote it: the wait itself may be closed already by an answer that came first.
        val deadline = office.counted().filterIsInstance<kp.model.Delivered>().lastOrNull { it.json["id"]?.let { at -> (at as? JsonPrimitive)?.content } == id }?.deadline?.value
        out.line("   waiting for $seat's answer" + (deadline?.let { " until ${views.fullTime(it)}" }.orEmpty()) + " — Ctrl-C ends the wait, not the tell")
        var version = office.changes.version()
        while (out.open && !office.closed) {
            val state = office.state
            state.delivered.values.firstOrNull { it.kind == ANSWER && it.re == id }?.let { answered ->
                out.line("answer ${answered.id} from ${answered.from} · ${views.time(answered.at)}")
                // Its body, as `kp show` prints it: each line `   | …`, escaped.
                views.show(answered.id)?.let { shown -> shown.drop(shown.indexOf(BODY_HEADING) + 1).takeWhile { it != POINTERS_HEADING } }?.forEach { out.line(it) }
                return@following OK
            }
            val hold = state.holds.values.firstOrNull { it.id == id && it.source == EFFECT_SOURCE }
            if (hold != null || id !in state.deadlines) {
                out.line("no answer from $seat by ${deadline?.let(views::fullTime) ?: "the tell's deadline"}")
                hold?.let { standing -> views.holdsView(state).rows.associateBy { it.key }[HOLD_KEY + standing.key]?.let { out.line("   ${it.key} · ${it.line}") } }
                out.line("   the seat may still answer: kp inbox shows it; sudo kp rule $id done ends the wait")
                return@following REFUSED
            }
            version = office.changes.await(version, HAND_POLL_MILLIS)
        }
        OK
    } ?: refusedFollower(out)

    /**
     * S5.7 T4 (D-425; contracts.md §4 "For S5.7", Amendment 134): `sudo kp as <role> <kind> [--stage <stage>] [--re <id>] [--to <addressee>]
     * [--body <text>] [key=value …] --reason <text…>` — the Admin speaks for a role. First his own `as`, signed, naming the role and the
     * kind, his reason its body; delivered, then the role's message: from the role, by `bora-cli`, signed, its pointer his `as`, its subject
     * naming both — judged as the role's own, so that every guard but who may send reads the role. Unsigned, it is refused to its caller
     * and sends nothing; a role the rules do not name sends nothing. A value that begins `[` or `{` is read as JSON, any other as text.
     */
    private fun speakFor(args: List<String>, peer: Peer, out: Out): Int {
        if (!peer.root) return REFUSED.also {
            say("${(listOf("kp", AS) + args.map { JsonPrimitive(it).toString() }).joinToString(" ")}: refused, unsigned — peer user ${peer.user}; nothing is sent")
            out.line("kp: as is the Admin speaking for a role and counts only under sudo — sudo kp as …")
        }
        // The words before `--reason`: the role, the kind and what the message carries; after it, the reason — none, the usage line.
        val head = args.takeWhile { it != REASON }
        val role = head.getOrNull(0) ?: return usage(out, AS_FORM)
        val kind = head.getOrNull(1) ?: return usage(out, AS_FORM)
        val reason = args.drop(head.size + 1).joinToString(" ").takeIf { it.isNotBlank() } ?: return usage(out, AS_FORM)
        var stage: String? = null
        var re: String? = null
        var to: String? = null
        var body: String? = null
        val fields = LinkedHashMap<String, JsonElement>()
        val each = head.drop(2).iterator()
        while (each.hasNext()) {
            val word = each.next()
            fun value(): String = if (each.hasNext()) each.next() else ""
            when {
                word == STAGE_FLAG -> stage = value().ifEmpty { return usage(out, AS_FORM) }
                word == RE_FLAG -> re = value().ifEmpty { return usage(out, AS_FORM) }
                word == TO_FLAG -> to = value().ifEmpty { return usage(out, AS_FORM) }
                word == BODY_FLAG -> body = value().ifEmpty { return usage(out, AS_FORM) }
                KEY_VALUE.matches(word) -> fields[word.substringBefore('=')] = word.substringAfter('=').let { text ->
                    if (text.startsWith("[") || text.startsWith("{")) runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) }.getOrNull()
                        ?: return usage(out, AS_FORM) else JsonPrimitive(text)
                }
                else -> return usage(out, AS_FORM)
            }
        }
        office.rules.ruleSet.engagement.roles[role] ?: return NOT_FOUND.also {
            out.line("kp: the rules name no role ${printable(role)}; nothing is sent — the roles are ${office.rules.ruleSet.engagement.roles.keys.joinToString(", ")}")
        }
        val speaking = input(AS_ROLE, stage = stage, args = mapOf(ROLE_ARG to JsonPrimitive(role), KIND to JsonPrimitive(kind)), body = reason)
        val first = (office.submit(Sender.Bora(signed = true), JsonObject(speaking + (SUBJECT to JsonPrimitive("as $role: $kind")))) as? Offer.Answered)?.answer
            ?: error("kp built input that is no message: $speaking")
        out.line("${said(first)} (the Admin's as-role, his reason)")
        if (first.status != Status.DELIVERED) return REFUSED
        val message = JsonObject(listOfNotNull(KIND to JsonPrimitive(kind), re?.let { RE to JsonPrimitive(it) }, stage?.let { STAGE to JsonPrimitive(it) },
            to?.let { TO_FIELD to JsonPrimitive(it) }, SUBJECT to JsonPrimitive("$kind — the Admin as $role"), body?.let { BODY to JsonPrimitive(it) },
            POINTERS to JsonArray(listOf(JsonPrimitive("mail:${first.id}"))), fields.takeIf { it.isNotEmpty() }?.let { ARGS to JsonObject(it) }).toMap())
        val offer = office.submit(kp.mailroom.Sender.As(role), message)
        val answer = (offer as? Offer.Answered)?.answer ?: return REFUSED.also { out.line("kp: the message for $role is no message — ${printable(offer.toString())}; nothing of it is sent") }
        out.line("${said(answer)} (from $role, by the Admin)")
        return if (answer.status == Status.REFUSED) REFUSED else OK
    }

    /**
     * S5.7 T6–T8 (D-423, D-424, D-444): `sudo kp stop`, `sudo kp restart [--now]`, `sudo kp swap-back` — acts on the service itself, the
     * Admin's alone: unsigned, refused to its caller as `seen` is, and nothing is done. `kp start` asked of a daemon that answers says it
     * runs: a stopped one answers no socket, and `kp` starts it itself. A daemon with no hands — a spec's office — says so.
     */
    private fun service(command: String, args: List<String>, peer: Peer, out: Out): Int {
        val form = "sudo kp $command" + if (command == RESTART) " [--now]" else ""
        if (command == START) return if (args.isNotEmpty()) usage(out, form) else hands?.running(out) ?: OK.also { out.line("the office ${office.name} runs — nothing to start") }
        if (!peer.root) return REFUSED.also {
            say("${(listOf("kp", command) + args.map { JsonPrimitive(it).toString() }).joinToString(" ")}: refused, unsigned — peer user ${peer.user}; nothing is done")
            out.line("kp: $command is the Admin's hand on the service and counts only under sudo — sudo kp $command")
        }
        if (args.isNotEmpty() && !(command == RESTART && args == listOf(NOW))) return usage(out, form)
        val acting = hands ?: return REFUSED.also { out.line("kp: this daemon runs no service of the office's — nothing is done") }
        return when (command) {
            STOP -> acting.stop(ADMIN, out)
            RESTART -> acting.restart(ADMIN, NOW in args, out)
            else -> acting.swapBack(ADMIN, out)
        }
    }

    /**
     * The operations [kind]'s arrows ask (the seat machine's `seat.*` effects of its transitions, read from the rules in force):
     * what Bora is answered with — not a wake the mailroom adds of itself.
     */
    private fun effect(kind: String): Set<String> = office.rules.ruleSet.lifecycle.machines.values.flatMap { machine -> machine.transitions.filter { it.kind == kind } }
        .flatMap { it.effects }.filterIsInstance<kp.rules.Effect.Do>().map { it.operation }.toSet()

    /**
     * What the operations of [effects] that delivered message [id] requested gave, each as one line — `seat.cancel: sent`,
     * `seat.wake: failed — why` — waiting for each result at most [handWait]; one with none by then is said to be still in
     * flight.
     */
    private fun outcome(id: String, from: Long, effects: Set<String>): List<String> {
        var version = from
        val until = System.nanoTime() + handWait.toNanos()
        while (true) {
            val ops = office.counted().filterIsInstance<kp.model.Op>().filter { it.cause == id && it.op in effects }
            val asked = ops.filter { it.phase == REQUESTED }.map { it.op }.distinct()
            val ended = ops.filter { it.phase != REQUESTED }.associateBy { it.op }
            if (asked.all { it in ended } || office.closed || System.nanoTime() > until) return asked.map { op ->
                val result = ended[op] ?: return@map "$op: no result yet — still in flight"
                when {
                    result.phase == OK_PHASE -> op + ((result.result?.get(CANCEL) as? JsonPrimitive)?.content?.let { ": $it" } ?: ": ok")
                    // S4.30 T3 (triage m-dsk-012461): a tell the seat cannot read now is kept, not lost — the answer says kept.
                    result.reason?.contains(KEPT) == true -> "$op: kept — ${printable(result.reason!!)}"
                    else -> "$op: ${result.phase}" + (result.reason?.let { " — ${printable(it)}" } ?: "")
                }
            }
            version = office.changes.await(version, HAND_POLL_MILLIS)
        }
    }

    /**
     * A command that answers an item by its ticket ([args]' first word, `5` or `#5`) — or, [byId], by the id of a message
     * on the log, as `kp reverse` names its item (contracts.md §6, Amendment 24): the message [compose] makes for the
     * item, submitted in Bora's name — signed when the peer is root. An unknown ticket or message is not an item: nothing
     * is sent.
     */
    private fun answer(out: Out, peer: Peer, args: List<String>, count: IntRange, form: String, byId: Boolean = false, compose: (Item) -> JsonObject): Int {
        if (args.size !in count) return usage(out, form)
        val named = args.first()
        val number = named.removePrefix("#").toLongOrNull()
        val item = when {
            number != null -> office.state.tickets[number]?.item ?: return NOT_FOUND.also { out.line("kp: no ticket #$number — kp inbox --all lists them") }
            !byId -> return usage(out, form)
            known(named) -> named
            else -> return NOT_FOUND.also { out.line("kp: no message $named — kp inbox --all lists the tickets") }
        }
        // S5.4 T10 (D-483): a ticket raised by a job's expiry is no message: it is answered when the job closes, and said so.
        if (!known(item)) {
            val job = office.state.jobs[item]
            if (job != null) {
                val seat = job.seat ?: "its seat"
                out.line("kp: #$number is the expiry of job $item of $seat, and no message: nothing is sent. It is answered when the job closes — when $seat sends its report.")
                out.line("   sudo kp tell $seat <text> asks the seat; sudo kp break $seat stops it")
                return REFUSED
            }
            if (number != null && office.state.tickets[number]?.raisedBy == EXPIRED_EVENT) {
                out.line("kp: #$number is the expiry of $item, a job that is closed: nothing is sent, and nothing is left to answer — kp inbox --all lists the tickets")
                return REFUSED
            }
        }
        return submit(out, peer, compose(Item(item, stageOf(item))))
    }

    /** A message the log holds: delivered, held, or not yet judged. */
    private fun known(id: String): Boolean = office.state.let { id in it.delivered || id in it.held || id in it.pending }

    /**
     * `kp reverse <digest item> minor|serious` (contracts.md §6): `reverse`, in reply to the item — a message id, or a
     * ticket whose item it is — so that it goes to whoever sent it, and naming it in `args.digest_item`. An item the log
     * does not hold is answered as `kp rule` answers one: nothing is sent, and the answer says so (Amendment 25).
     */
    /**
     * `kp reverse <digest item> minor|serious`. KP S5.10 T9: of the Deputy's act for the Admin — a message that names a delegation —
     * the reversal carries what the act added to a budget, where it moved units (its kind's `move`), so that its effect spends them
     * again; what has no undo stays, and kp says so in words. Whether it is counted, and ends the delegation, is the rules'.
     * KP S5.9 T10: `kp reverse <copy>`, one word — the copy of a changed done sentence, answered with no digest item; the mailroom
     * judges which it is.
     */
    private fun reverse(out: Out, peer: Peer, args: List<String>): Int {
        val act = args.firstOrNull()?.let { office.state.delivered[it] }?.takeIf { it.under != null }
        val moved = act?.takeIf { delivered -> office.rules.ruleSet.kinds[delivered.kind]?.effects.orEmpty().any { it is kp.rules.Effect.Move } }
        val undo = moved?.let { delivered ->
            listOfNotNull(
                (delivered.args.fields[BUDGET_ARG] as? kp.engine.Datum.Text)?.let { UNDO_BUDGET to JsonPrimitive(it.value) },
                (delivered.args.fields[UNITS_ARG] as? kp.engine.Datum.Number)?.let { UNDO_UNITS to JsonPrimitive(it.value.negate().toLong()) },
                (delivered.args.fields[SEAT_ARG] as? kp.engine.Datum.Text)?.let { SEAT_ARG to JsonPrimitive(it.value) },
            ).toMap()
        }.orEmpty()
        return said(out, act, undo,
            answer(out, peer, args, 1..2, "kp reverse <digest item> minor|serious · kp reverse <a changed done sentence's copy>", byId = true) { item ->
                args.getOrNull(1)?.let { severity -> message(REVERSE, item, mapOf(DIGEST_ITEM to JsonPrimitive(args[0]), SEVERITY to JsonPrimitive(severity)) + undo) }
                    ?: message(REVERSE, item)
            })
    }

    /** KP S5.10 T9: after the Admin's reversal of the Deputy's [act], what it undid — or that what it did stays. [code] is returned. */
    private fun said(out: Out, act: kp.engine.Delivery?, undo: Map<String, JsonPrimitive>, code: Int): Int {
        if (act != null && code == OK) out.line("   the Deputy's act ${act.id} under ${act.under}, reversed and counted against it: " + when {
            undo.containsKey(UNDO_BUDGET) -> "the units it added to ${undo[UNDO_BUDGET]} are taken back (${undo[UNDO_UNITS]})"
            else -> "what it did has no undo, and stays — a ${act.kind} once done is done (a seat re-seated stays re-seated); " +
                "undo it by your own hand if you want it undone"
        })
        return code
    }

    private class Item(val id: String, val stage: String?)

    private fun stageOf(id: String): String? = office.state.delivered[id]?.stage ?: office.state.pending[id]?.stage

    /** Bora's answer to [item]: its kind, in reply to the item, about the item's stage; [body] is the free text. */
    private fun message(kind: String, item: Item, args: Map<String, JsonElement> = emptyMap(), body: List<String> = emptyList()): JsonObject =
        input(kind, re = item.id, stage = item.stage, args = args, body = body.joinToString(" ").takeIf { it.isNotBlank() })

    /** What a sender supplies (contracts.md §2.1); `from`, `by` and `signed` are the mailroom's to set. */
    private fun input(kind: String, re: String? = null, stage: String? = null, args: Map<String, JsonElement> = emptyMap(), body: String? = null) = JsonObject(
        listOfNotNull(KIND to JsonPrimitive(kind), re?.let { RE to JsonPrimitive(it) }, stage?.let { STAGE to JsonPrimitive(it) },
            SUBJECT to JsonPrimitive(listOfNotNull(kind, re?.let { "re $it" }).joinToString(" ")),
            body?.let { BODY to JsonPrimitive(it) }, args.takeIf { it.isNotEmpty() }?.let { ARGS to JsonObject(it) }).toMap(),
    )

    /**
     * Submits [input] in Bora's name (`by: bora-cli`), signed when the peer is root; the mailroom's answer, in one line.
     * `kp` builds only messages — a kind, an item the log names, its stage and args as words (issue #45): input that is
     * no message would be a fault of `kp`'s own, not an answer to Bora's words.
     */
    private fun submit(out: Out, peer: Peer, input: JsonObject): Int = submitted(out, peer, input).let { if (it.status == Status.REFUSED) REFUSED else OK }

    /** [submit]'s answer itself — KP S5.9 T9: what a command says after it reads it. */
    private fun submitted(out: Out, peer: Peer, input: JsonObject): Answer {
        val answer = (office.submit(Sender.Bora(signed = peer.root), input) as? Offer.Answered)?.answer ?: error("kp built input that is no message: $input")
        out.line(said(answer))
        if (answer.status == Status.REFUSED && !peer.root) out.line("   (unsigned: Bora's answers count only under sudo — sudo kp …)")
        return answer
    }

    private fun said(answer: Answer): String = when (answer.status) {
        Status.DELIVERED -> "delivered ${answer.id}" + (answer.transition?.let { " — $it" } ?: "")
        Status.HELD -> "held ${answer.id}"
        Status.REFUSED -> "refused ${answer.id} — ${answer.rule}: ${answer.requirement}"
    }

    private fun print(out: Out, lines: List<String>): Int = OK.also { lines.forEach(out::line) }

    private fun usage(out: Out, text: String): Int = ControlSocket.USAGE.also { out.line("kp: $text") }

    private companion object {
        /** S5.4 T10: the record that raises a ticket for a job's expiry. */
        private const val EXPIRED_EVENT = "expired"
        const val OK = 0
        const val REFUSED = 1
        const val NOT_FOUND = 1
        const val APPROVAL = "approval"
        const val DECLINE = "decline"
        const val RULING = "ruling"
        const val REVERSE = "reverse"
        const val QUEUE_APPROVAL = "queue-approval"
        const val AWAY = "away"
        /** Bora's hand on a seat (Amendment 111): his four kinds, each a command of the same name. */
        const val TELL = "tell"
        /** S5.7 T6–T8: the Admin's hands on the service. */
        const val STOP = "stop"
        const val START = "start"
        const val RESTART = "restart"
        const val SWAP_BACK = "swap-back"
        const val NOW = "--now"
        val SERVICE = setOf(STOP, START, RESTART, SWAP_BACK)
        /** Who a signed hand on the service is by: a root peer is the Admin (contracts.md §6). */
        const val ADMIN = "the Admin"
        /** S5.7 T5: `kp log` and its words. */
        const val LOG = "log"
        /** How often a followed log looks whether `kp` has gone. */
        const val GONE_MILLIS = 1_000L
        const val SEAT_FLAG = "--seat"
        const val KIND_FLAG = "--kind"
        val LOG_WORDS = setOf("--stage", SEAT_FLAG, KIND_FLAG, "--since")
        const val LOG_FORM = "kp log [--stage <stage>] [--seat <seat>] [--kind <kind>] [--since <duration>] [--follow] — a duration is a whole number and m, h or d"
        /** S5.7 T4: the Admin speaking for a role — the command, his kind, and its words. */
        const val AS = "as"
        const val AS_ROLE = "as-role"
        const val REASON = "--reason"
        const val STAGE_FLAG = "--stage"
        const val RE_FLAG = "--re"
        const val TO_FLAG = "--to"
        const val BODY_FLAG = "--body"
        const val ROLE_ARG = "role"
        const val TO_FIELD = "to"
        const val POINTERS = "pointers"
        const val AS_FORM = "sudo kp as <role> <kind> [--stage <stage>] [--re <id>] [--to <addressee>] [--body <text>] [key=value …] --reason <text…>"
        /** S5.7 T2: `kp tell --wait`; the seat's reply kind; a hold a rule declared (FLAG_THREAD-09); a hold's key in `kp holds`. */
        const val WAIT = "--wait"
        const val ANSWER = "tell-answer"
        const val EFFECT_SOURCE = "effect"
        const val HOLD_KEY = "h-"
        const val BODY_HEADING = "body:"
        const val POINTERS_HEADING = "pointers:"
        val HANDS = setOf(TELL, "break", "reseat", "remove")
        const val SEAT = "seat"
        const val RETIRED = "retired"
        const val REMOVE = "remove"
        const val SEAT_65 = "SEAT-65"
        const val REQUESTED = "requested"
        const val OK_PHASE = "ok"
        /** What `seat.cancel`'s result names: `sent` or `nothing in flight` (contracts.md §4.4). */
        const val CANCEL = "cancel"
        /** What the seats' reason says of a `tell` they keep for a seat in a turn or with no session (S4.30 T3). */
        const val KEPT = "Bora's tell is kept"
        /** How long a hand on a seat waits for its operation's result before it answers Bora without it. */
        const val HAND_WAIT_MILLIS = 15_000L
        const val HAND_POLL_MILLIS = 200L
        const val OUTCOME = "outcome"
        /** A word `kp rule` carries as an arg: a name as the rules write an arg's, `=`, and its value. */
        val KEY_VALUE = Regex("^[a-z][a-z_]*=.+$")
        const val STAGES = "stages"
        const val DIGEST_ITEM = "digest_item"
        const val SEVERITY = "severity"
        const val KIND = "kind"
        const val RE = "re"
        const val STAGE = "stage"
        const val SUBJECT = "subject"
        const val BODY = "body"
        const val ARGS = "args"
        const val ALL = "--all"
        const val ALL_WORD = "all"
        const val BORA = "bora"
        const val FOLLOW = "--follow"
        const val FOLLOW_MILLIS = 30_000L
        const val SHOW = "show"
        const val FULL = "--full"
        const val SINCE = "--since"
        /** A duration `kp status --since` takes (Amendment 81): a whole number and a unit, minutes, hours or days. */
        val DURATION = Regex("^[0-9]+[mhd]$")
        const val STATUS_FORM = "kp status [effort | stage | seat] [--full | --since <duration>] — a duration is a whole number and m, h or d"
        /** S5.16 (Amendment 127): the six reads of the views — unsigned, writing nothing, no signal of presence. */
        const val SEATS = "seats"
        const val PLAN = "plan"
        const val MESSAGES = "messages"
        const val TRANSCRIPT = "transcript"
        const val VIEW = "view"
        const val FEED = "feed"
        const val HOLDS = "holds"
        /** KP S5.5 T10, T7, T8: the view of the budgets; the kinds `top-up` and `reset-day`, and their words. */
        const val BUDGETS = Views.BUDGETS
        const val TOP_UP = "top-up"
        const val RESET_DAY = "reset-day"
        const val BUDGET_ARG = "budget"
        const val UNITS_ARG = "units"
        const val SEAT_ARG = "seat"
        const val BUDGET_FORM = "kp budget <name> [<stage | seat | phase>] · kp budget <name> +<n> [<stage | seat | phase>] · kp budget reset-day · kp budget set <name> <n>"
        /** KP S5.8 T7, T9, T10, T13: the commands of the settings, their kinds and their words. */
        const val GAUGE_COMMAND = "gauge"
        const val SETTINGS = Views.SETTINGS
        const val GAUGE_KIND = "gauge-move"
        // KP S5.10: the Deputy's commands — each the name of the kind it submits, as `kp gauge` submits `gauge-move`.
        const val DELEGATE = "delegate"
        const val UNDELEGATE = "undelegate"
        const val DELEGATIONS = "delegations"
        const val ADMIN_MERGE = "admin-merge"
        const val ID_ARG = "id"
        const val TEXT_ARG = "text"
        const val REASON_ARG = "reason"
        const val REASON_FLAG = "--reason"
        const val UNDO_BUDGET = "undo_budget"
        const val UNDO_UNITS = "undo_units"
        const val DELEGATE_FORM = "kp delegate <file> [--dry]"
        const val ADMIN_MERGE_FORM = "kp admin-merge <stage> --reason <text>"
        const val BUDGET_SET = "budget-set"
        const val SETTINGS_WRITE = "settings.write"
        const val SET_WORD = "set"
        val WHOLE = Regex("^[1-9][0-9]{0,5}$")
        const val PROJECT_FLAG = "--project"
        const val PHASE_FLAG = "--phase"
        const val NOW_FLAG = "--now"
        const val DRY_FLAG = "--dry"
        val PHASE_ID = Regex("^[A-Z][A-Z0-9-]*/P[0-9]+$")
        const val COMPANY = "company"
        const val PROJECT = "project"
        const val PHASE = "phase"
        const val GAUGE_ARG = "gauge"
        const val POSITION_ARG = "position"
        const val SCOPE_ARG = "scope"
        const val PHASE_ARG = "phase"
        const val NOW_ARG = "now"
        const val COMMIT = "commit"
        const val PUSHED = "pushed"
        const val REASON_FIELD = "reason"
        const val SHA_SHOWN = 12
        const val GAUGE_FORM = "kp gauge <name> <position> [--project | --phase <effort>/P<n>] [--now] [--dry]"
        /** KP S5.9 T3: the Admin's hand-over of a phase — the command, its kind, its args, its file's name and its words. */
        const val HANDOVER = "handover"
        const val HAND_OVER = "hand-over"
        const val FILE_ARG = "file"
        const val POSITIONS_ARG = "positions"
        val HANDOVER_NAME = Regex("^phase-p([0-9]{1,6})\\.md$")
        const val HANDOVER_FORM = "kp handover <file> [--dry] — the file is <an effort's folder>/phase-p<n>.md in the project checkout"
        /** KP S5.9 T9: the Admin's re-plan — the command, its kind, its args and its words. */
        const val REPLAN = "replan"
        const val RE_PLAN = "re-plan"
        const val REASON_ARG = "reason"
        const val COMPLETED_ARG = "completed"
        const val COMPLETED_FLAG = "--completed"
        val LIST_NAME = Regex("^tasks-p([0-9]{1,6})-s([0-9]{1,6}\\.[0-9]{1,6})-.+\\.md$")
        const val REPLAN_FORM = "kp replan <file> [--completed] --reason <text…> — the file is <an effort's folder>/tasks-p<n>-s<n.m>-<name>.md in the project checkout"
        val UNITS_WORD = Regex("^\\+([1-9][0-9]{0,5})$")
        val STAGE_ID = Regex("^[A-Z][A-Z0-9-]*/P[0-9]+/S[0-9]+\\.[0-9]+$")
        val VIEWS = setOf(SEATS, PLAN, MESSAGES, TRANSCRIPT, VIEW, FEED, HOLDS, BUDGETS, SETTINGS, LOG, DELEGATIONS)
        const val TAIL = "--tail"
        /** S5.16 T10: how many feeds and followed transcripts the office serves at once (office/README.md says the number). */
        const val FOLLOWERS = 8
        /** KP S6.7 T9: how long a feed or a followed transcript asked while every place is taken waits for one to be given back. */
        val GIVEN_BACK: java.time.Duration = java.time.Duration.ofSeconds(5)
        /** How many lines of a transcript `--follow` alone begins with. */
        const val FOLLOW_TAIL = 500
        /** How often a followed transcript is looked at for lines written since. */
        const val TRANSCRIPT_POLL_MILLIS = 250L
        const val MESSAGES_FORM = "kp messages [--before <key>] [--match <text>]"
        const val VIEW_FORM = "kp view <inbox | stages | seats | messages [--before <key>] [--match <text>] | plan | holds | budgets | settings | item <key> | message <id> | hold <key> | budget <name> [<subject>]>"
        /** KP S5.5 T10: a budget's page is named by the budget, and the stage or seat it is kept for when the budget has more than one. */
        val BUDGET_PAGE_WORDS = setOf(1, 2)
        const val TRANSCRIPT_FORM = "kp transcript <seat> [--tail <n>] [--follow]"
        val HELP = listOf(
            "kp inbox [--all] [--follow]        what waits for Bora, by ticket, and the commands that answer it",
            "kp show <ticket | message id>      the message the log holds: head, subject, body, pointers, args",
            "kp status [effort | stage | seat] [--full | --since <duration>]",
            "                                   what is live: stages and seats not ended, held items, budgets",
            "kp seats                           the seats in use: state, stage, what each does",
            "kp messages [--before <key>] [--match <text>]",
            "                                   the newest 200 messages of the log, newest first",
            "kp log [--stage <stage>] [--seat <seat>] [--kind <kind>] [--since <duration>] [--follow]",
            "                                   the log's messages that match, newest first, a line each; --follow then each as it comes",
            "kp plan                            each effort's phases and stages, with their state",
            "kp holds                           what waits on what, whose the release is, since when; what was solved in the last day",
            "kp budgets                         each budget spent from: whose it is, what is left, its light, when its window ends",
            "kp budget <name> [<stage | seat>]  one budget and its last movements",
            "sudo kp budget <name> +<n> [<stage | seat>]   adds n units to it · sudo kp budget reset-day: the day's budgets begin anew",
            "sudo kp budget set <name> <n>      the budget's starting allotment, from its next window — a setting, committed",
            "kp settings                        each gauge's position by scope, who moved it and when, its preset; the zone; stray changes",
            "sudo kp gauge <name> <position> [--project | --phase <effort>/P<n>] [--now]",
            "                                   moves a gauge — the company's, the project's or a phase's; --now reaches a running phase,",
            "                                   and without it the move waits for the next hand-over",
            "kp gauge <name> <position> [--project | --phase <p>] --dry   what the move would change; nothing is sent",
            "sudo kp handover <file>            hands a phase over: its file, <effort's folder>/phase-p<n>.md, checked; the phase opens, its",
            "                                   budgets and positions from the file; the Principal writes its lists and is woken with it",
            "kp handover <file> --dry           what the hand-over would do: its check, the phase before, the budgets, the positions",
            "sudo kp replan <file> [--completed] --reason <text…>",
            "                                   the Admin's re-plan of a list of a phase handed over: committed, pushed, its coder told;",
            "                                   --completed records its stage as done by his word, the list's guards skipped",
            "kp show h-<seq>                    one hold's page: its chain, then each link on a line of its own",
            "kp transcript <seat> [--tail <n>] [--follow]",
            "                                   the seat's transcript; --follow then each line as it is written",
            "kp view <name> [<word>…]           one view as a frame: inbox, stages, seats, messages, plan, holds, item <key>, message <id>, hold <key>",
            "kp feed [<view>…]                  the views as frames: hello, then heads and views as they change, until input ends",
            "kp check <log…>                    re-judges log files and prints every difference",
            "sudo kp approve <ticket>           approval on that item",
            "sudo kp decline <ticket> [reason]  decline",
            "sudo kp rule <ticket | message id> <outcome> [key=value …] [text]",
            "sudo kp seen <message id>… | all   marks what was told to Bora as seen",
            "sudo kp reverse <digest item> minor|serious   a Deputy's act among them: recorded, and counted against its delegation",
            "sudo kp reverse <copy>             a changed done sentence put back, before the company's midnight; the rest of the re-plan stands",
            "kp delegations                     the delegations in force: words, end, budget left, acts, reversals; then the ledger",
            "kp delegate <file> --dry           what the delegation would admit, in plain words, and the items open now it would cover",
            "sudo kp delegate <file>            signs the delegation: the Deputy acts under it, for you, from its commit on",
            "sudo kp undelegate <id>            takes the delegation back: the Deputy acts under it no more",
            "sudo kp admin-merge <stage> --reason <text…>   the office merges the stage's pull request by your word, and records what it",
            "                                   passed over; a merge you did by hand: sudo kp rule <id> merged commit=<sha>",
            "sudo kp queue <stage>…             queue-approval for the current wave",
            "sudo kp away",
            "sudo kp tell [--wait] <seat> <text…>   Bora's word to a seat: an idle one reads it now, one in a turn when it ends;",
            "                                   --wait prints its answer when it comes, or at its deadline \"no answer\" and the hold",
            "sudo kp break <seat> [text…]       the seat's turn in flight cancelled now; the seat stays",
            "sudo kp as <role> <kind> [--stage <stage>] [--re <id>] [--to <addressee>] [--body <text>] [key=value …] --reason <text…>",
            "                                   the Admin speaks for a role, with his reason: judged as the role's own but for who may send",
            "sudo kp reseat <seat> [text…]      the seat's session ended, and the seat re-seated",
            "sudo kp remove <seat> [text…]      the seat's session ended and the seat retired; its home is kept",
            "sudo kp stop                       the service stopped: the daemon ends; kp then says since when",
            "sudo kp start                      the service started (kp itself, through systemd): the start records the stop",
            "sudo kp restart [--now]            a stop and a start; refused while a stage is in flight, which it names, unless --now",
            "sudo kp swap-back                  back to the daemon kept before the last swap, once it proves it reads today's log",
        )
    }
}
