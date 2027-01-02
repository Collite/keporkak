package kp.daemon

import kp.engine.Datum
import kp.engine.Engine
import kp.engine.FactRef
import kp.engine.MachineState
import kp.engine.State
import kp.engine.Ticket
import kp.log.LogLine
import kp.log.counted
import kp.mailroom.FactSource
import kp.model.Delivered
import kp.model.Envelope
import kp.model.Expired
import kp.model.Held
import kp.model.Message
import kp.model.Op
import kp.daemon.seats.PoolFacts
import kotlin.time.toJavaDuration
import kp.engine.Facts
import kp.engine.LedgerEntry
import kp.engine.Need
import kp.rules.Comparison
import kp.rules.DELEGATIONS
import kp.rules.ItemField
import kp.rules.Literal
import kp.rules.Loaded
import kp.rules.Operator
import kp.rules.Requirement
import kp.rules.Rules
import kp.rules.Value

/**
 * What `kp inbox` and `kp status` print (contracts.md §6), read from the folded state — and, for what the state does
 * not keep (an item's class when an expiry reported it, its message's `args.default`), from the line the ticket's
 * number is the `seq` of. A ticket is that `seq`: issued once, never renumbered (contracts.md §1, Amendment 15).
 */
internal class Views(
    private val office: Office, private val world: FactSource, private val transcripts: java.nio.file.Path? = null,
    /** S5.16 T4: the office's time zone — the daemon's — in which an inbox line and a message's line give their time. */
    private val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    /** S4.4: the log's lines as a view reads them — the office's files read again, or what the board has read of them already. */
    private val lines: () -> List<LogLine> = { office.lines() },
) {
    /** KP S5.10 T3, T8: what the Admin reads of his Deputy. */
    val deputy = DeputyViews(office, world, ::time)

    /**
     * Bora's inbox: the open tickets — with [all], the answered ones and those its stage's end closed too — each with its
     * class, kind, stage, the list's three lines and the default. A ticket about a stage that has ended is closed (Amendment 61).
     * Under them, what is told to him (Amendment 62): each message to Bora that is no ticket, until he answers it or marks
     * it seen ([told]). It writes nothing. [state] is the fold it reads: `--follow` notes what it printed from the same one.
     * Without [all] it is the view `inbox` of the table (S5.16 T2): each row's line, then what is printed under it, or its `empty`.
     */
    fun inbox(all: Boolean, state: State = office.state): List<String> {
        if (!all) return inboxView(state).let { view -> if (view.rows.isEmpty()) listOf(view.empty) else view.rows.flatMap { listOf(it.line) + it.under } }
        val open = Engine(office.rules.ruleSet).tickets(state)
        val tickets = state.tickets.toSortedMap()
        if (tickets.isEmpty() && told(state).isEmpty()) return listOf("no ticket has been issued")
        val lines = Index(lines())
        return tickets.flatMap { (number, ticket) -> item(number, ticket, lines, open = number in open) } +
            told(told(state), lines)
    }

    /**
     * S5.16 T2 (kb/contracts.md §4): the view `inbox` — the open tickets, then what is told to Bora, in `kp inbox`'s order. A row's
     * `line` is the item's first line as `kp inbox` prints it, made here once; what `kp inbox` prints under it rides beside it,
     * and is no part of a frame.
     */
    fun inboxView(state: State = office.state): ViewOf {
        val open = Engine(office.rules.ruleSet).tickets(state)
        val tickets = state.tickets.filter { (number, _) -> number in open }.toSortedMap()
        val told = told(state)
        // S5.6 T13: what waits on the Admin first — the holds whose release is his, oldest first; a hold that is a ticket's item is that
        // ticket's row, once: the inbox counts items, not records.
        val waits = state.holds.values.filter { (it.owner ?: BORA) == BORA }
        val lines = if (tickets.isEmpty() && told.isEmpty() && waits.isEmpty()) null else Index(lines())
        val ticketOf = waits.associateWith { hold -> ticketOf(hold, tickets, state) }
        val top = waits.map { hold -> ticketOf[hold]?.let { number -> itemRow(number, tickets.getValue(number), lines!!, open = true) } ?: holdRow(hold, state) }
        val shown = ticketOf.values.filterNotNull().toSet()
        val rows = top + tickets.filterKeys { it !in shown }.map { (number, ticket) -> itemRow(number, ticket, lines!!, open = true) } + told.map { told(it, lines!!) }
        // KP S5.10 T8: the Deputy's acts of the company's day, each with the line that reverses it — a group that asks nothing, and
        // is not counted among what waits for the Admin.
        val ruleSet = office.rules.ruleSet
        val acts = deputy.actsOfTheDay(state) { at -> Engine(ruleSet).day(at, ruleSet.settings.company?.zone ?: zone.id) }
        return ViewOf(INBOX, state.seq, "inbox · ${rows.size}" + if (acts.isEmpty()) "" else " · the Deputy's acts today · ${acts.size}", NOTHING_FOR_BORA, rows + acts)
    }

    /**
     * S5.6 T13: the open ticket a hold of the Admin's is one item with, if any — the ticket of the message it holds (a robot's, an ask
     * for an act on its thread), or of the late job of the seat it holds; null when it has none.
     */
    private fun ticketOf(hold: kp.engine.OpenHold, tickets: Map<Long, Ticket>, state: State): Long? {
        val jobs = state.openJobs(hold.id).map { it.id }.toSet()
        return tickets.entries.firstOrNull { (_, ticket) -> ticket.item == hold.id || ticket.item in jobs }?.key
    }

    /**
     * S5.6 T13: a hold of the Admin's that is no ticket's item, as `kp inbox` prints it — its time, key and chain — and under it the line to
     * type: his hand on the seat whose wake is kept, else the hold's page.
     */
    private fun holdRow(hold: kp.engine.OpenHold, state: State): Row {
        val key = KEY_PREFIX + hold.key
        val head = listOf(time(hold.since), key, chain(hold, state)).joinToString(" · ")
        val type = if (hold.source == KEPT_SOURCE && hold.by == MAILROOM) listOf("$SUDO reseat ${hold.id} [text]", "$SUDO tell ${hold.id} <text>")
            else listOf("$SHOW_HOLD $key")
        return Row(key, head, enter = listOf(VIEW, HOLD_PAGE, key), prints = listOf(VIEW, HOLD_PAGE, key), under = type.map { "   $it" })
    }

    /**
     * What is told to Bora (contracts.md §2.2, Amendment 62): the delivered messages whose `to` is Bora and that are no
     * ticket's item, in the order delivered — but those he has answered (a signed delivery whose `re` names it) or marked
     * seen (`sudo kp seen`: a `read` record of his).
     */
    fun told(state: State = office.state): List<String> {
        val items = state.tickets.values.map { it.item }.toSet()
        val unread = state.unread(BORA).toSet()
        val answered = state.delivered.values.filter { it.signed }.mapNotNull { it.re }.toSet()
        return state.delivered.values.filter { it.to == BORA && it.id !in items && it.id in unread && it.id !in answered }.map { it.id }
    }

    /**
     * The told messages [ids], each as `kp inbox` shows it: its id, kind, stage and sender, its list's three lines, its
     * report's three parts, and the two commands that answer it (Amendment 66): a ruling on it, or marking it seen; then
     * `kp show <id>`, which prints it (Amendment 68).
     */
    fun told(ids: Collection<String>, lines: Index = Index(lines())): List<String> = ids.flatMap { id -> told(id, lines).let { listOf(it.line) + it.under } }

    /** A told message's row (S5.16 T2, T4): its first line — its time, id, kind, stage and sender — and what `kp inbox` prints under it. */
    private fun told(id: String, lines: Index): Row {
        val message = lines.message(id) ?: return Row(id, "$id · ? · not on the log", enter = listOf(VIEW, ITEM, id), prints = listOf(SHOW_WORD, id))
        val stage = message.stage?.value
        val head = listOf(time(message.at.value), id, message.kind, stage ?: "no stage", "from ${message.from.value}").joinToString(" · ")
        val three = stage?.let { at -> "   " + THREE.joinToString(" · ") { line -> "$line: ${header(line, at)}" } }
        // S5.6 T12: its parts, each on a line of its own under its heading — never one paragraph joined by dots.
        return Row(id, head, enter = listOf(VIEW, ITEM, id), prints = listOf(SHOW_WORD, id),
            under = listOfNotNull(three) + parts(message) + listOf("$SUDO rule $id <outcome> [text]", "$SUDO seen $id", "$SHOW $id").map { "   $it" })
    }

    /** S5.16 T4: a time the log writes, as an inbox line and a message's line begin with it — `12-28 07:41` in the office's zone. */
    fun time(at: String): String = runCatching { SHORT.withZone(zone).format(java.time.Instant.parse(at)) }.getOrDefault(at)

    /** The items of [numbers] — those `--follow` has not shown yet. */
    fun items(numbers: Collection<Long>): List<String> {
        val tickets = office.state.tickets
        val lines = Index(lines())
        val open = Engine(office.rules.ruleSet).tickets(office.state)
        return numbers.sorted().flatMap { number -> tickets[number]?.let { item(number, it, lines, open = number in open) }.orEmpty() }
    }

    /**
     * S5.16 T8: the page `item <key>` — what `kp inbox` prints under the item, then `kp show`'s lines; null when [key] is no open item
     * of the inbox, a ticket (`#5`, `5`) or a told message's id. No hands in this stage (Amendment 127).
     */
    fun itemPage(key: String, state: State = office.state): List<String>? {
        val row = inboxView(state).rows.firstOrNull { it.key == key || it.key == "#${key.removePrefix("#")}" && key.removePrefix("#").toLongOrNull() != null } ?: return null
        return listOf(row.line) + row.under + (show(row.key!!.removePrefix("#")) ?: emptyList())
    }

    /** A ticket's item as `kp inbox` prints it: its row's line, then what is printed under it. */
    private fun item(number: Long, ticket: Ticket, lines: Index, open: Boolean): List<String> = itemRow(number, ticket, lines, open).let { listOf(it.line) + it.under }

    /** A ticket's item as `kp inbox` shows it; under an [open] one, the commands that answer it ([answering]); under each, `kp show <ticket>`. */
    private fun itemRow(number: Long, ticket: Ticket, lines: Index, open: Boolean): Row {
        val message = lines.message(ticket.item)
        val raised = lines.seq[number]
        // S5.4 T10: the expiry of a job is no message: it says what it is, and what may be typed.
        if (message == null && raised is Expired) lines.job(ticket.item)?.let { return jobRow(number, ticket, it, raised, lines, open) }
        val itemClass = when (raised) {
            is Delivered -> raised.deliveryClass
            is Expired -> raised.deliveryClass ?: "-"
            // A robot kept it for Bora: its class is B when the ticket asked `notify.bora`, which the mailroom asks for a
            // class-B item only — what `kp-notify` raises on the Mac (contracts.md §12, Amendment 45; S3.4 T6).
            is Held -> (if (lines.notified(number)) "B, " else "") + "held by ${raised.by}"
            else -> "-"
        }
        val stage = message?.stage?.value
        val head = listOfNotNull(message?.at?.value?.let(::time), "#$number", itemClass, message?.kind ?: "?", stage ?: "no stage", message?.from?.value?.let { "from $it" })
            .joinToString(" · ") + (if (raised is Expired) " — its deadline passed" else "") + (ticket.answeredBy?.let { " — answered by $it" } ?: "") +
            (if (ticket.answeredBy == null && Engine(office.rules.ruleSet).ended(office.state, stage)) " — closed: its stage has ended" else "")
        val three = stage?.let { at -> "   " + THREE.joinToString(" · ") { line -> "$line: ${header(line, at)}" } }
        // S5.6 T12: the request's form, or else every named part on a line of its own under its heading.
        val parts = message?.let(::parts).orEmpty()
        val answers = if (open && ticket.answeredBy == null && message != null) answering(number, message).map { "   $it" } else emptyList()
        val seats = if (open && stage != null) seats(number, stage, wakes = rulingAnswers(message)).map { "   $it" } else emptyList()
        return Row("#$number", head, enter = listOf(VIEW, ITEM, "#$number"), prints = listOf(SHOW_WORD, "$number"),
            under = listOfNotNull(three) + parts + answers + seats + "   $SHOW $number")
    }

    /**
     * S5.4 T10 (D-483): a ticket raised by a job's expiry, as `kp inbox` prints it — the job, its seat, since when it is open and
     * that its promised time passed; under an open one, what ends it — the seat's report, which answers the ticket — and what Bora
     * may type: his hand on the seat. No `kp rule` answers it: it is no message.
     */
    private fun jobRow(number: Long, ticket: Ticket, job: kp.model.Job, raised: Expired, lines: Index, open: Boolean): Row {
        val seat = job.seat ?: "no seat"
        val head = listOf(time(raised.at.value), "#$number", raised.deliveryClass ?: "-", "job ${job.job} of $seat", "open since ${time(job.at.value)}").joinToString(" · ") +
            " — its promised time passed" + (ticket.answeredBy?.let { " — answered by $it, which closed the job" } ?: "")
        val cause = lines.message(job.cause)
        val closes = cause?.let { office.rules.ruleSet.kinds[it.kind]?.opens?.closes }
            ?: office.rules.ruleSet.pool.offices.values.flatMap { it.scheduled?.seats.orEmpty() }.firstOrNull { it.seat == job.seat }?.job?.closes.orEmpty()
        // A job Bora's own message asked — his tell — ends with the turn of the seat that read it (S5.3); any other with the seat's report.
        val told = cause != null && cause.from.value == BORA && office.rules.ruleSet.kinds[cause.kind]?.opens == null
        val ends = if (told) "   it ends when a turn of $seat that read the tell ends: that closes the job and answers this ticket"
            else "   it ends when $seat sends ${closes.joinToString(" or ").ifEmpty { "its report" }}: that closes the job and answers this ticket"
        val under = if (open && ticket.answeredBy == null) listOf(ends) + (job.seat?.let(::hands).orEmpty()).map { "   $it" } else emptyList()
        return Row("#$number", head, enter = listOf(VIEW, ITEM, "#$number"), prints = listOf(SHOW_WORD, "$number"), under = under)
    }

    /**
     * S5.6 T12 (contracts.md §6 "For S5.6", Amendment 130; P5 retro item 17 (b)): a message's named parts as the Admin reads them — a
     * request's form ([form]) when it carries one; else each argument on a line of its own under its heading, in the order its kind
     * declares them, then any its kind no longer declares (a message from before): a report's are what is going on and what comes
     * next; a list one item a line, a mapping one key a line. Never a JSON line, never a paragraph joined by dots.
     */
    private fun parts(message: Message): List<String> {
        form(message).takeIf { it.isNotEmpty() }?.let { return it }
        val args = message.args ?: return emptyList()
        val declared = office.rules.ruleSet.kinds[message.kind]?.args?.keys.orEmpty()
        val names = declared.filter { it in args } + args.keys.filterNot { it in declared }
        val headings = REPORT.toMap()
        return names.flatMap { name -> part(headings[name] ?: name.replace('_', ' '), args.getValue(name)) }
    }

    private fun part(heading: String, value: kotlinx.serialization.json.JsonElement): List<String> = when (value) {
        is kotlinx.serialization.json.JsonArray -> listOf("   $heading:") + value.map { "      ${printable(scalar(it))}" }
        is kotlinx.serialization.json.JsonObject -> listOf("   $heading:") + value.entries.map { (key, item) -> "      ${printable(key)}: ${printable(scalar(item))}" }
        else -> listOf("   $heading: ${printable(scalar(value))}")
    }

    /** A value as text: a string as it is, anything else as written. */
    private fun scalar(value: kotlinx.serialization.json.JsonElement): String =
        (value as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content ?: value.toString()

    /** S5.6 T12: a time the log writes, whole — `2026-12-30 14:02 CET` — in the office's zone, the Admin's. */
    fun fullTime(at: String): String = runCatching { FULL.withZone(zone).format(java.time.Instant.parse(at)) }.getOrDefault(at)

    /**
     * S5.17 T7 (P5 retro items 5, 8): a request's form, as Bora reads it — in this order, each part a line of its own: what happened,
     * whether the work is fine, the lines to type (each on its own line, in order), what he will see, what not to do; then its
     * default and its citation, last. None for a message that carries none of the first three: it is printed as before.
     */
    /** KP S6.7 T5: whether a line to type is the office's own: it begins `kp ` or `sudo kp `. */
    private fun officeLine(line: String): Boolean = line.trim().let { it.startsWith("kp ") || it.startsWith("sudo kp ") || it == "kp" }

    private fun form(message: Message): List<String> {
        val args = message.args ?: return emptyList()
        fun text(name: String) = (args[name] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val lines = (args[FORM_TYPE] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ?: text(FORM_TYPE)?.let(::listOf)
        if (text(FORM_HAPPENED) == null && text(FORM_WORK) == null && lines == null) return emptyList()
        return listOfNotNull(text(FORM_HAPPENED)?.let { "   what happened: ${printable(it)}" }, text(FORM_WORK)?.let { "   the work: ${printable(it)}" }) +
            // KP S6.7 T5: a line that is not `kp`'s is marked — the office does not see what it does.
            (lines?.let { listOf("   type, in this order:") + it.map { line -> "      ${printable(line)}" + (if (officeLine(line)) "" else NOT_THE_OFFICES) } } ?: emptyList()) +
            listOfNotNull(text(FORM_AFTER)?.let { "   you will see: ${printable(it)}" }, text(FORM_NOT)?.let { "   do not: ${printable(it)}" },
                text(DEFAULT)?.let { "   default: ${printable(it)}" }, text(FORM_CITATION)?.let { "   citation: ${printable(it)}" })
    }

    /**
     * The commands that answer the item [message] of ticket [number] (contracts.md §6, Amendment 66): one for each kind among
     * its kind's `replies` — read from the rules in force — that a command of `kp` sends, written out with the ticket. The
     * ticket is its bare number: `#` would begin a comment in Bora's shell. A `ruling` on an item whose args name a seat
     * names it too (`seat=`); `<outcome>`, `[reason]` and `[text]` are Bora's to fill. No command sends `queued-approval`:
     * it is the Deputy's.
     */
    private fun answering(number: Long, message: Message): List<String> {
        val replies = office.rules.ruleSet.kinds[message.kind]?.replies.orEmpty()
        val seat = (message.args?.get(SEAT) as? kotlinx.serialization.json.JsonPrimitive)?.content
        return replies.mapNotNull { reply ->
            when (reply) {
                APPROVAL -> "$SUDO approve $number"
                DECLINE -> "$SUDO decline $number [reason]"
                RULING -> listOfNotNull("$SUDO rule $number <outcome>", seat?.let { "seat=$it" }, "[text]").joinToString(" ")
                else -> null
            }
        }
    }

    /**
     * `kp show` (contracts.md §6, Amendment 68): the message the log holds for [named] — a ticket, `5` or `#5`, or a message
     * id — its head (id, kind, stage, sender, addressee, time), then its subject, body, pointers and args; null when the log
     * holds none. What a seat wrote is printed as text ([printable]): each line of the body under `   | `, every control
     * character escaped, so that no line of it can be taken for `kp`'s own (review-045, B3). It writes nothing.
     */
    fun show(named: String): List<String>? {
        val number = named.removePrefix("#").toLongOrNull()
        val id = if (number != null) office.state.tickets[number]?.item ?: return null else named
        val message = Index(lines()).message(id) ?: return null
        // S5.6 T12: the time in the office's zone, the Admin's.
        val head = listOfNotNull(message.id.value, message.kind, message.stage?.value ?: "no stage", "from ${message.from.value}",
            "to ${(listOf(message.to.value) + message.cc.orEmpty().map { "cc ${it.value}" }).joinToString(", ")}", fullTime(message.at.value),
            message.re?.let { "re ${it.value}" }).joinToString(" · ") { printable(it) }
        val body = message.body?.split('\n')?.map { "   | ${printable(it)}" } ?: listOf("   (none)")
        val pointers = message.pointers?.takeIf { it.isNotEmpty() }?.map { "   - ${printable(it.value)}" } ?: listOf("   (none)")
        val seats = if (number != null) message.stage?.let { seats(number, it.value, wakes = rulingAnswers(message), texts = true) }.orEmpty() else emptyList()
        // S5.17 T7: a request's form first, in its order, before what is printed of every message. S5.6 T12: no other message's parts
        // are one JSON line: each is a line of its own under its heading — a message from before this stage too, parts or none.
        val form = form(message)
        val parts = if (form.isNotEmpty()) listOf("the request:") + form else listOf("parts:") + parts(message).ifEmpty { listOf("   (none)") }
        // KP S6.7 T1: a refusal over a fact that could not be read says which, and why — the file, the line and the words.
        val unreadable = lines().counted().map { it.entry }.filterIsInstance<kp.model.Refused>().lastOrNull { it.id == message.id.value }
            ?.let { refused -> refused.unreadable?.let { listOf("refused by ${printable(refused.rule)}: ${printable(it)}") } }.orEmpty()
        return listOf(head) + unreadable + parts + listOf("subject: ${printable(message.subject)}", "body:") + body + listOf("pointers:") + pointers + seats
    }

    /**
     * Whether a `ruling` answers [message] (contracts.md §2.2 "For S4.18", Amendment 87): its kind's `replies`, as the rules in
     * force read them, name it — a stall's `ruling-request`, never a proposal an `approval` answers. The view lists no kind.
     */
    private fun rulingAnswers(message: Message): Boolean = RULING in office.rules.ruleSet.kinds[message.kind]?.replies.orEmpty()

    /**
     * Under ticket [number] about [stage] (S4.19 T4; S4.17's run, findings 3 and 4): each seat of the stage in use — a seat the
     * log's requests started for the stage ([SeatLog]) that the pool's reading holds in use ([PoolFacts.inUse]) — with its
     * state, how long its agent has written nothing, the last line it wrote, read from its transcript; with [texts], its
     * agent's last whole text (`kp show`, S4.18); and, when [wakes] — a `ruling` answers the ticket's item ([rulingAnswers],
     * Amendment 87) — the one ruling that wakes it, whatever it has sent. None when no seat of the stage is in use. The view
     * names no rule and no state.
     */
    private fun seats(number: Long, stage: String, wakes: Boolean, texts: Boolean = false): List<String> {
        val state = office.state
        val inUse = PoolFacts.inUse(state)
        val seats = kp.daemon.seats.SeatLog(lines().counted().map { it.entry }).known.filter { (seat, known) -> known.stage == stage && seat in inUse }.keys.sorted()
        if (seats.isEmpty()) return emptyList()
        return listOf("seats of $stage in use:") + seats.flatMap { seat ->
            listOf("   $seat · ${inUse.getValue(seat).state} · ${wrote(seat)}") + (if (texts) said(seat) else emptyList()) +
                listOfNotNull("      $SUDO rule $number $CLEARED $SEAT=$seat".takeIf { wakes }) + hands(seat).map { "      $it" }
        }
    }

    /**
     * Bora's hand on [seat] (contracts.md §6 "For S4.30", Amendment 111): the two lines printed under every seat `kp inbox`,
     * `kp show <ticket>` and `kp status <seat>` show — whatever the ticket's kind; they answer no ticket and close none.
     */
    private fun hands(seat: String): List<String> = listOf("$SUDO tell $seat <text>", "$SUDO break $seat")

    /** How long [seat]'s agent has written nothing and the last line it wrote, from its transcript's last line with a time. */
    private fun wrote(seat: String): String {
        val (at, line) = transcripts?.let { Transcripts.last(it.resolve("$seat.log")) } ?: return "its agent has written nothing on its transcript"
        val silent = java.time.Duration.between(at, office.clock.now()).coerceAtLeast(java.time.Duration.ZERO)
        return "its agent has written nothing for ${kp.daemon.seats.StageQuiet.written(silent)} · last: ${printable(line)}"
    }

    /**
     * [seat]'s agent's last whole text (S4.18 T3; S4.19's Found line 9): its last message, its chunks joined as one text and
     * each of its lines under `      | `, printed as text ([printable]); or that its transcript holds none.
     */
    private fun said(seat: String): List<String> {
        val text = transcripts?.let { Transcripts.lastText(it.resolve("$seat.log")) } ?: return listOf("      its last text: none on its transcript")
        return listOf("      its last text:") + text.split('\n').map { "      | ${printable(it)}" }
    }

    /** A line of the stage list's header (PL-9: `rolls:`, `live:`, `touches:`), as the fact `stage.<line>` gives it. */
    private fun header(line: String, stage: String): String =
        when (val value = world.observe(FactRef("stage.$line", mapOf(STAGE to Datum.Text(stage))), stage)) {
            null -> "unknown"
            is Datum.Text -> value.value
            else -> value.json()
        }

    /**
     * How far `kp status` reaches back (contracts.md §6, Amendment 81): the stages and seats that have not ended ([Live]); those
     * too that ended within [Since.within] before now; every one on the log ([Full]).
     */
    sealed interface Reach {
        data object Live : Reach
        data class Since(val within: kotlin.time.Duration) : Reach
        data object Full : Reach
    }

    /**
     * Position, seats, budgets, held items (contracts.md §6) — all of it, or what concerns one effort, stage or seat. Of the
     * stages and seats, what [reach] shows (Amendment 81): a stage has ended as [Engine.ended] reads it, a seat when the pool's
     * reading no longer holds it in use ([PoolFacts.inUse]) — the view names no state. A stage or a seat [filter] names exactly
     * is shown whether it has ended or not; one line after them counts what was left out.
     */
    fun status(filter: String?, reach: Reach = Reach.Full, state: State = office.state): List<String> {
        val status = reading(filter, reach, state) ?: return listOf("nothing on the log is '$filter': an effort, a stage or a seat")
        val stages = seatStages()
        val failed = startsFailed()
        return buildList {
            add(status.head)
            add("Bora: ${status.presence}")
            // KP S6.7 T4: under a stage the watch has reported quiet, its quiet and what it waits for.
            status.stages.forEach { add(stageRow(it).line); quiet(it.name)?.let(::add); wholeCheck(it.name)?.let(::add) }
            // KP S6.7 T1, T2: what could not be read, once for all the tries it refused — not a line at each try.
            addAll(unreadableLines(filter))
            status.seats.forEach { seat ->
                add(seatRow(seat, stages, failed).line)
                // S4.30 T7: under the seat `kp status <seat>` names, Bora's hand on it — it answers no ticket (Amendment 111).
                if (seat.name == filter) hands(seat.name).forEach { add("   $it") }
            }
            // S4.6 (Amendment 119): each scheduled seat, live with its job, or what waits for it and why it is not started.
            addAll(status.scheduled)
            status.leftOut?.let(::add)
            // S5.6 T8: a band of chains in place of the lines "held" and "waiting": what waits ← on what · release: who · since when.
            if (status.held.isEmpty()) add("holds: none") else {
                add("holds:")
                status.held.forEach { add("   $it") }
            }
            add(IN_FLIGHT + status.inFlight.joinToString("; ").ifEmpty { "none" })
            add("open tickets: " + status.openTickets.joinToString(", ") { "#$it" }.ifEmpty { "none" })
            add("budgets: ${status.budgets}")
            // KP S5.5 T10: the budgets whose light is on, each with what is left and whose it is.
            add("lights: ${lights(state)}")
            // KP S5.9 T14: each phase handed over, its state and what is left of its budgets.
            add("phases: " + handedOver(state).joinToString("; ") { phaseLine(it, state) }.ifEmpty { "none handed over" })
            // KP S5.8 T13: the gauges not at Bora's, and each stray change of a settings file.
            addAll(settingsLines())
            addAll(status.reload)
            // S4.4 T7 (Amendment 117): whether the office's board is served — said only by a daemon that has one.
            status.board?.let { add("board: $it") }
        }
    }

    /**
     * KP S6.7 T1, T2 (contracts.md §2.2, Amendment 138): for the last day's refusals that name a fact that could not be read, each
     * stage and cause once — `could not read · <stage> · refused <n> times, the last at <time>: <fact> could not be read: <file:line: words>`
     * — of the stage or effort [filter] names, or all; a seat's filter shows none. The words are the refusal record's; none compared.
     */
    private fun unreadableLines(filter: String?): List<String> {
        val since = office.clock.now().minus(java.time.Duration.ofDays(1))
        val entries = lines().counted().map { it.entry }
        val stages = entries.filterIsInstance<Message>().associate { it.id.value to it.stage?.value }
        return entries.filterIsInstance<kp.model.Refused>()
            .filter { it.unreadable != null && runCatching { !java.time.Instant.parse(it.at.value).isBefore(since) }.getOrDefault(true) }
            .filter { refused -> filter == null || stages[refused.id]?.let { it == filter || it.startsWith("$filter/") } == true }
            .groupBy { stages[it.id] to it.unreadable!! }
            .map { (key, all) ->
                "could not read · ${key.first ?: "no stage"} · refused ${all.size} times, the last at ${time(all.last().at.value)}: ${printable(key.second)}"
            }
    }

    /** S5.16 T2: a stage's row — the line `kp status` prints of it, made here once; Enter leads to its status. */
    private fun stageRow(stage: kp.board.Position): Row =
        Row(stage.name, "stage ${stage.name}: ${stage.state}" + counters(stage), enter = listOf(RUN, STATUS, stage.name), prints = listOf(STATUS, stage.name))

    /**
     * KP S6.7 T4 (Amendment 138): where the log knows it, the line under [stage] in `kp status` — how quiet it was when the watch last
     * reported it (`stage.quiet_for`'s last report, and when) and what it waits for: each reply its messages are owed, the kind and
     * whose. Null where the watch never reported the stage's quiet. It names; POOL-18 compares the quiet.
     */
    /**
     * KP S6.7 T7 (Amendment 138): under a stage whose whole check the office started and the log holds no end of — GitHub's
     * `check-full.yml`, beside its review — `   waits for the whole check, started at <time> (run <id>)`; the merge waits for it.
     * Null for any other. The run and its verdict are GitHub's; the line names them, and compares nothing.
     */
    private fun wholeCheck(stage: String): String? {
        val counted = lines().counted().map { it.entry }
        fun text(json: kotlinx.serialization.json.JsonObject?, key: String) = (json?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.content
        val started = counted.filterIsInstance<kp.model.Op>().lastOrNull { op ->
            op.op == DISPATCH_OP && op.phase == OK_PHASE && text(op.result, PURPOSE_KEY) == WHOLE_PURPOSE && text(op.result, STAGE) == stage
        } ?: return null
        val run = text(started.result, RUN_KEY) ?: return null
        // KP S6.7 T8: a run whose failed jobs the office asked again waits from that ask, until the end of that attempt is reported.
        val again = counted.lastOrNull { it is kp.model.Op && it.op == RERUN_OP && it.phase == OK_PHASE && text(it.result, RUN_KEY) == run } as kp.model.Op?
        val since = counted.indexOf(again ?: started)
        val ended = counted.drop(since + 1).any { it is kp.model.Fact && it.fact == WHOLE_RUN && text(it.params, RUN_KEY) == run }
        if (ended) return null
        return if (again == null) "   waits for the whole check, started at ${time(started.at.value)} (run $run)"
            else "   waits for the whole check, its failed jobs run again at ${time(again.at.value)} (run $run, started at ${time(started.at.value)})"
    }

    private fun quiet(stage: String): String? {
        val reported = lines().counted().map { it.entry }.filterIsInstance<kp.model.Fact>()
            .lastOrNull { it.fact == kp.daemon.seats.StageQuiet.QUIET_FOR && it.stage == stage } ?: return null
        val waits = office.state.deadlines.values.filter { it.stage == stage }.map { "${it.to} owes an answer to ${it.kind} from ${it.from}" }
        return "   quiet ${(reported.value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: reported.value} at ${time(reported.at.value)}" +
            " · waits for: " + waits.joinToString("; ").ifEmpty { "no reply is owed" }
    }

    /**
     * S5.16 T2, T4 (P5 retro item 11): a seat's row — the line `kp status` prints of it, naming its stage after its state (a standing
     * or scheduled seat names none), made here once; its transcript is the seat's, and Enter follows it. S5.17 T3 (P5 retro item 15):
     * a seat whose last start failed says so last, with the reason the start gave ([startsFailed]).
     */
    private fun seatRow(seat: kp.board.Position, stages: Map<String, String>, failed: Map<String, String>): Row =
        Row(seat.name, "seat ${seat.name}: ${seat.state}" + (stages[seat.name]?.let { " · $it" } ?: "") + counters(seat) +
            (failed[seat.name]?.let { " · start failed: ${printable(it)}" } ?: ""),
            enter = listOf(TRANSCRIPT, seat.name), prints = listOf(STATUS, seat.name), transcript = seat.name)

    /**
     * S5.17 T3 (P5 retro item 15): each seat whose last start failed — the `seat.start` the log last requested for it ended `failed` —
     * with the reason the operation gave. A seat started again since is known by that later start, and is not here.
     */
    private fun startsFailed(): Map<String, String> {
        val lines = lines().counted().map { it.entry }
        val failed = lines.filterIsInstance<Op>().filter { it.op == SEAT_START && it.phase == FAILED }.associate { it.cause to (it.reason ?: NO_REASON) }
        return kp.daemon.seats.SeatLog(lines).known.mapNotNull { (seat, known) -> known.cause?.let(failed::get)?.let { seat to it } }.toMap()
    }

    /** Each seat the log started for a stage, with that stage; none for a seat the pool names as standing or scheduled. */
    private fun seatStages(): Map<String, String> {
        val entry = office.rules.ruleSet.pool.offices[office.name]
        val standing = entry?.let { it.standing.map { seat -> seat.seat } + it.scheduled?.seats.orEmpty().map { seat -> seat.seat } }.orEmpty().toSet()
        return kp.daemon.seats.SeatLog(lines().counted().map { it.entry }).known
            .mapNotNull { (seat, known) -> known.stage?.takeIf { seat !in standing }?.let { seat to it } }.toMap()
    }

    /** S5.16 T2: the view `stages` — the stages that have not ended, each its line in `kp status`. */
    /**
     * S5.6 T8 (contracts.md §6 "For S5.6", Amendment 130): the view `holds`, the sixth kind of the table — each hold that stands, oldest
     * first, one chain a row: what waits ← on what ← on what · release: who · since when, in the Admin's zone; Enter leads to the hold's
     * page. Then what was solved in the last day before the log's last line, each with who solved it or why it was closed.
     */
    fun holdsView(state: State = office.state): ViewOf {
        // The fold keeps them in the order their `held` records were written: oldest first.
        val standing = state.holds.values.map { hold -> Row(KEY_PREFIX + hold.key, chain(hold, state), enter = listOf(VIEW, HOLD_PAGE, KEY_PREFIX + hold.key)) }
        val solved = state.solvedWithinADay().map { done ->
            Row(null, "solved: ${what(done.standing)} · " + (done.solved?.let { "by $it" } ?: done.reason ?: "let go") + " · ${time(done.at)}")
        }
        return ViewOf(HOLDS, state.seq, "holds · ${standing.size}", NOTHING_HELD, standing + solved)
    }

    /**
     * KP S5.5 T10 (contracts.md §6 "For S5.5", Amendment 131): the view `budgets`, the seventh kind of the table — each budget the log holds
     * a record of, in the table's order, each subject in the order its first record was written: the budget · its owner · left of the
     * allotment · the light · the window's end, in the Admin's zone; one whose light is on names who may top it up and the line to
     * type. A budget no record names yet is whole: it is not shown. Enter leads to the budget's page.
     */
    fun budgetsView(state: State = office.state): ViewOf {
        val rows = budgetsOf(state).map { (name, subject) -> Row("$name $subject", budgetLine(name, subject, state), enter = listOf(VIEW, BUDGET, name, subject)) }
        return ViewOf(BUDGETS, state.seq, "budgets · ${rows.size}", NOTHING_SPENT, rows)
    }

    /** KP S5.5 T7: `kp budget <name> [<subject>]` — each subject of the budget: its line, then its last movements, newest last; null for no budget the rules name. */
    fun budgetPage(name: String, subject: String? = null, state: State = office.state): List<String>? {
        office.rules.ruleSet.engagement.budgets[name] ?: return null
        val subjects = budgetsOf(state).filter { it.first == name && (subject == null || it.second == subject) }
        if (subjects.isEmpty()) return listOf("$name: nothing spent from it yet" + (subject?.let { " for $it" } ?: "") + " — it is whole")
        return subjects.flatMap { (budgetName, of) ->
            val standing = state.budgets[budgetName to of]
            listOf(budgetLine(budgetName, of, state)) + standing?.last.orEmpty().map { move -> "   ${time(move.at)} · ${movement(move)}" }
        }
    }

    /** KP S5.5 T10: the line of `kp status` — each budget whose light is on, with what is left; none, the word. */
    fun lights(state: State = office.state): String =
        budgetsOf(state).filter { (name, subject) -> now(name, subject, state)?.light == true }
            .joinToString("; ") { (name, subject) -> now(name, subject, state)!!.let { "$name $subject ${it.left} of ${it.ceiling} left, ${it.owner}'s" } }.ifEmpty { "none" }

    /**
     * The budgets the log holds a record of: (name, subject), in the table's order, each subject as first written. KP S5.9 T5: and each
     * budget of a phase handed over, from its hand-over — opened then, though nothing is spent from it yet.
     */
    private fun budgetsOf(state: State): List<Pair<String, String>> {
        val byName = state.budgets.keys.groupBy { it.first }
        val handedOver = state.machines[PHASE_WORD].orEmpty().keys.filter { kp.engine.handedOverOf(state, it) != null }
        return office.rules.ruleSet.engagement.budgets.values.flatMap { budget ->
            val written = byName[budget.name].orEmpty()
            if (budget.per != kp.rules.BudgetScope.PHASE) written else written + handedOver.map { budget.name to it }.filterNot { it in written }
        }
    }

    private fun now(name: String, subject: String, state: State): kp.engine.BudgetNow? {
        val at = state.at ?: return null
        val engine = kp.engine.Engine(office.rules.ruleSet)
        return engine.budget(state, name, subject, engine.day(at, zone.id))
    }

    /** KP S5.5 T10: one budget's line — owner, left of the allotment, the light, the window's end; lit, who may top it up and how. */
    private fun budgetLine(name: String, subject: String, state: State): String {
        val budget = office.rules.ruleSet.engagement.budgets.getValue(name)
        val now = now(name, subject, state)
        // KP S5.9 T5: a phase's budget handed over, nothing spent from it yet: its line as the hand-over opened it.
        val standing = state.budgets[name to subject] ?: return opened(name, subject, state)
        val left = now?.left?.let { left -> "$left of ${now.ceiling} left" } ?: "${standing.tokens} tokens, only counted"
        val light = if (now?.light == true) "light on" else "light off"
        val end = if (budget.window == kp.rules.Window.DAY) "ends ${time(java.time.LocalDate.parse(standing.day).plusDays(1).atStartOfDay(zone).toInstant().toString())}" else "ends with the stage"
        val refused = state.budgetRefusals[name to subject]?.let { " · $it refused at its cap" }.orEmpty()
        val topUp = if (now?.light == true) " · may top it up: " + (budget.topsUp + "the Admin").joinToString(", ") +
            " — sudo kp budget $name +1" + (subject.takeIf { it != kp.engine.OFFICE_SUBJECT }?.let { " $it" } ?: "") else ""
        return "$name · $subject · ${now?.owner ?: standing.owner} · $left · $light · ${if (budget.window == kp.rules.Window.PHASE) PHASE_ENDS else end}$refused$topUp"
    }

    /** KP S5.9 T14: the phases handed over, in the order of their ids. */
    private fun handedOver(state: State): List<String> = java.util.TreeSet(state.machines[PHASE_WORD].orEmpty().keys.filter { kp.engine.handedOverOf(state, it) != null }).toList()

    /** KP S5.9 T14: a phase handed over — its state and, for each of its budgets, what is left of it: `KP/P7 handed_over · stages 3 of 4 · …`. */
    private fun phaseLine(phase: String, state: State): String {
        val budgets = office.rules.ruleSet.engagement.budgets.values.filter { it.per == kp.rules.BudgetScope.PHASE }.map { budget ->
            val now = now(budget.name, phase, state)
            "${(budget.allotment as? kp.rules.Allotment.Handover)?.part ?: budget.name} ${now?.left ?: "?"} of ${now?.ceiling ?: "?"}"
        }
        return "$phase ${state.machine(PHASE_WORD, phase)?.state ?: OPEN_PHASE} · " + budgets.joinToString(" · ")
    }

    /** KP S5.9 T5: a phase's budget opened by its hand-over, nothing spent from it yet — its owner, its start, its light and its end. */
    private fun opened(name: String, subject: String, state: State): String {
        val now = now(name, subject, state)
        val left = now?.left?.let { left -> "$left of ${now.ceiling} left" } ?: "not read"
        return "$name · $subject · ${now?.owner ?: "-"} · $left · ${if (now?.light == true) "light on" else "light off"} · $PHASE_ENDS"
    }

    /**
     * KP S5.8 T13 (contracts.md §6 "For S5.8", Amendment 132): the view `settings`, the eighth kind of the table — where the settings
     * in force were read, the company's zone, then each gauge of the rules: its position in force, by scope — the company's, the
     * project's, each phase's — who moved it and when, in the Admin's zone, and the preset it belongs to; each allotment the company
     * set; each stray change of a settings file, with the line that undoes it. It reads the rule set in force: nothing is asked.
     */
    fun settingsView(state: State = office.state): ViewOf {
        val rules = office.rules
        val settings = rules.ruleSet.settings
        val presets = rules.ruleSet.engagement.presets
        val read = listOf(COMPANY, PROJECT).joinToString(" · ") { scope -> "$scope at " + (rules.settings[scope]?.take(SHA_SHOWN) ?: "no commit — none written") }
        val zoneLine = settings.company?.zone?.let { "zone: $it — the company's" } ?: "zone: ${zone.id} — the office machine's, no company's yet"
        val gauges = rules.ruleSet.engagement.gauges.values.map { gauge ->
            val company = settings.company?.gauges?.get(gauge.name)
            val project = settings.project?.gauges?.get(gauge.name)
            val phases = settings.project?.phases.orEmpty().mapNotNull { (phase, moved) -> moved[gauge.name]?.let { phase to it } }
            val waiting = settings.project?.waiting.orEmpty().mapNotNull { (phase, moved) -> moved[gauge.name]?.let { phase to it } }
            val inForce = kp.engine.positionOf(rules.ruleSet, gauge.name, null)
            val line = "${gauge.name} · ${preset(inForce.position, presets)} (${inForce.scope})" +
                " · company: ${company?.let(::moved) ?: "—"} · project: ${project?.let(::moved) ?: "—"}" +
                phases.joinToString("") { (phase, moved) -> " · phase $phase: ${moved(moved)}" } +
                waiting.joinToString("") { (phase, moved) -> " · phase $phase next: ${moved(moved)} — waits for its hand-over" }
            Row(gauge.name, line, under = gauge.what?.let(::listOf).orEmpty())
        }
        val allotments = settings.company?.allotments.orEmpty().map { (budget, allotted) ->
            Row("allotment $budget", "allotment $budget · ${allotted.units} from its next window · ${allotted.by ?: "—"}${allotted.at?.let { " ${time(it)}" }.orEmpty()}")
        }
        val strays = office.strays.map { Row(null, "stray: ${it.line}") }
        // The zone is a row of the view, as every line `kp settings` prints is: a view is what its own command prints (contracts §4).
        return ViewOf(SETTINGS, state.seq, "settings · $read", NO_GAUGE, listOf(Row(ZONE_KEY, zoneLine)) + gauges + allotments + strays)
    }

    /** KP S5.8 T13: the key of the view settings' row that names the company's zone. */
    private val ZONE_KEY = "zone"

    /** KP S5.8 T13: a position as the Admin reads it — its name, and whose preset it is: Bora's, the careful one's. */
    private fun preset(position: String, presets: List<String>): String = when {
        position == presets.firstOrNull() -> "$position — Bora's"
        position in presets -> "$position — the $position preset's"
        else -> position
    }

    /** KP S5.8 T13: a move as `kp settings` says it: the position, who moved it and when, and `now` when it was said so. */
    private fun moved(moved: kp.rules.Moved): String =
        moved.position + listOfNotNull(moved.by, moved.at?.let(::time), "now".takeIf { moved.now }).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }

    /**
     * KP S5.8 T13: the line of `kp status` — each gauge whose position in force is not the first preset's, with its scope; none such,
     * the words; and each stray change of a settings file.
     */
    fun settingsLines(): List<String> {
        val ruleSet = office.rules.ruleSet
        val first = ruleSet.engagement.presets.firstOrNull()
        val moved = ruleSet.engagement.gauges.keys.map { kp.engine.positionOf(ruleSet, it, null) }.filter { it.position != first } +
            ruleSet.settings.project?.phases.orEmpty().flatMap { (phase, gauges) -> gauges.filterValues { it.now }.keys.map { kp.engine.positionOf(ruleSet, it, phase) } }
                .filter { it.position != first && it.scope.startsWith(kp.engine.PHASE_SCOPE) }
        val line = if (moved.isEmpty()) "settings: every gauge at $first's" else "settings: not $first's — " + moved.joinToString("; ") { "${it.gauge} at ${it.position} (${it.scope})" }
        return listOf(line) + office.strays.map { "stray: ${it.line}" }
    }

    /**
     * KP S5.8 T9: what moving [gauge] to [position] at [scope] — `company`, `project`, or `phase` with [phase] — would change, and nothing
     * sent: the two positions' values side by side — the one in force at that scope now, and the one named — and the phases whose own
     * position differs from the one named; null for a gauge the rules do not name. A position not built is said, as the loader says it.
     */
    fun gaugeDry(gauge: String, position: String, scope: String, phase: String?): List<String>? {
        val ruleSet = office.rules.ruleSet
        val table = ruleSet.engagement.gauges[gauge] ?: return null
        val now = kp.engine.positionOf(ruleSet, gauge, phase.takeIf { scope == PHASE_WORD })
        val to = table.positions[position]
        if (position !in table.positions) return listOf("$gauge: '$position' is no position of the gauge — ${table.built.joinToString(" or ")}; nothing would change")
        val head = "$gauge · ${table.what.orEmpty()} · ${now.position} (${now.scope}) → $position (${if (scope == PHASE_WORD) "phase $phase" else scope})" +
            if (to == null) " — the position '$position' is not built: the loader refuses it, and nothing would change" else ""
        val from = table.positions[now.position]
        val rows = when {
            to == null -> emptyList()
            from is kp.rules.GaugePosition.Limit && to is kp.rules.GaugePosition.Limit ->
                listOf("   value: ${from.value} → ${to.value}", "   decides: ${from.decides.key} → ${to.decides.key}")
            from is kp.rules.GaugePosition.Classes && to is kp.rules.GaugePosition.Classes -> (from.values.keys + to.values.keys).distinct().map { kind ->
                "   $kind: ${from.values[kind]?.let(::literal) ?: "—"} → ${to.values[kind]?.let(::literal) ?: "—"}" + if (from.values[kind] != to.values[kind]) "   ← changes" else ""
            }
            else -> emptyList()
        }
        val phases = ruleSet.settings.project?.phases.orEmpty().mapNotNull { (named, gauges) -> gauges[gauge]?.takeIf { it.position != position }?.let { named to it } }
            .filter { (named, _) -> scope != PHASE_WORD || named != phase }
        val differ = if (phases.isEmpty()) "phases whose own position differs: none" else
            "phases whose own position differs: " + phases.joinToString("; ") { (named, moved) -> "$named at ${moved.position}" + if (moved.now) " (now)" else " (waits for its hand-over)" }
        return listOf(head) + rows + differ + "nothing was sent: a dry move"
    }

    /**
     * KP S5.9 T3: what the hand-over of [phase] from [file] would do, as the office reads it now — whether the file passes its check,
     * where the phase and the phase before stand, the budgets it opens and the positions it sets — and that nothing was sent. What
     * the office cannot read is said so: `just handover-check` names each problem.
     */
    fun handOverDry(file: String, phase: String): List<String> {
        fun fact(name: String): kp.engine.Datum? = world.observe(kp.engine.FactRef(name, mapOf(PHASE_WORD to kp.engine.Datum.Text(phase))), null)
        fun shown(datum: kp.engine.Datum?): String = when (datum) {
            null -> "not read — just handover-check $file says why"
            is kp.engine.Datum.Fields -> datum.fields.entries.joinToString(" · ") { (key, value) -> "$key ${(value as? kp.engine.Datum.Text)?.value ?: value.json()}" }.ifEmpty { "none" }
            is kp.engine.Datum.Text -> datum.value
            else -> datum.json()
        }
        val state = office.state.machine(PHASE_WORD, phase)?.state ?: OPEN_PHASE
        // The effort's first phase, `P0`, has none before it.
        val before = phase.takeUnless { it.endsWith(FIRST_PHASE) }?.substringAfterLast("/P")?.toIntOrNull()?.let { "${phase.substringBeforeLast("/P")}/P${it.dec()}" }
        val passes = when (fact("handover.passes")) {
            kp.engine.Datum.Bool(true) -> "passes"
            kp.engine.Datum.Bool(false) -> "does not pass — just handover-check $file names each problem"
            else -> "not read — just handover-check $file says why"
        }
        return listOf(
            "hand-over of $phase from $file",
            "   check: $passes",
            "   the phase: $state" + if (state == OPEN_PHASE) " — never handed over" else " — a hand-over leaves only open",
            "   the phase before: " + (before?.let { "$it ${office.state.machine(PHASE_WORD, it)?.state ?: OPEN_PHASE}" } ?: "none — the effort's first"),
            "   budgets: ${shown(fact("handover.budget"))}",
            "   positions: ${shown(fact("handover.positions"))}",
            "   done: ${shown(fact("handover.done"))}",
            "nothing was sent: a dry hand-over",
        )
    }

    /** KP S5.9 T4, T5: the part [name] of [phase]'s hand-over — `positions`, `budget` — as the office reads its file now; null, unknown. */
    fun handOverPart(name: String, phase: String): kp.engine.Datum? =
        world.observe(kp.engine.FactRef("handover.$name", mapOf(PHASE_WORD to kp.engine.Datum.Text(phase))), null)

    private fun literal(literal: kp.rules.Literal): String = when (literal) {
        is kp.rules.Literal.Text -> literal.value
        is kp.rules.Literal.Number -> literal.value.toPlainString()
        is kp.rules.Literal.Bool -> literal.value.toString()
        kp.rules.Literal.Null -> "null"
    }

    /** KP S5.5 T7: one movement, as the page of a budget prints it. */
    private fun movement(move: kp.engine.BudgetMovement): String =
        // Every part, as the record says it — what was spent, what was moved and with which budget; nothing is compared.
        "spent ${move.spent} · moved ${move.moved}" + (move.with?.let { (budget, subject) -> " with $budget $subject" } ?: "") +
            (if (move.reset) " · its day begun anew" else "") + (move.tokens?.let { " · a turn's $it tokens" } ?: "") +
            " · by ${move.rule ?: "-"} · ${move.cause}" + (move.left?.let { " · $it left" } ?: "")


    /** S5.6 T8: one hold's page, `kp show h-<seq>` (and `kp view hold h-<seq>` for the board): its chain, then each link on a line of its own; null when none stands so. */
    fun holdPage(key: String, state: State = office.state): List<String>? {
        val hold = key.removePrefix(KEY_PREFIX).toLongOrNull()?.let(state.holds::get) ?: return null
        return listOf(chain(hold, state), "what waits: ${what(hold)}", "on what: ${on(hold, state)}", "release: ${hold.owner ?: BORA}", "since: ${time(hold.since)}") +
            listOfNotNull(hold.rule?.let { "by the rule: $it" }, hold.behind?.let { "behind: $KEY_PREFIX$it" })
    }

    /** S5.6 T8: the chain of [hold] — what waits ← on what ← what it stands behind, each link once — whose release it is, since when. */
    fun chain(hold: kp.engine.OpenHold, state: State): String {
        val links = arrayListOf(what(hold))
        val seen = hashSetOf(hold.key)
        var last = hold
        // What it stands behind, while that stands: each link's what; then on what the last of them waits.
        while (true) {
            val behind = last.behind?.let(state.holds::get)?.takeIf { seen.add(it.key) } ?: break
            links += what(behind)
            last = behind
        }
        links += on(last, state)
        return links.joinToString(" ← ") + " · release: ${hold.owner ?: BORA} · since ${time(hold.since)}"
    }

    /** What waits, in words: as the `held` record names it; a robot's message written before S5.6 by its id. */
    private fun what(hold: kp.engine.OpenHold): String = hold.what ?: hold.id

    /**
     * On what it waits, in words: the stages or the operations in flight a swap's wait reads, as the fold has them now; a late job's
     * report; else what the record says ends it.
     */
    private fun on(hold: kp.engine.OpenHold, state: State): String {
        val failed = hold.failed?.json().orEmpty()
        val active = office.rules.ruleSet.lifecycle.activeStates.toSet() + PAUSED
        return when {
            WORK_IN_FLIGHT in failed && state.machines[STAGE].orEmpty().any { it.value.state in active } ->
                state.machines[STAGE].orEmpty().filterValues { it.state in active }.toSortedMap().entries.joinToString(", ") { "${it.key} ${it.value.state}" }
            OPERATIONS_IN_FLIGHT in failed && state.operations.any { it.op != SWAP } ->
                state.operations.filter { it.op != SWAP }.joinToString(", ") { "${it.op} for ${it.cause}" }
            JOB_LATE in failed -> "the job's report"
            // S5.6 T11: an ask for an act waits on its thread ruled — the Admin's answer, and the line he types where it has a ticket.
            THREAD_STATE in failed -> "the Admin's answer" +
                state.tickets.entries.firstOrNull { it.value.item == hold.id }?.let { " — $SUDO rule ${it.key} $DONE" }.orEmpty()
            else -> hold.until
        }
    }

    /** The stage [hold] is about: its message's, or the stage of the message its trigger answers; none for a seat's. */
    private fun stageOf(hold: kp.engine.OpenHold, state: State): String? =
        (state.delivered[hold.id] ?: state.delivered[hold.cause.orEmpty()])?.stage ?: state.pending[hold.id]?.stage

    fun stagesView(state: State = office.state): ViewOf {
        val rows = checkNotNull(reading(null, Reach.Live, state)).stages.map(::stageRow)
        return ViewOf(STAGES, state.seq, "stages · ${rows.size}", "no stage is live", rows)
    }

    /** S5.16 T2, T5: the view `seats` — the seats in use, each its line in `kp status`, with its stage and its transcript. */
    fun seatsView(state: State = office.state): ViewOf {
        val stages = seatStages()
        val failed = startsFailed()
        val rows = checkNotNull(reading(null, Reach.Live, state)).seats.map { seatRow(it, stages, failed) }
        return ViewOf(SEATS, state.seq, "seats · ${rows.size}", "no seat is in use", rows)
    }

    /**
     * S5.16 T6: the view `messages` — the newest [MESSAGES_SHOWN] messages of the log, newest last, each on one line: its time, id,
     * kind, sender, addressee, stage and subject, each written by [printable]. [before] — a message's id — gives the ones before it;
     * [match], those whose sender, addressee, kind or stage holds the text. `shown` says of how many, when not all are shown. Null
     * when [before] is no message on the log.
     */
    fun messagesView(state: State = office.state, before: String? = null, match: String? = null): ViewOf? {
        val all = lines().counted().map { it.entry }.filterIsInstance<Message>()
            .filter { match == null || listOfNotNull(it.from.value, it.to.value, it.kind, it.stage?.value).any { word -> match in word } }
        val ids = all.map { it.id.value }
        if (before != null && before !in ids) return null
        // KP S5.5 T13 (KB D-22): newest first — the newest shown, or those before [before], the newest of them first.
        val rows = (if (before == null) all else all.take(ids.indexOf(before))).takeLast(MESSAGES_SHOWN).asReversed().map(::messageRow)
        val name = listOfNotNull(MESSAGES, before?.let { "$BEFORE $it" }, match?.let { "$MATCH $it" }).joinToString(" ")
        val empty = when {
            match != null -> "no message matches ${printable(match)}"
            before != null -> "the log holds no message before ${printable(before)}"
            else -> "the log holds no message"
        }
        return ViewOf(name, state.seq, "messages · ${all.size}", empty, rows, shown = if (rows.size != all.size) rows.size.toLong() to all.size.toLong() else null)
    }

    /** S5.16 T6: a message's row — time, id, kind, sender → addressee, stage, subject; Enter opens it, `d` prints it. */
    private fun messageRow(message: Message): Row = Row(message.id.value,
        listOf(time(message.at.value), message.id.value, message.kind, "${message.from.value} → ${message.to.value}", message.stage?.value ?: "no stage", message.subject)
            .joinToString(" · ") { printable(it) },
        enter = listOf(VIEW, MESSAGE, message.id.value), prints = listOf(SHOW_WORD, message.id.value))

    /**
     * S5.16 T5: the view `plan` — each effort of the office's project, its phases and their stages with their state: a stage's state
     * is the log's, or for one the log holds no record of, `exited` when its effort's `tasks-overview.md` ticks it and `planned`
     * otherwise — the reading `plan.proposable` makes of the plans and the log (kp-facts `Plan`, `Waves`). A stage's row leads to its
     * status. An effort's line and a phase's are lines of the office's between rows, with no key. A plan that cannot be read is one
     * line saying so.
     */
    fun planView(state: State = office.state): ViewOf {
        val efforts = office.rules.ruleSet.pool.offices[office.name]?.project?.efforts.orEmpty().toSortedMap()
        val rows = ArrayList<Row>()
        var stages = 0
        for ((effort, folder) in efforts) {
            val dir = office.project.resolve(folder).normalize()
            val plan = runCatching { java.nio.file.Files.readAllLines(dir.resolve(PLAN_FILE)) }.getOrNull()
            if (plan == null) {
                rows += Row(null, "$effort · ${printable("$folder/$PLAN_FILE".removePrefix("./"))} cannot be read")
                continue
            }
            val overview = runCatching { java.nio.file.Files.readAllLines(dir.resolve(OVERVIEW_FILE)) }.getOrDefault(emptyList())
            val read = PlanRows.of(plan)
            rows += Row(null, "$effort · ${read.size} stages")
            read.groupBy { it.first }.forEach { (phase, of) ->
                val states = of.map { (_, local, title) ->
                    val stage = "$effort/P$phase/$local"
                    val held = state.machine(STAGE, stage)?.state ?: if (PlanRows.ticked(overview, local)) EXITED else PLANNED
                    Triple(stage, title, held)
                }
                rows += Row(null, "$effort/P$phase · ${states.count { it.third == EXITED }} of ${states.size} exited" +
                    // KP S5.9 T14: a phase handed over shows its state and what is left of its budgets.
                    ("$effort/P$phase".takeIf { kp.engine.handedOverOf(state, it) != null }?.let { " · " + phaseLine(it, state) } ?: ""))
                states.forEach { (stage, title, held) ->
                    rows += Row(stage, "   ${printable(stage)} · ${printable(title)} · $held", enter = listOf(RUN, STATUS, stage), prints = listOf(STATUS, stage))
                }
                stages += states.size
            }
        }
        return ViewOf(PLAN, state.seq, "plan · $stages stages", "the office reads no plan", rows)
    }

    /**
     * What `kp status` prints, as one reading (S4.4 T1; contracts.md §13 "For S4.4", Amendment 117): what [status] prints and
     * the board shows, from [state] — the one fold both read. Null when [filter] names nothing on the log.
     */
    fun reading(filter: String?, reach: Reach = Reach.Full, state: State = office.state): kp.board.Status? {
        val rules = office.rules
        val engine = Engine(rules.ruleSet)
        val stages = state.machines[STAGE].orEmpty().filterKeys { filter == null || it == filter || it.startsWith("$filter/") }
        val seats = state.machines[SEAT].orEmpty().filterKeys { filter == null || it == filter }
        if (filter != null && stages.isEmpty() && seats.isEmpty()) return null
        val inUse = PoolFacts.inUse(state).keys
        val stageEnded = stages.mapValues { (stage, _) -> engine.ended(state, stage) }
        val shownStages = stages.filter { (stage, machine) -> stage == filter || shown(reach, stageEnded.getValue(stage), machine) }
        val shownSeats = seats.filter { (seat, machine) -> seat == filter || shown(reach, seat !in inUse, machine) }
        val presence = state.presence(BORA) ?: rules.ruleSet.lifecycle.machines[PRESENCE]?.states?.keys?.firstOrNull() ?: "unknown"
        val inScope = { stage: String? -> filter == null || stage in stages }
        val slots = rules.ruleSet.pool.budgets.slots
        fun position(name: String, machine: MachineState, ended: Boolean) =
            kp.board.Position(name, machine.state, machine.since, state.counters[name].orEmpty().entries.map { it.key to it.value }, ended)
        return kp.board.Status(
            // S4.34 (Amendment 121): a built daemon kept — its commit, since when, what holds its swap — on the head, which the board shows too.
            head = "office ${office.name} · rules ${rules.hash.take(HASH)} · log at seq ${state.seq}" + kept(state)?.let { " · $it" }.orEmpty(),
            presence = presence,
            stages = shownStages.toSortedMap().map { (stage, machine) -> position(stage, machine, stageEnded.getValue(stage)) },
            seats = shownSeats.toSortedMap().map { (seat, machine) -> position(seat, machine, seat !in inUse) },
            leftOut = leftOut(stages.size - shownStages.size, seats.size - shownSeats.size),
            // S5.6 T8: what waits, as chains — the board reads them where it read "held"; the message waits of before are no line of their own.
            held = state.holds.values.filter { filter == null || it.id == filter || inScope(stageOf(it, state)) && stageOf(it, state) != null }.map { chain(it, state) },
            waiting = emptyList(),
            inFlight = state.operations.filter { inScope(state.delivered[it.cause]?.stage) }.map { "${it.op} for ${it.cause} since ${it.since}" },
            openTickets = engine.tickets(state).keys.sorted(),
            budgets = "${slots.total} slots · per subscription ${slots.perSubscription.entries.joinToString(", ") { "${it.key} ${it.value}" }}" +
                " · per office ${slots.perOffice.entries.joinToString(", ") { "${it.key} ${it.value}" }} · ${slots.stagesInFlightPerEffort} stages in flight per effort",
            reload = office.refusedReload?.let { refused ->
                listOf("reload refused at ${refused.at} — the rules ${rules.hash.take(HASH)} stay in force:") + refused.problems.map { "   $it" }
            }.orEmpty(),
            board = Boards.said(office),
            scheduled = if (filter == null || seats.isNotEmpty()) scheduled(state, filter) else emptyList(),
        )
    }

    /**
     * S4.34 (Amendment 121): a daemon built at a stage's exit and kept — the last `office.build` that ended `ok` ([keptBuildOf]), no
     * `office.swap` ended since, and the install still owed as `office.install_owed` reads it: its commit, the stage it was built at
     * the exit of, since when, and what holds its swap — the swap in flight, or the stages in an active state or `paused`, as the
     * swap's performer reads them, or none: the next exit asks it. Null when no daemon is kept, or the fact cannot be read.
     */
    private fun kept(state: State): String? {
        val counted = lines().counted().map { it.entry }
        val build = keptBuildOf(counted) ?: return null
        if (counted.filterIsInstance<kp.model.Op>().any { it.op == SWAP && it.phase != REQUESTED && it.seq.toLong() > build.seq }) return null
        if (world.observe(FactRef(INSTALL_OWED), null) != Datum.Bool(true)) return null
        val holding = office.rules.ruleSet.lifecycle.activeStates.toSet() + PAUSED
        val stages = state.machines[STAGE].orEmpty().filterValues { it.state in holding }.toSortedMap().map { (stage, machine) -> "$stage ${machine.state}" }
        val swap = state.operations.firstOrNull { it.op == SWAP }
        return "kept daemon ${build.sha.take(HASH)}, built at the exit of ${build.stage}, since ${build.at} — its swap " + when {
            swap != null -> "asked by ${swap.cause}, in flight since ${swap.since}"
            stages.isNotEmpty() -> "waits for " + stages.joinToString(", ")
            else -> "is asked at the next exit"
        }
    }

    /**
     * S4.6 (Amendment 119, KB D-5): each scheduled seat the office's pool names — [filter] alone, when it names one — one line, as
     * `kp status` prints it and the board shows it: live, with its job — the robot's wake it was given, or the mail it holds;
     * or not live, with what waits for it and why it is not started — nothing waits, no slot of the office or the subscription,
     * the day's cap of `POOL-23` reached, or else at the next watch. Read from the fold, the log and the facts a view asks.
     */
    private fun scheduled(state: State, filter: String?): List<String> = scheduledSeats(state, filter) + jobs(state, filter)

    /**
     * S5.3 T10 (contracts.md §9 "For S5.3", Amendment 124): each open job — of the seat [filter] names alone, when it names one —
     * one line, oldest first: its id, its seat, since when, the time it promises, and how often a start asked it again. None
     * when no job is open. Read from the fold.
     */
    private fun jobs(state: State, filter: String?): List<String> = state.jobs.values.filter { filter == null || it.seat == filter }.map { job ->
        "job ${job.id} of ${job.seat ?: "no seat"}: asked ${job.since}, promised by ${job.deadline ?: "no time — passed, or none named"}, asked again ${job.askedAgain} times"
    }

    private fun scheduledSeats(state: State, filter: String?): List<String> {
        val entry = office.rules.ruleSet.pool.offices[office.name]?.scheduled ?: return emptyList()
        val lines = lines().counted().map { it.entry }
        return entry.seats.filter { filter == null || it.seat == filter }.map { (seat, role) ->
            val log = kp.daemon.seats.ScheduledLog(lines, seat, role)
            val held = state.machine(SEAT, seat)
            val starting = held?.state == PROVISIONED && log.starting
            val live = held != null && held.state != RETIRED && held.state != PROVISIONED || starting
            val head = "scheduled seat $seat ($role): "
            if (live) return@map head + "live, ${held!!.state} since ${held.since} — " + job(lines, seat, role)
            // S4.33 (Amendment 120): the mail that waits is what pool.scheduled_owed reads — no retire among it.
            val waits = log.kept.map { "a wake of ${it.rule} (${it.mode}) since ${it.at}" } +
                kp.daemon.seats.PoolFacts.waitingMail(office.rules.ruleSet, state, seat).map { (id, kind) -> "$kind $id unread" }
            val not = head + "not live, ${held?.let { "${it.state} since ${it.since}" } ?: "never started"} — waits: " + waits.joinToString("; ").ifEmpty { "nothing" }
            not + "; not started: " + why(state, seat, waits.isEmpty())
        }
    }

    /**
     * Why a scheduled seat that is not live is not started, as the facts and the log say it, concluding nothing: nothing waits;
     * else each slot the facts read closed, and how many `session-report`s `POOL-23` sent for it in its window beside its cap —
     * the robot compares them, the view only shows both.
     */
    private fun why(state: State, seat: String, nothing: Boolean): String {
        if (nothing) return "nothing waits for it"
        val slots = listOf(OFFICE_DIMENSION, SUBSCRIPTION_DIMENSION).filter { dimension ->
            world.observe(kp.engine.FactRef(SLOT_OPEN, mapOf(DIMENSION to kp.engine.Datum.Text(dimension))), null) == kp.engine.Datum.Bool(false)
        }
        val closed = slots.takeIf { it.isNotEmpty() }?.let { "no slot open — ${it.joinToString(", ") { dimension -> "budget.slot_open($DIMENSION=$dimension) is false" }}" }
        val thresholds = office.rules.ruleSet.robots.values.firstOrNull { robot -> robot.rules.any { it.id == CAP_RULE } }?.thresholds.orEmpty()
        val window = (thresholds[WINDOW] as? kp.rules.Literal.Text)?.value?.let { kp.rules.duration(it) }?.toJavaDuration()
        val sent = window?.let { office.clock.now().minus(it) }?.let { since ->
            state.delivered.values.count { delivery ->
                delivery.kind == SESSION_REPORT && (delivery.args.fields[SEAT] as? kp.engine.Datum.Text)?.value == seat &&
                    !kp.model.utc(delivery.at).toInstant(java.time.ZoneOffset.UTC).isBefore(since)
            }
        }
        val starts = "$CAP_RULE's session-reports for it in ${written(thresholds[WINDOW])}: ${sent ?: "unknown"} of $STARTS ${written(thresholds[STARTS])}"
        return listOfNotNull(closed, starts).joinToString("; ")
    }

    /** S4.33 T7: a robot's threshold as its file writes it — `24h`, `12` — not as the loader holds it; `unknown` when it has none. */
    private fun written(value: kp.rules.Literal?): String = when (value) {
        is kp.rules.Literal.Text -> value.value
        is kp.rules.Literal.Number -> value.value.toPlainString()
        is kp.rules.Literal.Bool -> value.value.toString()
        kp.rules.Literal.Null, null -> "unknown"
    }

    /** A live scheduled seat's job: the last robot's wake it was given since it was started, else the last mail it was woken with. */
    private fun job(lines: List<kp.model.Envelope>, seat: String, role: String): String {
        val started = lines.indexOfLast { it is kp.model.Op && it.op == SEAT_START && it.phase == "requested" && (it.with?.get(SEAT) as? kotlinx.serialization.json.JsonPrimitive)?.content == seat }
        val since = lines.drop(started + 1)
        val wake = since.filterIsInstance<kp.model.Op>().lastOrNull { op ->
            op.op == WAKE && op.phase == "ok" && (op.result?.get(ROLE) as? kotlinx.serialization.json.JsonPrimitive)?.content == role
        }
        if (wake != null) return "its job: a wake of ${(wake.result?.get(RULE) as? kotlinx.serialization.json.JsonPrimitive)?.content} " +
            "(${(wake.result?.get(MODE) as? kotlinx.serialization.json.JsonPrimitive)?.content}) for ${wake.cause}"
        val woken = since.filterIsInstance<kp.model.Op>().lastOrNull { op ->
            op.op == WAKE && op.phase == "ok" && (op.with?.get(SEAT) as? kotlinx.serialization.json.JsonPrimitive)?.content == seat
        }
        return woken?.let { "its job: mail ${it.cause}" } ?: "no job given yet"
    }

    /**
     * Whether a stage or a seat is shown under [reach]: one that has not [ended] always; one that has, under [Reach.Full], or
     * under [Reach.Since] when the time the fold keeps for its present state is within that duration before now.
     */
    private fun shown(reach: Reach, ended: Boolean, machine: MachineState): Boolean = when (reach) {
        Reach.Full -> true
        Reach.Live -> !ended
        is Reach.Since -> !ended || !java.time.Instant.parse(machine.since).isBefore(office.clock.now().minus(reach.within.toJavaDuration()))
    }

    /** The line that counts the [stages] and [seats] left out as ended (Amendment 81), and names the flags that show them; none when none was. */
    private fun leftOut(stages: Int, seats: Int): String? {
        val parts = listOfNotNull(stages.takeIf { it > 0 }?.let { "stages $it" }, seats.takeIf { it > 0 }?.let { "seats $it" })
        return parts.takeIf { it.isNotEmpty() }?.let { "left out as ended: ${it.joinToString(" · ")} — kp status --full shows them, kp status --since <duration> those ended within it" }
    }

    private fun counters(position: kp.board.Position): String = position.counters.joinToString("") { " · ${it.first} ${it.second}" }

    /** The lines of the log by `seq`, and its messages by id. */
    class Index(lines: List<LogLine>) {
        val seq: Map<Long, Envelope> = lines.associate { it.entry.seq.toLong() to it.entry }
        private val messages: Map<String, Message> = lines.mapNotNull { it.entry as? Message }.associateBy { it.id.value }
        /** S5.4 T10: each job by its id — the first `job` record that names it: its seat, its cause, since when. */
        private val jobs: Map<String, kp.model.Job> = lines.mapNotNull { it.entry as? kp.model.Job }.groupBy { it.job }.mapValues { it.value.first() }
        fun job(id: String): kp.model.Job? = jobs[id]
        /** The tickets whose `notify.bora` was requested: its cause is `#<ticket>`. */
        private val notified: Set<String> = lines.mapNotNull { it.entry as? Op }.filter { it.op == NOTIFY_BORA && it.phase == REQUESTED }.map { it.cause }.toSet()
        fun message(id: String): Message? = messages[id]
        fun notified(ticket: Long): Boolean = "#$ticket" in notified
    }

    companion object {
        /** S5.16: the five kinds of view of this stage, in the office's order (Amendment 127), and the pages `kp view` asks. */
        const val INBOX = "inbox"
        const val STAGES = "stages"
        const val SEATS = "seats"
        const val MESSAGES = "messages"
        const val PLAN = "plan"
        /** S5.6 T8: the sixth kind, and the page of one hold (`kp view hold h-<seq>`, kb/contracts.md §2). */
        const val HOLDS = "holds"
        /** KP S5.5 T10, T7: the view `budgets`, and one budget's page. */
        const val BUDGETS = "budgets"
        /** KP S5.8 T13: the view of the settings, the eighth kind. */
        const val SETTINGS = "settings"
        private const val NO_GAUGE = "the rules name no gauge"
        private const val SHA_SHOWN = 12
        private const val PHASE_WORD = "phase"
        /** KP S5.9 T3: the state a phase no record moved is in; the end of an effort's first phase's id. */
        private const val OPEN_PHASE = "open"
        private const val FIRST_PHASE = "/P0"
        /** KP S5.9 T5: where a phase's budget's window ends. */
        private const val PHASE_ENDS = "ends with the phase"
        const val BUDGET = "budget"
        /** KP S6.7 T5: how a ticket marks a line to type that is not `kp`'s. */
        /** KP S6.7 T7: what the line of a whole check waited for reads on the log. */
        private const val WHOLE_RUN = "whole.run"
        private const val WHOLE_PURPOSE = "whole"
        private const val DISPATCH_OP = "workflow.dispatch"
        private const val RERUN_OP = "workflow.rerun"
        private const val OK_PHASE = "ok"
        private const val RUN_KEY = "run"
        private const val PURPOSE_KEY = "purpose"
        const val NOT_THE_OFFICES = "   (not the office's: it does not see what this does)"
        private const val NOTHING_SPENT = "no budget has been spent from yet"
        /** The page of one of them, KB's word (kb/contracts.md §2): the kind's name less its plural — written so, no kind's name is a literal here. */
        val HOLD_PAGE = HOLDS.removeSuffix("s")
        const val KEY_PREFIX = "h-"
        private const val NOTHING_HELD = "nothing waits"
        private const val KEPT_SOURCE = "kept"
        private const val MAILROOM = "mailroom"
        /** S5.6 T13: the line that prints a hold's page — a read, as `kp show` is. */
        // T15's rehearsal: `kp view` answers the board and the TUI with a frame, which the terminal prints nothing of — `kp show` prints the page.
        private const val SHOW_HOLD = "kp show"
        private const val WORK_IN_FLIGHT = "office.work_in_flight"
        private const val OPERATIONS_IN_FLIGHT = "office.operations_in_flight"
        private const val JOB_LATE = "job.late"
        private const val THREAD_STATE = "thread.state"
        private const val DONE = "done"
        const val ITEM = "item"
        const val MESSAGE = "message"
        const val BEFORE = "--before"
        const val MATCH = "--match"
        /** How many messages the view `messages` shows: the newest (kb/contracts.md §4). */
        const val MESSAGES_SHOWN = 200
        /** The words a row's `enter` and `prints` begin with (kb/contracts.md §4). */
        private const val VIEW = "view"
        private const val RUN = "run"
        private const val TRANSCRIPT = "transcript"
        private const val STATUS = "status"
        private const val SHOW_WORD = "show"
        private const val NOTHING_FOR_BORA = "nothing waits for Bora"
        private const val PLAN_FILE = "plan.md"
        private const val OVERVIEW_FILE = "tasks-overview.md"
        private const val EXITED = "exited"
        private const val PLANNED = "planned"
        /** S5.16 T4: how an inbox line and a message's line give their time: month, day, hour and minute. */
        private val SHORT: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm")
        /** S5.6 T12: how `kp show` gives a message's time: date, hour, minute and zone. */
        private val FULL: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm zzz")
        private val THREE = listOf("rolls", "live", "touches")
        /**
         * A report's parts (`status-report`), as its args name them and as `kp inbox` and `kp show` head them. S5.6 T10 (Amendment 130): it
         * only tells — what is going on, what the sender does next; `bora_now` is a part of a report written before, printed as it was.
         */
        val REPORT = listOf("doing_now" to "going on", "bora_now" to "Bora now (a report before S5.6)", "after_approval" to "next")
        const val DEFAULT = "default"
        /** S5.17 T7: the parts of a ruling-request's form, as its args name them (rules/message-kinds.yaml). */
        const val FORM_HAPPENED = "happened"
        const val FORM_WORK = "work"
        const val FORM_TYPE = "type"
        const val FORM_AFTER = "after"
        const val FORM_NOT = "not"
        const val FORM_CITATION = "citation"
        const val STAGE = "stage"
        const val SEAT = "seat"
        /** S4.6 (Amendment 119): what the scheduled seats' lines read. */
        const val RETIRED = "retired"
        const val PROVISIONED = "provisioned"
        const val SEAT_START = "seat.start"
        const val WAKE = "seat.wake"
        const val ROLE = "role"
        const val RULE = "rule"
        const val MODE = "mode"
        const val SLOT_OPEN = "budget.slot_open"
        const val DIMENSION = "dimension"
        const val OFFICE_DIMENSION = "office"
        const val SUBSCRIPTION_DIMENSION = "subscription"
        const val SESSION_REPORT = "session-report"
        /** The Pool Manager's rule that starts a scheduled seat, and its two thresholds: the day's cap and its window. */
        const val CAP_RULE = "POOL-23"
        const val STARTS = "scheduled_starts"
        /** S4.34 (Amendment 121): what the kept daemon's part of the head reads. */
        const val SWAP = "office.swap"
        const val PAUSED = "paused"
        const val INSTALL_OWED = "office.install_owed"
        const val WINDOW = "scheduled_window"
        const val PRESENCE = "presence"
        const val BORA = "bora"
        const val HASH = 12
        const val NOTIFY_BORA = "notify.bora"
        const val REQUESTED = "requested"
        /** S5.17 T3: an operation that ended failed, and what a seat's line says when its failed start gave no reason. */
        const val FAILED = "failed"
        const val NO_REASON = "no reason given"
        /** How each command that answers an item begins: Bora's answers count only under `sudo` (contracts.md §6). */
        const val SUDO = "sudo kp"
        /** The command that prints an item's message (Amendment 68): a read, not signed. */
        const val SHOW = "kp show"
        const val APPROVAL = "approval"
        const val DECLINE = "decline"
        const val RULING = "ruling"
        /** The outcome of Bora's ruling that wakes a seat whatever it has sent (S4.17's run, finding 4). */
        const val CLEARED = "cleared"
    }
}

/**
 * [text] as one line of `kp`'s output that a reader cannot take for more (contracts.md §6, Amendment 68): every character
 * of [UNPRINTED]'s categories — a control (C0, DEL, C1), a format mark (those that turn a line's direction among them),
 * a line or paragraph separator — written `\uXXXX`, and `\` as `\\`, so that no escape can be faked. [json] text is JSON
 * already — its `\` and C0 escaped — so its `\` is left as it is.
 */
internal fun printable(text: String, json: Boolean = false): String = buildString {
    for (c in text) when {
        c == BACKSLASH && !json -> append("\\\\")
        c.category in UNPRINTED -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
}

private const val BACKSLASH = '\\'

/**
 * How `kp status` begins its line of the operations in flight (contracts.md §6), written here once (S4.18 T7, #117): `just stop`
 * matches it in what `kp status` prints, and stops the service only when the line goes on with `none`.
 */
internal const val IN_FLIGHT = "operations in flight: "

/** The characters [printable] writes as escapes: none of them is shown as itself. */
private val UNPRINTED = setOf(CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)

/**
 * A seat's transcript, `<roots.seats>/_transcripts/<seat>.log`, as the driver writes it (contracts.md §10): one line per event,
 * `<time> <seat> <event>`. Only its tail is read.
 */
internal object Transcripts {
    /** How much of a transcript's end is read for its last line. */
    private const val TAIL = 65_536L

    /** The last [TAIL] bytes of [file] as text; null when there is no file. */
    private fun tail(file: java.nio.file.Path): String? = runCatching {
        java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
            val from = (raf.length() - TAIL).coerceAtLeast(0L)
            val bytes = ByteArray((raf.length() - from).toInt())
            raf.seek(from)
            raf.readFully(bytes)
            String(bytes, Charsets.UTF_8)
        }
    }.getOrNull()

    /** The time and the event of [file]'s last line that begins with a time; null when there is none, or no file. */
    fun last(file: java.nio.file.Path): Pair<java.time.Instant, String>? {
        val tail = tail(file) ?: return null
        for (line in tail.split('\n').asReversed()) {
            val parts = line.split(' ', limit = 3)
            val at = parts.firstOrNull()?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() } ?: continue
            return at to parts.getOrElse(2) { "" }
        }
        return null
    }

    /**
     * The agent's last message in [file] as one text: the `agent:` lines of its last run — each a chunk the driver wrote as it
     * came (kp-driver `Lines`), a usage update (`context:`) between them not ending it — joined, each `\\n` the driver wrote
     * for a line break one again. Null when the tail read holds no `agent:` line, or there is no file.
     */
    fun lastText(file: java.nio.file.Path): String? {
        val events = tail(file)?.split('\n')?.mapNotNull { line ->
            line.split(' ', limit = 3).takeIf { parts -> runCatching { java.time.Instant.parse(parts.first()) }.isSuccess }?.getOrNull(2)
        } ?: return null
        val last = events.withIndex().lastOrNull { it.value.startsWith(AGENT) }?.index ?: return null
        val chunks = ArrayList<String>()
        for (event in events.subList(0, last + 1).asReversed()) {
            if (event.startsWith(AGENT)) chunks += event.removePrefix(AGENT) else if (!event.startsWith(USAGE)) break
        }
        return chunks.asReversed().joinToString("").replace("\\r", "\r").replace("\\n", "\n")
    }

    /**
     * S5.16 T7: [file]'s whole lines — the last [tail] of them, or all when null — and the offset after the last whole line: where a
     * follower reads on from. A line the driver has not ended yet is none of them.
     */
    fun lines(file: java.nio.file.Path, tail: Int?): Pair<List<String>, Long> {
        val (all, end) = after(file, 0L)
        return (if (tail == null) all else all.takeLast(tail)) to end
    }

    /** S5.16 T7: the whole lines written to [file] after [offset], and the offset after the last of them. A transcript is only appended to (contracts.md §10). */
    fun after(file: java.nio.file.Path, offset: Long): Pair<List<String>, Long> = runCatching {
        java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
            val bytes = ByteArray((raf.length() - offset).toInt())
            raf.seek(offset)
            raf.readFully(bytes)
            if (NEWLINE !in bytes) return@use emptyList<String>() to offset
            val last = bytes.lastIndexOf(NEWLINE)
            String(bytes, 0, last, Charsets.UTF_8).split('\n') to offset + last + 1
        }
    }.getOrDefault(emptyList<String>() to offset)

    private const val NEWLINE = '\n'.code.toByte()

    /** How the driver begins a chunk of the agent's message, and a usage update. */
    private const val AGENT = "agent: "
    private const val USAGE = "context: "
}

/**
 * KP S5.10 T3, T8 (D-367, D-369; architecture.md §10.1, §10.6; contracts.md §6 "For S5.10", Amendment 137): what the Admin reads of his
 * Deputy — a delegation said in plain words before he signs it (`kp delegate <file> --dry`), those in force with their acts and
 * reversals and the ledger (`kp delegations`), the day's acts in his inbox. Read from the rule set and the folded state; it decides
 * nothing — whether an item is admitted is the engine's answer, the same the guard gets.
 */
internal class DeputyViews(private val office: Office, private val world: FactSource, private val time: (String) -> String) {
    /**
     * T3: `--dry` — the delegation [text] as the loader would take it with the set in force: refused, the loader's words and nothing
     * more; taken, what it admits in plain words — which kinds, from whom, about what — its words, its end and budget, and which of
     * the items open now it would have covered. Nothing is sent.
     */
    fun dry(text: String): List<String> {
        val id = idOf(text) ?: return listOf("the file names no id: 'id: <small letters, digits and dashes>' — nothing would be written")
        val name = "$DELEGATIONS$id.yaml"
        val rules = office.rules
        val loaded = Rules.load(rules.texts + (name to text))
        if (loaded is Loaded.Invalid) return listOf("the delegation $id would be refused, and nothing written:") + loaded.problems.map { "   $it" } +
            "nothing was sent: a dry delegation"
        val set = (loaded as Loaded.Valid).ruleSet
        val delegation = set.delegations.getValue(id)
        val engine = Engine(set)
        val state = office.state
        val open = Engine(rules.ruleSet).tickets(state).values.map { it.item }.distinct()
        val covered = open.filter { item -> engine.admits(state, id, item, facts(engine, state, item)) }
        return listOf(
            "delegation $id — ${if (id in rules.ruleSet.delegations) "signed again, it takes the place of the one in force" else "a new one"}",
            "it admits: " + words(delegation.pattern),
            "in the Admin's words: " + delegation.words.lines().first() + if ('\n' in delegation.words.trim()) " …" else "",
            "it ends: " + (delegation.ends?.let { "at $it" } ?: "never by itself — until you take it back (kp undelegate $id)"),
            "its budget: " + (delegation.budget?.let { "acts a day: ${it.units}, ${if (it.perSeat) "for each seat — the one it acts on, else the one that asks" else "in all"}" }
                ?: "none of its own — the Deputy's day budget"),
            "never: a kind reserved to you — " + set.kinds.values.filter { it.reserved == kp.rules.Reserved.YES }.joinToString(", ") { it.name },
            "items open now: ${open.size}; it would have covered " + if (covered.isEmpty()) "none" else "${covered.size}: " + covered.joinToString(", ") { item -> describe(state, item) },
            "nothing was sent: a dry delegation",
        )
    }

    /**
     * T3, T8: `kp delegations` — each delegation of the set in force with its words, its end, what is left of its budget today, its
     * acts and its reversals — one two reversals ended said so — then the ledger: every act and advice, what the Admin did after it.
     */
    fun delegations(): List<String> {
        val ruleSet = office.rules.ruleSet
        val state = office.state
        val engine = Engine(ruleSet)
        val standings = engine.standings(state, clock())
        val head = if (standings.isEmpty()) listOf("no delegation is in force: the Deputy acts on nothing — every item is yours")
            else standings.flatMap { standing ->
                val delegation = ruleSet.delegations.getValue(standing.id)
                listOf(
                    "${standing.id} · " + when {
                        standing.ended -> "ended by ${standing.reversals} reversals — sign it again to give it back"
                        !standing.inForce -> "its end has come (${delegation.ends})"
                        else -> "in force" + (delegation.ends?.let { " until $it" } ?: ", until you take it back")
                    } + " · left today: ${standing.left ?: "unknown"} · acts: ${standing.acts.size} · reversals: ${standing.reversals}",
                    "   ${delegation.words.lines().first()}",
                    "   it admits: ${words(delegation.pattern)}",
                )
            }
        val ledger = engine.ledger(state)
        return head + (if (ledger.isEmpty()) listOf("the ledger: no act and no advice yet") else listOf("the ledger:") + ledger.map { "   " + line(it, state) })
    }

    /** T8: the acts of the day — the company's day of [now] — each with the line that reverses it: a group of `kp inbox` that asks nothing. */
    fun actsOfTheDay(state: State, day: (String) -> String): List<Row> {
        val today = day(office.clock.now().toString())
        return Engine(office.rules.ruleSet).ledger(state).filter { it.acted && day(it.at) == today }.map { entry ->
            Row("act ${entry.id}", "${time(entry.at)} · act ${entry.id} · the Deputy, for you, under ${entry.delegation}: ${entry.did} re ${entry.item?.let { describe(state, it) } ?: "—"}" +
                (entry.answer?.let { " · reversed by $it" } ?: ""),
                under = if (entry.answer == null) listOf("   ${Views.SUDO} reverse ${entry.id} minor") else emptyList())
        }
    }

    private fun line(entry: LedgerEntry, state: State): String =
        "${time(entry.at)} · ${entry.id} · under ${entry.delegation} · " +
            (if (entry.acted) "acted: ${entry.did}" else "advised: ${entry.did}") +
            " · item ${entry.item?.let { describe(state, it) } ?: "—"}" +
            " · you: " + (entry.answer?.let { if (entry.acted) "reversed it ($it)" else "answered ($it)" } ?: if (entry.acted) "let it stand" else "not yet") +
            " · " + when (entry.agreed) { true -> "agreed"; false -> "not agreed"; null -> "silence is not agreement" }

    private fun describe(state: State, item: String): String =
        (state.delivered[item] ?: state.pending[item]?.let { null })?.let { "$item (${it.kind} from ${it.from}${it.stage?.let { stage -> ", $stage" }.orEmpty()})" } ?: item

    /** `now`, the company's zone and the repository of [item]'s stage, as the world supplies them. */
    private fun facts(engine: Engine, state: State, item: String): Facts =
        Facts(clock().refs.associateWith { clock()[it]!! } + engine.admitsNeeds(state, item).filter { it.name == REPOSITORY }.mapNotNull { need ->
            val stage = (need.params[STAGE] as? Need.Param.Known)?.value as? Datum.Text ?: return@mapNotNull null
            val ref = FactRef(REPOSITORY, mapOf(STAGE to stage))
            world.observe(ref, stage.value)?.let { ref to it }
        })

    private fun clock(): Facts = Facts(listOfNotNull(FactRef(NOW, emptyMap()) to Datum.Text(office.clock.now().toString()),
        office.rules.ruleSet.settings.company?.zone?.let { FactRef(ZONE, emptyMap()) to Datum.Text(it) }).toMap())

    companion object {
        /** The id a delegation's file gives itself: its line `id: <id>`. */
        fun idOf(text: String): String? = Regex("(?m)^id:\\s*['\"]?([a-z0-9][a-z0-9-]*)['\"]?\\s*$").find(text)?.groupValues?.get(1)

        /** A pattern in plain words: each requirement, joined by "and". */
        fun words(pattern: List<Requirement>): String = pattern.joinToString(", and ") { words(it) }

        private fun words(requirement: Requirement): String = when (requirement) {
            is Requirement.Item -> "${field(requirement.field)} ${comparison(requirement.comparison)}"
            is Requirement.Any -> "any of (" + requirement.items.joinToString("; ") { words(it) } + ")"
            is Requirement.Not -> "not (" + words(requirement.item) + ")"
            else -> requirement.toString()
        }

        private fun field(field: ItemField): String = when (field) {
            ItemField.KIND -> "items of the kind"
            ItemField.SEAT -> "asked by"
            ItemField.STAGE -> "about the stage"
            ItemField.PHASE -> "about a stage of the phase"
            ItemField.EFFORT -> "about a stage of the effort"
            ItemField.REPOSITORY -> "about a stage of the repository"
        }

        private fun comparison(comparison: Comparison?): String {
            comparison ?: return "(any)"
            val values = when (val value = comparison.value) {
                is Value.Constant -> listOf(text(value.literal))
                is Value.Items -> value.items.map { (it as? Value.Constant)?.literal?.let(::text) ?: "?" }
                else -> listOf("?")
            }
            return when (comparison.operator) {
                Operator.EQ -> values.single()
                Operator.NE -> "other than ${values.single()}"
                Operator.IN -> values.joinToString(" or ")
                else -> "${comparison.operator.key} ${values.joinToString()}"
            }
        }

        private fun text(literal: Literal): String = when (literal) {
            is Literal.Text -> literal.value
            is Literal.Number -> literal.value.toPlainString()
            is Literal.Bool -> literal.value.toString()
            Literal.Null -> "null"
        }

        private const val NOW = "now"
        private const val ZONE = "clock.zone"
        private const val REPOSITORY = "stage.repository"
        private const val STAGE = "stage"
    }
}
