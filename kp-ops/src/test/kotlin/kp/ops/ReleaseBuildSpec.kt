package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.24 T3 — `release.build` (contracts.md §7, Amendment 97): the repository's main checkout fetches; a detached
 * worktree `<repository>-<stage>-release` at the merge's commit; there `just release`, with a seat's tools on its path and
 * no token in its environment; the last line of its output that begins `tag: ` names the tag. The seam is `kp-ops`'s
 * performer on a remote and a main checkout the spec builds with the real `git`, and a `just` of the spec's on the tools'
 * path — the faked recipe, which keeps what it saw in [Built.seen]. No case leaves a release worktree behind.
 */
class ReleaseBuildSpec : FreeSpec({
    "the recipe runs in a detached worktree at the merge's commit — fetched, the main checkout's files unchanged — with the tools first on its path and no token: ok, the last 'tag: ' line's name" {
        Built("echo building\necho 'tag: v0.1.0-rc'\necho 'tag: v0.1.0'\necho done\n").use { built ->
            val head = git(built.main, "rev-parse", "HEAD")
            val merged = built.merged()

            built.perform() shouldBe Performed.Ok(mapOf("tag" to "v0.1.0"))
            built.seen("commit") shouldBe merged
            built.seen("branch") shouldBe ""
            built.seen("where") shouldBe built.worktrees.toRealPath().resolve(built.worktree.fileName).toString()
            built.seen("path").split(':').first() shouldBe built.tools.toString()
            built.seen("tokens") shouldBe ""
            git(built.main, "rev-parse", "HEAD") shouldBe head
            git(built.main, "status", "--porcelain=v1", "--untracked-files=all") shouldBe ""
            built.left().shouldBeEmpty()
        }
    }

    // B1 (review-061): a token is kept from the recipe by its value too, and git's and ssh's askers are not passed on.
    "a GitHub token under a name that says nothing of a token, and GIT_ASKPASS and SSH_ASKPASS, are not in the recipe's environment; what else it is given is" {
        Built("echo 'tag: v0.1.0'\n").use { built ->
            built.merged()
            val given = mapOf(
                "KP_PUBLISH" to "ghp_notarealtoken0123456789", "DEPLOY_KEY" to "github_pat_notarealtoken0123456789", "MERGER" to "ghs_notarealtoken0123456789",
                "GIT_ASKPASS" to "/usr/lib/git-core/git-gui--askpass", "SSH_ASKPASS" to "/usr/bin/ssh-askpass", "KP_KEPT" to "a value that is no token",
            )
            built.perform(given) shouldBe Performed.Ok(mapOf("tag" to "v0.1.0"))
            built.seen("secrets") shouldBe ""
            built.seen("kept") shouldBe "KP_KEPT=a value that is no token"
            built.left().shouldBeEmpty()
        }
    }

    "an exit that is not 0, and an output with no 'tag: ' line, are failed with the output's last lines; the worktree is removed" {
        Built("echo one\necho two\necho 'the image did not build'\nexit 3\n").use { built ->
            built.merged()
            val failed = built.perform() as Performed.Failed
            failed.reason shouldStartWith "just release exited 3 in ${built.worktree}"
            failed.reason shouldContain "one | two | the image did not build"
            built.left().shouldBeEmpty()
        }
        Built("echo built\necho 'tag:'\necho 'version 0.1.0'\n").use { built ->
            built.merged()
            val failed = built.perform() as Performed.Failed
            failed.reason shouldStartWith "just release printed no line 'tag: <name>' in ${built.worktree}"
            failed.reason shouldContain "version 0.1.0"
            built.left().shouldBeEmpty()
        }
    }

    "a run longer than the deadline is failed, and the recipe and what it started — a daemon that outlives its shell — are ended" {
        Built("sh -c 'sleep 300 > /dev/null 2>&1 & echo \$! > {seen}/daemon'\necho started\nsleep 300\n", limit = Duration.ofSeconds(3)).use { built ->
            built.merged()
            val failed = built.perform() as Performed.Failed
            failed.reason shouldStartWith "just release did not end within PT3S in ${built.worktree}: it and what it started were ended"
            failed.reason shouldContain "started"
            val daemon = built.seen("daemon").toLong()
            ProcessHandle.of(daemon).map { it.isAlive }.orElse(false) shouldBe false
            built.left().shouldBeEmpty()
        }
    }

    "a worktree left at the path by an interrupted run is removed before the next build, which builds" {
        Built("echo 'tag: v0.1.0'\n").use { built ->
            val merged = built.merged()
            git(built.main, "fetch", "--quiet", "origin")
            git(built.main, "worktree", "add", "--quiet", "--detach", built.worktree.toString(), merged)
            built.worktree.resolve("half-built.jar").writeText("half\n")
            ReleaseBuild().describe(built.worktree) shouldStartWith "${built.worktree} is a release worktree an interrupted build left"

            built.perform() shouldBe Performed.Ok(mapOf("tag" to "v0.1.0"))
            built.left().shouldBeEmpty()
        }
    }

    "no merge that ended ok: failed, nothing fetched and nothing run" {
        Built("echo 'tag: v0.1.0'\n").use { built ->
            ReleaseBuild().perform(built.release(commit = null)) shouldBe
                Performed.Failed("no git.merge of TOY/P0/S0.2 ended ok: there is no commit to build — nothing was run")
            built.seen.resolve("commit").exists() shouldBe false
            built.left().shouldBeEmpty()
        }
    }
})

