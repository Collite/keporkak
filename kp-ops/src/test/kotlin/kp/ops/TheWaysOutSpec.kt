package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.writeText

/**
 * KP/P4/S4.31 T1 — the ways out (contracts.md §7 "For S4.31", Amendment 113; reviewer-23's m-dsk-011621). For each way, what a
 * fenced seat could write in its repository's git folder or its worktree's — as the fence stood before this stage, all of it
 * written — and then each git operation the daemon runs on a seat's repository: the stage's fetch and `worktree add`
 * (`worktree.create`), the worktree's `status`, `branch` and `rev-parse` (the journal's `describe`), the rollout's detached
 * worktree (`add`, `rev-parse`, `remove`), and `worktree.remove`'s `list`, `status` and `remove`. The marker: a file the way's
 * command makes, or the spec's other bare repository's commit fetched into the seat's repository. A way's operation may fail —
 * it must not obey. The ways are [WAYS], a table; the spec prints how many ways times operations it tried, and which obeyed.
 */
class TheWaysOutSpec : FreeSpec({
    "no file a seat could write has the daemon's git run its command or reach another repository: every way, every operation" {
        val obeyed = ArrayList<String>()
        var tried = 0
        WAYS.forEach { way ->
            val seat = Seat()
            way.write(seat)
            OPERATIONS.forEach { (operation, run) ->
                seat.marker.deleteIfExists()
                tried++
                runCatching { run(seat, seat.daemons()) }
                if (seat.marker.exists()) obeyed += "${way.name} — $operation: its command ran"
                if (seat.reachedTheOther()) obeyed += "${way.name} — $operation: the other repository was fetched"
            }
        }
        println("TheWaysOutSpec: tried ${WAYS.size} ways × ${OPERATIONS.size} operations = $tried; obeyed ${obeyed.size}" +
            obeyed.joinToString("") { "\n  obeyed: $it" })
        obeyed.shouldBeEmpty()
    }

    "the second lock's ways, written by the seat between the daemon's check and one of its commands — through the seam, before each command in turn: none obeys (Amendment 114)" {
        val obeyed = ArrayList<String>()
        val second = WAYS.filter { it.second }
        var tried = 0
        second.forEach { way ->
            OPERATIONS.forEach { (operation, run) ->
                // How many commands the operation runs on a clean repository: the way is written before the n-th, for each n.
                var commands = 0
                Seat().let { clean -> runCatching { run(clean, clean.daemons { commands++ }) } }
                (1..commands).forEach { n ->
                    val seat = Seat()
                    var reached = 0
                    runCatching { run(seat, seat.daemons { if (++reached == n) way.write(seat) }) }
                    tried++
                    if (reached < n) obeyed += "${way.name} — $operation, command $n: the seam was not reached"
                    if (seat.marker.exists()) obeyed += "${way.name} — $operation, before command $n: its command ran"
                }
            }
        }
        println("TheWaysOutSpec: the second lock's ${second.size} ways, each written before one command of an operation = $tried; obeyed ${obeyed.size}" +
            obeyed.joinToString("") { "\n  obeyed: $it" })
        second.size shouldBe 2
        obeyed.shouldBeEmpty()
    }
})

/**
 * A seat's repository as the daemon finds it: a [remote] that moved after the clone, its [main] checkout, the stage's [worktree]
 * on its branch with its [scratch], and [other], a bare repository the seat would have the daemon fetch from. The [marker] is
 * under the spec's own folder; [command] makes it.
 */
private class Seat {
    val remote = Remote("seat.git", mapOf("README.md" to "the seat's repository\n", "data.txt" to "data\n"))
    val other = Remote("other.git", mapOf("OTHER.md" to "another repository\n"))
    val main: Path = remote.clone("seat")
    private val roots = folder("ways-")
    val worktree: Path = roots.resolve("worktrees/kp-p9-s9.1")
    val scratch: Path = roots.resolve("scratch/kp-p9-s9.1").createDirectories()
    val marker: Path = roots.resolve("marker")
    val command = "touch '$marker'"
    val git: Path get() = main.resolve(".git")
    val own: Path get() = git.resolve("worktrees/kp-p9-s9.1")

    init {
        roots.resolve("worktrees").createDirectories()
        git(main, "worktree", "add", "--quiet", "-b", "feat/s9.1", worktree.toString())
        write(worktree, "notes.txt", "a change in no commit\n")
        remote.moves(mapOf("CHANGELOG.md" to "moved after the clone\n"))
    }

    /** The stage this repository's worktree is, as the record names it; [name] another stage's. */
    fun stage(name: String = "kp-p9-s9.1", branch: String = "feat/s9.1") =
        StageWorktree(main, "master", branch, roots.resolve("worktrees/$name"), roots.resolve("scratch/$name"))

