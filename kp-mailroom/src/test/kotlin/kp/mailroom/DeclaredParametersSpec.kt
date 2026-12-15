package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.28 T5 (#154) — a fact's declared parameters are read as `rules/vocabulary.yaml` writes them, not by splitting its
 * prose on commas ([declaredParameters]): the items at the commas and semicolons outside parentheses, each a name — after
 * `optional` — with what describes it in parentheses; prose declares nothing. `log.count` declares no `phase`: the words of its
 * scope name one. What reads it: the mailroom leaves a fact that only a stage can give unknown when it is asked about no stage.
 */
class DeclaredParametersSpec : StringSpec({
    "log.count, as the vocabulary writes it: kind, scope, where, window and since — no phase, no stage, no effort" {
        declaredParameters(
            "kind, scope (stage, seat, phase, effort or office); optional where (args to match), window (a duration), " +
                "since (a kind, or {wake: <mode>} — the entity’s last wake in that mode)",
        ) shouldBe listOf("kind", "scope", "where", "window", "since")
    }

    "the vocabulary's other forms: names, a name and prose, prose alone, none" {
        mapOf(
            "stage" to listOf("stage"),
            "stage, id" to listOf("stage", "id"),
            "stage, or a list of stages" to listOf("stage"),
            "name, or a stage (its `qa-<stage>` namespace)" to listOf("name"),
            "seat or role-in-stage" to emptyList(),
            "—" to emptyList(),
            "" to emptyList(),
        ).forEach { (params, declared) -> declaredParameters(params) shouldBe declared }
    }
})
