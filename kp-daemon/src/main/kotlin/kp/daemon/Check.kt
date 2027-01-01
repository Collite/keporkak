package kp.daemon

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kp.engine.Datum
import kp.engine.Decision
import kp.engine.Engine
import kp.engine.FactRef
import kp.engine.Facts
import kp.engine.Move
import kp.engine.Outcome
import kp.engine.State
import kp.engine.Trigger
import kp.engine.UNKNOWN_FACT
import kp.engine.fold
import kp.engine.settled
import kp.log.LogLine
import kp.log.LogReader
import kp.log.Unparseable
import kp.log.counted
import kp.log.passedOver
import kp.model.BudgetRecord
import kp.model.Delivered
import kp.model.Envelope
import kp.model.Held
import kp.model.Message
import kp.model.OfficeId
import kp.model.Record
import kp.model.Refused
import kp.model.Rules
import kp.rules.SETTINGS_FILES
import kp.model.Transition
import kp.model.parseLine
import kp.model.plain
import kp.model.readEnvelope
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.walk

/**
 * `kp check <log…>` (contracts.md §6, Amendment 5; Amendment 122 §6, KP S5.2 T7): re-judges log files and prints every
 * difference. A daemon's log — its files merged in `seq` order — has each message fed back through the engine with the
 * facts its record says were observed, on the state folded from the recorded lines before it, under the rule set of the
 * `rules` record before it: read from git at the record's `commit`, in the checkout the rules in force were read from. A
 * record with no `commit` — every one written before S5.2 — leaves its messages to the rules in force, as before, and the
 * check counts them; a set git cannot give (a commit it does not hold, files that were not the commit's) is named, and its
 * messages are counted "not judged" — no difference. Where the outcome differs, the message's line is printed with both. A
 * `rules` record naming another rule set, judged under the rules in force, is announced first. A hand log
 * (`by: hand:…`) has no observed fact: it is judged for what needs none — the sender's role, the `args`, the addressee
 * against the kind's declaration, the caps and windows, the state the stage is in — and what it could not check is
 * listed; the check says in which state it leaves each stage. A hand log that starts in the middle of a stage is said
 * to: a line refused only for the state the stage was in before the log began is not checked, not a slip. A repeated
 * id is reported in either. The check reads the files and writes nothing.
 */
internal class Check(private val rules: InForceRules, private val office: String? = null) {
    private val engine = Engine(rules.ruleSet)
    private val out = ArrayList<String>()
    private var findings = 0

    /** What to print, and the code: 0 when every outcome is reproduced and nothing is wrong, 1 otherwise. */
    fun run(paths: List<Path>): Pair<List<String>, Int> {
        out += "rules in force: ${rules.hash.take(HASH)}"
        val files = paths.flatMap { path ->
            when {
                path.isDirectory() -> path.walk().filter { it.isRegularFile() && it.name.endsWith(".jsonl") }.sorted().toList()
                path.isRegularFile() -> listOf(path)
                else -> emptyList<Path>().also { finding("$path: no such file or folder") }
            }
        }.distinct()
        val read = files.associateWith(::read)
        repeatedIds(read.values.flatten())
        val (hand, daemon) = read.entries.partition { (_, lines) -> lines.isNotEmpty() && lines.all { (it.entry as? Message)?.by?.startsWith(HAND) == true } }
        if (daemon.any { it.value.isNotEmpty() }) daemonLog(daemon.flatMap { it.value }.sortedBy { it.entry.seq })
        hand.forEach { (file, lines) -> handLog(file, lines.sortedBy { it.entry.seq }) }
        if (files.isEmpty()) finding("no log file to check")
        return out to (if (findings == 0) 0 else 1)
    }

    private fun finding(line: String) {
        findings++
        out += line
    }

    /**
     * The file's lines that read as messages or records. What does not is reported by its place and why — never by its
     * text: a file named by mistake (a key, a token) is not printed back.
     */
    private fun read(file: Path): List<LogLine> {
        val texts = try {
            file.readLines()
        } catch (error: java.io.IOException) {
            return emptyList<LogLine>().also { finding("$file: cannot be read as UTF-8 text (${error.javaClass.simpleName})") }
        }
        return texts.mapIndexedNotNull { index, text ->
            runCatching { LogLine(file, index + 1, parseLine(text)) }.getOrElse { error ->
                // The JSON reader's own message quotes its input; kp-model's names what is missing.
                val why = (error.message ?: error.javaClass.simpleName).takeUnless { "JSON input" in it || (text.isNotBlank() && text.trim() in it) } ?: "not JSON"
                finding("$file:${index + 1}: not a message or record of contracts.md §2 ($why)")
                null
            }
        }
    }

