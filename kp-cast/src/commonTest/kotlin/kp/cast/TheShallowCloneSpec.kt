package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import okio.Path

/**
 * A shallow clone (KT-a S2.3 T4; the list's flag 7; S2.1's found line 12): its history is not whole, and a mark it does
 * not hold cannot be told from one never written — `gate` and `marks` each exit 2 with one line that says why and how to
 * mend it. On a whole clone of the same repository they answer as before.
 */
class TheShallowCloneSpec : FunSpec({
    /** Clones the spec's project into [name] beside it, by real `git` with no configuration but the spec's; [depth] when given. */
    fun clone(folder: Path, name: String, depth: Boolean) {
        val arguments = listOf("git", "clone", "-q") + (if (depth) listOf("--depth", "1") else emptyList()) + listOf("file://$folder/project", "$folder/$name")
        runProgram(Call("/usr/bin/env", Repos.ISOLATED + arguments, "$folder")).exit shouldBe 0
    }

    fun run(folder: Path, project: String, vararg arguments: String): Ran =
        entry(listOf(arguments.first(), "--cast", "${Plans.cast}", "--project", "$folder/$project") + arguments.drop(1), disk, { null }, Writes.runner()) { Writes.TODAY }

    fun ready(repo: Repo, folder: Path) {
        kp(folder, "ratify", "${Plans.PLAN}#plan", *Plans.FILES.keys.toTypedArray()).written()
        listOf("project-repo", "code-repo").forEach { kp(folder, "grant", "KT-a", it).written() }
        // One commit more, so that a clone of depth 1 lacks the marks.
        repo.write("kt/notes.md", "notes\n")
        repo.commit()
    }

    test("on a --depth 1 clone, gate and marks each exit 2 with the line; on the whole clone they answer as before") {
        withDesign { repo, folder ->
            ready(repo, folder)
            val gate = run(folder, "project", "gate", "KT-a", "4")
            val marks = run(folder, "project", "marks", "kt/design/design.md")
            gate.exit shouldBe 0
            marks.exit shouldBe 0

            clone(folder, "shallow", depth = true)
            listOf(run(folder, "shallow", "gate", "KT-a", "4"), run(folder, "shallow", "marks", "kt/design/design.md")).forEach {
                it.exit shouldBe 2
                it.printed shouldBe emptyList()
                it.errors.single() shouldContain "is shallow"
                it.errors.single() shouldContain "git fetch --unshallow"
            }

            clone(folder, "whole", depth = false)
            run(folder, "whole", "gate", "KT-a", "4") shouldBe gate
            run(folder, "whole", "marks", "kt/design/design.md") shouldBe marks
        }
    }

    test("a folder in no work tree is exit 2 already, for both") {
        withCast(mapOf("nowhere/kt/design/design-phase-plan.md" to Plans.plan())) { temporary ->
            val folder = disk.canonicalize(temporary)
            run(folder, "nowhere", "gate", "KT-a", "4").exit shouldBe 2
            run(folder, "nowhere", "marks", "kt/design/design-phase-plan.md").exit shouldBe 2
        }
    }
    // S3.2 T6 (Collite/keporkak#265): git's answer to whether the history is shallow is read fail closed — what is neither
    // true nor false is no answer, and nothing is answered.
    test("git answers neither true nor false of whether it is shallow — nothing, or other text: exit 2, its answer named") {
        withCast(mapOf("project/a.md" to "# A\n")) { folder ->
            listOf("" to "nothing", "maybe\n" to "maybe", "true false\n" to "true false").forEach { (said, named) ->
                val shallow = Runner { call ->
                    call.arguments.takeLast(2) shouldBe listOf("rev-parse", "--is-shallow-repository")
                    answer(0, out = said)
                }
                val ran = entry(listOf("marks", "--cast", "${Plans.cast}", "--project", "$folder/project", "a.md"), disk, { null }, shallow)
                ran.exit shouldBe 2
                ran.printed shouldBe emptyList()
                ran.errors.single() shouldContain "git says neither true nor false of whether it is shallow: $named"
            }
        }
    }
})
