package kp.engine

/**
 * What a step of a walk (`rules/walks/`, contracts.md §12) may expect, and the one reader of its `expect:` (KP S5.2 T6;
 * spike 2 §5): the walker (`scripts/check-rules.py`, and the engine's walk harness beside it) and the daemon's harness (a
 * rehearsal, a hero) read a step's expectations here. A key no player judges fails the walk's loading — never silence:
 * `expect: class` was once judged by the walker and left out by the daemon's harness. The walker's own list is held to
 * [KEYS] by a spec (`check-rules.py --expects`).
 */
object Expectations {
    /** Every key a step may expect; both players judge each. */
    val KEYS: List<String> = listOf(
        "state", "states", "seats", "transitions", "sends", "wakes", "rules", "held", "class", "result",
        "refused", "refusal_contains", "refused_by",
    )

    /**
     * [expect], a step's `expect:` (absent: none), as its keys and values; a key that is not one of [KEYS] fails with [where]
     * — the walk and the step — named.
     */
    fun read(expect: Datum?, where: String): Map<String, Datum> {
        val fields = when (expect) {
            null, Datum.Null -> return emptyMap()
            is Datum.Fields -> expect.fields
            else -> throw IllegalArgumentException("$where: expect is a mapping of what the step expects")
        }
        fields.keys.firstOrNull { it !in KEYS }?.let { key ->
            throw IllegalArgumentException("$where expects '$key', which no player of a walk judges (it judges ${KEYS.joinToString(", ")})")
        }
        return fields
    }
}