    /** A message id used by more than one line (contracts.md §6: "reports a repeated id"). */
    private fun repeatedIds(lines: List<LogLine>) {
        val first = HashMap<String, LogLine>()
        lines.forEach { line ->
            val id = (line.entry as? Message)?.id?.value ?: return@forEach
            val earlier = first.putIfAbsent(id, line) ?: return@forEach
            val where = if (earlier.file == line.file) "line ${earlier.number}" else "${earlier.file}:${earlier.number}"
            finding("${line.file}:${line.number} $id: the id is used again — first on $where")
        }
    }

    // ---- a daemon's log

    /** The rule set a stretch of the log is judged under: its engine, or why it is not judged. */
    private sealed interface Stretch {
        /** Judged under the set at [commit] ([rules] its record). */
        class AtCommit(val engine: Engine, val rules: InForceRules) : Stretch
        /** No `commit` on its record, or before any record: judged under the rules in force, as before S5.2. */
        data object InForce : Stretch
        class NotJudged(val why: String) : Stretch
    }

    /** Each `rules` record's set, read once. */
    private val sets = HashMap<Pair<String, String>, Stretch>()

    private fun stretch(record: Rules): Stretch {
        val commit = record.commit ?: return Stretch.InForce
        val named = "rules ${record.hash.take(HASH)} at ${commit.take(HASH)}"
        if (record.dirty) return Stretch.NotJudged("$named were read with a rule file changed since that commit: git does not hold them")
        return sets.getOrPut(commit to record.hash) {
            val root = rules.root ?: return@getOrPut Stretch.NotJudged("$named: the rules in force were read from no checkout, and git is not asked")
            // KP S5.8 T1, T6: the product's files at the record's commit; the settings at the commits the record names for them — a
            // judgement replayed sees the positions of its own time, not today's.
            val product = record.files.keys.filterNot { it in SETTINGS_FILES }
            val settings = RuleFiles(root, office).settingsAt(record.settings)
            val texts = textsAt(root, commit, product)?.let { it + settings }
                ?: return@getOrPut Stretch.NotJudged("$named: $root holds no such commit, or not its files")
            if (record.files.keys.filter { it in SETTINGS_FILES }.toSet() != settings.keys)
                return@getOrPut Stretch.NotJudged("$named: the settings it names (${record.settings.keys.joinToString()}) cannot be read at their commits here")
            val (set, loaded) = InForceRules.of(texts)
            when {
                set == null -> Stretch.NotJudged("$named do not load: ${loaded.problems.firstOrNull()}")
                set.hash != record.hash -> Stretch.NotJudged("$named: the files of that commit hash to ${set.hash.take(HASH)}, not to the record's")
                else -> Stretch.AtCommit(if (set.hash == rules.hash) engine else Engine(set.ruleSet), set)
            }
        }
    }

