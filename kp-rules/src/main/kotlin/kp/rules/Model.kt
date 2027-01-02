package kp.rules

import java.math.BigDecimal
import kotlin.time.Duration

/** The rule set: the four rules files, the robots, the pool files and the personas' modes, typed and checked. */
class RuleSet internal constructor(
    val lifecycle: Lifecycle,
    val kinds: Map<String, Kind>,
    val engagement: Engagement,
    val vocabulary: Vocabulary,
    /** By file name (`deputy.yaml`), in the order the files state — the lowest `order:` first (contracts.md §8, Amendment 45). */
    val robots: Map<String, Robot>,
    val pool: Pool,
    /** The modes a role's persona declares (`agents/<role>/AGENT.md`); a robot's `wake:` names one of its own. */
    val personaModes: Map<String, Set<String>>,
    /**
     * KP S5.8 T1 (architecture.md §10.1; contracts.md §3 "For S5.8", Amendment 132): the company's settings and the project's — the
     * two roots beside the product's rule files — as the commit of the last settings write holds them; none before the first.
     */
    val settings: Settings = Settings.NONE,
    /**
     * KP S5.10 T1 (D-430, D-432; architecture.md §10.6; contracts.md §3 "For S5.10", Amendment 137): the delegations the company's
     * settings hold, by id — each a file read at the commit of the last settings write, as the settings are. None before the first.
     */
    val delegations: Map<String, Delegation> = emptyMap(),
)

/**
 * KP S5.10 T1 (D-367, D-370, D-382, D-430): one delegation — the Admin's instruction to the Deputy. [id] the file's name; [words] his
 * own words, which the Deputy's seat reads and which can only narrow; [pattern] what it covers, requirements of the form `{item: …}`
 * (and `any`, `not`) over the item's observed fields alone, all of which must hold; [ends] the end he gave — an instant, or a date at
 * whose start in the company's zone it ends — none: it stands until he takes it back; [budget] its own, none: the Deputy's day budget.
 */
data class Delegation(val id: String, val words: String, val pattern: List<Requirement>, val ends: String? = null, val budget: DelegationBudget? = null)

/**
 * KP S5.10 T7: a delegation's own budget — [units] acts a day, for each seat ([perSeat]) — the seat an act names, else the one that
 * asked its item — or for all of them together.
 */
data class DelegationBudget(val units: Int, val perSeat: Boolean)

/**
 * KP S5.10 T2 (D-367, D-369, D-433): a kind's `reserved` mark — what the Admin sends says whether only his own signature may send it.
 * [PER_REPOSITORY]: reserved, but for the repositories the company's settings name for it (`admin-merge`, D-379, D-462).
 */
enum class Reserved(val key: String) { NO("false"), YES("true"), PER_REPOSITORY("per-repository") }

/**
 * KP S5.10 T1 (D-382, D-430): the observed fields of an item a delegation's pattern may read, `{item: <field>}` — its kind, the effort,
 * phase and stage it is about, the stage's repository, and the seat that asks. Nothing of its text: the words of an item are no field.
 */
enum class ItemField(val key: String) { KIND("kind"), EFFORT("effort"), PHASE("phase"), STAGE("stage"), REPOSITORY("repository"), SEAT("seat") }

/** The parties that are not seats (contracts.md §1): a `to:` may name one, and none of them is a seat. */
val PARTIES: Set<String> = setOf("bora", "daemon", "mailroom", "ledger", "board")

// rules/stage-lifecycle.yaml (contracts.md §4.1)

enum class Event(val key: String) { MESSAGE("message"), OP_RESULT("op-result"), EXPIRY("expiry"), FACT("fact") }

data class State(val name: String, val description: String?, val terminal: Boolean, val boraGate: Boolean, val overlay: Boolean)

data class Transition(
    val id: String,
    val from: String,
    val to: String,
    /** Absent only for `on: fact`, which names no sender. */
    val kind: String?,
    val on: Event,
    val guard: String?,
    val require: List<Requirement>,
    val effects: List<Effect>,
)

data class Machine(val name: String, val states: Map<String, State>, val transitions: List<Transition>)

