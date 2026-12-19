package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

/**
 * KP/P4/S4.31 T3 and T4 — the second lock (contracts.md §7 "For S4.31", Amendment 113): the daemon's git does not follow a
 * linked worktree's pointers that lead from the main checkout its record names, and does not run in a repository whose own
 * configuration holds a key outside [GitCommand.KEPT], a file outside its git folder or another address than the pool's. Each
 * refusal is one line that names the file — and the key — never a value, and nothing is run: the seam is [GitCommand.run], on
 * repositories the spec makes, with a marker under the spec's own folder.
 */
class TheDaemonsGitObeysNoSeatSpec : FreeSpec({
    "T3: a worktree whose .git file leads to a git folder in the scratch is not run in: one line names the file and where it leads" {
        val r = Repo()
        val evil = r.evil()
        r.worktree.resolve(".git").writeText("gitdir: $evil\n")

        val ran = r.git.run(r.worktree, "status", main = r.main)

        ran.ok shouldBe false
        ran.output shouldBe "${GitCommand.REFUSAL} ${r.worktree}: ${r.worktree.resolve(".git")} leads to $evil, not to a worktree's folder in ${r.main.resolve(".git")}"
        r.marker.exists() shouldBe false
    }

    "T3: a worktree whose commondir leads elsewhere, a commondir in the main checkout's git folder, and a worktree with no main named are refused" {
        val led = Repo().apply { own.resolve("commondir").writeText("${evil()}\n") }
        val common = Repo().apply { main.resolve(".git/commondir").writeText("${evil()}\n") }
        val unnamed = Repo()

        led.git.run(led.worktree, "status", main = led.main).output shouldBe
            "${GitCommand.REFUSAL} ${led.worktree}: ${led.own.resolve("commondir")} leads to ${led.scratch.resolve("evil/.git")}, not to ${led.main.resolve(".git")}"
        common.git.run(common.main, "status").output shouldBe
            "${GitCommand.REFUSAL} ${common.main}: ${common.main.resolve(".git/commondir")} is there, and a main checkout's git folder holds none"
        unnamed.git.run(unnamed.worktree, "status").output shouldBe
            "${GitCommand.REFUSAL} ${unnamed.worktree}: ${unnamed.worktree.resolve(".git")} leads to a linked worktree's git folder, and the daemon names no main checkout for it"
        listOf(led, common).forEach { it.marker.exists() shouldBe false }
    }

    "T3: a worktree whose .git file leads to another worktree's own folder of the same repository is refused by that folder's gitdir" {
        val r = Repo()
        val second = r.scratch.resolve("second")
        git(r.main, "worktree", "add", "--quiet", "-b", "feat/second", second.toString())
        val others = r.main.resolve(".git/worktrees/second")
        r.worktree.resolve(".git").writeText("gitdir: $others\n")

        r.git.run(r.worktree, "status", main = r.main).output shouldBe
            "${GitCommand.REFUSAL} ${r.worktree}: ${others.resolve("gitdir")} leads to ${second.resolve(".git")}, not to ${r.worktree.resolve(".git")}"
    }

    "T3: a worktree of another main checkout than the one named is refused; its own main's is run in" {
        val r = Repo()
        val another = Repo()

        r.git.run(r.worktree, "status", main = another.main).ok shouldBe false
        r.git.run(r.worktree, "rev-parse", "--show-toplevel", main = r.main).output.trim() shouldBe r.worktree.toRealPath().toString()
        GitPointers.common(r.worktree, r.main) shouldBe r.main.resolve(".git").toAbsolutePath().normalize()
        GitPointers.common(r.worktree, another.main) shouldBe null
    }

    "T4: a key outside the list is refused with one line that names the key and the file, and no value; nothing is run" {
        val r = Repo()
        r.config("core.fsmonitor", r.command)

        val inMain = r.git.run(r.main, "status")
        val inWorktree = r.git.run(r.worktree, "status", main = r.main)

        inMain.output shouldBe "${GitCommand.REFUSAL} ${r.main}: ${r.main.resolve(".git/config")} holds the key core.fsmonitor, which is not one of its list (contracts.md §7 \"For S4.31\")"
        inWorktree.output shouldContain "holds the key core.fsmonitor"
        listOf(inMain, inWorktree).forEach { it.output shouldNotContain r.marker.toString() }
        r.marker.exists() shouldBe false
    }

    "T4: an included file is refused by its key — and its origin outside the git folder, were the key let through; the worktree's config.worktree is read too" {
        val included = Repo().apply { config("core.fsmonitor", command, scratch.resolve("included")); config("include.path", scratch.resolve("included").toString()) }
        val own = Repo().apply { config("extensions.worktreeConfig", "true"); config("core.fsmonitor", command, own.resolve("config.worktree")) }

        included.git.run(included.main, "status").output shouldBe
            "${GitCommand.REFUSAL} ${included.main}: ${included.main.resolve(".git/config")} holds the key include.path, which is not one of its list (contracts.md §7 \"For S4.31\")"
        own.git.run(own.worktree, "status", main = own.main).output shouldContain "holds the key extensions.worktreeconfig"
        listOf(included, own).forEach { it.marker.exists() shouldBe false }
    }

    "T4: remote.origin.url not the pool's address, and a branch's remote not origin, are refused without the value; the address the pool names is run with" {
        val moved = Repo().apply { config("remote.origin.url", "https://example.invalid/elsewhere.git", replace = true) }
        val branch = Repo().apply { config("branch.master.remote", "/elsewhere", replace = true) }
        val unnamed = Repo()

        moved.git.run(moved.main, "status").output shouldBe
            "${GitCommand.REFUSAL} ${moved.main}: ${moved.main.resolve(".git/config")} holds the key remote.origin.url, and it is not the address the pool names for ${moved.main}"
        branch.git.run(branch.main, "status").output shouldBe
            "${GitCommand.REFUSAL} ${branch.main}: ${branch.main.resolve(".git/config")} holds the key branch.master.remote, and it names another remote than origin"
        listOf(moved, branch).forEach { it.git.run(it.main, "status").output shouldNotContain "elsewhere" }
        unnamed.git.run(unnamed.main, "status").ok shouldBe true
        GitCommand().run(unnamed.main, "status").ok shouldBe true
    }

    "T4: dsk's checkouts' keys today — names only, as read on 2026-12-18 — pass but pull.rebase, which the refusal names for Bora" {
        val r = Repo()
        DSK.forEach { (key, value) -> r.config(key, value) }

        val ran = r.git.run(r.main, "fetch", "--quiet", "origin")

        ran.output shouldBe "${GitCommand.REFUSAL} ${r.main}: ${r.main.resolve(".git/config")} holds the key pull.rebase, which is not one of its list (contracts.md §7 \"For S4.31\")"
        r.config("pull.rebase", null)
        r.git.run(r.main, "fetch", "--quiet", "origin").ok shouldBe true
        println("TheDaemonsGitObeysNoSeatSpec: the daemon's list — ${GitCommand.KEPT.joinToString(", ")}")
    }

    "review-071 B1: a worktree whose index holds a nested repository is not run in — one line names its path; an untracked one is run in, and git does not enter it" {
        val r = Repo()
        val sub = r.worktree.resolve("sub")
        git(r.worktree, "init", "--quiet", sub.toString())
        write(sub, "s.txt", "s\n"); git(sub, "add", "s.txt"); git(sub, "commit", "--quiet", "-m", "s")
        r.config("core.fsmonitor", r.command, sub.resolve(".git/config"))
        write(sub, "s.txt", "changed\n")

        r.git.run(r.worktree, "status", main = r.main).ok shouldBe true
        r.marker.exists() shouldBe false
        git(r.worktree, "add", "sub")
        r.git.run(r.worktree, "status", main = r.main).output shouldContain
            "${GitCommand.REFUSAL} ${r.worktree}: its index holds $sub, a nested repository whose configuration is not in its git folder "
        r.marker.exists() shouldBe false
    }

    // CI run 50464432195: a roll's `just pin` rewrote a file at its size in the second `worktree add` wrote the index; the copy,
    // made a second later, told git the entry was not racy, and `add --all` staged nothing — "changed nothing, nothing to commit".
    "the daemon's copy of a worktree's index keeps its times: a file rewritten at its size in the second the index was written is staged by its add" {
        val (r, second) = generateSequence { Repo() }.take(5).map { r ->
            write(r.worktree, "README.md", "a repositorY\n")
            r to listOf(r.own.resolve("index"), r.worktree.resolve("README.md")).map { Files.getLastModifiedTime(it).to(TimeUnit.SECONDS) }
        }.first { (_, seconds) -> seconds.distinct().size == 1 }.let { (r, seconds) -> r to seconds.first() }
        // The copy is made in a later second than the file was written: what the roll's operation met.
        while (Instant.now().epochSecond <= second) Thread.sleep(20)
        r.git.run(r.worktree, "add", "--all", ".", main = r.main).ok shouldBe true
        r.git.run(r.worktree, "diff", "--cached", "--quiet", main = r.main).ok shouldBe false
    }

    "a folder in no repository is run in as before: check-ref-format at /" {
        GitCommand().run(Path.of("/"), "check-ref-format", "refs/heads/feat/a").ok shouldBe true
    }
})

