package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith

/**
 * The rules across files and the command (KT-a S1.1 T2), through S0.1's entry given a file system and an environment:
 * kt/contracts.md §2's last paragraph, §5's roles, §8's lines, `--json`, `-v`, `--cast` and `$KP_CAST`, and the exits.
 * The lines are shown with the cast's temporary folder taken off their paths.
 */
class TheCastCheckSpec : FunSpec({
    // The smallest cast that holds: two personalities, one with a type of its own; a craft; a resource; a tone; two types; a title.
    val small = mapOf(
        "markers.yaml" to "form: 1\nroles:\n  project-owner: {identities: [\"bora@post.cz\"]}\nmarks:\n  Ratified: [project-owner]\n",
        "personalities/author.md" to "---\nform: 1\nkind: personality\nid: author\nsquads: [design]\n---\n## How you work\n## What you may write\n## When you stop\n",
        "personalities/reviewer.md" to "---\nform: 1\nkind: personality\nid: reviewer\nsquads: [design]\nown_types: [findings]\n---\n## How you work\n## What you may write\n## When you stop\n",
        "crafts/planning/CRAFT.md" to "---\nform: 1\nkind: craft\nid: planning\nmakes: [plan]\nhandles: []\nresources: [project-repo]\nmade_from: []\n---\n## How\n",
        "resources/project-repo.md" to "---\nform: 1\nkind: resource\nid: project-repo\ngranted_by: project-owner\nborder: read-write\n---\n## What it is\n## How a worker reaches it\n",
        "tones/watson.md" to "---\nform: 1\nkind: tone\nid: watson\ndefault: true\n---\n## How you speak\n",
        "types/plan/TYPE.md" to "---\nform: 1\nkind: type\nid: plan\ncrafts: [planning]\nrequires: []\ninstance: {many: false, since: 2026-12-21}\ncheck: {front_matter: [type], headings: []}\n---\n## What it is\n## A reader checks\n",
        "types/plan/template.md" to "",
        "types/findings/TYPE.md" to "---\nform: 1\nkind: type\nid: findings\ncrafts: []\npersonality: reviewer\nrequires: [plan]\ninstance: {many: true, since: 2026-12-21}\ncheck: {front_matter: [type], headings: []}\n---\n## What it is\n## A reader checks\n",
        "types/findings/template.md" to "",
        "titles/designer.md" to "---\nform: 1\nkind: title\nid: designer\npersonality: author\ncrafts: [planning]\nunwritten: []\nlenses: []\n---\n",
    )

    /** `cast-check` over [files] with [options] and the environment [env]; the folder taken off what it printed. */
    fun check(files: Map<String, String>, vararg options: String, env: Map<String, String> = emptyMap()): Ran = withCast(files) { folder ->
        val ran = entry(listOf("cast-check", "--cast", "$folder") + options, disk, env::get)
        Ran(ran.printed.map { it.replace("$folder/", "") }, ran.exit, ran.errors.map { it.replace("$folder/", "") })
    }

    /** [files] with the text at [path] changed from [old] to [new]. */
    fun Map<String, String>.edit(path: String, old: String, new: String) = this + (path to getValue(path).replace(old, new))

    test("the smallest cast holds: exit 0 and no line") {
        check(small) shouldBe Ran(emptyList(), 0)
    }

    test("an id named and not there fails, naming both files' sides; the same id under a title's unwritten passes") {
        val named = small.edit("titles/designer.md", "crafts: [planning]", "crafts: [planning, mapping]")
        check(named) shouldBe Ran(listOf("titles/designer.md: id-missing: crafts names the craft 'mapping', and crafts/mapping/CRAFT.md is not there"), 1)
        check(named.edit("titles/designer.md", "unwritten: []", "unwritten: [mapping]")) shouldBe Ran(emptyList(), 0)
    }

    test("an id not there fails in each field that names one: own_types, makes, resources, a type's crafts, personality and requires, a title's personality, crafts and lenses (B1)") {
        check(small.edit("personalities/reviewer.md", "own_types: [findings]", "own_types: [findings, design]")) shouldBe
            Ran(listOf("personalities/reviewer.md: id-missing: own_types names the type 'design', and types/design/TYPE.md is not there"), 1)
        check(small.edit("crafts/planning/CRAFT.md", "makes: [plan]", "makes: [plan, design]")) shouldBe
            Ran(listOf("crafts/planning/CRAFT.md: id-missing: makes names the type 'design', and types/design/TYPE.md is not there"), 1)
        check(small.edit("crafts/planning/CRAFT.md", "resources: [project-repo]", "resources: [project-repo, code-repo]")) shouldBe
            Ran(listOf("crafts/planning/CRAFT.md: id-missing: resources names the resource 'code-repo', and resources/code-repo.md is not there"), 1)
        check(small.edit("types/plan/TYPE.md", "crafts: [planning]", "crafts: [planning, mapping]")) shouldBe
            Ran(listOf("types/plan/TYPE.md: id-missing: crafts names the craft 'mapping', and crafts/mapping/CRAFT.md is not there"), 1)
        check(small.edit("types/findings/TYPE.md", "personality: reviewer", "personality: editor")) shouldBe
            Ran(listOf("types/findings/TYPE.md: id-missing: personality names the personality 'editor', and personalities/editor.md is not there"), 1)
        check(small.edit("types/plan/TYPE.md", "requires: []", "requires: [design]")) shouldBe
            Ran(listOf("types/plan/TYPE.md: id-missing: requires names the type 'design', and types/design/TYPE.md is not there"), 1)
        check(small.edit("titles/designer.md", "personality: author", "personality: editor")) shouldBe
            Ran(listOf("titles/designer.md: id-missing: personality names the personality 'editor', and personalities/editor.md is not there"), 1)
        check(small.edit("titles/designer.md", "crafts: [planning]", "crafts: [planning, mapping]")) shouldBe
            Ran(listOf("titles/designer.md: id-missing: crafts names the craft 'mapping', and crafts/mapping/CRAFT.md is not there"), 1)
        check(small.edit("titles/designer.md", "lenses: []", "lenses: [skeptic]")) shouldBe
            Ran(listOf("titles/designer.md: id-missing: lenses names the lens 'skeptic', and lenses/skeptic.md is not there"), 1)
    }

    test("a kind's file with no front matter fails as front-matter, and is not passed over (B2)") {
        check(small + ("titles/designer.md" to "# The designer\n\nAll body.\n")) shouldBe
            Ran(listOf("titles/designer.md: front-matter: has no front matter: a first line '---', a mapping, a line '---'"), 1)
    }

    test("a file where no form stands fails as place: at the cast's root, not .md in a kind's folder, a type's folder without TYPE.md (B2)") {
        check(small + ("notes.md" to "notes\n")) shouldBe Ran(listOf(
            "notes.md: place: stands where no form of the cast is; the cast holds personalities/, crafts/, lenses/, resources/, tones/, types/, titles/ and markers.yaml",
        ), 1)
        check(small + ("tones/holmes.txt" to "plainly\n")) shouldBe
            Ran(listOf("tones/holmes.txt: place: stands where no form is; a tone is tones/<id>.md"), 1)
        check(small + ("types/design/template.md" to "")) shouldBe
            Ran(listOf("types/design: place: holds no TYPE.md; a type is types/<id>/TYPE.md"), 1)
    }

    test("a cast without markers.yaml fails as markers-missing (B2)") {
        check(small - "markers.yaml") shouldBe
            Ran(listOf("markers.yaml: markers-missing: the cast has no markers.yaml: who counts (kt/contracts.md §5)"), 1)
    }

    test("makes without the type's crafts, and crafts without the craft's makes, each fail") {
        check(small.edit("crafts/planning/CRAFT.md", "makes: [plan]", "makes: [plan, findings]")).printed shouldBe
            listOf("crafts/planning/CRAFT.md: makes-crafts: makes names the type 'findings', and types/findings/TYPE.md does not name 'planning' in its crafts")
        check(small.edit("crafts/planning/CRAFT.md", "makes: [plan]", "makes: []")).printed shouldBe
            listOf("types/plan/TYPE.md: makes-crafts: crafts names the craft 'planning', and crafts/planning/CRAFT.md does not name 'plan' in its makes")
    }

    test("requires with a cycle of one, of two and of three fails and prints the cycle") {
        val one = small.edit("types/plan/TYPE.md", "requires: []", "requires: [plan]")
        check(one) shouldBe Ran(listOf("types/plan/TYPE.md: requires-cycle: plan → plan"), 1)
        val two = small.edit("types/plan/TYPE.md", "requires: []", "requires: [findings]")
        check(two) shouldBe Ran(listOf("types/findings/TYPE.md: requires-cycle: findings → plan → findings"), 1)
        val three = two.edit("types/plan/TYPE.md", "requires: [findings]", "requires: [design]") +
            ("types/design/TYPE.md" to small.getValue("types/plan/TYPE.md").replace("id: plan", "id: design").replace("crafts: [planning]", "crafts: []\npersonality: reviewer").replace("requires: []", "requires: [findings]")) +
            ("types/design/template.md" to "")
        val threeOwned = three.edit("personalities/reviewer.md", "own_types: [findings]", "own_types: [findings, design]")
        check(threeOwned) shouldBe Ran(listOf("types/design/TYPE.md: requires-cycle: design → findings → plan → design"), 1)
    }

    test("a requires that names an id not there is one finding, and the cycle search goes on") {
        val both = small.edit("types/plan/TYPE.md", "requires: []", "requires: [plan, design]")
        check(both).printed shouldBe listOf(
            "types/plan/TYPE.md: id-missing: requires names the type 'design', and types/design/TYPE.md is not there",
            "types/plan/TYPE.md: requires-cycle: plan → plan",
        )
    }

    test("crafts: [] without personality, with one whose own_types lacks the type, and personality with crafts, each fail") {
        check(small.edit("types/findings/TYPE.md", "personality: reviewer\n", "")).printed shouldBe
            listOf("types/findings/TYPE.md: own-type: crafts is [] and no personality is named: whose own type is it?")
        check(small.edit("types/findings/TYPE.md", "personality: reviewer", "personality: author")).printed shouldBe
            listOf("types/findings/TYPE.md: own-type: the own type of the personality 'author', and personalities/author.md does not name 'findings' in its own_types")
        check(small.edit("types/plan/TYPE.md", "crafts: [planning]", "crafts: [planning]\npersonality: author")).printed shouldBe
            listOf("types/plan/TYPE.md: own-type: names a personality and crafts: a personality is named only with crafts: []")
    }

    test("no default tone and two default tones each fail; a resource's granted_by that is no role of the markers file fails") {
        check(small.edit("tones/watson.md", "default: true\n", "")).printed shouldBe
            listOf("tones: tone-default: no tone is the default; exactly one says default: true")
        val two = small + ("tones/holmes.md" to small.getValue("tones/watson.md").replace("id: watson", "id: holmes"))
        check(two).printed shouldBe listOf(
            "tones/holmes.md: tone-default: one of 2 default tones (holmes, watson); exactly one is",
            "tones/watson.md: tone-default: one of 2 default tones (holmes, watson); exactly one is",
        )
        check(small.edit("resources/project-repo.md", "granted_by: project-owner", "granted_by: bora")).printed shouldBe
            listOf("resources/project-repo.md: granted-by: granted_by is 'bora', no role of markers.yaml (its roles: project-owner)")
    }

    test("two files of one kind with one id fail, each named") {
        val twice = small + ("tones/holmes.md" to small.getValue("tones/watson.md").replace("default: true\n", ""))
        check(twice).printed shouldBe listOf(
            "tones/holmes.md: id-name: id is 'watson', and the file's name is 'holmes'",
            "tones/holmes.md: id-unique: the tone 'watson' stands in 2 files (tones/holmes.md, tones/watson.md)",
            "tones/watson.md: id-unique: the tone 'watson' stands in 2 files (tones/holmes.md, tones/watson.md)",
        )
    }

    test("form: 2 in any file, the markers file among them, exits 2 and names the file") {
        small.keys.filterNot { it.endsWith("template.md") }.forEach { path ->
            val ran = check(small.edit(path, "form: 1", "form: 2"))
            ran.exit shouldBe 2
            ran.printed.shouldBeEmpty()
            ran.errors shouldBe listOf("$path: form: form 2 is no form this program reads; it reads form 1")
        }
    }

    test("a file that is not YAML where front matter stands exits 2, and so does a cast folder that is not there") {
        val ran = check(small.edit("tones/watson.md", "default: true", "default: [true"))
        ran.exit shouldBe 2
        ran.errors.single() shouldStartWith "tones/watson.md: unreadable: the front matter is not YAML"
        val anchored = check(small.edit("tones/watson.md", "id: watson", "id: &name watson\nalso: *name"))
        anchored.exit shouldBe 2
        anchored.errors.single() shouldStartWith "tones/watson.md: unreadable: "
        val gone = entry(listOf("cast-check", "--cast", "/kp-cast-no-such-folder/cast"), disk) { null }
        gone shouldBe Ran(emptyList(), 2, listOf("kp-cast: cast-check: /kp-cast-no-such-folder/cast is no folder"))
    }

    test("every breach of one cast is printed in one run, in a stable order, and the exit is 1") {
        val broken = small
            .edit("tones/watson.md", "default: true\n", "")
            .edit("titles/designer.md", "lenses: []", "lenses: [skeptic]")
            .edit("crafts/planning/CRAFT.md", "kind: craft", "kind: crafts\ncolour: blue")
        check(broken) shouldBe Ran(listOf(
            "crafts/planning/CRAFT.md: field-unknown: colour is no field of a craft",
            "crafts/planning/CRAFT.md: kind-folder: kind is 'crafts', and a file under crafts/ is a craft",
            "titles/designer.md: id-missing: lenses names the lens 'skeptic', and lenses/skeptic.md is not there",
            "tones: tone-default: no tone is the default; exactly one says default: true",
        ), 1)
    }

    test("a line is <path>: <rule>: <text>; with --json one object a line with level, path, rule and text; ok lines only with -v") {
        val broken = small.edit("resources/project-repo.md", "border: read-write", "border: \"read-mostly\"")
        check(broken).printed shouldBe listOf("resources/project-repo.md: field-shape: border is 'read-mostly', not one of read-only, read-write, scratch")
        check(broken, "--json").printed shouldBe listOf(
            """{"level":"fail","path":"resources/project-repo.md","rule":"field-shape","text":"border is 'read-mostly', not one of read-only, read-write, scratch"}""",
        )
        val verbose = check(small, "-v")
        verbose.exit shouldBe 0
        verbose.printed shouldContain "tones/watson.md: ok: the tone 'watson' holds"
        verbose.printed.size shouldBe small.keys.count { !it.endsWith("template.md") }
    }

    test("--cast wins over \$KP_CAST, and with neither the exit is 2 with a line that names both") {
        val fromEnvironment = withCast(small) { folder -> entry(listOf("cast-check"), disk, mapOf("KP_CAST" to "$folder")::get) }
        fromEnvironment shouldBe Ran(emptyList(), 0)
        val wins = withCast(small) { folder -> entry(listOf("cast-check", "--cast", "$folder"), disk, mapOf("KP_CAST" to "/kp-cast-no-such-folder")::get) }
        wins shouldBe Ran(emptyList(), 0)
        val neither = entry(listOf("cast-check"), disk) { null }
        neither.exit shouldBe 2
        neither.errors.single() shouldContain "--cast"
        neither.errors.single() shouldContain "KP_CAST"
    }
    // S3.2 flag 5 (Collite/keporkak#233): §8's synopsis is one for all; a command that reads no project takes --project
    // and reads nothing from it — and an option taken and not read is still checked for its value.
    test("--project is taken and nothing is read from it, a folder that is not there among them; --project with no folder after it is exit 2") {
        check(small, "--project", "/kp-cast-no-such-folder") shouldBe Ran(emptyList(), 0)
        check(small, "--project", "/kp-cast-no-such-folder", env = mapOf("KP_PROJECT" to "/kp-cast-no-such-folder")) shouldBe Ran(emptyList(), 0)
        check(small, "--project").let {
            it.exit shouldBe 2
            it.errors.single() shouldContain "--project names no folder"
        }
    }
})