enum class Scope(val key: String) { STAGE("stage"), SEAT("seat"), EFFORT("effort") }

data class Counter(val name: String, val scope: Scope)

/** The stage lifecycle and its companion machines (found_item, flag_thread, seat, phase, presence). */
data class Lifecycle(
    val stage: Machine,
    val companions: Map<String, Machine>,
    val activeStates: List<String>,
    val counters: Map<String, Counter>,
) {
    val machines: Map<String, Machine> get() = mapOf(stage.name to stage) + companions
}

// rules/message-kinds.yaml (contracts.md §4.2)

/** KP S5.9 T5: [PHASE] is a phase's budget's window only — from its hand-over to its exit; no kind's window is a phase. */
enum class Window(val key: String) { STAGE("stage"), DAY("day"), RETURN("return"), SESSION("session"), PHASE("phase") }

sealed interface Destination {
    /** One or more roles or parties (`teamlead | pool`). */
    data class Parties(val names: List<String>) : Destination
    /** `to: {re: from}` — the asker. */
    data class Reply(val field: ReplyField) : Destination
    /** `to: a seat` — any seat, named by the message's args. */
    data object AnySeat : Destination
    /** S5.4 T3 (D-350): `to: {manager: from}` — the sender's manager, [managerOf]; no kind on master is so addressed. */
    data object Manager : Destination
}

enum class ArgType(val key: String) { STRING("string"), ARRAY("array"), OBJECT("object"), BOOLEAN("boolean"), INTEGER("integer"), NUMBER("number") }

data class ArgSpec(val type: ArgType?, val enum: List<Literal>?, val required: Boolean, val items: ArgSpec?, val requiredFields: List<String>)

data class ClassCase(val condition: Requirement, val messageClass: MessageClass)

data class ClassRule(val default: MessageClass, val cases: List<ClassCase>)

data class Kind(
    val name: String,
    val from: List<String>,
    val to: Destination,
    val cc: List<String>,
    val fires: String?,
    val guard: String?,
    /** The prose of who answers, with its conditions ("if FIX FIRST", "optional"). */
    val reply: String?,
    /** The kinds that answer this one (contracts.md §4.2): a delivery of one that names a waiting message of this kind in `re` answers it. */
    val replies: List<String>,
    val note: String?,
    /** The prose companion of [expiry]. */
    val onExpiry: String?,
    val args: Map<String, ArgSpec>,
    val classRule: ClassRule,
    /** `null`: the engagement's default applies. */
    val maxFires: Int?,
    val window: Window,
    val deadline: Duration?,
    val expiry: List<Effect>,
    val require: List<Requirement>,
    /** The roles of [cc] whose copy wakes no seat (contracts.md §2.2, Amendment 61): unread mail, read at the seat's next wake. */
    val quiet: List<String> = emptyList(),
    /** `opens: {job: …}` (contracts.md §4.2, §9 "For S5.3", Amendment 124): its delivery asks the addressed seat a job; null, none. */
    val opens: Opens? = null,
    /**
     * S5.17 T6 (P5 retro item 14): `max_fires_by_robots` — the cap of a robot's sends of the kind in its window, counted among the
     * robots' sends alone; the others' are counted among their own against [maxFires]. Null: a robot's send shares [maxFires].
     */
    val maxFiresByRobots: Int? = null,
    /**
     * S5.4 T12 (D-483): `max_fires_in_reply_to` — by the kind a message of this one replies to (its `re`), the cap of those in its
     * window, counted among them alone; the others are counted among themselves against [maxFires]. `re-verdict`'s confirmations
     * after a `master-taken` are counted apart from its fix rounds' re-verdicts. Empty: every message shares [maxFires].
     */
    val maxFiresInReplyTo: Map<String, Int> = emptyMap(),
    /** KP S5.5 T3, T6, T8: `effects` — what its delivery does to a budget: `spend`, `move`, `reset`. Empty: nothing. */
    val effects: List<Effect> = emptyList(),
    /** KP S5.8 T5: `max_fires: {gauge: <name>}` — the cap read through the gauge; [maxFires] is then null. */
    val maxFiresGauge: String? = null,
    /** KP S5.10 T2: `reserved` — said by every kind the Admin sends, by no other; null where the file says nothing. */
    val reserved: Reserved? = null,
)

