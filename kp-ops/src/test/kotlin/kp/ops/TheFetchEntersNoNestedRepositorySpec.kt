package kp.ops

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/**
 * KP/P4/S4.32 T4 — #184: the daemon's fetch enters no nested repository, whatever a `.gitmodules` says (contracts.md §7 "For
 * S4.32", Amendment 115). Every fetch of the daemon's carries the command line's own no, `--no-recurse-submodules`, beside the
 * `-c` settings of S4.31. The case: a seat's pushed branch carries a gitlink and a `.gitmodules` that asks for the recursion
 * (`fetchRecurseSubmodules = true`); nested repositories stand where git looks — the main checkout's tree and its
 * `.git/modules` — each fetching through an `uploadpack` that writes the marker; the office user's own configuration makes
 * every submodule active, without which git enters none. Plain git, with the same files, writes the marker: the control.
 */
class TheFetchEntersNoNestedRepositorySpec : StringSpec({
    "every fetch of the daemon's — worktree.create's among them — carries --no-recurse-submodules on its command line, and nothing else does" {
        Nested().use { n ->
            val traced = GitCommand(executable = n.tracer.toString())
            traced.run(n.main, "fetch", "--quiet", "origin").ok shouldBe true
            traced.run(n.main, "status", "--short").ok shouldBe true
            Worktrees(traced).create(StageWorktree(n.main, "master", "feat/s9.1", n.root.resolve("worktrees/kp-p9-s9.1"), n.root.resolve("scratch/kp-p9-s9.1")))

            val fetches = n.traced().filter { "fetch" in it }
            fetches.shouldNotBeEmpty()
            fetches.filter { line -> line.dropWhile { it != "fetch" }.getOrNull(1) != GitCommand.NO_RECURSION }.shouldBeEmpty()
            n.traced().filter { GitCommand.NO_RECURSION in it && "fetch" !in it }.shouldBeEmpty()
        }
    }

    "a seat's pushed gitlink with a .gitmodules that asks for the recursion: the daemon's fetch of its branch writes no marker; plain git's does" {
        Nested().use { n ->
            n.plain(n.control, "fetch", "--quiet", "origin", "+refs/heads/feat/s9.1:refs/remotes/origin/feat/s9.1")
            n.marker.exists() shouldBe true
            Files.delete(n.marker)

            val fetched = GitCommand(environment = n.office).run(n.main, "fetch", "--quiet", "origin", "+refs/heads/feat/s9.1:refs/remotes/origin/feat/s9.1")

            fetched.ok shouldBe true
            git(n.main, "rev-parse", "refs/remotes/origin/feat/s9.1") shouldBe n.remote.head("feat/s9.1")
            n.marker.exists() shouldBe false
        }
    }
})

/**
 * A remote whose branch `feat/s9.1`, pushed by a seat, carries a gitlink `sub` and a `.gitmodules` that asks a fetch to enter it;
 * the [main] checkout and a [control] clone, each with a nested repository in its tree and in its `.git/modules` whose fetch writes
 * the [marker]; and the office user's configuration ([office]) that makes every submodule active.
 */
private class Nested : AutoCloseable {
    val root: Path = folder("nested-")
    val remote = Remote("seat.git", mapOf("README.md" to "the seat's repository\n"))
    private val nested: Path = root.resolve("nested").also { dir ->
        git(root, "init", "--quiet", "--initial-branch=master", dir.toString())
        write(dir, "n.txt", "n\n"); git(dir, "add", "n.txt"); git(dir, "commit", "--quiet", "-m", "n")
    }
    val marker: Path = root.resolve("marker")
    private val global: Path = root.resolve("office.gitconfig").also { it.writeText("[submodule]\n\tactive = *\n") }
    val office = mapOf("GIT_CONFIG_GLOBAL" to global.toString(), "GIT_CONFIG_NOSYSTEM" to "1")
    val main: Path = remote.clone("main")
    val control: Path = remote.clone("control")
    val tracer: Path = root.resolve("git-traced")
    private val trace: Path = root.resolve("trace")

    init {
        val seat = remote.clone("seat")
        git(seat, "checkout", "--quiet", "-b", "feat/s9.1")
        write(seat, ".gitmodules", "[submodule \"sub\"]\n\tpath = sub\n\turl = $nested\n\tfetchRecurseSubmodules = true\n")
        git(seat, "update-index", "--add", "--cacheinfo", "160000,${git(nested, "rev-parse", "HEAD")},sub")
        git(seat, "add", ".gitmodules"); git(seat, "commit", "--quiet", "-m", "a gitlink, and a .gitmodules that asks for the recursion")
        git(seat, "push", "--quiet", "origin", "feat/s9.1")
        for (checkout in listOf(main, control)) {
            evil(checkout.resolve("sub").also { git(root, "clone", "--quiet", nested.toString(), it.toString()) })
            evil(checkout.resolve(".git/modules/sub").also { git(root, "clone", "--quiet", "--bare", nested.toString(), it.toString()) })
            write(checkout, ".gitmodules", "[submodule \"sub\"]\n\tpath = sub\n\turl = $nested\n\tfetchRecurseSubmodules = true\n")
        }
        // The nested repository moves, and the seat's branch with it: a fetch that entered would have something to fetch.
        write(nested, "m.txt", "m\n"); git(nested, "add", "m.txt"); git(nested, "commit", "--quiet", "-m", "m")
        git(seat, "update-index", "--cacheinfo", "160000,${git(nested, "rev-parse", "HEAD")},sub")
        git(seat, "commit", "--quiet", "-m", "the gitlink moves"); git(seat, "push", "--quiet", "origin", "feat/s9.1")
        tracer.writeText("#!/bin/sh\nprintf '%s\\n' \"\$*\" >> '$trace'\nexec git \"\$@\"\n")
        Files.setPosixFilePermissions(tracer, PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    /** A nested repository whose fetch from its origin runs the [marker]'s command first. */
    private fun evil(repository: Path) {
        git(repository, "config", "remote.origin.url", nested.toString())
        git(repository, "config", "remote.origin.uploadpack", "touch '$marker'; git-upload-pack")
    }

    /** Each command line the traced git ran, as its words. */
    fun traced(): List<List<String>> = if (trace.exists()) trace.readLines().map { it.split(' ') } else emptyList()

    /** Plain git in [dir], with the office user's configuration and none of the daemon's settings: the control. */
    fun plain(dir: Path, vararg args: String) {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args).redirectErrorStream(true).apply {
            environment().apply { keys.removeAll { it.startsWith("GIT_") }; putAll(office) }
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.joinToString(" ")} failed:\n$output" }
    }

    override fun close() {
        root.toFile().deleteRecursively()
        remote.home.toFile().deleteRecursively()
    }
}