/** The keys dsk's three checkouts hold beside a clone's (`git config --local --list --name-only`), with harmless values. */
private val DSK = listOf("branch.feat/kp-keporkak-p4-s4.30-boras-hand-on-a-seat.remote" to "origin", "branch.feat/kp-keporkak-p4-s4.30-boras-hand-on-a-seat.merge" to "refs/heads/feat/x", "pull.rebase" to "true")

/** A repository as the daemon finds it: a [main] checkout cloned from a remote, the stage's [worktree], its [scratch]. */
private class Repo {
    private val remote = Remote("repo.git", mapOf("README.md" to "a repository\n"))
    val main: Path = remote.clone("repo")
    private val roots = folder("obeys-")
    val worktree: Path = roots.resolve("worktrees/kp-p9-s9.1")
    val scratch: Path = roots.resolve("scratch/kp-p9-s9.1").createDirectories()
    val own: Path get() = main.resolve(".git/worktrees/kp-p9-s9.1")
    val marker: Path = roots.resolve("marker")
    val command = "touch '$marker'"
    /** The daemon's git, the pool naming the remote's folder as this repository's address. */
    val git = GitCommand(addresses = { mapOf(main to setOf(remote.dir.toString())) })

    init {
        roots.resolve("worktrees").createDirectories()
        git(main, "worktree", "add", "--quiet", "-b", "feat/s9.1", worktree.toString())
    }

    /** [key] set to [value] in [file] — removed when null — by the spec's own git, which runs no command for it. */
    fun config(key: String, value: String?, file: Path = main.resolve(".git/config"), replace: Boolean = false) {
        if (value == null) git(main, "config", "--file", file.toString(), "--unset-all", key)
        else git(main, "config", "--file", file.toString(), if (replace) "--replace-all" else "--add", key, value)
    }

    /** A git folder in the scratch whose `config` runs [command] at a status. */
    fun evil(): Path {
        val evil = scratch.resolve("evil")
        if (!evil.exists()) {
            git(scratch, "init", "--quiet", evil.toString())
            config("core.fsmonitor", command, evil.resolve(".git/config"))
        }
        return evil.resolve(".git")
    }
}