    private fun daemonLog(all: List<LogLine>) {
        // A record with no commit is judged under the rules in force: a set other than theirs is said first, as before S5.2.
        all.mapNotNull { it.entry as? Rules }.filter { it.commit == null }.map { it.hash }.distinct().filter { it != rules.hash }.forEach { hash ->
            out += "the log was written under rules ${hash.take(HASH)}, not those in force: a difference may come from that"
        }
        // A voided judgement's lines but its first count for nothing (contracts.md §2.2, §3): they are not re-judged, and no
        // record among them is taken for what happened to a message — the judgement that carried its first line again says that.
        val lines = all.counted()
        (all.size - lines.size).takeIf { it > 0 }?.let { skipped ->
            out += "$skipped voided line${if (skipped == 1) "" else "s"} skipped: a start voided the judgement they were in, and they count for nothing"
        }
        var state = State()
        var judged = 0
        var differ = 0
        val notJudged = ArrayList<String>()
        // The set each message is judged under (KP S5.2 T7): that of the last `rules` record before it.
        var stretch: Stretch = Stretch.InForce
        val inForce = ArrayList<String>()
        val unjudged = LinkedHashMap<String, Int>()
        lines.forEachIndexed { index, line ->
            (line.entry as? Rules)?.let { record -> stretch = stretch(record).also { if (it is Stretch.NotJudged) unjudged.putIfAbsent(it.why, 0) } }
            val message = line.entry as? Message
            val under = stretch
            if (message != null && !message.by.startsWith(HAND) && under is Stretch.NotJudged) {
                unjudged[under.why] = unjudged.getValue(under.why) + 1
            } else if (message != null && !message.by.startsWith(HAND)) {
                val judging = (under as? Stretch.AtCommit)?.engine ?: engine.also { inForce += message.id.value }
                val record = lines.drop(index + 1).firstOrNull { (it.entry as? Record)?.let(::about) == message.id.value }?.entry
                when {
                    record == null -> notJudged += "${line.file}:${line.number} ${message.id.value}: no record says what happened to it"
                    // KP S5.6 T1: a message its rule kept back (a `wait:`, the engine's HOLD) is re-judged as any other; a robot's hold is not.
                    record is Held && record.source != WAIT -> notJudged += "${line.file}:${line.number} ${message.id.value}: held by ${record.by} — a robot's hold is not re-judged"
                    else -> {
                        judged++
                        val recorded = recorded(record, lines.drop(lines.indexOfFirst { it.entry === record } + 1))
                        val rejudged = rejudged(judge(judging, state, message, (record.json[OBSERVED] as? JsonObject)), message)
                        if (recorded != rejudged) {
                            differ++
                            finding("${line.file}:${line.number} ${message.id.value} ${message.kind}: recorded $recorded; re-judged $rejudged")
                        }
                    }
                }
            } else if (message != null) {
                finding("${line.file}:${line.number} ${message.id.value}: a hand-recorded line among the daemon's")
            }
            // Each line as written: a message inside a judgement is judged on what the lines before it in that judgement did.
            state = fold(listOf(line.entry), state).settled()
        }
        out += "$judged message${if (judged == 1) "" else "s"} re-judged: " + if (differ == 0) "every recorded outcome is reproduced" else "$differ differ${if (differ == 1) "s" else ""}"
        // Said with no count compared (the daemon decides nothing, build-support/decides-nothing.yaml): a count is only printed.
        val commits = lines.mapNotNull { (it.entry as? Rules)?.commit }
        if (inForce.isNotEmpty()) out += "messages judged under the rules in force, " +
            (if (commits.isEmpty()) "the log's rules records naming no commit" else "no rules record before them naming a commit") + ": ${inForce.size}"
        unjudged.forEach { (why, count) -> out += "not judged: $why — messages: $count" }
        notJudged.forEach { out += "not re-judged: $it" }
        out += "not re-judged: the results of operations and the expiries — their records carry no observed facts"
    }

    /** The message fed back through the engine with the facts its record observed; a fact it did not observe is unknown. */
    private fun judge(engine: Engine, state: State, message: Message, observed: JsonObject?): Decision {
        val trigger = Trigger.Arrival(message)
        val recorded = observed.orEmpty().mapValues { Datum.of(plain(it.value.toString())) }.filterValues { it != UNKNOWN_FACT }
        return engine.judge(state, trigger, Facts.collect(engine.needs(state, trigger)) { ref: FactRef -> recorded[ref.toString()] })
    }

    /** What the record and the transitions written right after it say happened to the message. */
    private fun recorded(record: Envelope, after: List<LogLine>): String = when (record) {
        is Refused -> refusal(record.rule, record.requirement, record.failed?.let { Datum.of(plain(it.toString())) })
        is Delivered -> {
            val moves = after.map { it.entry }.takeWhile { it is Transition && it.cause == record.id }.map { it as Transition }
                .map { move(it.machine, it.subject, it.from, it.to, it.rule, it.counted.orEmpty().mapValues { (_, value) -> value.toLong() }) }
            // KP S5.5 T2: the budgets the judgement spent, written after its transitions — a robot's rule's are not re-judged.
            val budgets = after.map { it.entry }.takeWhile { (it is Transition || it is BudgetRecord) && (it as? Transition)?.cause ?: (it as BudgetRecord).cause == record.id }
                .filterIsInstance<BudgetRecord>().filterNot { it.rule in robotRules }
                .map { budget(it.budget, it.subject, it.spent, it.moved, it.left, it.ceiling, it.light, it.day) }
            delivery(record.rule, moves, record.deliveryClass, record.ticket != null, record.deadline?.value, record.answers, record.counted.orEmpty().mapValues { it.value.toLong() }, budgets)
        }
        // KP S5.6 T1: what a judgement that came to HOLD wrote — the rule and the requirement that keep the message back.
        is Held -> "held ${record.rule}: ${record.requirement}"
        else -> "${(record as Record).event}"
    }

