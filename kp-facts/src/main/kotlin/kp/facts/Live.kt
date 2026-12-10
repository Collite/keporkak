package kp.facts

import java.nio.file.Path
import java.time.Duration

/** What the live target answers for one namespace (contracts.md §4.4, Amendment 85): it stands, it does not, or it could not be asked. */
sealed interface NamespaceAnswer {
    data class Present(val evidence: String) : NamespaceAnswer
    data class Absent(val evidence: String) : NamespaceAnswer
    data class Failed(val reason: String) : NamespaceAnswer
}

/** The one reader of a live target (S4.1 T1): what the cluster tool answers for namespace [name], asked with the target's context. */
fun interface LiveTarget {
    fun namespace(name: String): NamespaceAnswer
}

/** The live target's facts (contracts.md §4.4, Amendment 85), read through [target]. */
class LiveFacts(private val target: LiveTarget) {
    fun observe(fact: String, params: Map<String, Any> = emptyMap()): Observation = TODO("S4.1 T5")
}

/** The cluster tool at [tool], asked with the kubeconfig [kubeconfig] and the context [context]. */
class ClusterTool(private val tool: Path?, private val kubeconfig: Path, private val context: String, private val limit: Duration = Duration.ofSeconds(30)) : LiveTarget {
    override fun namespace(name: String): NamespaceAnswer = TODO("S4.1 T5")
}
