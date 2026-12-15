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
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.28 T2, T3 — the fence in the one runner, held by cases that need no `bwrap` (contracts.md §7 "For S4.28", Amendment
 * 108). The seam is [Fence.arguments] — the one function that gives a recipe's fence — and `kp-ops`' performers on a remote
 * and a main checkout the spec builds with the real `git`, a `just` of the spec's on the tools' path and a `bwrap` of the
 * spec's first on the runner's `PATH`: one that keeps what it is given and runs the command after its `--`, one that refuses,
 * or none. An office with a fence never runs a recipe unfenced: `bwrap` not there, or refusing, is `failed`, and the recipe
 * is not run. The real `bwrap` is [BehindTheFenceSpec]'s.
 */
class FenceSpec : FreeSpec({
    "the arguments: the machine read-only, /dev, /proc and /tmp its own, the home and the runtime folder empty, then what is read, then what is written, in a process space of its own" {
        val fence = Fence(
            reads = listOf("~/.local/bin/mise", "/opt/tools"), writes = listOf("~/.gradle"), tools = listOf("~/.local/share/mise/shims"),
            home = Path.of("/home/office"), runtime = Path.of("/run/user/1000"),
        )
        val behind = Behind(checkout = Path.of("/home/office/Dev/kp-toy"), handed = listOf(Path.of("/home/office/.kube/qa.yaml")), written = listOf(Path.of("/home/office/.local/share/keporkak/next")))

        fence.arguments(Path.of("/home/office/Dev/_wt/kp-toy-s0.2-release"), behind) shouldBe listOf(
            "--ro-bind", "/", "/", "--dev", "/dev", "--proc", "/proc", "--tmpfs", "/tmp",
            "--tmpfs", "/home/office", "--tmpfs", "/run/user/1000",
            "--ro-bind-try", "/home/office/.local/share/mise/shims", "/home/office/.local/share/mise/shims",
            "--ro-bind-try", "/home/office/.local/bin/mise", "/home/office/.local/bin/mise",
            "--ro-bind-try", "/opt/tools", "/opt/tools",
            "--ro-bind", "/home/office/Dev/kp-toy", "/home/office/Dev/kp-toy",
            "--ro-bind", "/home/office/.kube/qa.yaml", "/home/office/.kube/qa.yaml",
            "--bind-try", "/home/office/.gradle", "/home/office/.gradle",
            "--bind", "/home/office/Dev/_wt/kp-toy-s0.2-release", "/home/office/Dev/_wt/kp-toy-s0.2-release",
            "--bind", "/home/office/.local/share/keporkak/next", "/home/office/.local/share/keporkak/next",
            "--chdir", "/home/office/Dev/_wt/kp-toy-s0.2-release", "--unshare-pid", "--die-with-parent", "--",
        )
    }

    "an office's fence from its entry: the runtime folder the environment names, else none that is not there" {
        val home = folder("home-")
        val runtime = folder("runtime-")
        Fence.of(listOf("~/a"), listOf("~/b"), listOf("~/c"), home, mapOf("XDG_RUNTIME_DIR" to runtime.toString())) shouldBe
            Fence(listOf("~/a"), listOf("~/b"), listOf("~/c"), home, runtime)
        Fence.of(emptyList(), emptyList(), emptyList(), home, mapOf("XDG_RUNTIME_DIR" to runtime.resolve("gone").toString())).runtime shouldBe
            Path.of("/run/user/${java.nio.file.Files.getAttribute(home, "unix:uid")}").takeIf { java.nio.file.Files.isDirectory(it) }
    }

    "a variable of the session that names a socket or an agent is not given behind a fence; others are" {
        listOf("SSH_AUTH_SOCK", "SSH_AGENT_PID", "GPG_AGENT_INFO", "DBUS_SESSION_BUS_ADDRESS", "DOCKER_HOST", "DISPLAY", "WAYLAND_DISPLAY", "XAUTHORITY", "KP_SOCKET")
            .filterNot(Fence::ofTheSession).shouldBeEmpty()
        listOf("HOME", "PATH", "LANG", "XDG_RUNTIME_DIR", "JAVA_HOME", "KUBECONFIG", "KP_LIVE_TARGET").filter(Fence::ofTheSession).shouldBeEmpty()
    }

    "on an office with a fence the recipe runs inside bwrap, given its arguments and then setsid --wait just, without the session's sockets and agents" {
        Fenced(Bwrap.KEEPS).use { f ->
            f.perform() shouldBe Performed.Ok(mapOf("tag" to "v0.1.0"))
            val arguments = f.fence.arguments(f.worktree, Behind(checkout = f.main))
            // The fence is tried first, with nothing in it; then the recipe runs in it.
            f.given() shouldBe listOf(arguments + "true", arguments + listOf("setsid", "--wait", "just", "release"))
            f.seen("session") shouldBe ""
            f.seen("kept") shouldBe "KP_KEPT=a value that is no token"
            f.seen("tokens") shouldBe ""
            f.left().shouldBeEmpty()
        }
    }

    "bwrap that refuses: the operation is failed and says so, and the recipe is not run" {
        Fenced(Bwrap.REFUSES).use { f ->
            val failed = f.perform() as Performed.Failed
            failed.reason shouldStartWith "just release was not run in ${f.worktree}: the office names a fence and "
            failed.reason shouldContain "refused it, exit 1: bwrap: setting up uid map: Permission denied — nothing was run"
            f.ran() shouldBe false
            f.given().size shouldBe 1
            f.left().shouldBeEmpty()
        }
    }

    "no bwrap on the path: the operation is failed and says so, and the recipe is not run" {
        Fenced(Bwrap.NONE).use { f ->
            (f.perform() as Performed.Failed).reason shouldBe
                "just release was not run in ${f.worktree}: the office names a fence and bwrap is not on the daemon's path — nothing was run"
            f.ran() shouldBe false
            f.left().shouldBeEmpty()
        }
    }

    "a roll and a launcher's build on an office whose bwrap refuses: each failed, nothing run" {
        Fenced(Bwrap.REFUSES).use { f ->
            val roll = GitOps({ Minted.Ok(Token("ghs_theSpecsOwnToken", "2026-12-13T10:00:00Z")) }, environment = f.environment)
                .roll(StageRoll("TOY/P0/S0.2", "bp-dsk", "toy-image", "v0.2.0", "kp-toy", f.main, "master", f.worktree, listOf(f.tools), Duration.ofMinutes(1), f.fence))
            (roll as Performed.Failed).reason shouldStartWith "just pin bp-dsk toy-image v0.2.0 was not run in ${f.worktree}: the office names a fence and "
            val launcher = OfficeBuild(environment = f.environment)
                .perform(OfficeLauncher("TOY/P0/S0.2", f.main, f.worktree, f.merged(), listOf(f.tools), f.home.resolve("next"), Duration.ofMinutes(1), f.fence))
            (launcher as Performed.Failed).reason shouldStartWith "just launcher was not run in ${f.worktree}: the office names a fence and "
            f.ran() shouldBe false
            f.left().shouldBeEmpty()
        }
    }
})