    private fun rejudged(decision: Decision, message: Message): String = when (decision.outcome) {
        // S5.6 T2: a seat's message its rule keeps back is refused, and nothing of it waits.
        Outcome.HOLD if message.by.startsWith(SEAT) -> refusal(decision.rule, decision.requirement, decision.failed)
        Outcome.REFUSE -> refusal(decision.rule, decision.requirement, decision.failed)
        Outcome.DELIVER -> delivery(decision.rule, decision.moves.map(::move), decision.messageClass?.name, decision.waitsForBora, decision.deadline, decision.answers, decision.counted,
            decision.budgets.map { budget(it.budget, it.subject, it.spent, it.moved, it.left, it.ceiling, it.light, it.day) })
        // S5.4 T5, S5.6 T1: kept back by its rule's `wait:` — its `held` record names the rule and the requirement.
        Outcome.HOLD -> "held ${decision.rule}: ${decision.requirement}"
        Outcome.FIRE, Outcome.NOTHING -> decision.outcome.name.lowercase()
    }

    private fun refusal(rule: String?, requirement: String?, failed: Datum?): String =
        "refused $rule: $requirement" + (failed?.let { " · failed ${it.json()}" } ?: "")

    private fun delivery(
        rule: String?, moves: List<String>, messageClass: String?, ticket: Boolean, deadline: String?, answers: String?, counted: Map<String, Long>,
        budgets: List<String> = emptyList(),
    ): String =
        listOfNotNull("delivered" + (rule?.let { " $it" } ?: ""), moves.takeIf { it.isNotEmpty() }?.joinToString(", "), "class $messageClass",
            "ticket".takeIf { ticket }, deadline?.let { "deadline $it" }, answers?.let { "answers $it" },
            counted.takeIf { it.isNotEmpty() }?.toSortedMap()?.entries?.joinToString(" ", "counted ") { "${it.key}=${it.value}" },
            budgets.takeIf { it.isNotEmpty() }?.joinToString(", ")).joinToString(" · ")

    /** KP S5.5 T2: a budget record as the check compares it — what was spent or moved, what is left of what ceiling, the light, the day. */
    private fun budget(name: String, subject: String, spent: Long, moved: Long, left: Long?, ceiling: Long?, light: Boolean, day: String) =
        "budget $name $subject spent $spent moved $moved left ${left ?: "-"} of ${ceiling ?: "-"}" + (if (light) " light" else "") + " on $day"

    /** KP S5.5 T2: the robots' rules, whose budget records a check does not re-judge. */
    private val robotRules: Set<String> by lazy { rules.ruleSet.robots.values.flatMap { robot -> robot.rules.map { it.id } }.toSet() }

    private fun move(move: Move) = move(move.machine, move.subject, move.from, move.to, move.rule, move.counted)

    private fun move(machine: String, subject: String, from: String, to: String, rule: String?, counted: Map<String, Long>) =
        "$machine $subject $from→$to" + (rule?.let { " by $it" } ?: "") + counted.toSortedMap().entries.joinToString("") { " ${it.key}=${it.value}" }

    /** The message a `delivered`, `refused` or `held` record is about. */
    private fun about(record: Record): String? = when (record) {
        is Delivered -> record.id
        is Refused -> record.id
        is Held -> record.id
        else -> null
    }

    // ---- a hand log

    /**
     * A hand log, on its own: each message judged with no fact but the time it was recorded at. What the engine cannot
     * decide without an observed fact — a requirement that reads one, or a signature, which a hand-carried line does not
     * have — is not checked, and moves nothing. What it decides is applied as the mailroom would record it, so the next
     * line is judged in the state the last one left. A stage the log has not moved, whose line is refused for the state
     * it is in, began before the log (D-55): its state is not known, and no line is a slip for it — the log says so once.
     */
    private fun handLog(file: Path, lines: List<LogLine>) {
        // A first, silent reading finds the stages the log began in the middle of; the second says so from their first line.
        val began = handLog(lines, emptySet(), say = {}, slip = {})
        handLog(lines, began, say = { out += it }, slip = ::finding)
    }

