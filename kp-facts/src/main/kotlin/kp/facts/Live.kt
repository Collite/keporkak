package kp.facts

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** What the live target answers for one namespace (contracts.md §4.4, Amendment 85): it stands, it does not, or it could not be asked. */
sealed interface NamespaceAnswer {
    /** The namespace stands — a terminating one too: its pods may not be gone. */
    data class Present(val evidence: String) : NamespaceAnswer

    data class Absent(val evidence: String) : NamespaceAnswer

    /** The target could not be asked, or its answer is not one of the two: never taken for an absent namespace. */
    data class Failed(val reason: String) : NamespaceAnswer
}

/**
 * The one reader of a live target (S4.1 T1; contracts.md §4.4, Amendment 85): what the cluster tool answers for namespace
 * [name], asked with the target's context. The daemon's facts ask it; a spec tables it with a reader of its own.
 */
fun interface LiveTarget {
    fun namespace(name: String): NamespaceAnswer
}

/**
 * What the GitOps repository's own recipe answers of a rollout (contracts.md §7 "For S4.2", Amendment 99): complete, not
 * complete, or not known — a run that could not be made, ended otherwise, or took longer than a live fact may.
 */
sealed interface RolloutAnswer {
    data class Complete(val evidence: String) : RolloutAnswer

    data class NotComplete(val evidence: String) : RolloutAnswer

    /** The recipe could not say: never taken for a rollout that is not complete. */
    data class Failed(val reason: String) : RolloutAnswer

    companion object {
        /**
         * `just verify-deploy <target> <pin>`'s end as the fact reads it (Amendment 99): exit 0 complete, 1 not complete, any
         * other end — null: past the limit — not known; [what] names the run, [last] its last lines.
         */
        fun of(exit: Int?, what: String, last: String): RolloutAnswer = when (exit) {
            0 -> Complete("$what exited 0 — $last")
            1 -> NotComplete("$what exited 1 — $last")
            null -> Failed("$what did not end within a live fact's limit; it was ended — $last")
            else -> Failed("$what exited $exit — $last")
        }
    }
}

/**
 * The one reader of a rollout (S4.2 T5; Amendment 99): whether the live target [target] serves the pin [pin] — by the last
 * `gitops.roll` with that pin that ended `ok` on the target's GitOps repository, and that repository's `just verify-deploy`.
 * The daemon reads it; a spec tables it with a reader of its own.
 */
fun interface Rollout {
    fun complete(target: String, pin: String): RolloutAnswer
}

/**
 * The live target's facts (contracts.md §4.4, §2.2 "For S4.1", Amendment 85), read through [target]:
 * - `live.namespace_absent(name | stage)` — whether the namespace [name], or a stage's `qa-<stage>` ([qaNamespace]), is
 *   gone from the target: true or false as the target answers, and **unknown, never false or true, when it cannot be
 *   asked** or answers what is neither; a name no namespace can have is unknown, and the target is not asked;
 * - `live.rollout_complete(target, pin)` (S4.2, Amendment 99) — through [rollout]: true when the GitOps repository's recipe
 *   says the target serves the pin, false when it says it does not or no roll of that pin ever landed, and **unknown when it
 *   cannot say** — never false for a failure; without a target and a pin it is unknown and nothing is asked.
 */
class LiveFacts(private val target: LiveTarget, private val rollout: Rollout = Rollout { _, _ -> RolloutAnswer.Failed("no reader of a rollout is given") }) {
    fun observe(fact: String, params: Map<String, Any> = emptyMap()): Observation = when (fact) {
        NAMESPACE_ABSENT -> namespaceAbsent(params)
        ROLLOUT_COMPLETE -> rolloutComplete(params)
        else -> Observation.Unknown("the live target's facts do not answer '$fact'")
    }

    private fun rolloutComplete(params: Map<String, Any>): Observation {
        val target = (params["target"] as? String)?.takeIf { it.isNotBlank() && it != "none" }
            ?: return Observation.Unknown("live.rollout_complete is asked with no live target: nothing is asked")
        val pin = (params["pin"] as? String)?.takeIf { it.isNotBlank() } ?: return Observation.Unknown("live.rollout_complete is asked with no pin: nothing is asked")
        return when (val answer = rollout.complete(target, pin)) {
            is RolloutAnswer.Complete -> Observation.Value(true, answer.evidence)
            is RolloutAnswer.NotComplete -> Observation.Value(false, answer.evidence)
            is RolloutAnswer.Failed -> Observation.Unknown("whether $target serves $pin cannot be said: ${answer.reason}")
        }
    }

