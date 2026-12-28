package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import okio.Path

/**
 * `gate <effort> <id>` (KT-a S2.3 T2; kt/contracts.md §6, §7, §8; the list's flags 3 to 8): whether entry `<id>` of the
 * plan of the design phase may be begun. Each case builds its repository in its temporary folder by real `git`; the marks
 * and the grants are written by S2.2's commands, as the owner. Exit 0 prints the `made_from` lines; 1 names every cause;
 * 2 could not tell.
 */
class TheGateSpec : FunSpec({
    val plan = Plans.PLAN

    fun gate(folder: Path, vararg arguments: String) = kp(folder, "gate", *arguments)
    fun text(repo: Repo, path: String) = disk.read(repo.folder / path) { readUtf8() }
    fun h(repo: Repo, path: String) = hashOf(text(repo, path))
    fun made(repo: Repo, vararg paths: String) = paths.map { "- {path: $it, at: ${h(repo, it)}}" }

    /** The plan's section and every file of the set ratified; both resources granted to `KT-a`. */
    fun ready(folder: Path, ratify: List<String> = Plans.FILES.keys.toList(), grant: List<String> = listOf("project-repo", "code-repo")) {
        kp(folder, "ratify", "$plan#plan", *ratify.toTypedArray()).written()
        grant.forEach { kp(folder, "grant", "KT-a", it).written() }
    }

    test("everything ratified and granted: exit 0 and the made_from lines, in the order of gated_by and of paths") {
        withDesign { repo, folder ->
            ready(folder)
            gate(folder, "KT-a", "4") shouldBe Ran(made(repo, "kt/design/design.md"), 0)
            gate(folder, "KT-a", "2") shouldBe Ran(made(repo, "kt/design/01-frame-and-forks.md", "kt/design/02-qb-grill.md"), 0)
            gate(folder, "KT-a", "5") shouldBe Ran(made(repo, *Plans.FILES.keys.filter { "review" !in it }.toTypedArray()), 0)
        }
    }

    test("the score, gated by nothing, passes on the plan's mark and its grants alone, and prints no line") {
        withDesign { repo, folder ->
            ready(folder, ratify = emptyList(), grant = listOf("project-repo"))
            gate(folder, "KT-a", "1") shouldBe Ran(emptyList(), 0)
            repo.git("status", "--porcelain").isEmpty() shouldBe true
        }
    }

    test("(c) the plan's section not ratified: that one cause, and nothing more is judged") {
        withDesign { _, folder ->
            ready(folder, ratify = emptyList(), grant = emptyList())
            kp(folder, "reopen", plan).written()
            gate(folder, "KT-a", "4").let {
                it.printed.single() shouldStartWith "$plan#plan: gate: "
                it.printed.single() shouldContain "reopened"
                it.exit shouldBe 1
            }
        }
        withDesign { _, folder ->
            gate(folder, "KT-a", "4").let {
                it.printed shouldBe listOf("$plan#plan: gate: the plan is not ratified: a plan nobody ratified says nothing of its gates — ratify $plan#plan")
                it.exit shouldBe 1
            }
        }
    }

    test("(b) the plan fails §6: its findings, and nothing more is judged") {
        withDesign(Plans.plan(Plans.block("crafts: [technical-architecture]" to "crafts: []"))) { _, folder ->
            gate(folder, "KT-a", "4").let {
                it.rules() shouldBe listOf("plan-crafts")
                it.printed.single() shouldStartWith "$plan: plan-crafts: "
                it.exit shouldBe 1
            }
        }
    }

    test("(d) a gating path not ratified") {
        withDesign { _, folder ->
            ready(folder, ratify = emptyList())
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("kt/design/design.md: gate: entry 2 gates 4 and is not ratified"), 1)
        }
    }

    test("(d) a gating path claimed since: its text changed after its mark") {
        withDesign { repo, folder ->
            ready(folder)
            val mark = repo.git("log", "-1", "--format=%H", "--grep=^Ratified: ").trim()
            repo.write("kt/design/design.md", Plans.artefact("design", "design, changed"))
            repo.commit()
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("kt/design/design.md: gate: entry 2 gates 4 and is claimed since ${mark.take(12)}"), 1)
        }
    }

    test("(d) a gating path reopened") {
        withDesign { repo, folder ->
            ready(folder)
            kp(folder, "reopen", "kt/design/design.md").written()
            val reopened = repo.git("rev-parse", "HEAD").trim()
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("kt/design/design.md: gate: entry 2 gates 4 and is reopened ${reopened.take(12)}"), 1)
        }
    }

    test("(d) a gating file gone") {
        withDesign { repo, folder ->
            ready(folder)
            repo.git("rm", "-q", "kt/design/design.md")
            repo.commit()
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("kt/design/design.md: gate: entry 2 gates 4 and its file is gone: it is not in the working folder"), 1)
        }
    }

    test("(d) a gating entry with no path yet") {
        withDesign(Plans.plan(Plans.block("    paths: [kt/design/design.md]\n" to "    paths: []\n"))) { _, folder ->
            ready(folder)
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("$plan: gate: entry 2 gates 4 and has no path yet"), 1)
        }
    }

    test("(d) a resource not granted") {
        withDesign { _, folder ->
            ready(folder, grant = listOf("project-repo"))
            gate(folder, "KT-a", "4") shouldBe Ran(listOf(
                "code-repo: gate: KT-a holds no grant of code-repo, which the craft technical-architecture names: its line in kt/grants.yaml and a counted Granted: KT-a code-repo, both",
            ), 1)
        }
    }

    test("(d) a grant's line without its trailer: not held") {
        withDesign { repo, folder ->
            ready(folder, grant = listOf("project-repo"))
            repo.write("kt/grants.yaml", text(repo, "kt/grants.yaml") + "  - {resource: code-repo, date: 2026-12-27}\n")
            repo.commit()
            gate(folder, "KT-a", "4").let {
                it.printed.single() shouldStartWith "code-repo: gate: KT-a holds no grant of code-repo"
                it.exit shouldBe 1
            }
        }
    }

    test("(d) a grant's trailer without its line: not held (§7: the line taken out by hand)") {
        withDesign { repo, folder ->
            ready(folder)
            repo.write("kt/grants.yaml", text(repo, "kt/grants.yaml").without("  - {resource: code-repo"))
            repo.commit()
            gate(folder, "KT-a", "4").let {
                it.printed.single() shouldStartWith "code-repo: gate: KT-a holds no grant of code-repo"
                it.exit shouldBe 1
            }
        }
    }

    test("(d) a grant whose line and trailer are there, the trailer by an author no role counts: not held") {
        withDesign { repo, folder ->
            ready(folder, grant = listOf("project-repo"))
            repo.write("kt/grants.yaml", text(repo, "kt/grants.yaml") + "  - {resource: code-repo, date: 2026-12-27}\n")
            repo.commit("Granted: KT-a code-repo", email = Repos.OTHER)
            gate(folder, "KT-a", "4").let {
                it.printed.single() shouldStartWith "code-repo: gate: KT-a holds no grant of code-repo"
                it.exit shouldBe 1
            }
        }
    }

    test("(d) two causes at once: both named, none hides the other") {
        withDesign { _, folder ->
            ready(folder, ratify = emptyList(), grant = listOf("project-repo"))
            gate(folder, "KT-a", "4").let {
                it.printed shouldHaveSize 2
                it.printed[0] shouldStartWith "kt/design/design.md: gate: entry 2 gates 4 and is not ratified"
                it.printed[1] shouldStartWith "code-repo: gate: KT-a holds no grant of code-repo"
                it.exit shouldBe 1
            }
        }
        withDesign { _, folder ->
            ready(folder, ratify = listOf("kt/design/02-qb-grill.md"), grant = emptyList())
            gate(folder, "KT-a", "2").printed.map { it.substringBefore(": gate: ") } shouldBe listOf("kt/design/01-frame-and-forks.md", "project-repo")
        }
    }

    test("(d) a taken-over gating entry passes on its hash with no mark, and fails when one word changes") {
        withDesign { repo, folder ->
            val design = h(repo, "kt/design/design.md")
            val taken = Plans.plan(Plans.block("    why: required\n    gated_by: [1]\n" to "    why: taken-over\n    gated_by: [1]\n    at: \"$design\"\n"))
            repo.write(plan, taken)
            repo.commit()
            ready(folder, ratify = emptyList())
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("- {path: kt/design/design.md, at: $design}"), 0)
            repo.write("kt/design/design.md", text(repo, "kt/design/design.md").replace("design.", "designs."))
            gate(folder, "KT-a", "4") shouldBe Ran(listOf(
                "kt/design/design.md: gate: entry 2 gates 4 and is taken over at $design, and its text now hashes to ${h(repo, "kt/design/design.md")}",
            ), 1)
        }
    }

    test("S2.4: a gating path, ratified or taken over, is hashed by its body: a state written into its front matter holds the gate") {
        withDesign { repo, folder ->
            val design = h(repo, "kt/design/design.md")
            ready(folder)
            repo.write("kt/design/design.md", text(repo, "kt/design/design.md").replaceFirst("---\n", "---\nstate: checked\n"))
            repo.commit()
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("- {path: kt/design/design.md, at: $design}"), 0)

            val taken = Plans.plan(Plans.block("    why: required\n    gated_by: [1]\n" to "    why: taken-over\n    gated_by: [1]\n    at: \"$design\"\n"))
            repo.write(plan, taken)
            repo.commit()
            kp(folder, "ratify", "$plan#plan").written()
            gate(folder, "KT-a", "4") shouldBe Ran(listOf("- {path: kt/design/design.md, at: $design}"), 0)
        }
    }

    test("a taken-over entry's hashes are compared path for path, in the order of paths") {
        withDesign { repo, folder ->
            val (one, two) = listOf("kt/design/01-frame-and-forks.md", "kt/design/02-qb-grill.md").map { h(repo, it) }
            fun taken(at: String) = Plans.plan(Plans.block("    why: required\n    gated_by: []\n" to "    why: taken-over\n    gated_by: []\n    at: [$at]\n"))
            repo.write(plan, taken("$one, $two"))
            repo.commit()
            ready(folder, ratify = emptyList())
            gate(folder, "KT-a", "2").exit shouldBe 0
            repo.write(plan, taken("$two, $one"))
            repo.commit()
            kp(folder, "ratify", "$plan#plan").written()
            gate(folder, "KT-a", "2").let {
                it.printed shouldHaveSize 2
                it.exit shouldBe 1
            }
        }
    }

    test("the section status changed after the plan was ratified: still 0; one word of the plan's prose changed: 1") {
        withDesign { repo, folder ->
            ready(folder)
            repo.write(plan, Plans.plan(status = Plans.STATUS.replace("| 2 | draft |", "| 2 | checked |")))
            repo.commit()
            gate(folder, "KT-a", "4").exit shouldBe 0
            repo.write(plan, Plans.plan(prose = "The set, and what gates every entry.", status = Plans.STATUS.replace("| 2 | draft |", "| 2 | checked |")))
            repo.commit()
            gate(folder, "KT-a", "4").let {
                it.printed.single() shouldStartWith "$plan#plan: gate: the plan is claimed since "
                it.exit shouldBe 1
            }
        }
    }

    test("flag 3: no plan, a file not bound to the type, an id not in the set: exit 2, named; another effort's plan: 1") {
        withDesign { repo, folder ->
            ready(folder)
            gate(folder, "KT-a", "9").let {
                it.exit shouldBe 2
                it.errors.single() shouldBe "$plan: unreadable: no entry 9 in the set: its ids are 1, 2, 3, 4, 5"
            }
            gate(folder, "KT-b", "4").let {
                it.printed shouldBe listOf("$plan: gate: the plan is the effort KT-a's, not KT-b's")
                it.exit shouldBe 1
            }
            repo.write(plan, Plans.plan().replace("type: plan-of-the-design-phase", "type: design"))
            gate(folder, "KT-a", "4").let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "$plan: unreadable: "
                it.errors.single() shouldContain "'design'"
            }
            repo.write(plan, Plans.plan().replace("---\ntype: plan-of-the-design-phase\neffort: KT-a\nstate: draft\nmade_from: []\ndate: 2026-12-27\n---\n", ""))
            gate(folder, "KT-a", "4").exit shouldBe 2
            repo.git("rm", "-q", "-f", plan)
            gate(folder, "KT-a", "4").let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "$plan: unreadable: "
                it.errors.single() shouldContain "not in the working folder"
            }
            gate(folder, "QQ-a", "4").let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "qq/design/design-phase-plan.md"
            }
        }
    }

    test("--plan names another plan, relative to the project; its section is the one marked") {
        withDesign { repo, folder ->
            repo.git("mv", plan, "kt/other-plan.md")
            repo.commit()
            kp(folder, "ratify", "kt/other-plan.md#plan", *Plans.FILES.keys.toTypedArray()).written()
            listOf("project-repo", "code-repo").forEach { kp(folder, "grant", "KT-a", it).written() }
            gate(folder, "KT-a", "4", "--plan", "kt/other-plan.md") shouldBe Ran(made(repo, "kt/design/design.md"), 0)
            gate(folder, "KT-a", "4").exit shouldBe 2
        }
    }

    test("--json: each made_from line one object of level ok; a cause one of level fail") {
        withDesign { repo, folder ->
            ready(folder)
            gate(folder, "--json", "KT-a", "4").printed shouldBe listOf(
                """{"level":"ok","path":"kt/design/design.md","rule":"made-from","text":"- {path: kt/design/design.md, at: ${h(repo, "kt/design/design.md")}}"}""",
            )
            kp(folder, "reopen", "kt/design/design.md").written()
            gate(folder, "--json", "KT-a", "4").printed.single() shouldStartWith """{"level":"fail","path":"kt/design/design.md","rule":"gate","text":"entry 2 gates 4 and is reopened """
        }
    }

    test("(a) a history that cannot be read: exit 2, never 0") {
        withCast(emptyMap()) { temporary ->
            val folder = disk.canonicalize(temporary)
            disk.createDirectories(folder / "project")
            Repo(folder / "project").git("init", "-q", "-b", "master")
            (folder / "project").write(plan, Plans.plan())
            gate(folder, "KT-a", "4").let {
                it.exit shouldBe 2
                it.printed shouldBe emptyList()
                it.errors.single() shouldContain "history"
            }
        }
    }

    test("a grants file that cannot be read: exit 2, never nothing") {
        withDesign { repo, folder ->
            ready(folder)
            repo.write("kt/grants.yaml", "form: 1\neffort: KT-a\ngrants: [\n")
            gate(folder, "KT-a", "4").let {
                it.exit shouldBe 2
                it.errors.single() shouldStartWith "kt/grants.yaml: unreadable: "
            }
        }
    }

    test("flag 8 (review-005 F1): a grants file of another effort holds nothing for this one, whatever its trailers") {
        withDesign { repo, folder ->
            kp(folder, "ratify", "$plan#plan", "kt/design/design.md").written()
            repo.write("kt/grants.yaml", "form: 1\neffort: KT-b\ngrants:\n  - {resource: project-repo, date: 2026-12-27}\n  - {resource: code-repo, date: 2026-12-27}\n")
            repo.commit("Granted: KT-a project-repo\nGranted: KT-a code-repo")
            gate(folder, "KT-a", "4").printed.map { it.substringBefore(": gate: ") } shouldBe listOf("project-repo", "code-repo")
            val history = readHistory("${repo.folder}", Writes.runner())
            val cast = readCast(disk, Plans.cast).cast
            held("KT-a", "project-repo", readGrants(text(repo, "kt/grants.yaml")), history, cast) shouldBe false
            held("KT-a", "project-repo", readGrants(text(repo, "kt/grants.yaml").replace("KT-b", "KT-a")), history, cast) shouldBe true
        }
    }
})