    /** One reading of a hand log, knowing the stages it [began] in the middle of; what it finds of them, returned. */
    private fun handLog(lines: List<LogLine>, began: Set<String>, say: (String) -> Unit, slip: (String) -> Unit): Set<String> {
        var state = State()
        var seq = 0L
        val unread = sortedSetOf<String>()
        var unsigned = false
        val stages = LinkedHashSet<String>()
        // The stages a delivered line of this log moved, and those it began in the middle of.
        val moved = HashSet<String>()
        val middle = LinkedHashSet<String>()
        fun take(entry: JsonObject) {
            state = fold(listOf(readEnvelope(JsonObject(entry + (SEQ to JsonPrimitive(++seq))))), state).settled()
        }
        fun position(stage: String) = if (stage in middle && stage !in moved) "the state of $stage is not known" else "$stage is ${stageOf(state, stage)}"
        lines.forEach { line ->
            val message = line.entry as? Message ?: return@forEach
            message.stage?.value?.let { stage ->
                stages += stage
                if (stage in began && stage !in moved && middle.add(stage)) say("${line.file}: starts in the middle of $stage: the state it was in before line ${line.number} is not known")
            }
            val renumbered = readEnvelope(JsonObject(message.json + (SEQ to JsonPrimitive(seq + 1)))) as Message
            val trigger = Trigger.Arrival(renumbered)
            val decision = engine.judge(state, trigger, Facts.collect(engine.needs(state, trigger)) { ref -> if (ref.name == NOW) Datum.Text(message.at.value) else null })
            val where = "${line.file}:${line.number} ${message.id.value} ${message.kind}"
            take(renumbered.json)
            when (decision.outcome) {
                Outcome.DELIVER -> {
                    say("$where: delivered" + (decision.rule?.let { " $it" } ?: "") + decision.moves.joinToString("") { " · ${it.machine} ${it.subject} ${it.from}→${it.to}" })
                    take(record(message, "delivered", TO to JsonPrimitive(message.to.value).let { kotlinx.serialization.json.JsonArray(listOf(it)) },
                        CLASS to JsonPrimitive(decision.messageClass?.name ?: "A"), RULE to decision.rule?.let(::JsonPrimitive),
                        ANSWERS to decision.answers?.let(::JsonPrimitive), DEADLINE to decision.deadline?.let(::JsonPrimitive)))
                    decision.moves.filter { it.machine == STAGE_MACHINE }.forEach { moved += it.subject }
                    decision.moves.forEach { move ->
                        take(record(message, "transition", MACHINE to JsonPrimitive(move.machine), SUBJECT to JsonPrimitive(move.subject), FROM to JsonPrimitive(move.from),
                            TO to JsonPrimitive(move.to), RULE to JsonPrimitive(move.rule), CAUSE to JsonPrimitive(message.id.value),
                            COUNTED to move.counted.takeIf { it.isNotEmpty() }?.let { counted -> JsonObject(counted.mapValues { JsonPrimitive(it.value) }) }))
                    }
                }
                Outcome.REFUSE -> {
                    val failed = decision.failed as? Datum.Fields
                    val facts = failed?.let(::factsIn).orEmpty().ifEmpty { if (failed?.fields?.containsKey(HOLDS) == true) decision.unsupplied.map { it.name } else emptyList() }
                    when {
                        failed?.fields?.containsKey(SIGNED) == true -> {
                            unsigned = true
                            say("$where: not checked — it needs a signature, which a hand-carried line does not have")
                        }
                        facts.any { name -> decision.unsupplied.any { it.name == name } } -> {
                            unread += facts
                            say("$where: not checked — it reads ${facts.distinct().joinToString(", ")}, which a hand log does not record" +
                                (message.stage?.value?.let { "; " + position(it) } ?: ""))
                        }
                        else -> {
                            val stage = message.stage?.value?.takeIf { rules.ruleSet.kinds[message.kind]?.fires == decision.requirement }
                            if (stage != null && stage !in moved) {
                                if (middle.add(stage)) say("${line.file}: starts in the middle of $stage: the state it was in before line ${line.number} is not known")
                                say("$where: not checked — the state of $stage is not known (${decision.requirement})")
                                return@forEach
                            }
                            slip("$where: refused — ${decision.requirement}" + (stage?.let { " — " + position(it) } ?: ""))
                            take(record(message, "refused", RULE to JsonPrimitive(decision.rule ?: message.kind), REQUIREMENT to JsonPrimitive(decision.requirement ?: "")))
                        }
                    }
                }
                // S5.4 T5: a message kept back by a `wait:` is said so, with the rule and the requirement.
                Outcome.HOLD -> say("$where: held by ${decision.rule}: ${decision.requirement}")
                Outcome.FIRE, Outcome.NOTHING -> say("$where: ${decision.outcome.name.lowercase()}")
            }
        }
        stages.forEach { stage -> say(if (stage in middle && stage !in moved) "$stage is left in a state the log does not show" else "$stage is left in ${stageOf(state, stage)}") }
        if (unread.isNotEmpty()) say("not checked, a hand log records no observed fact: ${unread.joinToString(", ")}")
        if (unsigned) say("not checked: signatures — a hand-carried line has none")
        return middle
    }