/** The `bwrap` first on the runner's `PATH`: one that keeps its arguments and runs what follows its `--`, one that refuses, or none. */
enum class Bwrap { KEEPS, REFUSES, NONE }

/**
 * A repository's main checkout cloned from its remote, a tools' folder holding a `just` whose `release` keeps what it saw —
 * the session's variables it was given, the tokens, a variable it may keep — and prints a tag; an office user's [home]; and
 * a folder holding the spec's [bwrap], first on the [environment]'s `PATH`, which the session's socket and agent are in.
 */
class Fenced(bwrap: Bwrap) : AutoCloseable {
    val remote = Remote("kp-toy.git", mapOf("README.md" to "# kp-toy\n"))
    val main: Path = remote.clone("kp-toy")
    val tools: Path = remote.home.resolve("tools").createDirectories()
    val home: Path = remote.home.resolve("office-home").createDirectories()
    private val seen: Path = remote.home.resolve("seen").createDirectories()
    private val programs: Path = remote.home.resolve("programs").createDirectories()
    private val worktrees: Path = remote.home.resolve("worktrees").createDirectories()
    val worktree: Path = worktrees.resolve("kp-toy-toy-p0-s0.2-release")
    val fence = Fence(listOf("~/.local/share/mise"), listOf("~/.gradle"), emptyList(), home, null)
    val environment: Map<String, String> = System.getenv() + mapOf(
        "PATH" to if (bwrap == Bwrap.NONE) programs.toString() else "$programs:${System.getenv("PATH")}", "GH_TOKEN" to "ghs_notarealtoken0123456789", "SSH_AUTH_SOCK" to "/run/user/1000/ssh-agent.socket",
        "DBUS_SESSION_BUS_ADDRESS" to "unix:path=/run/user/1000/bus", "GPG_AGENT_INFO" to "/run/user/1000/gnupg/S.gpg-agent", "KP_KEPT" to "a value that is no token",
    )