/**
 * The job a kind's delivery asks of its addressee (KP S5.3; D-434): [closes], the kinds whose delivery from that seat closes it —
 * each sent by the role the kind is addressed to — and [promised], the time it promises where the kind has no deadline.
 */
data class Opens(val closes: List<String>, val promised: Duration?)

// rules/engagement.yaml (contracts.md §4.3)

data class Role(
    val host: String?,
    val may: String?,
    val never: String?,
    /** S5.4 T1 (D-350): the role this one reports to — its manager; null at the top of the line or off it. */
    val reportsTo: String? = null,
    /** S5.4 T1: the role this one asks before its [reportsTo] — the Principal beside the line, for the TeamLead. */
    val asksFirst: String? = null,
    /** S5.4 T1 (D-350): what lies outside the role's rights — not forbidden, its manager's (prose; `never:` while it is absent). */
    val outside: String? = null,
    /** S5.4 T1: beside the line — manages nobody, is asked. */
    val beside: Boolean = false,
)

/**
 * KP S5.10 T5 (D-432, D-433; architecture.md §10.6): `engagement.yaml:for_the_admin` — a message of a kind the Admin sends, from a seat of
 * [role] and naming a delegation (`under`), is his act for him when every requirement of [require] holds: the guard holds the Deputy,
 * not its model. [rule] is the prose a refusal quotes.
 */
data class ForTheAdmin(val rule: String?, val role: String, val require: List<Requirement>)

/** S5.4 T1: the role a sender — a role, or a seat `<role>-…` — holds, as the engine's `roleOwns` reads it; null for none. */
fun Engagement.roleOf(sender: String): String? = roles.keys.firstOrNull { sender == it || sender.startsWith("$it-") }

/**
 * S5.4 T3: the sender's manager, whom `to: {manager: from}` addresses — its role's `asks_first`, else its `reports_to`; one
 * level, none skipped. Null at the top of the line or off it.
 */
fun Engagement.managerOf(sender: String): String? = roleOf(sender)?.let(roles::get)?.let { it.asksFirst ?: it.reportsTo }

data class Graduation(val rule: String?, val n: Int?, val never: List<String>)

data class Presence(val idleHoursToAbsent: Duration?, val signals: List<String>, val whileAbsent: String?, val onReturn: String?)

data class SecondKey(val rule: String?, val require: List<Requirement>, val otherwise: MessageClass)

/**
 * `engagement.yaml:stop_gate` (contracts.md §4.3, §11): [rule], the prose a block quotes; the cap on consecutive
 * blocks; the requirements under which a turn may not end yet — `{trigger: seat}` is the seat whose turn is ending.
 */
data class StopGate(val rule: String?, val maxConsecutiveBlocks: Value, val require: List<Requirement>)

data class EngagementQa(
    val instancesPerOffice: Int,
    val queue: String?,
    val computerUse: Map<String, String>,
    val candidates: String?,
    val durableRoll: String?,
    val rollback: String?,
    val exclusivity: String?,
)

