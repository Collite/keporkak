package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.daemon.InForceRules
import kp.daemon.RuleFiles
import kp.daemon.checkout
import kp.daemon.fenceOf
import kp.ops.Fence
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/**
 * KP/P4/S4.29 T1 to T3 — a seat's session behind the office's fence (contracts.md §7 "For S4.29", Amendment 109), held by
 * cases that need no `bwrap`. The seams: the real pool's dsk fence as `Fence.arguments` gives it (T1); and the daemon composed
 * as the service composes it ([ServiceOffice]), a seat started as the rules start one, on an office whose fence's home is the
 * fixture's folder and whose `bwrap` is the spec's — one that notes its arguments and the agent's environment and runs what
 * follows its `--`, or one that refuses, or none (T2, T3). The real `bwrap` is [ASeatBehindTheRealFenceSpec]'s.
 */
class ASeatsFenceSpec : StringSpec({
    "T1: the real pool's dsk fence writes Gradle's caches and its wrapper, and binds neither ~/.gradle nor its daemon registry" {
        val dsk = InForceRules.of(RuleFiles(checkout).read()).first!!.ruleSet.pool.offices.getValue("dsk")
        val arguments = fenceOf(dsk, emptyMap())!!.arguments(Path.of("/w"))
        val home = System.getProperty("user.home")
        bound(arguments, "--bind-try").shouldContainAll("$home/.gradle/caches", "$home/.gradle/wrapper", "$home/.cache/mise")
        bound(arguments).filter { it == "$home/.gradle" || it.startsWith("$home/.gradle/daemon") }.shouldBeEmpty()
    }

    "T2, T3, T7: a stage's coder starts inside the fence — the seat's home, scratch, worktree, its repository's .git and its list's folder written, the project's log and git folder read over it; the project and Keporkak read; nothing else of the home" {
        Fenced(Fake.KEEPS).use { f ->
            f.office.started("coder-1", "coder", S31, level = "junior")
            val (probe, session) = f.calls()
            val arguments = session.substringBefore(" -- ").split(' ')
            probe shouldBe session.substringBefore(" -- ") + " -- true"
            val written = bound(arguments, "--bind")
            written shouldBe listOf(f.worktree, f.folder.resolve("seats/coder-1"), f.folder.resolve("scratch/kp-p3-s3.1"), f.repository.resolve(".git"),
                f.office.project, f.repository.resolve(".git/worktrees/kp-p3-s3.1")).map(Path::toString)
            val mail = f.office.project.resolve("mail").toString()
            val git = f.office.project.resolve(".git").toString()
            arguments.dropLast(4).takeLast(33).take(6) shouldBe listOf("--ro-bind", mail, mail, "--ro-bind", git, git)
            bound(arguments, "--ro-bind").shouldContainAll(f.office.project.toString(), f.office.root.toString())
            bound(arguments).filter { it.startsWith(f.office.roots.secrets.toString()) || it.startsWith(f.folder.resolve("seats/coder-2").toString()) }.shouldBeEmpty()
            arguments.take(11) shouldBe listOf("--ro-bind", "/", "/", "--dev", "/dev", "--proc", "/proc", "--tmpfs", "/tmp", "--tmpfs", f.folder.toString())
            arguments.takeLast(4) shouldBe listOf("--chdir", f.worktree.toString(), "--unshare-pid", "--die-with-parent")
            session.substringAfter(" -- ") shouldContain FakeAgents.MAIN
        }
    }

    "T2 (review-067 B1): the .git written is that of the repository the stage's worktree.create record names, whatever the worktree's .git file or its commondir — which the seat writes — names: the secrets folder, or the office's other repository" {
        // A seat that pointed either file at the secrets folder before its re-seat: the next start writes neither it nor
        // anything under it, and binds no .git at all — the files say which of the pool's repositories it is, nothing more.
        // And a seat that pointed its .git file at the office's other repository, which the pool names too (the re-review).
        val pointed = listOf<(Fenced) -> Path>(
            { f -> f.office.roots.secrets.also { f.worktree.resolve(".git").writeText("gitdir: $it\n") } },
            { f -> f.office.roots.secrets.also { f.repository.resolve(".git/worktrees/kp-p3-s3.1/commondir").writeText("$it\n") } },
            { f -> f.other.resolve(".git").also { f.worktree.resolve(".git").writeText("gitdir: $it\n") } },
        )
        pointed.forEach { point ->
            Fenced(Fake.KEEPS).use { f ->
                val named = point(f)
                f.office.started("coder-1", "coder", S31, level = "junior")
                val arguments = f.calls().last().substringBefore(" -- ").split(' ')
                bound(arguments, "--bind").filter { it.startsWith(named.toString()) }.shouldBeEmpty()
                bound(arguments, "--bind") shouldBe listOf(f.worktree, f.folder.resolve("seats/coder-1"), f.folder.resolve("scratch/kp-p3-s3.1"),
                    f.office.project).map(Path::toString)
            }
        }
    }

    "S4.31 T2: what configures git is shown read over the written .git, last — the common config, info and hooks; the worktree's commondir, gitdir and config.worktree; its .git file — each named from the record, each made before the start when missing" {
        Fenced(Fake.KEEPS).use { f ->
            val git = f.repository.resolve(".git")
            val own = git.resolve("worktrees/kp-p3-s3.1")
            // A repository with no info, no hooks and no config.worktree: each is made, so that bwrap has a source to bind.
            listOf(git.resolve("info"), git.resolve("hooks")).forEach { it.toFile().deleteRecursively() }
            own.resolve("config.worktree").exists() shouldBe false
            f.office.started("coder-1", "coder", S31, level = "junior")
            val arguments = f.calls().last().substringBefore(" -- ").split(' ')
            val kept = listOf(git.resolve("config"), git.resolve("info"), git.resolve("hooks"), git.resolve("worktrees"), f.worktree.resolve(".git")).map(Path::toString)
            val pointers = listOf(own.resolve("commondir"), own.resolve("gitdir"), own.resolve("config.worktree")).map(Path::toString)
            // The worktree's own folder written again over `worktrees`, kept: no worktree of the seat's own beside it.
            arguments.dropLast(4).takeLast(27) shouldBe kept.flatMap { listOf("--ro-bind", it, it) } + listOf("--bind", "$own", "$own") +
                pointers.flatMap { listOf("--ro-bind", it, it) }
            bound(arguments, "--bind") shouldContain git.toString()
            git.resolve("info").isDirectory() shouldBe true
            git.resolve("hooks").isDirectory() shouldBe true
            own.resolve("config.worktree").exists() shouldBe true
            f.office.journal.filter { "without its repository's .git" in it }.shouldBeEmpty()
        }
    }

    "S4.31 T2: a stage's seat whose worktree has no worktree.create record, or whose pointers lead from it, starts — no .git written, nothing of git kept — and says what it lacks" {
        Fenced(Fake.KEEPS, made = false).use { f ->
            f.office.started("coder-1", "coder", S31, level = "junior")
            val arguments = f.calls().last().substringBefore(" -- ").split(' ')
            bound(arguments).filter { it.startsWith(f.repository.resolve(".git").toString()) || it == f.worktree.resolve(".git").toString() }.shouldBeEmpty()
            f.office.journal.single { "without its repository's .git" in it } shouldBe
                "seats: coder-1 starts behind the fence without its repository's .git: no worktree.create record names its stage's repository: no .git is written, and its commits fail"
        }
        Fenced(Fake.KEEPS).use { f ->
            f.worktree.resolve(".git").writeText("gitdir: ${f.office.roots.secrets}\n")
            f.office.started("coder-1", "coder", S31, level = "junior")
            f.office.journal.single { "without its repository's .git" in it } shouldContain "the pointers of ${f.worktree} do not lead to ${f.repository.resolve(".git")}"
        }
    }

    "T3: its environment is the seat's, without what names a socket or an agent and without XDG_RUNTIME_DIR; HOME stays; the token reaches it, never on a command line" {
        Fenced(Fake.KEEPS).use { f ->
            f.office.started("coder-1", "coder", S31, level = "junior")
            val environment = f.agentEnvironment()
            listOf("SSH_AUTH_SOCK", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS", "GPG_AGENT_INFO").filter { it in environment }.shouldBeEmpty()
            environment["HOME"] shouldBe "/home/office"
            environment["KP_KEPT"] shouldBe "kept"
            environment["CLAUDE_CODE_OAUTH_TOKEN"] shouldBe TOKEN
            environment["GIT_CONFIG_NOSYSTEM"] shouldBe "1"
            f.calls().filter { TOKEN in it }.shouldBeEmpty()
        }
    }

    "T2, T7: a seat with no stage works in the project, read; a TeamLead writes the folder of its globs, and no file of it alone; the project's log and git folder are read over it" {
        val folder = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "no-stage-")
        val project = kp.daemon.repository(folder.resolve("project")).also { it.resolve("mail").createDirectories() }
        val places = kp.driver.home.Places(project, folder.resolve("scratch/seats"), project, null, emptyList(), null,
            Seats.ownGlobs("teamlead", project, listOf(".")), writesItsWorkingDirectory = false)
        SeatFence.made(places)
        val arguments = Fence(emptyList(), emptyList(), emptyList(), folder, null).arguments(project, SeatFence.behind(places, folder.resolve("seats/teamlead-1"), checkout))
        bound(arguments, "--bind") shouldBe listOf(folder.resolve("seats/teamlead-1"), folder.resolve("scratch/seats"), project).map(Path::toString)
        val mail = project.resolve("mail").toString()
        val git = project.resolve(".git").toString()
        arguments.takeLast(14) shouldBe listOf("--bind", "$project", "$project", "--ro-bind", mail, mail, "--ro-bind", git, git,
            "--chdir", "$project", "--unshare-pid", "--die-with-parent", "--")
        bound(arguments, "--ro-bind").take(2) shouldBe listOf("/", project.toString())
    }

    "S4.31 T6: kept and written are the same kind of path — a project through a link, one with a trailing /., or its own file named by the real path, keeps mail/ and .git read under the folder written" {
        val folder = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "same-kind-")
        val real = kp.daemon.repository(folder.resolve("project")).also { it.resolve("mail").createDirectories() }
        val link = Files.createSymbolicLink(folder.resolve("link"), real)
        listOf(link to link, Path.of("$real/.") to real, link to real).forEach { (project, own) ->
            val places = kp.driver.home.Places(project, folder.resolve("scratch/seats"), project, own.resolve("tasks-p3-s3.1-a-stage.md"), emptyList(), null,
                emptyList(), writesItsWorkingDirectory = false)
            SeatFence.made(places)
            val behind = SeatFence.behind(places, folder.resolve("seats/coder-1"), checkout)
            val top = own.toRealPath()
            behind.written shouldContain top
            behind.kept shouldBe listOf(top.resolve("mail"), top.resolve(".git"))
        }
    }

    "T2: a QA seat is handed the pool's kubeconfig, read, and its fixtures folder is made and written; a reviewer's record is made and written" {
        Fenced(Fake.KEEPS).use { f ->
            f.office.started("qa-1", "qa", S31)
            val qa = f.calls().last().substringBefore(" -- ").split(' ')
            bound(qa, "--ro-bind") shouldContain f.kubeconfig.toString()
            bound(qa, "--bind") shouldContain f.office.project.resolve("fixtures").toString()
            f.office.project.resolve("fixtures").isDirectory() shouldBe true
        }
        Fenced(Fake.KEEPS, state = "ready_for_review").use { f ->
            // As a stage has it: the reviewer's line is read beside its coder's.
            f.office.started("coder-1", "coder", S31, level = "junior")
            f.office.started("reviewer-1", "reviewer", S31)
            val reviewer = f.calls().last().substringBefore(" -- ").split(' ')
            bound(reviewer, "--bind") shouldContain f.office.project.toString()
            bound(reviewer) shouldNotContain f.office.project.resolve("review-001.md").toString()
            f.office.project.resolve("review-001.md").exists() shouldBe true
            bound(reviewer).filter { it == f.kubeconfig.toString() }.shouldBeEmpty()
        }
    }

    "T3: never unfenced — bwrap that refuses, or none, fails the start with that reason, and no agent runs" {
        Fenced(Fake.REFUSES).use { f ->
            val reason = f.failed("coder-1", "coder")
            reason shouldStartWith "coder-1 was not started: the office names a fence and "
            reason shouldContain "refused it, exit 1: bwrap: setting up uid map: Permission denied — never unfenced"
            f.office.agents.received("coder-1").shouldBeEmpty()
        }
        Fenced(Fake.NONE).use { f ->
            f.failed("coder-1", "coder") shouldContain "is not on the daemon's path — never unfenced"
            f.office.agents.received("coder-1").shouldBeEmpty()
        }
    }

    // S4.32 T6 (#169): one source for a seat's fence — what the office check asks of the daemon is the function a seat's start gives.
    "S4.32 T6: SeatFence.arguments, given a started coder's places, is to the byte the fence its start gave bwrap — and ofTheCheck binds S4.31's .git as it does" {
        Fenced(Fake.KEEPS).use { f ->
            f.office.started("coder-1", "coder", S31, level = "junior")
            val session = f.calls().last().substringBefore(" -- ").split(' ')
            val pool = InForceRules.of(RuleFiles(f.office.root).read()).first!!.ruleSet.pool.offices.getValue("panda")
            val list = Files.list(f.office.project).use { files -> files.toList().single { it.fileName.toString().startsWith("tasks-p3-s3.1-") } }
            val places = kp.driver.home.Places(f.worktree, f.folder.resolve("scratch/kp-p3-s3.1"), f.office.project, list,
                pool.repos.values.map { Seats.home(it) }, null, Seats.ownGlobs("coder", f.office.project, pool.project.efforts.values))

            SeatFence.arguments(f.fence, places, f.folder.resolve("seats/coder-1"), f.office.root, repository = f.repository).dropLast(1) shouldBe session

            val check = f.folder.resolve("check").createDirectories()
            val asked = SeatFence.ofTheCheck(f.fence, check, f.office.project, f.office.root, pool.repos.values.map { Seats.home(it) })
            val git = check.resolve("repository/.git").toRealPath()
            bound(asked, "--ro-bind").shouldContainAll(listOf("config", "info", "hooks", "worktrees").map { git.resolve(it).toString() })
            bound(asked, "--bind").shouldContainAll(git.toString(), git.resolve("worktrees/worktree").toString(), check.resolve("worktree").toRealPath().toString())
            asked.takeLast(5) shouldBe listOf("--chdir", check.resolve("worktree").toString(), "--unshare-pid", "--die-with-parent", "--")
        }
    }
}) {
    companion object {
        /** The paths [arguments] binds, with [flag] or with any. */
        fun bound(arguments: List<String>, flag: String? = null): List<String> =
            arguments.indices.filter { arguments[it] in BINDS && (flag == null || arguments[it] == flag) }.map { arguments[it + 1] }

        private val BINDS = setOf("--bind", "--bind-try", "--ro-bind", "--ro-bind-try")
    }
}

