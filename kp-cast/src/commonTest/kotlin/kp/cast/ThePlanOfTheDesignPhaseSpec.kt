package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The plan of the design phase, held by `artefact-check` (KT-a S2.3 T1; kt/contracts.md §6; the list's flags 1 and 2): a
 * file bound to the type `plan-of-the-design-phase` keeps its type's `check`, then §6 — one fenced `yaml` block in the
 * section `plan`, its fields, and §6's rules, each with a rule id of its own. Each case writes the plan in its temporary
 * folder and reads the fixture cast of [Plans].
 */
class ThePlanOfTheDesignPhaseSpec : FunSpec({
    fun check(text: String, use: (Ran, String) -> Unit = { _, _ -> }): Ran = withCast(mapOf("project/${Plans.PLAN}" to text)) { folder ->
        val file = "$folder/project/${Plans.PLAN}"
        entry(listOf("artefact-check", "--cast", "${Plans.cast}", "--project", "$folder/project", file), disk, { null }, StandIn()).also { use(it, file) }
    }

    /** The one finding of [text]: its rule, and the line that names it, which holds [words]. */
    fun finding(text: String, rule: String, vararg words: String) {
        val ran = check(text)
        ran.rules() shouldBe listOf(rule)
        words.forEach { ran.printed.single() shouldContain it }
        ran.exit shouldBe 1
    }

    fun breaks(vararg changes: Pair<String, String>) = Plans.plan(Plans.block(*changes))

    test("the fixture cast holds, and a plan as §6's example writes it holds: exit 0, no line") {
        entry(listOf("cast-check", "--cast", "${Plans.cast}"), disk) { null } shouldBe Ran(emptyList(), 0)
        check(Plans.plan()) shouldBe Ran(emptyList(), 0)
    }

    test("the section plan holds exactly one fenced yaml block: none, or two, is the finding plan-block") {
        finding(Plans.plan().replace("```yaml\n", "```text\n"), "plan-block", "no fenced yaml block")
        finding(Plans.plan().replace("## 2. The status", "```yaml\neffort: KT-a\n```\n\n## 2. The status"), "plan-block", "2 fenced yaml blocks")
        // A block of another language beside it is prose: the yaml block is still the one.
        check(Plans.plan(prose = "The set.\n\n```text\nnot the plan\n```")) shouldBe Ran(emptyList(), 0)
    }

    test("a block that is not YAML is exit 2, named") {
        check(Plans.plan("effort: [KT-a\noutcomes: ]\n")) { ran, file ->
            ran.exit shouldBe 2
            ran.errors.single() shouldContain "$file: unreadable: "
            ran.errors.single() shouldContain "the block of the section plan"
        }
    }

    test("each field of the block missing, alone: field-missing, named") {
        mapOf(
            "effort" to ("effort: KT-a\n" to ""),
            "outcomes" to ("outcomes: [architecture]\n" to ""),
            "set[1].id" to ("  - id: 2\n    type: design\n" to "  - type: design\n"),
            "set[1].type" to ("    type: design\n" to ""),
            "set[1].paths" to ("    paths: [kt/design/design.md]\n" to ""),
            "set[1].by" to ("    by: {personality: author, crafts: [design], profiles: []}\n    why: required\n    gated_by: [1]" to "    why: required\n    gated_by: [1]"),
            "set[0].by.personality" to ("{personality: author, crafts: [framing]" to "{crafts: [framing]"),
            "set[0].by.crafts" to ("crafts: [framing], " to ""),
            "set[0].by.profiles" to ("[framing], profiles: [keporkak]}" to "[framing]}"),
            "set[0].why" to ("    why: required\n    gated_by: []\n" to "    gated_by: []\n"),
            "set[0].gated_by" to ("    gated_by: []\n" to ""),
        ).forEach { (field, change) -> finding(breaks(change), "field-missing", field) }
        // The set itself: then no entry is there to break a rule, and its one finding is that.
        finding(Plans.plan("effort: KT-a\noutcomes: [architecture]\n"), "field-missing", "set")
    }

    test("each field of the block misshapen, alone: field-shape, named") {
        mapOf(
            "effort" to ("effort: KT-a" to "effort: [KT-a]"),
            "outcomes" to ("outcomes: [architecture]" to "outcomes: architecture"),
            "set[1].id" to ("  - id: 2\n" to "  - id: [2]\n"),
            "set[1].type" to ("    type: design\n" to "    type: {id: design}\n"),
            "set[1].paths" to ("    paths: [kt/design/design.md]\n" to "    paths: kt/design/design.md\n"),
            "set[1].by" to ("    by: {personality: author, crafts: [design], profiles: []}\n    why: required\n    gated_by: [1]" to "    by: author\n    why: required\n    gated_by: [1]"),
            "set[0].by.personality" to ("{personality: author, crafts: [framing]" to "{personality: [author], crafts: [framing]"),
            "set[0].by.crafts" to ("crafts: [framing], " to "crafts: framing, "),
            "set[0].by.profiles" to ("profiles: [keporkak]}\n    why: required\n    gated_by: []" to "profiles: keporkak}\n    why: required\n    gated_by: []"),
            "set[2].why" to ("    why: decided\n" to "    why: wanted\n"),
            "set[0].gated_by" to ("    gated_by: []\n" to "    gated_by: none\n"),
        ).forEach { (field, change) -> finding(breaks(change), "field-shape", field) }
        finding(Plans.plan("- effort: KT-a\n"), "field-shape", "a mapping")
        finding(Plans.plan(Plans.BLOCK.replace("set:\n", "set: {}\n").lines().takeWhile { !it.startsWith("  ") }.joinToString("\n") + "\n"), "field-shape", "set")
    }

    test("at: only with why taken-over, required with it, one hash of §4 a path") {
        val taken = "    why: required\n    gated_by: []\n" to "    why: taken-over\n    gated_by: []\n"
        val hashes = "    at: [3f9c0a17be21, 77a1c2d09e45]\n"
        check(breaks(taken.first to taken.second + hashes)) shouldBe Ran(emptyList(), 0)
        finding(breaks(taken), "field-missing", "set[0].at", "taken-over")
        finding(breaks("    why: decided\n" to "    why: decided\n    at: 3f9c0a17be21\n"), "field-shape", "set[2].at", "only with why: taken-over")
        finding(breaks(taken.first to taken.second + "    at: [3f9c0a17be21, draft]\n"), "field-shape", "set[0].at[1]", "12 hex digits")
        // One path, one hash: the example's scalar form.
        check(breaks("    why: decided\n" to "    why: taken-over\n    at: \"3f9c0a17be21\"\n")) shouldBe Ran(emptyList(), 0)
    }

    test("a taken-over entry with fewer hashes than paths: field-shape, named") {
        finding(
            breaks("    why: required\n    gated_by: []\n" to "    why: taken-over\n    gated_by: []\n    at: \"3f9c0a17be21\"\n"),
            "field-shape", "set[0].at", "2 paths", "1 hash",
        )
    }

    test("an id stands once in the set") {
        finding(breaks("  - id: 3\n" to "  - id: 2\n"), "field-shape", "set[2].id", "'2'")
    }

    test("plan-type: every type and every outcome is a type of the cast") {
        finding(breaks("    type: detailed-design\n" to "    type: sketch\n"), "plan-type", "set[2]", "'sketch'")
        finding(breaks("outcomes: [architecture]" to "outcomes: [architecture, roadmap]"), "plan-type", "outcomes", "'roadmap'")
    }

    test("plan-personality: by.personality is a personality of the cast") {
        finding(breaks("{personality: author, crafts: [design], profiles: []}\n    why: decided" to "{personality: designer, crafts: [design], profiles: []}\n    why: decided"),
            "plan-personality", "set[2]", "'designer'")
    }

    test("plan-closure: each type of the closure of outcomes by requires has an entry that is required or taken-over") {
        finding(breaks("    type: frame\n    paths: [kt/design/01-frame-and-forks.md, kt/design/02-qb-grill.md]\n    by: {personality: author, crafts: [framing], profiles: [keporkak]}\n    why: required" to
            "    type: frame\n    paths: [kt/design/01-frame-and-forks.md, kt/design/02-qb-grill.md]\n    by: {personality: author, crafts: [framing], profiles: [keporkak]}\n    why: decided"),
            "plan-closure", "'frame'")
        // The outcome itself is in its closure.
        finding(breaks("    why: required\n    gated_by: [2]\n" to "    why: decided\n    gated_by: [2]\n"), "plan-closure", "'architecture'")
    }

    // S3.2 flag 7 (Collite/keporkak#264): an id the closure reaches by requires that is no type of the cast is named.
    test("plan-closure: a type of the closure requires an id the cast does not hold — named, with the type that requires it") {
        val fixture = Plans.cast.parent!!
        val copied = disk.listRecursively(fixture).filter { disk.metadata(it).isRegularFile }
            .associate { it.relativeTo(fixture).segments.joinToString("/") to disk.read(it) { readUtf8() } }
        val ghostly = copied + ("cast/types/frame/TYPE.md" to copied.getValue("cast/types/frame/TYPE.md").replace("requires: []", "requires: [ghost]"))
        withCast(ghostly + ("project/${Plans.PLAN}" to Plans.plan(Plans.BLOCK))) { folder ->
            val ran = entry(listOf("artefact-check", "--cast", "$folder/cast", "--project", "$folder/project", "$folder/project/${Plans.PLAN}"), disk, { null }, StandIn())
            ran.printed.filter { ": plan-closure: " in it } shouldBe listOf(
                "$folder/project/${Plans.PLAN}: plan-closure: plan.outcomes: the type 'frame' of their closure by requires names the type 'ghost', and types/ghost/TYPE.md is not there",
            )
            ran.exit shouldBe 1
        }
    }

    test("plan-requires: a required entry's gated_by holds an entry of each type its type requires") {
        finding(breaks("    why: required\n    gated_by: [2]\n" to "    why: required\n    gated_by: [3]\n"), "plan-requires", "set[3]", "'design'")
    }

    test("plan-gated-by: gated_by names ids of the set, and has no cycle") {
        finding(breaks("    why: decided\n    gated_by: [2]\n" to "    why: decided\n    gated_by: [2, 9]\n"), "plan-gated-by", "set[2]", "'9'")
        finding(breaks("    why: required\n    gated_by: []\n" to "    why: required\n    gated_by: [3]\n"), "plan-gated-by", "cycle", "1 → 3 → 2 → 1")
        finding(breaks("    why: decided\n    gated_by: [2]\n" to "    why: decided\n    gated_by: [2, 3]\n"), "plan-gated-by", "cycle", "3 → 3")
    }

    test("plan-exit-review: exactly one entry of type exit-review, mandatory, gated by every other id") {
        val exit = "  - id: 5\n    type: exit-review\n    paths: [kt/review-001.md]\n    by: {personality: reviewer, crafts: [], profiles: []}\n    why: mandatory\n    gated_by: [1, 2, 3, 4]\n"
        finding(breaks(exit to ""), "plan-exit-review", "no entry")
        finding(breaks("    why: mandatory\n" to "    why: decided\n"), "plan-exit-review", "set[4]", "mandatory")
        finding(breaks("gated_by: [1, 2, 3, 4]" to "gated_by: [1, 2, 4]"), "plan-exit-review", "set[4]", "'3'")
        // Two: the count is the one cause; each is gated by the four others, so no cycle stands between them.
        finding(breaks(exit to exit + exit.replace("id: 5", "id: 6").replace("review-001", "review-002")), "plan-exit-review", "2 entries")
    }

    test("plan-crafts: by.crafts holds every craft of the entry's type, each a craft of the cast") {
        finding(breaks("crafts: [technical-architecture]" to "crafts: []"), "plan-crafts", "set[3]", "'technical-architecture'")
        finding(breaks("crafts: [framing]" to "crafts: [framing, juggling]"), "plan-crafts", "set[0]", "'juggling'")
    }

    test("plan-profiles: each name of by.profiles is a file docs/profiles/<name>.md beside the cast (contracts §2.4)") {
        finding(breaks("crafts: [framing], profiles: [keporkak]" to "crafts: [framing], profiles: [keporkak, nowhere]"), "plan-profiles", "set[0]", "docs/profiles/nowhere.md")
    }

    test("two rules broken at once: both named") {
        check(breaks("    type: detailed-design\n" to "    type: sketch\n", "crafts: [technical-architecture]" to "crafts: []")).let {
            it.rules() shouldContainExactlyInAnyOrder listOf("plan-type", "plan-crafts")
            it.exit shouldBe 1
        }
    }

    test("the type's own check runs first and still holds: a missing section is named once, by the type") {
        check(Plans.plan().replace(" {#plan}", "")) { ran, file ->
            ran shouldBe Ran(listOf("$file: section-missing: no heading '## … {#plan}'; the type 'plan-of-the-design-phase' requires the section plan"), 1)
        }
    }

    test("a file of another type is not held to §6") {
        check(Plans.plan().replace("type: plan-of-the-design-phase", "type: design")) shouldBe Ran(emptyList(), 0)
    }
})