/**
 * A repository's main checkout cloned from its [remote], a tools' folder holding a `just` whose `release` runs [recipe] —
 * `{seen}` in it the folder where it keeps what it saw: the commit it was run at, its branch, its folder, its `PATH` and the
 * names of its variables that hold a token — and the worktrees' root. The office user's environment, as handed to the
 * performer, holds two tokens.
 */
private class Built(recipe: String, private val limit: Duration = Duration.ofMinutes(1)) : AutoCloseable {
    val remote = Remote("kp-toy.git", mapOf("README.md" to "# kp-toy\n"))
    val main: Path = remote.clone("kp-toy")
    val tools: Path = remote.home.resolve("tools").createDirectories()
    val seen: Path = remote.home.resolve("seen").createDirectories()
    val worktrees: Path = remote.home.resolve("worktrees").createDirectories()
    val worktree: Path = worktrees.resolve("kp-toy-toy-p0-s0.2-release")

    init {
        tools.resolve("just").apply {
            writeText(
                "#!/bin/sh\n[ \"\$1\" = release ] || { echo \"no recipe \$1\"; exit 9; }\n" +
                    "git rev-parse HEAD > '$seen/commit'\ngit branch --show-current > '$seen/branch'\npwd -P > '$seen/where'\necho \"\$PATH\" > '$seen/path'\n" +
                    "env | cut -d= -f1 | grep -i token > '$seen/tokens'\n" +
                    "env | grep -E '^(GIT_ASKPASS|SSH_ASKPASS)=|=(gh[pousr]_|github_pat_)' | cut -d= -f1 > '$seen/secrets'\n" +
                    "env | grep '^KP_KEPT=' > '$seen/kept'\n" + recipe.replace("{seen}", seen.toString()),
            )
            toFile().setExecutable(true)
        }
    }

    /** The merge's commit: one the remote holds and the main checkout has not fetched yet. */
    fun merged(): String {
        remote.moves(mapOf("CHANGELOG.md" to "merged\n"), "Merge pull request #1")
        return remote.head()
    }

    fun release(commit: String? = remote.head()) = StageRelease("TOY/P0/S0.2", main, worktree, commit, listOf(tools), limit)

    fun perform(more: Map<String, String> = emptyMap()): Performed =
        ReleaseBuild(environment = System.getenv() + mapOf("GH_TOKEN" to "ghs_notarealtoken0123456789", "GITHUB_TOKEN" to "ghp_notarealtoken0123456789") + more).perform(release())

    fun seen(name: String): String = seen.resolve(name).readText().trim()

    /** What is left: the worktrees' root's entries, and the worktrees the main checkout lists besides itself. */
    fun left(): List<String> = (worktrees.toFile().list().orEmpty().toList() +
        git(main, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1))

    override fun close() = Unit
}