data class Engagement(
    val principles: List<String>,
    val roles: Map<String, Role>,
    val classes: Map<MessageClass, String>,
    val graduation: Graduation,
    /** A cap is a number, a duration, or — for the expiry default — prose. */
    val caps: Map<String, Literal>,
    val presence: Presence?,
    val mailroomDeclaredEffects: List<String>,
    val secondKey: SecondKey?,
    val qa: EngagementQa?,
    val identity: Map<String, String>,
    val whatNoGuardHolds: List<String>,
    /**
     * `stop_gate`, named by the turn it guards: the engine reads it, and the engine's source holds no kind's name —
     * `stop` is one (contracts.md §4.3, S1.2's fence).
     */
    val turnGate: StopGate?,
    val permissions: Map<String, String>,
    /** Every scalar of the file by its dotted path — what `{engagement: <path>}` reads. */
    val values: Map<String, Literal>,
    /**
     * S5.17 T9 (P5retro items 4, 6): `refusals_not_counted` — the facts whose failure refuses a seat's message for no fault of its
     * own (no slot open): such a refusal is not counted in the seat's `refusals.today`, and POOL-4 does not pause it for it.
     */
    val refusalsNotCounted: List<String> = emptyList(),
    /** S5.17 T10 (#203): `read_with_a_retire` — the kinds a seat's carried-out `retire` records read with it. */
    val readWithARetire: List<String> = listOf("retire"),
    /** KP S5.5 T1 (D-407): `budgets` — each by its name, in the file's order (S5.4 T2 read the block keyed by cap; nothing spent by it). */
    val budgets: Map<String, Budget> = emptyMap(),
    /** S5.4 T2, T4 (D-350): `refusals` — `ask: reports_to` names whom a refused sender asks; null, a refusal names nobody. */
    val refusals: Refusals? = null,
    /** KP S5.5 T5: `budget_light`; null when the file has none — no light is derived. */
    val budgetLight: BudgetLight? = null,
    /** KP S5.5 T9: `turns` — where the turn a kind wakes is booked; null when the file has none — no turn is booked. */
    val turns: Turns? = null,
    /**
     * KP S5.8 T4 (D-457): `presets` — the positions every gauge's table builds, its columns; the first is in force where no setting
     * names another (Bora's).
     */
    val presets: List<String> = emptyList(),
    /** KP S5.8 T4 (D-418, D-419): `gauges` — each by its name, in the file's order. The autonomy profiles are the gauge of classes. */
    val gauges: Map<String, Gauge> = emptyMap(),
    /** KP S5.10 T5 (D-432): `for_the_admin` — what admits the Deputy's act under a delegation; null, no act for the Admin is admitted. */
    val forTheAdmin: ForTheAdmin? = null,
) {
    /**
     * The blocks of requirements a `{holds: …}` may name, by name — `second_key`. `stop_gate` is none (contracts.md §4.1,
     * Amendment 19): it is judged only when a turn is about to end, and a rule whose requirement equals its own repeats nothing.
     */
    val blocks: Map<String, List<Requirement>>
        get() = listOfNotNull(secondKey?.let { "second_key" to it.require }).toMap()
}

/**
 * KP S5.5 T1 (D-407, D-415; architecture.md §10.3; contracts.md §4 "For S5.5", Amendment 131): a budget of `engagement.yaml:budgets`
 * — a cap with an owner. [name] its name; [per] what one is kept for — a stage, a seat, the office; [roles]: for a budget of a stage,
 * the role that spends it (its first), for one of a seat the roles whose seats have one; [owner] a role, `bora`, or `reports_to` — the
 * spender's manager, the Admin at the top of the line; [allotment] the start, null for one only counted (a turn's tokens); [window]
 * when it starts again — the stage, or the company's day; [topsUp] who may add to it besides the Admin, each a role or `reports_to`;
 * [from] the budget such a top-up gives from — the giver's own of it. The file holds the start only: what is spent and moved are
 * `budget` records, and what is left is the fold's. No judgement changes its outcome by a budget in S5.5: the caps still rule.
 */
data class Budget(
    val name: String,
    val per: BudgetScope,
    val roles: List<String>,
    val owner: String,
    val allotment: Allotment?,
    val window: Window,
    val topsUp: List<String> = emptyList(),
    val from: String? = null,
)

/**
 * KP S5.8 T4 (D-418, D-419, D-457; architecture.md §10.4): a gauge of `engagement.yaml:gauges` — a table in the rules, position to
 * values. [sets] what its values are: the class a kind goes under where its own cases say none ([GaugeSets.Classes], what were the
 * autonomy profiles), or a budget's limit ([GaugeSets.Limit]). [positions]: each position the table names, by its name — its values,
 * or null for one named and not built, which a setting may not choose. A gauge only chooses among values the rules write.
 */
data class Gauge(val name: String, val what: String?, val sets: GaugeSets, val positions: Map<String, GaugePosition?>) {
    /** The positions a setting may choose: those built. */
    val built: Set<String> get() = positions.filterValues { it != null }.keys
}