    private fun stageOf(state: State, stage: String): String = state.stage(stage) ?: rules.ruleSet.lifecycle.stage.states.keys.first()

    /** The facts a requirement in its file form reads: every `fact:` in it, at any depth. */
    private fun factsIn(datum: Datum): List<String> = when (datum) {
        is Datum.Fields -> datum.fields.flatMap { (key, value) -> if (key == FACT && value is Datum.Text) listOf(value.value) else factsIn(value) }
        is Datum.Items -> datum.items.flatMap(::factsIn)
        else -> emptyList()
    }

    /** A record about [message], as the mailroom would write it, with its `seq` still to be given. */
    private fun record(message: Message, event: String, vararg fields: Pair<String, JsonElement?>): JsonObject = buildJsonObject {
        put("v", JsonPrimitive(1))
        put("at", JsonPrimitive(message.at.value))
        put("event", JsonPrimitive(event))
        if (event != "transition") put("id", JsonPrimitive(message.id.value))
        fields.forEach { (key, value) -> if (value != null) put(key, value) }
    }

    private companion object {
        const val HASH = 12
        const val STAGE_MACHINE = "stage"
        const val HAND = "hand:"
        const val NOW = "now"
        const val OBSERVED = "observed"
        const val SEQ = "seq"
        const val FACT = "fact"
        const val HOLDS = "holds"
        const val SIGNED = "signed"
        const val TO = "to"
        const val CLASS = "class"
        const val RULE = "rule"
        const val ANSWERS = "answers"
        const val DEADLINE = "deadline"
        const val MACHINE = "machine"
        const val SUBJECT = "subject"
        const val FROM = "from"
        const val CAUSE = "cause"
        const val COUNTED = "counted"
        const val REQUIREMENT = "requirement"
    }
}

/**
 * `kp-daemon fold --check <project>` (Amendment 122 §2.2, §6; KP S5.2 T4): folds [office]'s log of the project checkout as a
 * start would — every stage file and the office's — with no socket, no seat and no write. It prints the last `seq`, the rules
 * in force (the last `rules` record's hash) and what it passed over, and ends 0; on the first line it cannot read it prints
 * the line's place and why, and ends 1. What `kp swap-back` asks of the kept daemon before it swaps (S5.8), and what a
 * person asks after a hand edit of a log. It is tried on a copy of a log: it opens the files for reading only.
 */
internal object FoldCheck {
    fun run(project: Path, office: String, out: (String) -> Unit): Int {
        val read = LogReader(project, OfficeId(office)).read()
        // A line that does not read comes first, before a gap or a repeat the reader found around it.
        (read.problems.firstOrNull { it is Unparseable } ?: read.problems.firstOrNull())?.let { problem ->
            out("fold --check: $problem")
            return 1
        }
        if (read.lines.isEmpty()) {
            out("fold --check: ${project.resolve("mail")} holds no line of office $office")
            return 1
        }
        val state = fold(read.lines.map { it.entry })
        out("last seq ${state.seq}")
        out("rules ${state.rules?.take(HASH_SHOWN) ?: "none: no rules record"}")
        out(read.passedOver.toString())
        return 0
    }

    private const val HASH_SHOWN = 12
}

/** KP S5.6 T1: the `source` of a `held` record a judgement wrote when it came to HOLD (architecture.md §10.2, source 1). */
private const val WAIT = "wait"
/** The `by` of a seat's own message (contracts.md §2.1). */
private const val SEAT = "seat:"
