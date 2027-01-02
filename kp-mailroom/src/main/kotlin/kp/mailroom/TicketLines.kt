package kp.mailroom

import kp.engine.State
import kp.rules.Literal
import kp.rules.Requirement
import kp.rules.RobotTrigger
import kp.rules.RuleSet
import kp.rules.Value

/**
 * KP S6.7 T5 (contracts.md §4 "For S6.7", Amendment 138): `request.lines_unknown(lines, stage)` — the first of a `ruling-request`'s
 * lines to type ([lines], its `type`) the office does not know, and why; empty when each is known, or is no line of `kp`'s. Given by
 * the mailroom as it gives `clock.today`: it reads the rules in force and the fold, and compares no value of theirs — the kind's
 * requirement (`eq: ''`) does.
 *
 * A line of `kp`'s begins `kp ` or `sudo kp `; its next word must be one of the office's commands ([COMMANDS], the words the control
 * socket answers — KpCommands, held to this list by a spec). `kp rule <ticket> <outcome> …` names its ticket — a number, `#<n>` or a
 * `<…>` the Admin fills — and an outcome: a word that some rule heard by a `ruling` follows from where the stage and its thread
 * stand ([followed]). Any other line is allowed; the ticket marks it (the office does not see what it does) — but a merge by hand
 * ([BY_HAND]) is refused, naming the office's own way.
 */
internal class TicketLines(private val rules: RuleSet, private val state: State) {
    fun unknown(lines: List<String>, stage: String?): String {
        for (line in lines) {
            val words = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val kp = when {
                words.firstOrNull() == KP -> words.drop(1)
                words.take(2) == listOf(SUDO, KP) -> words.drop(2)
                else -> null
            }
            if (kp == null) {
                if (BY_HAND.containsMatchIn(line)) return "'$line' merges by hand, which no rule follows: the office merges — the TeamLead's " +
                    "merge, by kp-merger — and a merge the Admin does by hand is recorded by 'sudo kp rule <the number of this ticket> merged commit=<sha>'"
                continue
            }
            val command = kp.firstOrNull() ?: return "'$line' names no command of the office's"
            if (command !in COMMANDS) return "'$line': the office has no command '$command' — its commands are ${COMMANDS.joinToString(", ")}"
            if (command == RULE) ruleLine(line, kp.drop(1), stage)?.let { return it }
        }
        return ""
    }

    /** Why the words after `kp rule` are not a ruling some rule follows; null when they are. */
    private fun ruleLine(line: String, rest: List<String>, stage: String?): String? {
        var at = 0
        val ticket = rest.getOrNull(at) ?: return "'$line' names no ticket"
        if (ticket.startsWith("<")) {
            while (at < rest.size && !rest[at].endsWith(">")) at++
            if (at == rest.size) return "'$line': the ticket's '<' is not closed"
        } else if (!TICKET.matches(ticket)) return "'$line': '$ticket' is no ticket — a number, #<n>, or <…> for the Admin to fill"
        val outcome = rest.getOrNull(at + 1) ?: return "'$line' names no outcome"
        if (!OUTCOME.matches(outcome)) return "'$line': '$outcome' is no outcome — a word such as wait, no or done"
        val followed = followed(stage)
        if (ANY !in followed && outcome !in followed) return "'$line': no rule follows the outcome '$outcome' from where ${stage ?: "the thread"} stands — those followed: ${followed.sorted().joinToString(", ")}"
        return null
    }

    /**
     * The outcomes a `ruling` answering a new request about [stage] is followed by: each transition heard by `ruling` — of the stage
     * machine from the stage's state, of a companion machine (the thread's) from any — and each robot rule on a delivered `ruling`;
     * one that asks no outcome follows every one ([ANY]).
     */
    private fun followed(stage: String?): Set<String> {
        val stageState = stage?.let { state.machine(rules.lifecycle.stage.name, it)?.state }
        val transitions = rules.lifecycle.stage.transitions.filter { it.kind == RULING && (it.from == WILDCARD || stageState == null || stageState in it.from.split('|', ',').map(String::trim)) } +
            rules.lifecycle.companions.values.flatMap { it.transitions }.filter { it.kind == RULING }
        val robots = rules.robots.values.flatMap { it.rules }.filter { it.on == RobotTrigger.Delivered(RULING) }
        return (transitions.map { it.require } + robots.map { it.condition }).flatMap { outcomes(it) }.toSet()
    }

    /** The outcomes [require] lets through: those its `arg: outcome` requirements name, or [ANY] when none names one. */
    private fun outcomes(require: List<Requirement>): Set<String> {
        val named = require.flatMap(::named)
        return if (named.isEmpty()) setOf(ANY) else named.toSet()
    }

    private fun named(requirement: Requirement): List<String> = when (requirement) {
        is Requirement.Arg -> if (requirement.name == OUTCOME_ARG) words(requirement.comparison?.value) else emptyList()
        is Requirement.Any -> requirement.items.flatMap(::named)
        else -> emptyList()
    }

    private fun words(value: Value?): List<String> = when (value) {
        is Value.Constant -> listOfNotNull((value.literal as? Literal.Text)?.value)
        is Value.Items -> value.items.flatMap(::words)
        else -> emptyList()
    }

    companion object {
        /** The office's commands: what `kp` sends the control socket and the daemon answers (KpCommands; a spec holds the two alike). */
        val COMMANDS: List<String> = listOf(
            "inbox", "status", "seats", "plan", "holds", "budgets", "budget", "gauge", "settings", "messages", "log", "transcript", "view", "feed",
            "show", "seen", "help", "check", "approve", "decline", "rule", "reverse", "queue", "away", "tell", "break", "reseat", "remove",
            "as", "stop", "start", "restart", "swap-back",
        )
        /** A merge done outside the office: GitHub's button by its command, or git's merge or push onto the default branch. */
        val BY_HAND = Regex("""\bgh\s+pr\s+merge\b|\bgit\s+merge\b|\bgit\s+push\b.*\b(master|main)\b""")
        private val TICKET = Regex("^#?[0-9]+$")
        private val OUTCOME = Regex("^[a-z][a-z_-]*$")
        private const val KP = "kp"
        private const val SUDO = "sudo"
        private const val RULE = "rule"
        private const val RULING = "ruling"
        private const val OUTCOME_ARG = "outcome"
        private const val WILDCARD = "*"
        private const val ANY = "*any*"
    }
}