/** KP S5.8 T4: what a gauge's values set. */
sealed interface GaugeSets {
    /** A kind's class, where its own cases say none: each position maps a kind to a class (or a word the profiles wrote). */
    data object Classes : GaugeSets
    /** The limit of [budget]: each position a number — the cap's and the allotment's — and whether the cap or the budget decides. */
    data class Limit(val budget: String) : GaugeSets
}

/** KP S5.8 T4: one built position of a gauge. */
sealed interface GaugePosition {
    /** Of a gauge of classes: each kind — or a word of the table's — to its value. */
    data class Classes(val values: Map<String, Literal>) : GaugePosition
    /**
     * Of a gauge of a limit (T11): [value], the cap's number and the budget's starting allotment; [decides], who refuses at it — the
     * cap, counting the uses in the window against [value] alone, or the budget, whose ceiling its top-ups raise.
     */
    data class Limit(val value: Int, val decides: Decides) : GaugePosition
}

/** KP S5.8 T11: who decides at a gauge's limit — the cap (a count against the table's value) or the budget (what is left of it). */
enum class Decides(val key: String) { CAP("cap"), BUDGET("budget") }

/**
 * KP S5.8 T1, T3, T6 (D-406, D-421, D-449, D-455, D-461): the settings in force — the company's and the project's, each as the commit
 * of its last settings write holds its `settings.yaml`; null where there is none yet.
 */
data class Settings(val company: ScopeSettings?, val project: ScopeSettings?) {
    companion object {
        val NONE = Settings(null, null)
    }
}

/**
 * KP S5.8: one settings file. [gauges] a gauge's position at this scope, by the gauge's name; [zone] the company's time zone (T12,
 * the company's only); [allotments] a budget's starting allotment (T10, the company's only); [phases] a phase's own positions, by
 * the phase (`KP/P5`) — the project's only.
 */
data class ScopeSettings(
    val gauges: Map<String, Moved> = emptyMap(),
    val zone: String? = null,
    val allotments: Map<String, Allotted> = emptyMap(),
    val phases: Map<String, Map<String, Moved>> = emptyMap(),
    /**
     * KP S5.8 T8, review-095 B1 (D-455): a phase's moves said without `--now`, by phase and gauge — each waits for the phase's next
     * hand-over (S5.9), and the phase's position in force ([phases]) stays as it is until then.
     */
    val waiting: Map<String, Map<String, Moved>> = emptyMap(),
    /**
     * KP S5.10 T11 (D-379, D-433, D-462): `delegable` — by a kind reserved per repository, the repositories where a delegation may
     * admit it: `admin-merge` the one such kind. The company's only; empty unless the Admin names one.
     */
    val delegable: Map<String, List<String>> = emptyMap(),
)

/** KP S5.8 T7, T8, T13: a gauge's position as its move wrote it: who moved it and when, and whether it was said `--now`. */
data class Moved(val position: String, val by: String? = null, val at: String? = null, val now: Boolean = false)

/** KP S5.8 T10: a starting allotment as `kp budget set` wrote it. */
data class Allotted(val units: Int, val by: String? = null, val at: String? = null)

/** KP S5.5 T1: what one budget of a name is kept for — each stage, each seat of its roles, or the office; KP S5.9 T5: each phase handed over. */
enum class BudgetScope(val key: String) { STAGE("stage"), SEAT("seat"), OFFICE("office"), PHASE("phase") }

/**
 * KP S5.5 T1: a budget's starting allotment as the file writes it — a whole number, the cap `{cap: <name>}` of the engagement, or a
 * kind's `{max_fires: <kind>}`: a budget said of a cap starts where the cap does, so the two agree.
 */
sealed interface Allotment {
    data class Units(val units: Int) : Allotment
    data class Cap(val cap: String) : Allotment
    data class MaxFires(val kind: String) : Allotment
    /** KP S5.8 T11: `{gauge: <name>}` — the value of the position in force: where the gauge says the budget decides, it starts there. */
    data class Gauge(val gauge: String) : Allotment
    /**
     * KP S5.9 T5: `{handover: <part>}` — a phase's budget starts at the number its hand-over's `budget:` gives for [part]: `stages`,
     * `reserve`, `tokens` or `days`. A phase's budget only, and a phase's budget starts only so.
     */
    data class Handover(val part: String) : Allotment
}