    private fun namespaceAbsent(params: Map<String, Any>): Observation {
        val name = when {
            params["name"] is String -> params["name"] as String
            params["stage"] is String -> qaNamespace(params["stage"] as String) ?: return Observation.Unknown("'${params["stage"]}' makes no namespace name")
            else -> return Observation.Unknown("live.namespace_absent is asked with neither a name nor a stage")
        }
        if (!NAMESPACE.matches(name)) return Observation.Unknown("'$name' is no namespace's name: the target is not asked")
        return when (val answer = target.namespace(name)) {
            is NamespaceAnswer.Absent -> Observation.Value(true, answer.evidence)
            is NamespaceAnswer.Present -> Observation.Value(false, answer.evidence)
            is NamespaceAnswer.Failed -> Observation.Unknown("the live target cannot say whether $name stands: ${answer.reason}")
        }
    }

    companion object {
        const val NAMESPACE_ABSENT = "live.namespace_absent"
        const val ROLLOUT_COMPLETE = "live.rollout_complete"

        /** The facts read here, each with the parameters `rules/vocabulary.yaml` gives it. */
        val ANSWERED: Map<String, Fact> = listOf(Fact(NAMESPACE_ABSENT, listOf("name", "stage")), Fact(ROLLOUT_COMPLETE, listOf("target", "pin"))).associateBy { it.name }

        /** A namespace's name (RFC 1123 label): at most 63 of a-z, 0-9 and `-`, beginning and ending with a letter or a digit. */
        private val NAMESPACE = Regex("[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?")
    }
}

/**
 * A stage's namespace on the live target (contracts.md §12): `qa-` and the stage id in lower case, each run of other
 * characters than a-z and 0-9 one `-` — `KP/P4/S4.1` is `qa-kp-p4-s4-1`; `kp-qa` makes the same. Null when that is no
 * namespace's name.
 */
fun qaNamespace(stage: String): String? =
    ("qa-" + stage.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')).takeIf { it != "qa-" && it.length <= 63 }

/**
 * The cluster tool at [tool] as the daemon asks it (S4.1 T5): with the kubeconfig [kubeconfig] and the target's context
 * [context] on every call, and `get namespace <name> --ignore-not-found -o name` — nothing printed is absent, the
 * namespace's own `namespace/<name>` is present. Anything else — no tool, a non-zero exit, another answer, a call that does
 * not end within [limit] — is a failure. It reads only what the tool prints, never the kubeconfig, and passes no line of
 * what it printed on but the first of its errors.
 */
class ClusterTool(private val tool: Path?, private val kubeconfig: Path, private val context: String, private val limit: Duration = LIMIT) : LiveTarget {
    override fun namespace(name: String): NamespaceAnswer {
        val program = tool?.takeIf { Files.isRegularFile(it) && Files.isExecutable(it) } ?: return NamespaceAnswer.Failed("no cluster tool on the office's path")
        val asked = "get namespace $name on $context"
        val process = try {
            ProcessBuilder(program.toString(), "--kubeconfig", kubeconfig.toString(), "--context", context, "get", "namespace", name, "--ignore-not-found", "-o", "name")
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null"))).start()
        } catch (error: java.io.IOException) {
            return NamespaceAnswer.Failed("$asked cannot run: ${error.message}")
        }
        var output = ""
        var errors = ""
        val readers = listOf(
            thread(isDaemon = true, name = "kp-facts-live") { output = process.inputStream.bufferedReader().readText() },
            thread(isDaemon = true, name = "kp-facts-live") { errors = process.errorStream.bufferedReader().readText() },
        )
        if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            return NamespaceAnswer.Failed("$asked did not end within ${limit.toMillis()} ms; it was ended")
        }
        readers.forEach { it.join(limit.toMillis()) }
        if (readers.any { it.isAlive }) return NamespaceAnswer.Failed("$asked ended, but its output stayed open")
        val code = process.exitValue()
        if (code != 0) return NamespaceAnswer.Failed("$asked failed: " + (errors.lines().firstOrNull { it.isNotBlank() }?.trim() ?: "exit $code"))
        return when (output.trim()) {
            "" -> NamespaceAnswer.Absent("the live target $context holds no namespace $name (get namespace --ignore-not-found printed nothing)")
            "namespace/$name" -> NamespaceAnswer.Present("the live target $context holds the namespace $name")
            else -> NamespaceAnswer.Failed("$asked answered what is neither nothing nor namespace/$name")
        }
    }

    companion object {
        /** How long one call may take: 30 s. */
        val LIMIT: Duration = Duration.ofSeconds(30)
    }
}
