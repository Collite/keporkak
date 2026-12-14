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
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.26 T4 — `office.build` (contracts.md §7, Amendment 104): the office's own repository fetched in its main checkout;
 * a detached worktree at the merge's commit; there `just launcher <folder>`, with a seat's tools on its path and no token; the
 * launcher kept as `<data home>/keporkak/next/<sha>/`, an older one removed; the worktree removed whatever the result. The
 * seam is `kp-ops`' performer on a remote and a main checkout the spec builds with the real `git`, a data home of its own, and
 * a `just` of the spec's on the tools' path — the faked recipe. Nothing in force changes: the main checkout and the installed
 * daemon are as they were.
 */
class OfficeBuildSpec : FreeSpec({
    "the launcher is built in a detached worktree at the merge's commit, with the tools first on its path and no token, and kept as next/<sha>; an older one is removed; nothing in force changes" {
        Launched("mkdir -p \"\$2/bin\" && echo '#!/bin/sh' > \"\$2/bin/kp-daemon\" && git rev-parse HEAD > \"\$2/built-at\"\n").use { built ->
            val head = git(built.main, "rev-parse", "HEAD")
            val older = built.next.resolve("0".repeat(40)).createDirectories()
            val merged = built.merged()

            built.perform() shouldBe Performed.Ok(mapOf("sha" to merged))
            built.next.listDirectoryEntries().map { it.name } shouldBe listOf(merged)
            built.next.resolve("$merged/built-at").readText().trim() shouldBe merged
            older.exists() shouldBe false
            built.seen("where") shouldBe built.worktrees.toRealPath().resolve(built.worktree.fileName).toString()
            built.seen("tokens") shouldBe "0"
            git(built.main, "rev-parse", "HEAD") shouldBe head
            git(built.main, "status", "--porcelain=v1", "--untracked-files=all") shouldBe ""
            built.installed.readText() shouldBe "the daemon that runs\n"
            built.left().shouldBeEmpty()
        }
    }

    "a build that fails is failed with its last lines; nothing is kept, the launcher kept before stays, and the worktree is removed" {
        Launched("echo 'compiling'\necho 'e: Office.kt:12 unresolved reference'\nexit 1\n").use { built ->
            val before = built.next.resolve("1".repeat(40)).createDirectories()
            built.merged()
            val failed = built.perform() as Performed.Failed
            failed.reason shouldStartWith "just launcher exited 1 in ${built.worktree}"
            failed.reason shouldContain "compiling | e: Office.kt:12 unresolved reference"
            built.next.listDirectoryEntries() shouldBe listOf(before)
            built.left().shouldBeEmpty()
        }
        Launched("echo 'built nothing'\n").use { built ->
            built.merged()
            (built.perform() as Performed.Failed).reason shouldStartWith "just launcher ended 0 and left no bin/kp-daemon"
            built.next.listDirectoryEntries().shouldBeEmpty()
            built.left().shouldBeEmpty()
        }
    }

    "a build longer than its limit is failed, and the recipe and what it started are ended" {
        Launched("echo started\nsleep 300\n", limit = Duration.ofSeconds(3)).use { built ->
            built.merged()
            (built.perform() as Performed.Failed).reason shouldStartWith "just launcher did not end within PT3S in ${built.worktree}: it and what it started were ended"
            built.left().shouldBeEmpty()
        }
    }

    "what an interrupted build left — its worktree, its half-built launcher — is only described, then removed by the next build, which builds" {
        Launched("mkdir -p \"\$2/bin\" && echo '#!/bin/sh' > \"\$2/bin/kp-daemon\"\n").use { built ->
            val merged = built.merged()
            git(built.main, "fetch", "--quiet", "origin")
            git(built.main, "worktree", "add", "--quiet", "--detach", built.worktree.toString(), merged)
            built.next.resolve(".building-$merged/bin").createDirectories()
            OfficeBuild().describe(built.worktree) shouldStartWith "${built.worktree} is a worktree an interrupted office.build left"

            built.perform() shouldBe Performed.Ok(mapOf("sha" to merged))
            built.next.listDirectoryEntries().map { it.name } shouldBe listOf(merged)
            built.left().shouldBeEmpty()
        }
    }

    "no merge that ended ok: failed, nothing fetched and nothing run" {
        Launched("exit 0\n").use { built ->
            OfficeBuild().perform(built.launcher(commit = null)) shouldBe
                Performed.Failed("no git.merge of KP/P4/S4.26 ended ok: there is no commit to build — nothing was run")
            built.seen.resolve("where").exists() shouldBe false
        }
    }
})

/**
 * The office's own repository: its main checkout cloned from [remote], a tools' folder holding a `just` whose `launcher` keeps
 * where it ran and how many names of its environment say token, then runs [recipe]; the worktrees' root; and a data home whose
 * `keporkak/daemon` is the daemon installed, which no build touches.
 */
private class Launched(recipe: String, private val limit: Duration = Duration.ofMinutes(1)) : AutoCloseable {
    val remote = Remote("keporkak.git", mapOf("README.md" to "# keporkak\n"))
    val main: Path = remote.clone("keporkak")
    val tools: Path = remote.home.resolve("tools").createDirectories()
    val seen: Path = remote.home.resolve("seen").createDirectories()
    val worktrees: Path = remote.home.resolve("worktrees").createDirectories()
    val worktree: Path = worktrees.resolve("keporkak-kp-p4-s4.26-office")
    private val data: Path = remote.home.resolve("data").createDirectories()
    val next: Path = data.resolve("keporkak/next").createDirectories()
    val installed: Path = data.resolve("keporkak/daemon").createDirectories().resolve("bin-kp-daemon").apply { writeText("the daemon that runs\n") }

    init {
        tools.resolve("just").apply {
            writeText("#!/bin/sh\n[ \"\$1\" = launcher ] || { echo \"no recipe \$1\"; exit 9; }\npwd -P > '$seen/where'\n" +
                "env | cut -d= -f1 | grep -ci token > '$seen/tokens'\n" + recipe)
            toFile().setExecutable(true)
        }
    }

    /** The merge's commit: one the remote holds and the main checkout has not fetched yet. */
    fun merged(): String {
        remote.moves(mapOf("CHANGELOG.md" to "merged\n"), "Merge pull request #1")
        return remote.head()
    }

    fun launcher(commit: String? = remote.head()) = OfficeLauncher("KP/P4/S4.26", main, worktree, commit, listOf(tools), next, limit)

    fun perform(): Performed = OfficeBuild(environment = System.getenv() + mapOf("GH_TOKEN" to "ghs_notarealtoken0123456789")).perform(launcher())

    fun seen(name: String): String = seen.resolve(name).readText().trim()

    /** What is left: the worktrees' root's entries, and the worktrees the main checkout lists besides itself. */
    fun left(): List<String> = (worktrees.toFile().list().orEmpty().toList() +
        git(main, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1))

    override fun close() = Unit
}