/**
 * KP S5.5 T9 (D-417): `engagement.yaml:turns` — the budget a turn is booked to, by the kind whose delivery woke the seat ([kinds]: kind →
 * budget; a budget of seats books only a turn of a seat of its roles); [wake], a robot's wake of its own seat; [default], any other — the
 * stage's. Tokens are counted and shown; no turn is refused by it.
 */
data class Turns(val default: String, val wake: String?, val kinds: Map<String, String>)

/** KP S5.5 T5 (D-416): `engagement.yaml:budget_light` — a light is on at the last [quarter] of the ceiling, at the latest at [last] units left. */
data class BudgetLight(val quarter: BigDecimal, val last: Int)

/** S5.4 T2 (D-350): `engagement.yaml:refusals` — [ask] is `reports_to`: a refusal names the refused sender's manager. */
data class Refusals(val ask: String)

// rules/vocabulary.yaml (contracts.md §4.4)

enum class Source { O, L, P, C }

data class FactSpec(val name: String, val params: String, val returns: String, val sources: Set<Source>)

data class OperationSpec(val name: String, val requestedBy: String?, val identity: String?, val results: String?)

data class Vocabulary(val facts: Map<String, FactSpec>, val operations: Map<String, OperationSpec>, val attestations: Map<String, String>)

// robots/*.yaml (contracts.md §8)

sealed interface RobotTrigger {
    data class Fact(val name: String) : RobotTrigger
    data class Delivered(val kind: String) : RobotTrigger
    data class Arrives(val kind: String) : RobotTrigger
    data class Expired(val kind: String) : RobotTrigger
    data class Presence(val state: String) : RobotTrigger
    data class Operation(val operation: String, val outcome: Outcome) : RobotTrigger
}

sealed interface Action {
    data class Send(val kind: String, val to: Value, val args: Map<String, Value>) : Action
    /** Starts or wakes the robot's own seat in one of its persona's modes. */
    data class Wake(val mode: String) : Action
    /** KP S5.5 T3: the rule spends one unit of [budget] when it acts — a wake of the Retro, of the Reaper, of the TeamLead for a STUCK: line. */
    data class Spend(val budget: String) : Action
}

/** An executed rule has [on] and [then]; a rule `for: persona` has neither and is only rendered. */
data class RobotRule(
    val id: String,
    val whenText: String?,
    val note: String?,
    val forPersona: Boolean,
    val on: RobotTrigger?,
    val condition: List<Requirement>,
    val then: List<Action>,
    /** S5.4 T5: `wait:` beside `if:` — while one fails and all of [condition] holds, the rule is kept back; no rule on master has one. */
    val wait: List<Requirement> = emptyList(),
)

sealed interface Intercept {
    data class Kind(val name: String) : Intercept
    data class ClassTo(val messageClass: MessageClass, val to: String) : Intercept
}

data class ProseRule(val id: String, val whenText: String?, val note: String?)

/** A delivery discipline (contracts.md §8): [id] is what a hold by the queue names, `by: robot:<id>`. */
data class Queue(val id: String, val order: List<String>, val nextWhen: Requirement, val prose: List<ProseRule>)

data class Robot(
    val file: String,
    val role: String,
    /**
     * Where it is asked among the active robots: the lowest first (`order:`, contracts.md §8, Amendment 45). A file whose
     * order is missing or not whole is refused for it, and read on as [UNORDERED] — last, as the walker asks it — so that
     * what else it says is checked; a rule set with such a file is never in force.
     */
    val order: Int,
    val activeWhen: Requirement,
    val intercepts: List<Intercept>,
    val rules: List<RobotRule>,
    val queue: Queue?,
    val thresholds: Map<String, Literal>,
    /** Prose the persona reads; never executed. */
    val limits: List<String>,
    /**
     * KP S5.10 T4 (D-431; contracts.md §8 "For S5.10", Amendment 137): `intercept_when` — while it holds, the robot takes what its
     * [intercepts] name and keeps it; once it fails, what it kept is let go. Null: while the robot is active, as before.
     */
    val interceptWhen: Requirement? = null,
) {
    /** What keeps what the robot intercepts: its `intercept_when`, else its `active_when`. */
    val intercepting: Requirement get() = interceptWhen ?: activeWhen
    companion object {
        /** The order of a robot file refused for its `order:`: asked last. */
        const val UNORDERED = Int.MAX_VALUE
    }
}

