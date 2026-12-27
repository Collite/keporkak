package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import okio.Path.Companion.toPath

/**
 * A type's `check.command` (KT-a S1.3 T2; kt/contracts.md §2.7; the list's flag 1): `<command> --project <project>
 * <file>`, the command's path taken from the checkout that holds the cast — the cast folder's parent — and run there.
 * The stand-in records each call and answers as the spec tells it.
 */
class TheCheckCommandSpec : FunSpec({
    val list = "---\ntype: stage-list\ndate: 2026-12-22\n---\n# A list\n"

    /** `artefact-check` of a stage list in a checkout whose `scripts/list-check` is there when [script]; the folder taken off. */
    fun check(stand: StandIn, script: Boolean = true, project: String? = "project"): Pair<Ran, String> =
        withCast(Artefacts.cast + mapOf("project/kt/list.md" to list) + (if (script) mapOf("scripts/list-check" to "#!/bin/sh\n") else emptyMap())) { temporary ->
            val folder = disk.canonicalize(temporary)
            val options = if (project == null) emptyList() else listOf("--project", "$folder/$project")
            val ran = entry(listOf("artefact-check", "--cast", "$folder/cast") + options + "$folder/project/kt/list.md", disk, { null }, stand)
            Ran(ran.printed.map { it.replace("$folder/", "") }, ran.exit, ran.errors.map { it.replace("$folder/", "") }) to "$folder"
        }

    test("the command is called as flag 1 says: its path under the cast's checkout, --project, the file, in the checkout") {
        val stand = StandIn()
        val (ran, folder) = check(stand)
        ran shouldBe Ran(emptyList(), 0)
        stand.calls shouldBe listOf(Call("$folder/scripts/list-check", listOf("--project", "$folder/project", "$folder/project/kt/list.md"), folder))
    }

    test("with no --project the project is \$KP_PROJECT, else the git work tree of the working folder (S2.1, flag 1)") {
        withCast(Artefacts.cast + mapOf("kt/list.md" to list, "scripts/list-check" to "#!/bin/sh\n")) { temporary ->
            val folder = disk.canonicalize(temporary)
            val here = "${disk.canonicalize(".".toPath())}"
            val stand = StandIn { call -> if (call.program == "git") answer(0, out = "/the/work/tree\n") else answer(0) }
            entry(listOf("artefact-check", "--cast", "$folder/cast", "$folder/kt/list.md"), disk, mapOf("KP_PROJECT" to "/elsewhere")::get, stand).exit shouldBe 0
            entry(listOf("artefact-check", "--cast", "$folder/cast", "$folder/kt/list.md"), disk, { null }, stand).exit shouldBe 0
            stand.calls.map { it.program to it.arguments } shouldBe listOf(
                "$folder/scripts/list-check" to listOf("--project", "/elsewhere", "$folder/kt/list.md"),
                "git" to GIT_GUARDS + listOf("rev-parse", "--show-toplevel"),
                "$folder/scripts/list-check" to listOf("--project", "/the/work/tree", "$folder/kt/list.md"),
            )
            stand.calls[1].folder shouldBe here

            val nowhere = StandIn { call -> if (call.program == "git") answer(128, err = "fatal: not a git repository\n") else answer(0) }
            entry(listOf("artefact-check", "--cast", "$folder/cast", "$folder/kt/list.md"), disk, { null }, nowhere).let {
                it.exit shouldBe 2
                it.errors.single() shouldContain "not a git repository"
            }
        }
    }

    test("another exit is one finding with the command's last line") {
        val stand = StandIn { answer(1, out = "list-check: x\nFAIL cites: y\nlist-check: fails — 1 requirement(s)\n\n") }
        check(stand).first shouldBe Ran(listOf("project/kt/list.md: check-command: scripts/list-check exits 1: list-check: fails — 1 requirement(s)"), 1)
        val quiet = StandIn { answer(3, err = "traceback\nboom\n") }
        check(quiet).first shouldBe Ran(listOf("project/kt/list.md: check-command: scripts/list-check exits 3: boom"), 1)
        val silent = StandIn { answer(1) }
        check(silent).first shouldBe Ran(listOf("project/kt/list.md: check-command: scripts/list-check exits 1 and prints nothing"), 1)
    }

    test("a command that is not there is exit 2 and names the path; nothing is started") {
        val stand = StandIn()
        val (ran, _) = check(stand, script = false)
        ran shouldBe Ran(emptyList(), 2, listOf("project/kt/list.md: unreadable: the check command of the type 'stage-list' is not there: scripts/list-check"))
        stand.calls.shouldBeEmpty()
    }

    test("a command that cannot be started is exit 2 and says why") {
        val stand = StandIn { throw Unstartable("permission denied") }
        check(stand).first shouldBe Ran(emptyList(), 2, listOf("project/kt/list.md: unreadable: the check command scripts/list-check cannot be started: permission denied"))
    }
})
