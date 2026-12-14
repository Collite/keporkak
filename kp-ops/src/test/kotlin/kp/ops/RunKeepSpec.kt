package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.26 T3 — `run.keep` (contracts.md §7, Amendment 104): `just grab <stage> --keep` in the office's own checkout,
 * through the one runner, then the project committed and pushed as `project.commit_push` does — tried whatever the grab's
 * end. The seam: `kp-ops`' performer on a project checkout cloned from a bare remote the spec builds with the real `git`, the
 * real [ProjectPush] with a token of the spec's, and a `just` of the spec's first on the tools' path — the faked grab, which
 * writes the run's folder or fails as the spec says and keeps what it was given in [Kept.seen].
 */
class RunKeepSpec : FreeSpec({
    "the grab writes the run's folder and the push holds: ok, the pushed commit's sha, the folder on the remote, the grab given what the caller gives and no token" {
        Kept("mkdir -p \"\$KP_PROJECT/rehearsals/s4.26-run\" && echo 'a transcript' > \"\$KP_PROJECT/rehearsals/s4.26-run/coder-20.txt\"\n").use { kept ->
            val done = kept.perform() as Performed.Ok
            done.result["sha"] shouldBe kept.remote.head()
            kept.remote.show("rehearsals/s4.26-run/coder-20.txt") shouldBe "a transcript"
            kept.seen("args") shouldBe "grab KP/P4/S4.26 --keep"
            kept.seen("where") shouldBe kept.own.toRealPath().toString()
            kept.seen("project") shouldBe kept.project.toString()
            kept.seen("tokens") shouldBe "0"
        }
    }

    "a grab that fails is failed with its last lines, and the push is made all the same: the log's last lines reach origin" {
        Kept("echo 'reading the log'\necho 'kp status could not be asked'\nexit 2\n").use { kept ->
            write(kept.project, "mail/KP/p4-s4.26.jsonl", "{\"seq\":1}\n{\"seq\":2}\n")
            val failed = kept.perform() as Performed.Failed
            failed.reason shouldStartWith "the run's folder was not written: just grab exited 2 in ${kept.own}"
            failed.reason shouldContain "reading the log | kp status could not be asked"
            kept.remote.show("mail/KP/p4-s4.26.jsonl") shouldBe "{\"seq\":1}\n{\"seq\":2}"
        }
    }

    "a grab that ends 0 with no folder is failed; a push that is refused is failed, naming the push, with the folder written" {
        Kept("echo 'nothing kept'\n").use { kept ->
            (kept.perform() as Performed.Failed).reason shouldStartWith "the run's folder was not written: just grab ended 0 and wrote no ${kept.project.resolve("rehearsals/s4.26-run")}"
        }
        Kept("mkdir -p \"\$KP_PROJECT/rehearsals/s4.26-run\" && echo kept > \"\$KP_PROJECT/rehearsals/s4.26-run/kp-status.txt\"\n", mints = false).use { kept ->
            val failed = kept.perform() as Performed.Failed
            failed.reason shouldStartWith "the push did not hold: "
            failed.reason shouldContain "no token for keporkak-project"
            kept.project.resolve("rehearsals/s4.26-run/kp-status.txt").readText() shouldBe "kept\n"
        }
    }

    "both failed: the reason names both, the grab first" {
        Kept("exit 1\n", mints = false).use { kept ->
            val reason = (kept.perform() as Performed.Failed).reason
            reason shouldStartWith "the run's folder was not written: just grab exited 1"
            reason shouldContain "; the push did not hold: no token for keporkak-project"
        }
    }
})

/**
 * The office's own checkout [own], the project checkout [project] cloned from [remote], and the faked `just` in [tools]: its
 * `grab` runs [grab] after keeping, under [seen], its arguments, its folder, the project it was given and how many names of
 * its environment say token.
 */
private class Kept(grab: String, mints: Boolean = true) : AutoCloseable {
    private val base: Path = folder("run-keep-")
    val remote = Remote("keporkak-project.git", mapOf(".gitignore" to "mail/.writer.lock\n*.log\n", "STATUS.md" to "# KP — status\n"))
    val project: Path = remote.clone("project")
    val own: Path = base.resolve("keporkak").createDirectories()
    private val seen: Path = base.resolve("seen").createDirectories()
    val tools: Path = base.resolve("tools").createDirectories().also { tools ->
        tools.resolve("just").apply {
            writeText("#!/bin/sh\n[ \"\$1\" = grab ] || exit 9\necho \"\$*\" > '$seen/args'\npwd -P > '$seen/where'\necho \"\$KP_PROJECT\" > '$seen/project'\n" +
                "env | cut -d= -f1 | grep -ci token > '$seen/tokens'\n" + grab)
            toFile().setExecutable(true)
        }
    }
    private val push = ProjectPush(project, { repository ->
        if (mints) Minted.Ok(Token("ghs_theSpecsOwnToken", "2026-12-14T10:00:00Z")) else Minted.Failed("the spec mints none for $repository")
    })

    fun perform(): Performed = RunKeep(mapOf("PATH" to "/usr/bin:/bin", "GITHUB_TOKEN" to "ghs_notForTheGrab")).perform(
        StageRun("KP/P4/S4.26", own, project, listOf(tools), mapOf("KP_PROJECT" to project.toString())),
    ) { push.commitPush("run.keep of KP/P4/S4.26") }

    fun seen(name: String): String = seen.resolve(name).readText().trim()

    override fun close() {
        base.toFile().deleteRecursively()
    }
}