// pool/*.yaml (contracts.md §9)

data class Line(val vendor: String, val model: String, val effort: String)

/** A vendor's adapter and its pin; the SDK's pin lives in the version catalog only (contracts.md §9, Amendment 10). */
data class Vendor(val name: String, val adapter: String, val adapterVersion: String?)

data class RoleModel(val model: String, val effort: String)

data class Roster(
    val vendors: Map<String, Vendor>,
    /** Low → high; one line per (model, effort). */
    val order: List<Line>,
    val levels: Map<String, Map<String, Line>>,
    val reviewFloor: String,
    /** A model only the listed roles may run. */
    val reserved: Map<String, List<String>>,
    val roleModels: Map<String, RoleModel>,
)

data class Office(
    val name: String,
    val os: String,
    val user: String,
    val roots: Map<String, String>,
    val project: Project,
    val repos: Map<String, String>,
    val liveTargets: List<String>,
    val computerUse: String,
    val qaVendor: String,
    val listen: Map<String, String>,
    /** `watch.every`: how often the daemon reports its seats' facts (contracts.md §9, Amendment 22), as the file writes it. */
    val watchEvery: String,
    /**
     * `seat_path`: the folders of the office's build tools, as the file writes them — `~` the office user's home — put on
     * every seat's PATH after its own programs (contracts.md §9, Amendment 54). Empty for an office without the key.
     */
    val seatPath: List<String> = emptyList(),
    /**
     * `standing`: the seats the office keeps for as long as it works — the Pool Manager's seat, a TeamLead, a Principal —
     * each a seat and its role, in the file's order (contracts.md §9, Amendment 56). Empty for an office without the key.
     */
    val standing: List<Standing> = emptyList(),
    /**
     * `watch.origin_every`: how often the daemon brings the office's project checkout up to its origin (contracts.md §7, §10,
     * Amendment 73), as the file writes it; null for an office without the key — it does not follow origin.
     */
    val originEvery: String? = null,
    /**
     * `qa.kubeconfig`: the file that holds the office's live targets' contexts and nothing else, as the file writes its path —
     * `~` the office user's home (contracts.md §9, Amendment 85; D-207). The daemon gives the path as `KUBECONFIG` to a seat
     * of the role `qa` and to no other. Null for an office without the key.
     */
    val qaKubeconfig: String? = null,
    /**
     * `gitops`: per live target, the GitOps repository — a name under [repos] — and the branch a roll commits to (contracts.md
     * §9, §7 "For S4.2", Amendment 99). Empty for an office without the key: no office names one before P6.
     */
    val gitops: Map<String, GitOps> = emptyMap(),
    /**
     * `keep_runs`: at a stage's exit the office writes the run's folder and pushes the project once more (contracts.md §9,
     * Amendment 104; D-272). False for an office without the key.
     */
    val keepRuns: Boolean = false,
    /**
     * `fence`: what a recipe the daemon runs for a repository may reach (contracts.md §7 "For S4.28", §9, Amendment 108;
     * D-281) — its `reads` and its `writes`, as the file writes them. Null for an office without the key: it has no fence.
     */
    val fence: OfficeFence? = null,
    /**
     * `scheduled`: the seats that live for one job — started when work waits for one, retired when it is done (contracts.md §9
     * "For S4.6", Amendment 119) — and the `linger` a seat with no work is kept for, as the file writes it. Null for an office
     * without the key.
     */
    val scheduled: Scheduled? = null,
    /**
     * `schedule`: a name and its time of day, `HH:MM` by the office machine's clock, each reported once a day as `clock.due`
     * (Amendment 119). Empty for an office without the key.
     */
    val schedule: Map<String, String> = emptyMap(),
    /**
     * `installs`: the effort whose stages build this office (contracts.md §9 "For S4.34", Amendment 121; D-334) — one of
     * [project]'s efforts. Only its stages' exits ask `office.build` and leave an install owed. Null for an office without the
     * key: the repository alone decides, as before.
     */
    val installs: String? = null,
    /**
     * KP S5.8 T3 (D-421; architecture.md §10.1): `company` — the folder of the company's settings, `settings.yaml` in it, as the file
     * writes its path, `~` the office user's home: a folder of the project repository for now. Null for an office without the key.
     */
    val company: String? = null,
)