    init {
        tools.resolve("just").apply {
            writeText(
                "#!/bin/sh\ntouch '$seen/ran'\n" +
                    "env | cut -d= -f1 | grep -E '^(SSH_AUTH_SOCK|DBUS_SESSION_BUS_ADDRESS|GPG_AGENT_INFO)$' > '$seen/session'\n" +
                    "env | cut -d= -f1 | grep -i token > '$seen/tokens'\nenv | grep '^KP_KEPT=' > '$seen/kept'\n" +
                    "[ \"\$1\" = launcher ] && exit 0\necho 'tag: v0.1.0'\n",
            )
            toFile().setExecutable(true)
        }
        when (bwrap) {
            Bwrap.KEEPS -> "#!/bin/sh\nprintf '%s\\n' \"\$@\" | tr '\\n' '\\t' >> '$seen/given'\necho >> '$seen/given'\n" +
                "while [ \"\$1\" != -- ]; do shift; done\nshift\nexec \"\$@\"\n"
            Bwrap.REFUSES -> "#!/bin/sh\nprintf '%s\\n' \"\$@\" | tr '\\n' '\\t' >> '$seen/given'\necho >> '$seen/given'\n" +
                "echo 'bwrap: setting up uid map: Permission denied' >&2\nexit 1\n"
            Bwrap.NONE -> null
        }?.let { script -> programs.resolve("bwrap").apply { writeText(script); toFile().setExecutable(true) } }
    }

    /** The merge's commit: one the remote holds and the main checkout has not fetched yet. */
    fun merged(): String {
        remote.moves(mapOf("CHANGELOG.md" to "merged\n"), "Merge pull request #1")
        return remote.head()
    }

    fun perform(): Performed =
        ReleaseBuild(environment = environment).perform(StageRelease("TOY/P0/S0.2", main, worktree, merged(), listOf(tools), Duration.ofMinutes(1), fence))

    /** Each run of the spec's `bwrap`: the arguments it was given. */
    fun given(): List<List<String>> = seen.resolve("given").takeIf { it.exists() }?.readLines().orEmpty().filter { it.isNotEmpty() }.map { it.trimEnd('\t').split('\t') }

    fun seen(name: String): String = seen.resolve(name).readText().trim()

    /** Whether the recipe ran at all. */
    fun ran(): Boolean = seen.resolve("ran").exists()

    /** What is left: the worktrees' root's entries, and the worktrees the main checkout lists besides itself. */
    fun left(): List<String> = (worktrees.toFile().list().orEmpty().toList() +
        git(main, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1))

    override fun close() = Unit
}
