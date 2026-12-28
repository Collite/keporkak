package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import okio.Path

/**
 * The marks, read (KT-a S2.1 T2; kt/contracts.md §3, §5, §8; the list's flags 2, 4 to 7): each case builds a small
 * repository in its temporary folder with real `git` and asks `marks`. A line is `<path[#id]> <hash> <answer>`, then
 * its notes and its `made_from` lines, indented. A commit is named by its first twelve digits.
 */
class TheMarksSpec : FunSpec({
    val owner = Repos.OWNER
    val other = Repos.OTHER
    val text = "# Design\nPlan.\n"
    val h = hash(text)

    fun marks(folder: Path, vararg arguments: String): Ran =
        entry(listOf("marks", "--cast", "$folder/cast", "--project", "$folder/project") + arguments, disk, { null }, Repos.runner)

    fun short(commit: String) = commit.take(12)
    /** The day of the [n]th commit a [Repo] makes, as an answer prints it; [at] the same day as a commit is given it. */
    fun day(n: Int) = "2026-12-${n.toString().padStart(2, '0')}"
    fun at(n: Int) = "${day(n)}T10:00:00+00:00"

    test("the four answers, each with its commit: not ratified, ratified, claimed since, ratified again, reopened") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            repo.commit()
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h not ratified"), 1)

            val ratified = repo.commit("Ratified: a.md $h")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h ratified ${short(ratified)} ${day(2)}"), 0)

            repo.write("a.md", "# Design\nPlans.\n")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md ${hash("# Design\nPlans.\n")} claimed since ${short(ratified)}"), 1)

            repo.write("a.md", text)
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h ratified ${short(ratified)} ${day(2)}"), 0)

            val reopened = repo.commit("Reopened: a.md")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h reopened ${short(reopened)}"), 1)
        }
    }

    test("a Ratified: newer than the Reopened: with the present hash is ratified; an older one is not") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            val older = repo.commit("Ratified: a.md $h")
            repo.commit("Reopened: a.md")
            val stale = repo.commit("Ratified: a.md 000000000000")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h claimed since ${short(stale)}"), 1)
            older.isNotEmpty() shouldBe true

            // The newest commit carries the oldest date: newer is earlier in --topo-order from HEAD, never the date.
            val newer = repo.commit("Ratified: a.md $h", date = at(1))
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h ratified ${short(newer)} ${day(1)}"), 0)
        }
    }

    test("a trailer for another path with this file's hash never counts; a renamed file is not ratified") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            repo.write("b.md", text)
            repo.commit("Ratified: b.md $h")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h not ratified"), 1)

            repo.commit("Ratified: a.md $h")
            repo.git("mv", "a.md", "c.md")
            repo.commit()
            marks(folder, "c.md") shouldBe Ran(listOf("c.md $h not ratified"), 1)
        }
    }

    val plan = "---\ntype: plan\n---\n# The plan\n## 1. Phases {#plan}\nOne phase.\n## 2. Stages {#status}\nOne stage.\n"

    test("a Reopened: path reopens each section of the path; a section's own mark does not ratify the file") {
        withRepo { repo, folder ->
            repo.write("p.md", plan)
            val section = hashOf(plan, "plan")
            val ratified = repo.commit("Ratified: p.md#plan $section")
            marks(folder, "p.md#plan") shouldBe Ran(listOf("p.md#plan $section ratified ${short(ratified)} ${day(1)}"), 0)
            marks(folder, "p.md") shouldBe Ran(listOf("p.md ${hashOf(plan)} not ratified"), 1)
            marks(folder, "p.md#status") shouldBe Ran(listOf("p.md#status ${hashOf(plan, "status")} not ratified"), 1)

            val reopened = repo.commit("Reopened: p.md")
            marks(folder, "p.md#plan") shouldBe Ran(listOf("p.md#plan $section reopened ${short(reopened)}"), 1)
        }
    }

    test("two trailers in one commit; a commit with a Ratified: for the path and an older hash") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            repo.write("b.md", "# B\n")
            val both = repo.commit("Ratified: a.md $h", "Ratified: b.md ${hash("# B\n")}")
            marks(folder, "a.md", "b.md") shouldBe Ran(listOf(
                "a.md $h ratified ${short(both)} ${day(1)}",
                "b.md ${hash("# B\n")} ratified ${short(both)} ${day(1)}",
            ), 0)

            repo.write("a.md", "# Design\nPlans.\n")
            repo.commit()
            val again = repo.commit("Ratified: a.md $h")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md ${hash("# Design\nPlans.\n")} claimed since ${short(again)}"), 1)
            repo.write("a.md", text)
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h ratified ${short(again)} ${day(3)}"), 0)
        }
    }

    test("an author not listed: its trailer is printed 'not counted' and changes no answer — for each key") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            val claude = repo.commit("Ratified: a.md $h", email = other)
            marks(folder, "a.md") shouldBe Ran(listOf(
                "a.md $h not ratified",
                "  note: Ratified in ${short(claude)}: written by $other, not counted",
            ), 1)

            val ratified = repo.commit("Ratified: a.md $h")
            val reopen = repo.commit("Reopened: a.md", email = other)
            val audit = repo.commit("Audited: a.md $h")
            marks(folder, "a.md") shouldBe Ran(listOf(
                "a.md $h ratified ${short(ratified)} ${day(2)}",
                "  note: Audited in ${short(audit)}: written by $owner, not counted",
                "  note: Reopened in ${short(reopen)}: written by $other, not counted",
                "  note: Ratified in ${short(claude)}: written by $other, not counted",
            ), 0)
        }
    }

    test("a path with a blank, with a ':' and with a non-ASCII letter in its name") {
        withRepo { repo, folder ->
            val names = listOf("kt/a b.md", "kt/plan:v2.md", "kt/žluťoučký.md")
            names.forEach { repo.write(it, text) }
            val ratified = repo.commit(*names.map { "Ratified: $it $h" }.toTypedArray())
            marks(folder, *names.toTypedArray()) shouldBe Ran(names.map { "$it $h ratified ${short(ratified)} ${day(1)}" }, 0)
        }
    }

    test("made_from: same, changed since, gone, no version recorded, and a path outside the project never compared") {
        withRepo { repo, folder ->
            repo.write("kt/one.md", "one\n")
            repo.write("kt/two.md", "two\n")
            val artefact = """
                ---
                type: design
                made_from:
                  - {path: kt/one.md, at: ${hash("one\n")}}
                  - {path: kt/two.md, at: 3f9c0a17be21}
                  - {path: kt/gone.md, at: 77a1c2d09e45}
                  - kt/bare.md
                  - {path: kt/no-at.md}
                  - {path: "Collite/keporkak:skills/planning/SKILL.md", at: "$COMMIT"}
                ---
                # Design
            """.trimIndent() + "\n"
            repo.write("kt/design.md", artefact)
            val ratified = repo.commit("Ratified: kt/design.md ${hashOf(artefact)}")
            marks(folder, "kt/design.md") shouldBe Ran(listOf(
                "kt/design.md ${hashOf(artefact)} ratified ${short(ratified)} ${day(1)}",
                "  kt/one.md same",
                "  kt/two.md changed since 3f9c0a17be21",
                "  kt/gone.md changed since 77a1c2d09e45: it is gone",
                "  kt/bare.md no version recorded",
                "  kt/no-at.md no version recorded",
                "  Collite/keporkak:skills/planning/SKILL.md at $COMMIT: outside the project, not compared",
            ), 1)

            val held = artefact.lines().filterNot { "two.md" in it || "gone.md" in it }.joinToString("\n")
            repo.write("kt/design.md", held)
            marks(folder, "kt/design.md").let {
                it.printed.drop(1) shouldBe listOf(
                    "  kt/one.md same",
                    "  kt/bare.md no version recorded",
                    "  kt/no-at.md no version recorded",
                    "  Collite/keporkak:skills/planning/SKILL.md at $COMMIT: outside the project, not compared",
                )
                it.exit shouldBe 1
            }
            repo.commit("Ratified: kt/design.md ${hashOf(held)}")
            marks(folder, "kt/design.md").exit shouldBe 1
        }
    }

    test("made_from: an at that is no hash is free text (§3): no version recorded, never compared") {
        withRepo { repo, folder ->
            repo.write("kt/one.md", "one\n")
            val artefact = "---\ntype: design\nmade_from:\n  - {path: kt/one.md, at: draft of 2026-12-21}\n  - {path: kt/one.md, at: 8fbba0b}\n---\n# D\n"
            repo.write("d.md", artefact)
            repo.commit("Ratified: d.md ${hashOf(artefact)}")
            marks(folder, "d.md").let {
                it.printed.first() shouldBe "d.md ${hashOf(artefact)} ratified ${short(repo.git("rev-parse", "HEAD").trim())} ${day(1)}"
                it.printed.drop(1) shouldBe listOf(
                    "  kt/one.md no version recorded: at is 'draft of 2026-12-21', no hash",
                    "  kt/one.md no version recorded: at is '8fbba0b', no hash",
                )
                it.exit shouldBe 1
            }
        }
    }

    // AF-21 (kt/contracts.md §8 "marks"; KT-a S2.3 flag 11; Collite/keporkak#239).
    test("AF-21: a made_from entry that reads no version recorded, alone, makes the exit 1, as changed since does") {
        withRepo { repo, folder ->
            listOf(
                "---\ntype: design\nmade_from: [kt/bare.md]\n---\n# D\n",
                "---\ntype: design\nmade_from:\n  - {path: kt/no-at.md}\n---\n# D\n",
                "---\ntype: design\nmade_from:\n  - {path: kt/one.md, at: draft of 2026-12-21}\n---\n# D\n",
            ).forEach { artefact ->
                repo.write("d.md", artefact)
                repo.commit("Ratified: d.md ${hashOf(artefact)}")
                // S3.2 T6 (#281, #283): the answer is ratified, so the entry alone gives the 1.
                marks(folder, "d.md").let {
                    it.printed.first() shouldContain " ratified "
                    it.exit shouldBe 1
                }
            }
        }
    }

    test("AF-21: an entry outside the project, alone, never makes the exit 1") {
        withRepo { repo, folder ->
            val artefact = "---\ntype: design\nmade_from:\n  - {path: \"Collite/keporkak:skills/planning/SKILL.md\", at: \"$COMMIT\"}\n---\n# D\n"
            repo.write("d.md", artefact)
            repo.commit("Ratified: d.md ${hashOf(artefact)}")
            marks(folder, "d.md").exit shouldBe 0
        }
    }

    // S3.2 flag 6 (kt/contracts.md §3; Collite/keporkak#238): the shape alone — one name, '/', one name, ':' — says an
    // entry is outside. With an at of 40 hex digits it is printed and never changes the exit; with any other at, or none,
    // it reads no version recorded, exit 1 (AF-21): it fails closed, and its line says how to write a path of the project.
    test("flag 6: the shape with an at of 40 hex digits is outside, printed with its at, and never changes the exit") {
        withRepo { repo, folder ->
            repo.write("kt/plan:v2.md", "two\n")
            val artefact = "---\ntype: design\nmade_from:\n  - {path: \"kt/plan:v2.md\", at: \"$COMMIT\"}\n---\n# D\n"
            repo.write("d.md", artefact)
            repo.commit("Ratified: d.md ${hashOf(artefact)}")
            marks(folder, "d.md").let {
                it.printed.drop(1) shouldBe listOf("  kt/plan:v2.md at $COMMIT: outside the project, not compared")
                it.exit shouldBe 0
            }
        }
    }

    test("flag 6: the shape with an at of 12 hex digits, and with none, reads no version recorded, exit 1 — whether or not a file of that name is in the project") {
        withRepo { repo, folder ->
            repo.write("kt/one.md", "one\n")
            repo.commit()
            listOf(true, false).forEach { there ->
                if (there) repo.write("kt/plan:v2.md", "two\n") else disk.delete(repo.folder / "kt/plan:v2.md")
                listOf(
                    "{path: \"kt/plan:v2.md\", at: ${hashOf("two\n")}}" to
                        "  kt/plan:v2.md no version recorded: at is '${hashOf("two\n")}', and a path of the shape <owner>/<repo>:<path> is outside the project, " +
                        "with a commit's whole id, 40 hex digits, as its at; a file of the project is written ./kt/plan:v2.md",
                    "\"kt/plan:v2.md\"" to
                        "  kt/plan:v2.md no version recorded: a path of the shape <owner>/<repo>:<path> is outside the project, " +
                        "with a commit's whole id, 40 hex digits, as its at; a file of the project is written ./kt/plan:v2.md",
                    "{path: \"Collite/keporkak:README.md\", at: \"${COMMIT.take(12)}\"}" to
                        "  Collite/keporkak:README.md no version recorded: at is '${COMMIT.take(12)}', and a path of the shape <owner>/<repo>:<path> is outside the project, " +
                        "with a commit's whole id, 40 hex digits, as its at; a file of the project is written ./Collite/keporkak:README.md",
                ).forEach { (entry, line) ->
                    val artefact = "---\ntype: design\nmade_from:\n  - $entry\n  - {path: kt/one.md, at: ${hashOf("one\n")}}\n---\n# D\n"
                    repo.write("d.md", artefact)
                    repo.commit("Ratified: d.md ${hashOf(artefact)}")
                    marks(folder, "d.md").let {
                        it.printed.drop(1) shouldBe listOf(line, "  kt/one.md same")
                        it.exit shouldBe 1
                    }
                }
            }
        }
    }

    test("flag 6: a path of the project with a colon that has not the shape is compared as any other: same, changed since — and so is the shape written ./") {
        withRepo { repo, folder ->
            repo.write("kt/a/plan:v2.md", "two\n")
            repo.write("kt/plan:v2.md", "two\n")
            val artefact = "---\ntype: design\nmade_from:\n  - {path: \"kt/a/plan:v2.md\", at: ${hashOf("two\n")}}\n" +
                "  - {path: \"./kt/plan:v2.md\", at: ${hashOf("two\n")}}\n---\n# D\n"
            repo.write("d.md", artefact)
            repo.commit("Ratified: d.md ${hashOf(artefact)}")
            marks(folder, "d.md").let {
                it.printed.drop(1) shouldBe listOf("  kt/a/plan:v2.md same", "  ./kt/plan:v2.md same")
                it.exit shouldBe 0
            }
            repo.write("kt/a/plan:v2.md", "three\n")
            marks(folder, "d.md").let {
                it.printed.drop(1) shouldBe listOf("  kt/a/plan:v2.md changed since ${hashOf("two\n")}", "  ./kt/plan:v2.md same")
                it.exit shouldBe 1
            }
        }
    }

    test("S2.4: a made_from entry is compared by its body's hash: a state written into its front matter leaves it same") {
        withRepo { repo, folder ->
            val one = "---\ntype: frame\nstate: draft\n---\n# One\n"
            repo.write("kt/one.md", one)
            val artefact = "---\ntype: design\nmade_from:\n  - {path: kt/one.md, at: ${hashOf(one)}}\n---\n# D\n"
            repo.write("d.md", artefact)
            repo.commit("Ratified: d.md ${hashOf(artefact)}")
            repo.write("kt/one.md", one.replace("state: draft", "state: ratified"))
            repo.commit()
            marks(folder, "d.md").let {
                it.printed.drop(1) shouldBe listOf("  kt/one.md same")
                it.exit shouldBe 0
            }
            repo.write("kt/one.md", "---\ntype: frame\nstate: ratified\n---\n# Ones\n")
            marks(folder, "d.md").printed.drop(1) shouldBe listOf("  kt/one.md changed since ${hashOf(one)}")
        }
    }

    test("marks exits 0 only when every answer is ratified and every compared entry same; else 1; flag 7's 2") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            repo.write("b.md", "# B\n")
            repo.commit("Ratified: a.md $h")
            marks(folder, "a.md").exit shouldBe 0
            marks(folder, "a.md", "b.md").exit shouldBe 1
            // Flag 2: a path that leaves the project's root, or is not in the working folder, has no body to hash.
            marks(folder, "../cast/markers.yaml").let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "leaves the project"
            }
            marks(folder, "a.md", "nowhere.md").let {
                it.printed shouldBe listOf("a.md $h ratified ${short(repo.git("rev-parse", "HEAD").trim())} ${day(1)}")
                it.exit shouldBe 2
                it.errors.single() shouldContain "nowhere.md"
            }
            marks(folder, "a.md#nowhere").errors.single() shouldContain "{#nowhere}"
        }
        withRepo { repo, folder ->
            repo.write("a.md", text)
            marks(folder, "a.md").let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "history"
            }
        }
        withRepo(init = false) { repo, folder ->
            repo.write("a.md", text)
            marks(folder, "a.md").let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "history"
            }
        }
    }

    test("--json gives one object a line: the answer, its notes and its made_from lines") {
        withRepo { repo, folder ->
            val artefact = "---\ntype: design\nmade_from: [kt/bare.md]\n---\n# D\n"
            repo.write("d.md", artefact)
            val claude = repo.commit("Ratified: d.md ${hashOf(artefact)}", email = other)
            marks(folder, "--json", "d.md").printed shouldBe listOf(
                """{"level":"fail","path":"d.md","rule":"marks","text":"${hashOf(artefact)} not ratified"}""",
                """{"level":"note","path":"d.md","rule":"not-counted","text":"Ratified in ${short(claude)}: written by $other, not counted"}""",
                """{"level":"fail","path":"d.md","rule":"made-from","text":"kt/bare.md no version recorded"}""",
            )
        }
    }

    test("a key the markers file does not list is counted for nobody") {
        withRepo(markers = "form: 1\nroles:\n  project-owner: {identities: [\"$owner\"]}\nmarks:\n  Reopened: [project-owner]\n") { repo, folder ->
            repo.write("a.md", text)
            val mark = repo.commit("Ratified: a.md $h")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h not ratified", "  note: Ratified in ${short(mark)}: written by $owner, not counted"), 1)
        }
    }

    test("S2.4: ratified by ratify, its state: then written and committed still reads ratified; one word of its body: claimed since") {
        withProject { repo, folder ->
            val design = Writes.design
            repo.write("kt/design.md", design)
            repo.commit()
            command(folder, "ratify", "kt/design.md").exit shouldBe 0
            val mark = repo.git("rev-parse", "HEAD").trim().take(12)
            val day = repo.git("log", "-1", "--format=%as").trim()
            val h = hashOf(design)

            val checked = design.replace("state: draft", "state: checked")
            repo.write("kt/design.md", checked)
            repo.commit()
            command(folder, "marks", "kt/design.md") shouldBe Ran(listOf("kt/design.md $h ratified $mark $day"), 0)

            repo.write("kt/design.md", checked.replace("A frame.", "A frames."))
            command(folder, "marks", "kt/design.md") shouldBe
                Ran(listOf("kt/design.md ${hashOf(checked.replace("A frame.", "A frames."))} claimed since $mark"), 1)
        }
    }

    test("flag 1: with no --project the project is \$KP_PROJECT, else the git work tree of the working folder") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            val ratified = repo.commit("Ratified: a.md $h")
            val line = "a.md $h ratified ${short(ratified)} ${day(1)}"
            val cast = listOf("marks", "--cast", "$folder/cast", "a.md")
            entry(cast, disk, mapOf("KP_PROJECT" to "${repo.folder}")::get, Repos.runner) shouldBe Ran(listOf(line), 0)

            val asked = mutableListOf<List<String>>()
            val toplevel = Runner { call ->
                asked += call.arguments
                if (call.arguments.takeLast(2) == listOf("rev-parse", "--show-toplevel")) answer(0, out = "${repo.folder}\n") else Repos.runner(call)
            }
            entry(cast, disk, { null }, toplevel) shouldBe Ran(listOf(line), 0)
            asked.first() shouldBe GIT_GUARDS + listOf("rev-parse", "--show-toplevel")

            val nowhere = Runner { answer(128, err = "fatal: not a git repository (or any of the parent directories): .git\n") }
            entry(cast, disk, { null }, nowhere).let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "not a git repository"
            }
        }
    }
})

/** A commit's whole id, 40 hex digits: the `at` of an entry outside the project (kt/contracts.md §3). */
private const val COMMIT = "8fbba0b5c3e1d2f4a6b7c8d9e0f1a2b3c4d5e6f7"