/** An office's scheduled seats (Amendment 119): the `linger` as the file writes it — a duration — and each seat with its role. */
data class Scheduled(val linger: String, val seats: List<Standing>)

/**
 * An office's `fence` (Amendment 108): the paths — a folder or a file, absolute or `~/…` — a recipe behind it is shown to
 * read, [reads], and to write, [writes]; either empty when the file leaves it out.
 */
data class OfficeFence(val reads: List<String> = emptyList(), val writes: List<String> = emptyList())

/** A live target's GitOps repository (Amendment 99): its name under the office's `repos`, and the branch a roll commits to. */
data class GitOps(val repo: String, val branch: String)

/** A standing seat of an office (contracts.md §9, Amendment 56): its name, and the role a persona declares for it. */
data class Standing(val seat: String, val role: String, val job: SeatJob? = null)

/**
 * A scheduled seat's `job` (contracts.md §9 "For S5.3", Amendment 124; D-434, D-435): the kinds whose delivery from it closes
 * its job, the time it promises when what asked it names none, as the file writes it, and its own notes — a path under
 * `notes/` of the project checkout.
 */
data class SeatJob(val closes: List<String>, val promised: String, val notes: String)

/** The office's one project checkout, and each effort's folder relative to it; `mail/` is at its root (Amendment 4). */
data class Project(val checkout: String, val efforts: Map<String, String>)

data class Slots(val total: Int, val perSubscription: Map<String, Int>, val perOffice: Map<String, Int>, val stagesInFlightPerEffort: Int)

data class Budgets(val slots: Slots, val warn: List<BigDecimal>, val onCap: String, val usage: Usage)

/**
 * How a turn's tokens are counted and DEP-6's baseline (contracts.md §9, Amendment 44; D-92, D-116): the block `usage:`
 * of `pool/budgets.yaml`.
 */
data class Usage(val weights: Weights, val median: Median)

/** Each part of a turn's tokens against an input token (`usage.weights`): a turn counts their weighted sum, rounded. */
data class Weights(val input: BigDecimal, val output: BigDecimal, val cacheWrite: BigDecimal, val cacheRead: BigDecimal)

/** The daily median (`usage.median`): over the last [span] days — `median.days` — on which a turn ended; with fewer than [least], none. */
data class Median(val span: Int, val least: Int)

data class Pool(
    val roster: Roster,
    val offices: Map<String, Office>,
    val budgets: Budgets,
    /** Every scalar of a pool file by its dotted path — what `{roster: …}`, `{budget: …}` and (per office) `{office: …}` read. */
    val values: Map<PoolFile, List<Map<String, Literal>>>,
    /** `pool/offices.yaml`'s block `github:` (Amendment 33); null when the file has none. */
    val github: GitHub? = null,
    /** The line each value of a pool file stands on: the file's path → dotted path → line (S3.13: a pool fact's evidence). */
    val lines: Map<String, Map<String, Int>> = emptyMap(),
)

/**
 * The block `github:` of `pool/offices.yaml` (contracts.md §9, Amendment 33): the [organization]; each App by its identity
 * — a name of the rules and of its key's file — with its id and its installation's id; and for each role the App it acts
 * as and what its token may do (D-38). A role with no entry gets no token. None of it is a secret.
 */
data class GitHub(val organization: String, val apps: Map<String, GitHubApp>, val seats: Map<String, GitHubSeat>)

/** An App's id and its installation's id in the organization. */
data class GitHubApp(val app: Long, val installation: Long)

/** The App a role acts as — an identity of [GitHub.apps] — and its token's [permissions]: a permission's name → `read` or `write`. */
data class GitHubSeat(val app: String, val permissions: Map<String, String>)