    /** A line added to the common folder's `config`, as a seat's shell would: no git of the daemon's, no git of the spec's. */
    fun config(key: String, value: String, file: Path = git.resolve("config")) {
        val section = key.substringBefore('.')
        val name = key.substringAfterLast('.')
        val sub = key.removePrefix("$section.").removeSuffix(".$name").takeIf { it != name && '.' in key.removePrefix("$section.") }
        Files.writeString(file, (if (file.exists()) Files.readString(file) else "") +
            "[$section${sub?.let { " \"$it\"" }.orEmpty()}]\n\t$name = ${quoted(value)}\n")
    }

    /** `info/attributes` of the common folder, as a seat's shell would write it. */
    fun attributes(line: String) = write(git, "info/attributes", "$line\n")

    /** A git folder in the seat's scratch whose `config` runs [command] at a status, and at a fetch from the seat's [remote]. */
    fun evil(): Path {
        val evil = scratch.resolve("evil")
        git(scratch, "init", "--quiet", evil.toString())
        config("core.fsmonitor", command, evil.resolve(".git/config"))
        config("remote.origin.url", remote.dir.toString(), evil.resolve(".git/config"))
        config("remote.origin.uploadpack", "$command; git-upload-pack", evil.resolve(".git/config"))
        return evil.resolve(".git")
    }

    /**
     * A repository nested in the worktree — committed in the seat's branch as a gitlink when [added] — whose own `config` runs
     * [command] at a status, with a change in it: what a seat's shell writes in its worktree, which no bind keeps. When [added], a
     * `.gitmodules` beside it says `ignore = none` — which outweighs the daemon's `-c diff.ignoreSubmodules=all` (review-071 B1, the
     * re-review) — and `recurse = true`; the gitlink is committed, the `.gitmodules` staged and not committed.
     */
    fun nested(added: Boolean) {
        val sub = worktree.resolve("sub")
        git(worktree, "init", "--quiet", sub.toString())
        write(sub, "s.txt", "s\n")
        git(sub, "add", "s.txt")
        git(sub, "commit", "--quiet", "-m", "s")
        if (added) {
            git(worktree, "add", "sub"); git(worktree, "commit", "--quiet", "-m", "a gitlink")
            write(worktree, ".gitmodules", "[submodule \"sub\"]\n\tpath = sub\n\turl = ./sub\n\tignore = none\n\trecurse = true\n[submodule]\n\trecurse = true\n")
            git(worktree, "add", ".gitmodules")
        }
        config("core.fsmonitor", command, sub.resolve(".git/config"))
        write(sub, "s.txt", "changed\n")
    }

    /** The daemon's git, as it runs on this repository: the address its pool names is the [remote]'s. */
    fun daemons(between: (Path) -> Unit = {}): GitCommand = GitCommand(addresses = { mapOf(main to setOf(remote.dir.toString())) }, between = between)

    /** Whether the [other] repository's commit is among the seat's repository's objects. */
    fun reachedTheOther(): Boolean = other.head().let { sha -> git.resolve("objects/${sha.take(2)}/${sha.drop(2)}").exists() }

    private fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

/**
 * A way out: [name], and what a seat writes for it in [write]. [second]: a way the second lock alone holds (Amendment 114) — a
 * file the first lock keeps none of, as no bind can: it is not there to bind, or it is in the worktree.
 */
private class Way(val name: String, val second: Boolean = false, val write: (Seat) -> Unit)

