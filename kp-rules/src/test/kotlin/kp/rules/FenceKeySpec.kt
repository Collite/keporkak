package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.28 T1 — `pool/offices.yaml`'s `fence` (contracts.md §9, §7 "For S4.28", Amendment 108; D-281): an office may name
 * what a recipe the daemon runs for a repository may reach — `fence: {reads: […], writes: […]}`, each a list of paths, a folder
 * or a file, absolute or `~/…`, none holding ':'; either may be left out; nothing else beside them. Absent: the office has no
 * fence. Anything else is refused by the load in the words `scripts/check-rules.py` and `just office-check` use
 * (`tests/test_s4_28_fence_key.py`). dsk names one (the worked edit `_closed/rule-edits-s4.28-261215/pool.diff`); panda none.
 */
class FenceKeySpec : StringSpec({
    "the pool in force: dsk's fence reads as the worked edit writes it, and panda has none" {
        val offices = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.pool.offices
        offices.getValue("dsk").fence shouldBe OfficeFence(
            reads = listOf("~/.local/bin/mise", "~/.local/share/mise", "~/.config/mise"),
            // S4.29 (Amendment 109; review-066): Gradle's caches and wrapper, not its home whole.
            // S4.34 (D-337): and Kotlin/Native's toolchain, which a fenced build cannot use read only.
            writes = listOf("~/.gradle/caches", "~/.gradle/wrapper", "~/.cache/mise", "~/.konan"),
        )
        offices.getValue("panda").fence shouldBe null
    }

    "reads and writes, either left out, or both: read as written" {
        mapOf(
            "{reads: [/opt/tools, ~/.config/tool.toml], writes: [~/.cache]}" to OfficeFence(listOf("/opt/tools", "~/.config/tool.toml"), listOf("~/.cache")),
            "{reads: [~/.local/share/mise]}" to OfficeFence(reads = listOf("~/.local/share/mise")),
            "{writes: [~/.gradle]}" to OfficeFence(writes = listOf("~/.gradle")),
            "{}" to OfficeFence(),
        ).forEach { (value, fence) ->
            val files = filesOnMaster()
            val loaded = Rules.load(files + (OFFICES to files.getValue(OFFICES).replaceFirst(QA, "$QA\n    fence: $value")))
            loaded.problems shouldBe emptyList()
            (loaded as Loaded.Valid).ruleSet.pool.offices.getValue("panda").fence shouldBe fence
        }
    }

    "a path neither absolute nor ~/…, one holding ':', a list that is not of paths, another key, a fence that is no map: each refused in its words" {
        mapOf(
            "{reads: [.local/share/mise]}" to listOf("fence.reads: '.local/share/mise' is neither absolute nor ~/…"),
            "{writes: ['~user/.gradle']}" to listOf("fence.writes: '~user/.gradle' is neither absolute nor ~/…"),
            "{reads: ['/opt/a:/opt/b']}" to listOf("fence.reads: '/opt/a:/opt/b' holds ':'"),
            "{writes: ~/.gradle}" to listOf("fence.writes must be a list of paths"),
            "{reads: [~/.config, 3]}" to listOf("fence.reads must be a list of paths"),
            "{reads: ['']}" to listOf("fence.reads must be a list of paths"),
            "{reads: [/opt], hides: [~/.ssh], shows: []}" to listOf("fence: unknown field 'hides'", "fence: unknown field 'shows'"),
            "[~/.gradle]" to listOf("fence must be {reads, writes}"),
            "true" to listOf("fence must be {reads, writes}"),
        ).forEach { (value, problems) ->
            problemsAfter(OFFICES, QA, "$QA\n    fence: $value") shouldBe problems.map { "pool/offices.yaml: panda: $it" }
        }
    }

    // KP/P4/S4.29 T6 (review-066 F3; Amendment 109): the machine's root, the office user's home whole, a way out by `..` — each
    // refused, in the words check-rules.py and office-check.py say (the same values in test_s4_28_fence_key.py).
    "a path that is /, that is ~ alone, or that holds ..: each refused in its words" {
        mapOf(
            "{writes: [/]}" to listOf("fence.writes: '/' is the machine's root"),
            "{reads: ['//']}" to listOf("fence.reads: '//' is the machine's root"),
            "{writes: [~//]}" to listOf("fence.writes: '~//' is the office user's home whole"),
            "{reads: [~/]}" to listOf("fence.reads: '~/' is the office user's home whole"),
            "{writes: [~/../other]}" to listOf("fence.writes: '~/../other' holds '..'"),
            "{reads: [/opt/../home]}" to listOf("fence.reads: '/opt/../home' holds '..'"),
            "{reads: [~/..data]}" to emptyList(),
        ).forEach { (value, problems) ->
            problemsAfter(OFFICES, QA, "$QA\n    fence: $value") shouldBe problems.map { "pool/offices.yaml: panda: $it" }
        }
    }
}) {
    private companion object {
        const val QA = "qa: {vendor: claude}"
    }
}
