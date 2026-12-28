package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/**
 * The reader and the forms (KT-a S1.1 T1): front matter by kt/contracts.md §4's first point, and each file of the cast
 * held to its kind's form of §2 — fields, their shapes, the headings and their order — and the markers file of §5.
 * Each breach is a finding that names the file, relative to the cast folder, and its rule.
 */
class TheFormsSpec : FunSpec({
    // One file of each kind that keeps its form, at the path §2 gives it, and a cast that holds across them.
    val personality = """
        ---
        form: 1
        kind: personality
        id: reviewer
        squads: [design, working]
        ---
        # Reviewer

        ## How you work
        Reads what was made.

        ## What you may write
        Findings.

        ## When you stop
        When the review is written.
    """.trimIndent()
    val craft = """
        ---
        form: 1
        kind: craft
        id: planning
        makes: [plan]
        handles: ["a design with open questions"]
        resources: [project-repo]
        made_from: ["Collite/keporkak:skills/planning/SKILL.md"]
        ---
        ## How
        Cut the design into stages.
    """.trimIndent()
    val lens = """
        ---
        form: 1
        kind: lens
        id: skeptic
        ---
        ## When you explore
        Ask what is missing.

        ## When you attack
        Ask what breaks.
    """.trimIndent()
    val resource = """
        ---
        form: 1
        kind: resource
        id: project-repo
        granted_by: project-owner
        border: read-write
        ---
        ## What it is
        The project's repository.

        ## How a worker reaches it
        Through its checkout.
    """.trimIndent()
    val tone = """
        ---
        form: 1
        kind: tone
        id: watson
        default: true
        ---
        ## How you speak
        Plainly.
    """.trimIndent()
    val type = """
        ---
        form: 1
        kind: type
        id: plan
        crafts: [planning]
        requires: []
        instance:
          many: false
          since: 2026-12-21
        check:
          front_matter: [type, effort, state, made_from, date]
          headings: ["## 1. Phases"]
        ---
        ## What it is
        The phases and stages of an effort.

        ## A reader checks
        - Does each phase name its stages?
    """.trimIndent()
    val title = """
        ---
        form: 1
        kind: title
        id: designer
        personality: reviewer
        crafts: [planning]
        unwritten: [managing-the-design-phase]
        lenses: []
        ---
        A designer.
    """.trimIndent()
    // kt/contracts.md §5, as it stands there.
    val markers = """
        form: 1
        roles:
          project-owner: {identities: ["bora@post.cz", "bora@collite.cz"]}
        marks:
          Ratified: [project-owner]
          Reopened: [project-owner]
          Granted: by-resource             # the role the resource's `granted_by` names
          Audited: []                      # nobody yet (FC-4)
    """.trimIndent()
    val good = mapOf(
        "personalities/reviewer.md" to personality,
        "crafts/planning/CRAFT.md" to craft,
        "lenses/skeptic.md" to lens,
        "resources/project-repo.md" to resource,
        "tones/watson.md" to tone,
        "types/plan/TYPE.md" to type,
        "types/plan/template.md" to "---\ntype: plan\n---\n",
        "titles/designer.md" to title,
        "markers.yaml" to markers,
    )

    /** What [files] read to: each finding as its file and its rule. */
    fun breaches(files: Map<String, String>): List<Pair<String, String>> =
        withCast(files) { folder -> checkCast(disk, folder).findings.map { it.path to it.rule } }

    test("a file whose first line is exactly --- with a later --- and a mapping between has front matter; any other file is all body") {
        val held = frontMatter("---\nid: plan\nmany: false\n---\n## What it is\n")
        held.front shouldBe Tree.Mapping(mapOf("id" to Tree.Scalar("plan"), "many" to Tree.Scalar("false")))
        held.body shouldBe "## What it is\n"

        frontMatter(" ---\nid: plan\n---\nbody").front.shouldBeNull()
        frontMatter("---\nid: plan\nbody, and no line that closes").front.shouldBeNull()
        val list = "---\n- plan\n- design\n---\nbody"
        frontMatter(list).front.shouldBeNull()
        frontMatter(list).body shouldBe list
    }

    test("each of the kinds of §2 and the markers file is read from a file that keeps its form, at the path §2 gives it") {
        withCast(good) { folder ->
            val read = readCast(disk, folder)
            read.findings.shouldBeEmpty()
            read.unreadable.shouldBeEmpty()
            read.cast.files.map { it.kind to it.id } shouldContainExactlyInAnyOrder listOf(
                "personality" to "reviewer", "craft" to "planning", "lens" to "skeptic", "resource" to "project-repo",
                "tone" to "watson", "type" to "plan", "title" to "designer", "markers" to null,
            )
        }
    }

    test("per kind, a required field missing, a field the form does not know and a value of the wrong shape each name the file and its rule") {
        // Each kind's file; a required field it drops; a value of the wrong shape, as the line it becomes.
        val cases = listOf(
            Triple("personalities/reviewer.md", "squads:", "squads: [design, testing]"),
            Triple("crafts/planning/CRAFT.md", "makes:", "makes: plan"),
            Triple("lenses/skeptic.md", "kind:", "id: Skeptic"),
            Triple("resources/project-repo.md", "border:", "border: read-mostly"),
            Triple("tones/watson.md", "id:", "default: yes"),
            Triple("types/plan/TYPE.md", "requires:", "  since: yesterday"),
            Triple("titles/designer.md", "lenses:", "lenses: {skeptic: yes}"),
        )
        cases.forEach { (path, required, wrong) ->
            breaches(good + (path to good.getValue(path).without(required))) shouldContain (path to "field-missing")
            breaches(good + (path to good.getValue(path).replace("form: 1\n", "form: 1\ncolour: blue\n"))) shouldContain (path to "field-unknown")
            val key = wrong.trim().substringBefore(':')
            val shaped = good.getValue(path).lines().joinToString("\n") { if (it.trim().startsWith("$key:")) wrong else it }
            breaches(good + (path to shaped)) shouldContain (path to "field-shape")
        }
    }

    test("the shapes the list names: an id with an upper-case letter, a border not one of three, squads not of two") {
        breaches(good + ("lenses/skeptic.md" to lens.replace("id: skeptic", "id: Skeptic"))) shouldContain ("lenses/skeptic.md" to "field-shape")
        breaches(good + ("resources/project-repo.md" to resource.replace("read-write", "read-mostly"))) shouldContain ("resources/project-repo.md" to "field-shape")
        breaches(good + ("personalities/reviewer.md" to personality.replace("[design, working]", "[design, testing]"))) shouldContain ("personalities/reviewer.md" to "field-shape")
    }

    test("per kind, a required heading missing and headings out of order each name the file and its rule; more headings after the required ones pass") {
        // Each kind's file with its first two required headings; a kind with one has no order to break, a title none.
        val cases = listOf(
            Triple("personalities/reviewer.md", "## How you work", "## What you may write"),
            Triple("crafts/planning/CRAFT.md", "## How", null),
            Triple("lenses/skeptic.md", "## When you explore", "## When you attack"),
            Triple("resources/project-repo.md", "## What it is", "## How a worker reaches it"),
            Triple("tones/watson.md", "## How you speak", null),
            Triple("types/plan/TYPE.md", "## What it is", "## A reader checks"),
        )
        cases.forEach { (path, first, second) ->
            breaches(good + (path to good.getValue(path).replace("$first\n", "## Something else\n"))) shouldContain (path to "heading-missing")
            if (second != null) {
                val swapped = good.getValue(path).replace("$first\n", "@@\n").replace("$second\n", "$first\n").replace("@@\n", "$second\n")
                breaches(good + (path to swapped)) shouldContain (path to "heading-order")
            }
            breaches(good + (path to good.getValue(path) + "\n\n## More\nAfter the required ones.\n")).shouldBeEmpty()
        }
    }

    test("a heading inside a fenced code block is not a heading") {
        val fenced = craft.replace("## How\n", "```\n## How\n```\n")
        breaches(good + ("crafts/planning/CRAFT.md" to fenced)) shouldContain ("crafts/planning/CRAFT.md" to "heading-missing")
    }

    test("an id that is not the file's or folder's name, a kind that is not the folder's kind, and a type without its template each name the file and its rule") {
        breaches(good + ("lenses/skeptic.md" to lens.replace("id: skeptic", "id: doubter"))) shouldContain ("lenses/skeptic.md" to "id-name")
        breaches(good + ("crafts/planning/CRAFT.md" to craft.replace("id: planning", "id: plans"))) shouldContain ("crafts/planning/CRAFT.md" to "id-name")
        breaches(good + ("tones/watson.md" to tone.replace("kind: tone", "kind: lens"))) shouldContain ("tones/watson.md" to "kind-folder")
        breaches(good - "types/plan/template.md") shouldContain ("types/plan/TYPE.md" to "type-template")
    }

    test("a personality naming an id of another kind between backticks names the file and its rule") {
        val naming = personality.replace("Reads what was made.", "Reads what `planning` made.")
        breaches(good + ("personalities/reviewer.md" to naming)) shouldContain ("personalities/reviewer.md" to "personality-names")
        breaches(good) shouldNotContain ("personalities/reviewer.md" to "personality-names")
    }

    test("the markers file as §5 gives it is read; a marks entry naming a role that is not there fails") {
        breaches(good).filter { it.first == "markers.yaml" }.shouldBeEmpty()
        breaches(good + ("markers.yaml" to markers.replace("Reopened: [project-owner]", "Reopened: [project-lead]"))) shouldContain ("markers.yaml" to "marks-role")
    }
    // S3.2 T6 (Collite/keporkak#222): a mapping whose keys are ids — the markers file's roles — holds each key to an id.
    test("a role's key that is no id is field-shape, named, and the only breach of the markers file") {
        val odd = markers.replace("roles:\n", "roles:\n  Project-Lead: {identities: []}\n")
        withCast(good + ("markers.yaml" to odd)) { folder ->
            checkCast(disk, folder).findings.filter { it.path == "markers.yaml" } shouldBe
                listOf(Finding("markers.yaml", "field-shape", "roles has the key 'Project-Lead', not an id"))
        }
    }

    // S3.2 T6 (Collite/keporkak#236): the calendar's leap rule — a year divisible by 100 is no leap year unless by 400.
    test("a day of the calendar: 2000-02-29 is a day, 2100-02-29 is none; 2024-02-29 is one, 2023-02-29 none") {
        day("2000-02-29") shouldBe 20000229
        day("2100-02-29").shouldBeNull()
        day("2024-02-29") shouldBe 20240229
        day("2023-02-29").shouldBeNull()
        day("2100-02-28") shouldBe 21000228
    }
})