private const val S31 = "KP/P3/S3.1"
private const val TOKEN = "no-token-the-fake-agent-needs-none"

private enum class Fake { KEEPS, REFUSES, NONE }

/**
 * The daemon as the service composes it, panda's fence on the fixture's folder as the office user's home, and its `bwrap` the
 * spec's [Fake]; S3.1's worktree a linked worktree of a [repository] of the fixture's, and panda's `qa.kubeconfig` a file of
 * the fixture's. The agents carry a session's socket and runtime folder, which the fence does not pass on.
 */
private class Fenced(fake: Fake, state: String = "assigned", made: Boolean = true) : AutoCloseable {
    private val bin: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "fake-bwrap-")
    private val fenceOf: (Path) -> Fence = { folder -> Fence(reads = emptyList(), writes = listOf("~/fake"), tools = emptyList(), home = folder, runtime = null, program = bin.resolve(if (fake == Fake.NONE) "none" else "bwrap").toString()) }
    val office: ServiceOffice = ServiceOffice(mapOf(S31 to state),
        fence = fenceOf,
        offices = { folder, text -> text.replace("    qa: {vendor: claude}\n", "    qa: {vendor: claude, kubeconfig: \"$folder/kube.yaml\"}\n")
            .replaceFirst("kp-toy: ~/Dev/keporkak/kp-toy}", "kp-toy: \"$folder/kp-toy\"}")
            .replaceFirst("repos: {keporkak: ~/Dev/keporkak/keporkak,", "repos: {keporkak: \"$folder/keporkak\",") },
        carried = mapOf("SSH_AUTH_SOCK" to "/run/user/1000/ssh", "XDG_RUNTIME_DIR" to "/run/user/1000", "DBUS_SESSION_BUS_ADDRESS" to "unix:path=/run/bus",
            "GPG_AGENT_INFO" to "/run/gpg", "KP_KEPT" to "kept", "HOME" to "/home/office"),
        made = if (made) mapOf(S31 to "kp-toy") else emptyMap())
    val folder: Path get() = office.folder
    /** The fence the daemon was given: panda's, on the fixture's folder. */
    val fence: Fence get() = fenceOf(folder)
    val worktree: Path = office.roots.worktrees.resolve("kp-p3-s3.1")
    val repository: Path = kp.daemon.repository(folder.resolve("kp-toy")).also { repository ->
        kp.daemon.write(repository, "README.md", "# kp-toy\n")
        kp.daemon.git(repository, "add", "-A")
        kp.daemon.git(repository, "commit", "--quiet", "-m", "first")
        kp.daemon.git(repository, "worktree", "add", "--quiet", "-b", "feat/s3.1", worktree.toString())
    }
    val kubeconfig: Path = folder.resolve("kube.yaml").also { it.writeText("contexts: [bp-dsk]\n") }
    /** The office's other repository, panda's `keporkak`: not the one S3.1's `worktree.create` record names. */
    val other: Path = kp.daemon.repository(folder.resolve("keporkak"))

    init {
        bin.resolve("bwrap").apply {
            writeText(when (fake) {
                Fake.REFUSES -> "#!/bin/sh\necho 'bwrap: setting up uid map: Permission denied' >&2\nexit 1\n"
                else -> "#!/bin/sh\nprintf '%s\\n' \"\$*\" >> '$bin/calls'\nwhile [ \"\$#\" -gt 0 ] && [ \"\$1\" != '--' ]; do shift; done\nshift\n" +
                    "[ \"\$1\" = true ] || env > '$bin/agent.env'\nexec \"\$@\"\n"
            })
            toFile().setExecutable(true)
        }
    }

    /** What the spec's `bwrap` was given, one call a line: the probe's and the session's. */
    fun calls(): List<String> = bin.resolve("calls").takeIf { it.exists() }?.readLines().orEmpty()

    /** The environment the agent was started with, behind the spec's `bwrap`. */
    fun agentEnvironment(): Map<String, String> = bin.resolve("agent.env").readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    /** [seat] asked as [role] on S3.1: the reason its `seat.start` failed. */
    fun failed(seat: String, role: String): String {
        office.report(seat, role, S31, office.request(seat, role, S31, "junior"))
        office.until("$seat's start failed") { office.ops("seat.start").any { it.phase == "failed" } }
        return office.ops("seat.start").first { it.phase == "failed" }.reason!!
    }

    override fun close() = office.close()
}
