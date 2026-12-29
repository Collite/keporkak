package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

/**
 * `artefact-check` (KT-a S1.3 T1; kt/contracts.md §2.7, §3, §4, §8; the list's flags 2 and 4): a file is held to the
 * form of the type its `type:` names. Each spec writes [Artefacts.cast] under `cast/` of a temporary checkout and its
 * artefacts beside it; the lines are shown with that folder taken off. No program is started: the stand-in answers.
 */
class TheArtefactCheckSpec : FunSpec({
    /** `artefact-check` over [paths] of [files] in a checkout that holds the cast, with [options]; the folder taken off. */
    fun check(files: Map<String, String>, vararg paths: String, options: List<String> = emptyList(), run: Runner = StandIn()): Ran =
        withCast(Artefacts.cast + files) { temporary ->
            val folder = disk.canonicalize(temporary)
            val arguments = listOf("artefact-check", "--cast", "$folder/cast", "--project", "$folder") + options + paths.map { "$folder/$it" }
            val ran = entry(arguments, disk, { null }, run)
            Ran(ran.printed.map { it.replace("$folder/", "") }, ran.exit, ran.errors.map { it.replace("$folder/", "") })
        }

    /** The plan with [old] replaced by [new]. */
    fun plan(old: String, new: String) = mapOf("kt/plan.md" to Artefacts.plan.replace(old, new))

    test("a plan that keeps its type holds: exit 0 and no line; with -v one ok line") {
        check(mapOf("kt/plan.md" to Artefacts.plan), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(mapOf("kt/plan.md" to Artefacts.plan), "kt/plan.md", options = listOf("-v")) shouldBe
            Ran(listOf("kt/plan.md: ok: the plan holds"), 0)
    }

    test("a file with no front matter is no artefact, and the run still exits 0") {
        check(mapOf("README.md" to "# A readme\n\nNo front matter.\n"), "README.md") shouldBe
            Ran(listOf("README.md: no-artefact: no artefact: it has no front matter (kt/contracts.md §3)"), 0)
    }

    test("a type: that the cast does not hold fails and names it") {
        check(plan("type: plan", "type: roadmap"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: artefact-type: type is 'roadmap', and the cast holds no types/roadmap/TYPE.md"), 1)
        check(plan("type: plan\n", ""), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: artefact-type: has front matter and no type: — which type is it?"), 1)
    }

    test("each field of the type's check.front_matter missing fails, naming the field; fields of §3 beyond them pass") {
        listOf("effort: KT-a\n", "state: draft\n", "date: 2026-12-22\n").forEach { line ->
            val field = line.substringBefore(":")
            check(plan(line, ""), "kt/plan.md") shouldBe
                Ran(listOf("kt/plan.md: field-missing: $field is missing; the type 'plan' requires it in check.front_matter"), 1)
        }
        val noMadeFrom = Artefacts.plan.replace(Regex("made_from:\n(  - .*\n)+"), "")
        check(mapOf("kt/plan.md" to noMadeFrom), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-missing: made_from is missing; the type 'plan' requires it in check.front_matter"), 1)
        // design requires type alone: §3's other fields may be absent, and persona, size, checked stand beside them.
        check(mapOf("kt/design.md" to "---\ntype: design\npersona: designer\nsize: S\nchecked: yes\n---\n"), "kt/design.md") shouldBe Ran(emptyList(), 0)
    }

    test("effort that is no scalar fails") {
        check(plan("effort: KT-a", "effort: [KT-a, KP]"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-shape: effort is a list, not a scalar"), 1)
    }

    test("state other than draft or checked fails") {
        check(plan("state: draft", "state: checked"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(plan("state: draft", "state: ratified"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-shape: state is 'ratified', not one of draft, checked"), 1)
    }

    test("made_from as a list of bare strings passes, as mappings with path and at passes, as anything else fails") {
        check(plan("  - {path: kt/design/frame.md, at: 3f9c0a17be21}", "  - kt/design/frame.md"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(plan("  - kt/design/design.md", "  - {path: kt/design/design.md, at: \"Collite/keporkak@8fbba0b\"}"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(plan("  - {path: kt/design/frame.md, at: 3f9c0a17be21}", "  - {path: kt/design/frame.md}"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-shape: made_from[1] is a mapping without at; an entry is a path, or a mapping of path and at"), 1)
        check(plan("  - {path: kt/design/frame.md, at: 3f9c0a17be21}", "  - {path: kt/design/frame.md, at: 3f9c0a17be21, by: me}"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-shape: made_from[1] has by; an entry is a path, or a mapping of path and at"), 1)
        check(plan("  - {path: kt/design/frame.md, at: 3f9c0a17be21}", "  - [kt/design/frame.md]"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-shape: made_from[1] is a list; an entry is a path, or a mapping of path and at"), 1)
        val scalar = Artefacts.plan.replace(Regex("made_from:\n(  - .*\n)+"), "made_from: kt/design/design.md\n")
        check(mapOf("kt/plan.md" to scalar), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-shape: made_from is 'kt/design/design.md', not a list"), 1)
    }

    test("a date that is no day of the calendar fails") {
        check(plan("date: 2026-12-22", "date: 2026-13-45"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: field-shape: date is '2026-13-45', not a day (yyyy-mm-dd)"), 1)
    }

    test("a heading of check.headings missing, or out of order, fails; a heading inside a code block does not count") {
        check(plan("## 2. Stages {#status}", "## Two. Stages {#status}"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: heading-missing: the heading '## 2. Stages' is missing"), 1)
        val swapped = Artefacts.plan.substringBefore("## 1. Phases") + "## 2. Stages {#status}\nOne stage.\n\n## 1. Phases {#plan}\nOne phase.\n"
        check(mapOf("kt/plan.md" to swapped), "kt/plan.md").printed shouldContain
            "kt/plan.md: heading-order: the heading '## 1. Phases' stands after '## 2. Stages'; the type names them in the order '## 1. Phases' · '## 2. Stages'"
        val fenced = Artefacts.plan.replace("## 2. Stages {#status}\n", "```\n## 2. Stages {#status}\n```\n")
        check(mapOf("kt/plan.md" to fenced), "kt/plan.md").printed shouldContain
            "kt/plan.md: heading-missing: the heading '## 2. Stages' is missing"
    }

    test("an id of check.sections missing as {#id}, there twice, or only inside a code block fails") {
        check(plan("## 2. Stages {#status}", "## 2. Stages"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: section-missing: no heading '## … {#status}'; the type 'plan' requires the section status"), 1)
        check(plan("One stage.", "One stage.\n\n## 3. More {#plan}"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: section-twice: the section plan stands at lines 13 and 19; an id stands once"), 1)
        check(plan("## 2. Stages {#status}", "## 2. Stages\n~~~\n## Inside {#status}\n~~~"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: section-missing: no heading '## … {#status}'; the type 'plan' requires the section status"), 1)
    }

    test("a line ending in two blanks fails with its number; the same line in a code block passes; fences by backticks and by tildes") {
        check(plan("One phase.", "One phase.  "), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: line-break: line 14 ends in two blanks, a line break the hash does not see (kt/contracts.md §4)"), 1)
        check(plan("One phase.", "One phase. "), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(plan("One phase.", "```\nOne phase.  \n```"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(plan("One phase.", "~~~text\nOne phase.   \n~~~"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
    }

    test("a front-matter line ending in two blanks fails with its number in the file, as a body line does (review-004 B1)") {
        check(plan("effort: KT-a", "effort: KT-a  "), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: line-break: line 3 ends in two blanks, a line break the hash does not see (kt/contracts.md §4)"), 1)
    }

    test("a file with CRLF line ends is read as one with LF (flag 6)") {
        check(mapOf("kt/plan.md" to Artefacts.plan.replace("\n", "\r\n")), "kt/plan.md") shouldBe Ran(emptyList(), 0)
    }

    test("a file dated before its type's since gets its note and exits 0; with a breach beside it, 1") {
        check(plan("date: 2026-12-22", "date: 2026-12-20"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: older-than-type: dated 2026-12-20, older than its type: the type 'plan' holds since 2026-12-21"), 0)
        check(plan("date: 2026-12-22", "date: \"2026-12-21\""), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(mapOf("kt/plan.md" to Artefacts.plan.replace("date: 2026-12-22", "date: 2026-12-20").replace("state: draft", "state: done")), "kt/plan.md") shouldBe Ran(listOf(
            "kt/plan.md: field-shape: state is 'done', not one of draft, checked",
            "kt/plan.md: older-than-type: dated 2026-12-20, older than its type: the type 'plan' holds since 2026-12-21",
        ), 1)
    }

    test("several files: each judged, every finding printed, the exit the worst") {
        val files = mapOf(
            "README.md" to "# No front matter\n",
            "kt/plan.md" to Artefacts.plan.replace("state: draft", "state: open"),
            "kt/other.md" to Artefacts.plan.replace("type: plan", "type: roadmap"),
            "kt/design.md" to "---\ntype: design\n---\n",
        )
        check(files, "README.md", "kt/plan.md", "kt/other.md", "kt/design.md") shouldBe Ran(listOf(
            "README.md: no-artefact: no artefact: it has no front matter (kt/contracts.md §3)",
            "kt/plan.md: field-shape: state is 'open', not one of draft, checked",
            "kt/other.md: artefact-type: type is 'roadmap', and the cast holds no types/roadmap/TYPE.md",
        ), 1)
        val unreadable = check(files, "kt/design.md", "kt/missing.md", "kt/plan.md")
        unreadable.exit shouldBe 2
        unreadable.printed shouldBe listOf("kt/plan.md: field-shape: state is 'open', not one of draft, checked")
        unreadable.errors.size shouldBe 1
    }

    test("with --json, one object a line with its level: note, fail, ok") {
        val files = mapOf("README.md" to "no front matter\n", "kt/plan.md" to Artefacts.plan.replace("state: draft", "state: open"), "kt/design.md" to "---\ntype: design\n---\n")
        check(files, "README.md", "kt/plan.md", "kt/design.md", options = listOf("--json", "-v")).printed shouldBe listOf(
            """{"level":"note","path":"README.md","rule":"no-artefact","text":"no artefact: it has no front matter (kt/contracts.md §3)"}""",
            """{"level":"fail","path":"kt/plan.md","rule":"field-shape","text":"state is 'open', not one of draft, checked"}""",
            """{"level":"ok","path":"kt/design.md","rule":"ok","text":"the design holds"}""",
        )
    }

    test("a file that is not there, no file named, and no cast each exit 2 and say which") {
        check(emptyMap(), "kt/missing.md").let {
            it.exit shouldBe 2
            it.errors.single().startsWith("kt/missing.md: unreadable: ") shouldBe true
        }
        withCast(Artefacts.cast) { folder ->
            entry(listOf("artefact-check", "--cast", "$folder/cast"), disk, { null }, StandIn()) shouldBe
                Ran(emptyList(), 2, listOf("kp-cast: artefact-check: no file named; artefact-check takes <file>…"))
            entry(listOf("artefact-check", "x.md"), disk, { null }, StandIn()) shouldBe
                Ran(emptyList(), 2, listOf("kp-cast: artefact-check: no cast: give --cast DIR, or set KP_CAST"))
        }
    }

    test("a cast that fails cast-check is still read: its findings are cast-check's, not artefact-check's") {
        val broken = mapOf("cast/tones/holmes.md" to "---\nform: 1\nkind: tone\nid: holmes\ndefault: true\n---\n## How you speak\n")
        check(broken + mapOf("kt/design.md" to "---\ntype: design\n---\n"), "kt/design.md") shouldBe Ran(emptyList(), 0)
    }

    test("a type with no check.command starts nothing") {
        val stand = StandIn()
        check(mapOf("kt/plan.md" to Artefacts.plan, "kt/design.md" to "---\ntype: design\n---\n"), "kt/plan.md", "kt/design.md", run = stand).exit shouldBe 0
        stand.calls.shouldBeEmpty()
    }

    // AF-19 (kt/contracts.md §2.7, "How an artefact's headings are held"; KT-a S2.3 flag 10): by name, in the type's order,
    // other headings free before, between and after them. The cast's own files keep §2's strict rule.
    test("AF-19: a heading with a parenthesis or an id after its name is found by its name") {
        check(plan("## 1. Phases {#plan}", "## 1. Phases (KT-a S2.3) {#plan}"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        check(plan("## 2. Stages {#status}", "## 2. Stages (two of them)   {#status}"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
    }

    test("AF-19: a heading before, between and after the named ones is free") {
        val free = Artefacts.plan.replace("## 1. Phases", "## Flags\nFree.\n\n## 1. Phases").replace("## 2. Stages", "## 1b. Open questions\nFree.\n\n## 2. Stages") + "\n## After\nFree.\n"
        check(mapOf("kt/plan.md" to free), "kt/plan.md") shouldBe Ran(emptyList(), 0)
    }

    test("AF-19: a heading whose name only begins with a named one is not it") {
        check(plan("## 2. Stages {#status}", "## 2. Stages per phase {#status}"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: heading-missing: the heading '## 2. Stages' is missing"), 1)
        check(plan("## 1. Phases {#plan}", "## 1. Phases. {#plan}"), "kt/plan.md").printed shouldBe
            listOf("kt/plan.md: heading-missing: the heading '## 1. Phases' is missing")
    }

    test("AF-19: two named ones in the wrong order: heading-order; one missing: heading-missing") {
        val swapped = Artefacts.plan.substringBefore("## 1. Phases") + "## Flags\n\n## 2. Stages {#status}\nOne stage.\n\n## 1. Phases {#plan}\nOne phase.\n"
        check(mapOf("kt/plan.md" to swapped), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: heading-order: the heading '## 1. Phases' stands after '## 2. Stages'; the type names them in the order '## 1. Phases' · '## 2. Stages'"), 1)
        check(plan("## 1. Phases {#plan}", "## Phases {#plan}"), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: heading-missing: the heading '## 1. Phases' is missing"), 1)
    }

    // S3.2 flag 7 (Collite/keporkak#266): a named heading that stands more than once holds heading-order when some choice
    // of one occurrence each stands in the type's order.
    test("AF-19: a named heading that stands twice holds the order when one choice of occurrences stands in it; none: heading-order") {
        val body = Artefacts.plan.substringBefore("## 1. Phases")
        val twice = body + "## 2. Stages\nAn early one.\n\n## 1. Phases {#plan}\nOne phase.\n\n## 2. Stages {#status}\nOne stage.\n"
        check(mapOf("kt/plan.md" to twice), "kt/plan.md") shouldBe Ran(emptyList(), 0)
        val none = body + "## 2. Stages {#status}\nOne stage.\n\n## 2. Stages\nAgain.\n\n## 1. Phases {#plan}\nOne phase.\n"
        check(mapOf("kt/plan.md" to none), "kt/plan.md") shouldBe
            Ran(listOf("kt/plan.md: heading-order: the heading '## 1. Phases' stands after '## 2. Stages'; the type names them in the order '## 1. Phases' · '## 2. Stages'"), 1)
    }

    test("AF-20: a type that names no heading holds for any headings, or none") {
        check(mapOf("kt/design.md" to "---\ntype: design\n---\n## Z\n## A (a)\n## Z\n"), "kt/design.md") shouldBe Ran(emptyList(), 0)
        check(mapOf("kt/design.md" to "---\ntype: design\n---\nNo heading.\n"), "kt/design.md") shouldBe Ran(emptyList(), 0)
    }

    test("AF-19: a file of the cast keeps the strict rule — its first headings, whole lines, in order") {
        val resource = FORMS.first { it.kind == "resource" }
        val fields = readYaml("form: 1\nkind: resource\nid: r\ngranted_by: project-owner\nborder: read-only\n") as Tree.Mapping
        hold(resource, fields, "## What it is (more)\n## How a worker reaches it\n").map { it.rule } shouldBe listOf("heading-missing")
        hold(resource, fields, "## What it is\n## Between\n## How a worker reaches it\n").map { it.rule } shouldBe listOf("heading-order")
        hold(resource, fields, "## What it is\n## How a worker reaches it\n## After\n") shouldBe emptyList()
    }

    test("AF-21: a made_from mapping with no at is a breach, field-shape; the bare string is not") {
        check(plan("  - {path: kt/design/frame.md, at: 3f9c0a17be21}", "  - {path: kt/design/frame.md}"), "kt/plan.md").rules() shouldBe listOf("field-shape")
        check(plan("  - {path: kt/design/frame.md, at: 3f9c0a17be21}", "  - kt/design/frame.md"), "kt/plan.md") shouldBe Ran(emptyList(), 0)
    }
})
