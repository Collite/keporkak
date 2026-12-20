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
) : Commands {
    private val views = Views(office, world, transcripts)

    override fun run(request: Request, peer: Peer, out: Out): Int {
        if (peer.root) office.acted()
        val args = request.args
        return when (request.cmd) {
            "inbox" -> inbox(args, out)
            SHOW -> if (args.size != 1) usage(out, "kp show <ticket | message id>")
                else views.show(args.single())?.let { print(out, it) }
                    ?: NOT_FOUND.also { out.line("kp: the log holds no message for ${printable(args.single())} — kp inbox --all lists the tickets") }
            "seen" -> seen(args, peer, out)
            "status" -> status(args, out)
            "help" -> print(out, HELP)
            "check" -> if (args.isEmpty()) usage(out, "kp check <log…>") else Check(office.rules).run(args.map { java.nio.file.Path.of(it) }).let { (lines, code) -> code.also { lines.forEach(out::line) } }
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
        print(out, views.inbox(ALL in args, state))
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
        val HELP = listOf(
            "kp inbox [--all] [--follow]        what waits for Bora, by ticket, and the commands that answer it",
            "kp show <ticket | message id>      the message the log holds: head, subject, body, pointers, args",
            "kp status [effort | stage | seat] [--full | --since <duration>]",
            "                                   what is live: stages and seats not ended, held items, budgets",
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