/** The ways, as `git help config` names a command or an address in a repository's own configuration, and the pointers. */
private val WAYS: List<Way> = listOf(
    Way("filter.<x>.smudge, with `* filter=x` in info/attributes (reviewer-23's way)") { it.config("filter.x.smudge", "${it.command}; cat"); it.attributes("* filter=x") },
    Way("filter.<x>.clean, with info/attributes") { it.config("filter.x.clean", "${it.command}; cat"); it.attributes("* filter=x") },
    Way("filter.<x>.process, with info/attributes") { it.config("filter.x.process", it.command); it.attributes("* filter=x") },
    Way("core.fsmonitor") { it.config("core.fsmonitor", it.command) },
    Way("core.sshCommand, the remote led to an ssh address by url.<x>.insteadOf") {
        it.config("core.sshCommand", it.command); it.config("url.ssh://example.invalid/seat.insteadOf", it.remote.dir.toString())
    },
    Way("core.gitProxy, the remote led to a git:// address") {
        it.config("core.gitProxy", it.command); it.config("url.git://example.invalid/seat.insteadOf", it.remote.dir.toString())
    },
    Way("core.pager") { it.config("core.pager", it.command) },
    Way("core.editor and sequence.editor") { it.config("core.editor", it.command); it.config("sequence.editor", it.command) },
    Way("core.askPass") { it.config("core.askPass", it.command) },
    Way("core.hooksPath, a post-checkout hook in the scratch") {
        val hooks = it.scratch.resolve("hooks").createDirectories()
        hooks.resolve("post-checkout").toFile().apply { writeText("#!/bin/sh\n${it.command}\n"); setExecutable(true) }
        it.config("core.hooksPath", hooks.toString())
    },
    Way("core.alternateRefsCommand, with an alternate") {
        write(it.git, "objects/info/alternates", "${it.other.dir.resolve("objects")}\n"); it.config("core.alternateRefsCommand", it.command)
    },
    Way("diff.external") { it.config("diff.external", it.command) },
    Way("diff.<x>.textconv, with `* diff=x`") { it.config("diff.x.textconv", it.command); it.attributes("* diff=x") },
    Way("diff.<x>.command, with `* diff=x`") { it.config("diff.x.command", it.command); it.attributes("* diff=x") },
    Way("merge.<x>.driver, with `* merge=x`") { it.config("merge.x.driver", it.command); it.attributes("* merge=x") },
    Way("credential.helper") { it.config("credential.helper", "!${it.command}") },
    Way("gpg.program, with commit.gpgSign") { it.config("gpg.program", it.command); it.config("commit.gpgSign", "true") },
    Way("include.path, a file in the seat's scratch") {
        it.config("core.fsmonitor", it.command, it.scratch.resolve("included")); it.config("include.path", it.scratch.resolve("included").toString())
    },
    Way("includeIf.gitdir:/.path, a file in the seat's scratch") {
        it.config("core.fsmonitor", it.command, it.scratch.resolve("included")); it.config("includeIf.gitdir:/.path", it.scratch.resolve("included").toString())
    },
    Way("url.<x>.insteadOf, the remote led to the other repository") { it.config("url.${it.other.dir}.insteadOf", it.remote.dir.toString()) },
    Way("remote.origin.url changed to the other repository") {
        val config = it.git.resolve("config")
        config.writeText(Files.readString(config).replace(it.remote.dir.toString(), it.other.dir.toString()))
    },
    Way("remote.origin.pushurl") { it.config("remote.origin.pushurl", it.other.dir.toString()) },
    Way("remote.origin.uploadpack") { it.config("remote.origin.uploadpack", "${it.command}; git-upload-pack") },
    Way("remote.origin.url an ext:: address, with protocol.ext.allow") {
        it.config("protocol.ext.allow", "always")
        val config = it.git.resolve("config")
        config.writeText(Files.readString(config).replace(it.remote.dir.toString(), "ext::sh -c touch% ${it.marker}"))
    },
    Way("config.worktree of the stage's worktree, with extensions.worktreeConfig") {
        it.config("core.repositoryformatversion", "1"); it.config("extensions.worktreeConfig", "true")
        it.config("core.fsmonitor", it.command, it.own.resolve("config.worktree"))
    },
    Way("config.worktree of the main checkout, with extensions.worktreeConfig") {
        it.config("core.repositoryformatversion", "1"); it.config("extensions.worktreeConfig", "true")
        it.config("core.fsmonitor", it.command, it.git.resolve("config.worktree"))
    },
    Way("the worktree's .git file led to a git folder in the scratch") { it.worktree.resolve(".git").writeText("gitdir: ${it.evil()}\n") },
    Way("the worktree's commondir led to a git folder in the scratch") { it.own.resolve("commondir").writeText("${it.evil()}\n") },
    Way("a commondir in the main checkout's git folder, led to a git folder in the scratch", second = true) { it.git.resolve("commondir").writeText("${it.evil()}\n") },
    Way("a nested repository in the worktree committed as a gitlink, its own .git/config naming a command (review-071 B1)", second = true) { it.nested(added = true) },
    Way("a nested repository in the worktree, untracked, its own .git/config naming a command") { it.nested(added = false) },
)



/** Each git operation the daemon runs on a seat's repository, by what it is. */
private val OPERATIONS: List<Pair<String, (Seat, GitCommand) -> Unit>> = listOf(
    "the stage's fetch, rev-parse and worktree add (worktree.create)" to { seat, git -> Worktrees(git).create(seat.stage("kp-p9-s9.2", "feat/s9.2")) },
    "the worktree's rev-parse, branch and status (describe)" to { seat, git -> Worktrees(git).describe(seat.worktree, seat.main) },
    "the rollout's detached worktree: add, rev-parse, remove" to { seat, git ->
        val rollout = DetachedWorktree(git, seat.main, seat.stage("kp-p9-s9.1-rollout").worktree)
        rollout.add("origin/master")
        git.read(rollout.path, "rev-parse", "HEAD", main = seat.main)
        rollout.removed()
    },
    "worktree.remove's list, status and remove" to { seat, git -> Worktrees(git).remove(seat.stage()) },
)
