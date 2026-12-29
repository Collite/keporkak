package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * `walk` (KT-a S1.3 T2; kt/contracts.md §8; architecture §4, FC-15): a type's closure by `requires`, predecessors first,
 * one type a line with its crafts; with `--title`, whether the title's crafts make each. Over [Artefacts.cast]: design ←
 * plan ← stage-list (which requires design too), and findings, the reviewer's own, requiring plan.
 */
class TheWalkSpec : FunSpec({
    /** `walk` with [arguments] over [Artefacts.cast] changed by [files]; the folder taken off. */
    fun walk(vararg arguments: String, files: Map<String, String> = emptyMap(), env: Map<String, String> = emptyMap()): Ran =
        withCast(Artefacts.cast + files) { folder ->
            val ran = entry(listOf("walk", "--cast", "$folder/cast") + arguments, disk, env::get, StandIn())
            Ran(ran.printed.map { it.replace("$folder/", "") }, ran.exit, ran.errors.map { it.replace("$folder/", "") })
        }

    /** The cast's TYPE.md of [id] with [old] replaced by [new]. */
    fun type(id: String, old: String, new: String) = "cast/types/$id/TYPE.md".let { mapOf(it to Artefacts.cast.getValue(it).replace(old, new)) }

    test("walk of one type prints its closure by requires, predecessors first, one type a line with its crafts") {
        walk("plan") shouldBe Ran(listOf("design: crafts design", "plan: crafts planning"), 0)
    }

    test("a type reached by two ways is printed once; several types asked give one closure") {
        walk("stage-list") shouldBe Ran(listOf("design: crafts design", "plan: crafts planning", "stage-list: crafts planning"), 0)
        walk("stage-list", "plan", "design") shouldBe Ran(listOf("design: crafts design", "plan: crafts planning", "stage-list: crafts planning"), 0)
    }

    test("a type of a personality's own is printed with the personality") {
        walk("findings") shouldBe Ran(listOf("design: crafts design", "plan: crafts planning", "findings: own type of the personality reviewer"), 0)
    }

    test("a type's craft that is not in the cast exits 1 and says which") {
        walk("plan", files = type("plan", "crafts: [planning]", "crafts: [planning, testing]")) shouldBe Ran(listOf(
            "design: crafts design",
            "plan: crafts planning, testing",
            "cast/types/plan/TYPE.md: walk-craft: the type 'plan' names the craft 'testing', and crafts/testing/CRAFT.md is not there",
        ), 1)
    }

    test("a type's craft that stands only under a title's unwritten exits 1 and says which") {
        walk("plan", files = type("plan", "crafts: [planning]", "crafts: [planning, mapping]")) shouldBe Ran(listOf(
            "design: crafts design",
            "plan: crafts planning, mapping",
            "cast/types/plan/TYPE.md: walk-craft: the type 'plan' names the craft 'mapping', and it is unwritten (titles/designer.md)",
        ), 1)
    }

    test("walk --title says, per type of the closure, whether the title's crafts make it; exit 1 when one is not made, naming the type and the craft") {
        walk("stage-list", "--title", "designer") shouldBe Ran(listOf(
            "design: crafts design · designer: not made, it lacks the craft 'design'",
            "plan: crafts planning · designer: made",
            "stage-list: crafts planning · designer: made",
        ), 1)
        walk("plan", "--title", "designer", files = type("design", "crafts: [design]", "crafts: [planning]")) shouldBe
            Ran(listOf("design: crafts planning · designer: made", "plan: crafts planning · designer: made"), 0)
    }

    test("walk --title: a craft the title holds only as unwritten does not make a type; an own type is made by its personality alone") {
        val mapped = type("plan", "crafts: [planning]", "crafts: [planning, mapping]")
        walk("plan", "--title", "designer", files = mapped + type("design", "crafts: [design]", "crafts: [planning]")).printed shouldBe listOf(
            "design: crafts planning · designer: made",
            "plan: crafts planning, mapping · designer: not made, it lacks the craft 'mapping' (unwritten)",
            "cast/types/plan/TYPE.md: walk-craft: the type 'plan' names the craft 'mapping', and it is unwritten (titles/designer.md)",
        )
        // The title names mapping among its crafts and under unwritten, as the fixture cast's designer does: still not made.
        val named = mapOf("cast/titles/designer.md" to Artefacts.cast.getValue("cast/titles/designer.md").replace("crafts: [planning]", "crafts: [planning, mapping]"))
        walk("plan", "--title", "designer", files = mapped + named + type("design", "crafts: [design]", "crafts: [planning]")).printed[1] shouldBe
            "plan: crafts planning, mapping · designer: not made, it lacks the craft 'mapping' (unwritten)"
        val reviewer = mapOf("cast/titles/reviewer.md" to "---\nform: 1\nkind: title\nid: reviewer\npersonality: reviewer\ncrafts: []\nunwritten: []\nlenses: []\n---\n")
        walk("findings", "--title", "reviewer", "--title", "designer", files = reviewer + type("plan", "requires: [design]", "requires: []")) shouldBe Ran(listOf(
            "plan: crafts planning · reviewer: not made, it lacks the craft 'planning' · designer: made",
            "findings: own type of the personality reviewer · reviewer: made · designer: not made, it is the reviewer's own",
        ), 0)
    }

    // AF-25 (kt/architecture.md §9; KT-a S2.4 flag 5): with --title, 1 when a type of the closure is made by none of the
    // titles named; a personality's own type is skipped before the question. Each line still says per title made or why not.
    val architect = mapOf("cast/titles/architect.md" to "---\nform: 1\nkind: title\nid: architect\npersonality: author\ncrafts: [design]\nunwritten: []\nlenses: []\n---\n")

    test("AF-25: two titles that between them make every type of the closure exit 0") {
        walk("stage-list", "--title", "designer", "--title", "architect", files = architect) shouldBe Ran(listOf(
            "design: crafts design · designer: not made, it lacks the craft 'design' · architect: made",
            "plan: crafts planning · designer: made · architect: not made, it lacks the craft 'planning'",
            "stage-list: crafts planning · designer: made · architect: not made, it lacks the craft 'planning'",
        ), 0)
    }

    test("AF-25: the same two titles with a type neither makes exit 1, that type's line saying so for each") {
        val testing = mapOf("cast/crafts/testing/CRAFT.md" to "---\nform: 1\nkind: craft\nid: testing\nmakes: [plan]\nhandles: []\nresources: [project-repo]\nmade_from: []\n---\n## How\n")
        walk("plan", "--title", "designer", "--title", "architect", files = architect + testing + type("plan", "crafts: [planning]", "crafts: [planning, testing]")) shouldBe Ran(listOf(
            "design: crafts design · designer: not made, it lacks the craft 'design' · architect: made",
            "plan: crafts planning, testing · designer: not made, it lacks the craft 'testing' · architect: not made, it lacks the craft 'planning' and the craft 'testing'",
        ), 1)
    }

    test("AF-25: one title alone that lacks a type exits 1, as before") {
        walk("plan", "--title", "architect", files = architect) shouldBe Ran(listOf(
            "design: crafts design · architect: made",
            "plan: crafts planning · architect: not made, it lacks the craft 'planning'",
        ), 1)
    }

    test("AF-25: a personality's own type under titles of other personalities is not counted: 0") {
        walk("findings", "--title", "designer", "--title", "architect", files = architect) shouldBe Ran(listOf(
            "design: crafts design · designer: not made, it lacks the craft 'design' · architect: made",
            "plan: crafts planning · designer: made · architect: not made, it lacks the craft 'planning'",
            "findings: own type of the personality reviewer · designer: not made, it is the reviewer's own · architect: not made, it is the reviewer's own",
        ), 0)
    }

    test("walk --title of an id that is no title exits 1 and names it") {
        walk("plan", "--title", "coder") shouldBe Ran(listOf(
            "design: crafts design",
            "plan: crafts planning",
            "cast/titles/coder.md: walk-title: 'coder' is no title of the cast",
        ), 1)
    }

    test("walk of an id that is no type exits 1; so does a requires that names one") {
        walk("roadmap") shouldBe Ran(listOf("cast/types/roadmap/TYPE.md: walk-type: 'roadmap' is no type of the cast"), 1)
        walk("plan", files = type("plan", "requires: [design]", "requires: [design, vision]")) shouldBe Ran(listOf(
            "design: crafts design",
            "plan: crafts planning",
            "cast/types/plan/TYPE.md: walk-type: requires names the type 'vision', and types/vision/TYPE.md is not there",
        ), 1)
    }

    test("walk ends on a cycle of requires and names it") {
        walk("stage-list", files = type("design", "requires: []", "requires: [stage-list]")) shouldBe
            Ran(listOf("cast/types/stage-list/TYPE.md: walk-cycle: stage-list → plan → design → stage-list"), 1)
    }

    test("walk reads no project and no state: \$KP_PROJECT is not read; --project is taken and nothing is read from it (S3.2 flag 5)") {
        walk("plan", env = mapOf("KP_PROJECT" to "/no/such/folder")) shouldBe Ran(listOf("design: crafts design", "plan: crafts planning"), 0)
        walk("plan", "--project", "/no/such/folder") shouldBe Ran(listOf("design: crafts design", "plan: crafts planning"), 0)
    }

    test("--project with no folder after it is exit 2, as for every command") {
        walk("plan", "--project").let {
            it.exit shouldBe 2
            it.errors.single() shouldContain "--project names no folder"
        }
    }

    test("-v is taken: the closure's lines are printed without it and with it, the same (S3.2 flag 5)") {
        walk("plan", "-v") shouldBe walk("plan")
        walk("plan", "-v").printed shouldBe listOf("design: crafts design", "plan: crafts planning")
    }

    test("--json: one object a line — the closure's lines level ok, rule walk, the type's file as path; each cause level fail with its rule") {
        walk("plan", "--json", files = type("plan", "crafts: [planning]", "crafts: [planning, testing]")) shouldBe Ran(listOf(
            """{"level":"ok","path":"cast/types/design/TYPE.md","rule":"walk","text":"design: crafts design"}""",
            """{"level":"ok","path":"cast/types/plan/TYPE.md","rule":"walk","text":"plan: crafts planning, testing"}""",
            """{"level":"fail","path":"cast/types/plan/TYPE.md","rule":"walk-craft","text":"the type 'plan' names the craft 'testing', and crafts/testing/CRAFT.md is not there"}""",
        ), 1)
        walk("plan", "--json", "--title", "architect", files = architect).printed shouldBe listOf(
            """{"level":"ok","path":"cast/types/design/TYPE.md","rule":"walk","text":"design: crafts design · architect: made"}""",
            """{"level":"fail","path":"cast/types/plan/TYPE.md","rule":"walk","text":"plan: crafts planning · architect: not made, it lacks the craft 'planning'"}""",
        )
        walk("stage-list", "--json", files = type("design", "requires: []", "requires: [stage-list]")).printed shouldBe listOf(
            """{"level":"fail","path":"cast/types/stage-list/TYPE.md","rule":"walk-cycle","text":"stage-list → plan → design → stage-list"}""",
        )
    }

    test("walk with no type exits 2") {
        walk() shouldBe Ran(emptyList(), 2, listOf("kp-cast: walk: no type named; walk takes <type>… [--title <id>]…"))
    }
})
