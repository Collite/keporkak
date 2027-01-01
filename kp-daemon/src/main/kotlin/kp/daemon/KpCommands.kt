package kp.daemon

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
            MESSAGES -> messages(args, out)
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
        val seat = subject?.takeUnless { STAGE_ID.matches(it) }
        val words = mapOf(BUDGET_ARG to JsonPrimitive(name), UNITS_ARG to JsonPrimitive(units.toLong())) + listOfNotNull(seat?.let { SEAT_ARG to JsonPrimitive(it) })
        return submit(out, peer, input(TOP_UP, stage = stage, args = words))
    }

    /**
     * KP S5.8 T7, T8, T9 (D-420, D-422, D-455): `kp gauge <name> <position> [--project | --phase <phase>] [--now] [--dry]` — with
     * `--dry`, what the move would change, and nothing sent; without it the kind `gauge-move`, signed under sudo, for the company's settings,
     * the project's, or a phase's in the project's; `--now` reaches a running phase, and a company's or a project's move needs it
     * until S5.9 (m-dsk-036048). The mailroom judges it as any message, and its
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
        // The Admin's ruling m-dsk-036048: until S5.9's hand-over record the rules refuse a company's or a project's move said without
        // --now; its refusal is followed by the line he types instead. The mailroom refused it; kp only says what to type.
        val instead = if (now || scope == PHASE) null else "   (until S5.9's hand-over, a company's or a project's move is said --now: sudo kp gauge " +
            "${printable(name)} ${printable(position)}${if (scope == PROJECT) " $PROJECT_FLAG" else ""} $NOW_FLAG)"
        return written(out, peer, input(GAUGE_KIND, args = gaugeArgs), instead)
    }

    /**
     * KP S5.8 T7, T10: submits [input] — a `gauge-move` or a `budget-set` — in Bora's name, signed under sudo, and answers with the mailroom's
     * answer and, delivered, with what its `settings.write` gave: the scope and the commit in force, and whether it was pushed; or why
     * nothing was written — the loader's words. It waits for the result at most as long as a hand on a seat does.
     */
    private fun written(out: Out, peer: Peer, input: JsonObject, instead: String? = null): Int {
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
                    if (fields[PUSHED] != "true") out.line("   its push was refused: ${printable(fields[REASON].orEmpty())} — the commit is in force here, and the office's next push of the project takes it")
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

    /** Runs [body] as one of the connections that stay open (a feed, a followed transcript); null when [FOLLOWERS] are open already. */
    private fun following(body: () -> Int): Int? {
        if (!following.tryAcquire()) return null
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
    private fun hand(command: String, args: List<String>, peer: Peer, out: Out): Int {
        val form = "sudo kp $command <seat> " + if (command == TELL) "<text…>" else "[text…]"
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
        return OK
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
    private fun reverse(out: Out, peer: Peer, args: List<String>): Int =
        answer(out, peer, args, 2..2, "kp reverse <digest item> minor|serious", byId = true) { item ->
            message(REVERSE, item, mapOf(DIGEST_ITEM to JsonPrimitive(args[0]), SEVERITY to JsonPrimitive(args[1])))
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
    private fun submit(out: Out, peer: Peer, input: JsonObject): Int {
        val answer = (office.submit(Sender.Bora(signed = peer.root), input) as? Offer.Answered)?.answer ?: error("kp built input that is no message: $input")
        out.line(said(answer))
        if (answer.status == Status.REFUSED && !peer.root) out.line("   (unsigned: Bora's answers count only under sudo — sudo kp …)")
        return if (answer.status == Status.REFUSED) REFUSED else OK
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
        const val BUDGET_FORM = "kp budget <name> [<stage | seat>] · kp budget <name> +<n> [<stage | seat>] · kp budget reset-day · kp budget set <name> <n>"
        /** KP S5.8 T7, T9, T10, T13: the commands of the settings, their kinds and their words. */
        const val GAUGE_COMMAND = "gauge"
        const val SETTINGS = Views.SETTINGS
        const val GAUGE_KIND = "gauge-move"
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
        const val REASON = "reason"
        const val SHA_SHOWN = 12
        const val GAUGE_FORM = "kp gauge <name> <position> [--project | --phase <effort>/P<n>] [--now] [--dry]"
        val UNITS_WORD = Regex("^\\+([1-9][0-9]{0,5})$")
        val STAGE_ID = Regex("^[A-Z][A-Z0-9-]*/P[0-9]+/S[0-9]+\\.[0-9]+$")
        val VIEWS = setOf(SEATS, PLAN, MESSAGES, TRANSCRIPT, VIEW, FEED, HOLDS, BUDGETS, SETTINGS)
        const val TAIL = "--tail"
        /** S5.16 T10: how many feeds and followed transcripts the office serves at once (office/README.md says the number). */
        const val FOLLOWERS = 8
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
            "kp plan                            each effort's phases and stages, with their state",
            "kp holds                           what waits on what, whose the release is, since when; what was solved in the last day",
            "kp budgets                         each budget spent from: whose it is, what is left, its light, when its window ends",
            "kp budget <name> [<stage | seat>]  one budget and its last movements",
            "sudo kp budget <name> +<n> [<stage | seat>]   adds n units to it · sudo kp budget reset-day: the day's budgets begin anew",
            "sudo kp budget set <name> <n>      the budget's starting allotment, from its next window — a setting, committed",
            "kp settings                        each gauge's position by scope, who moved it and when, its preset; the zone; stray changes",
            "sudo kp gauge <name> <position> [--project | --phase <effort>/P<n>] [--now]",
            "                                   moves a gauge — the company's, the project's or a phase's; --now reaches a running phase",
            "kp gauge <name> <position> [--project | --phase <p>] --dry   what the move would change; nothing is sent",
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
            "sudo kp reverse <digest item> minor|serious",
            "sudo kp queue <stage>…             queue-approval for the current wave",
            "sudo kp away",
            "sudo kp tell <seat> <text…>        Bora's word to a seat: an idle one reads it now, one in a turn when it ends",
            "sudo kp break <seat> [text…]       the seat's turn in flight cancelled now; the seat stays",
            "sudo kp reseat <seat> [text…]      the seat's session ended, and the seat re-seated",
            "sudo kp remove <seat> [text…]      the seat's session ended and the seat retired; its home is kept",
        )
    }
}
