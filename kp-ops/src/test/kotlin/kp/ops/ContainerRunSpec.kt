package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP S5.11 T2 — `tests.containers` (contracts.md §7 "For S5.11", Amendment 133; architecture.md §10.8): the tests QA named, at a
 * commit of the stage's repository, in a detached worktree, run by `just spec` behind a fence of their own — the office's — with the
 * engine's socket handed by path and `DOCKER_HOST` naming it, and no token; `ok(outcome, exit, report)`, the report the whole output;
 * the engine started when its socket is not there; `failed` with why when nothing could be run. The seam is `kp-ops`' performer on a
 * remote and a main checkout the spec builds with the real `git`, a `just` of the spec's that notes what it was given, a fence whose
 * program is the spec's and notes its arguments, and an engine whose start is the spec's. Whether a container then reads a secret is
 * the engine's wrapper's to hold, and the slow spec's to show (tests/test_s5_11_a_container_reads_no_secret.py).
 */
class ContainerRunSpec : FreeSpec({
    "the engine is up: the named tests run by just spec at the commit, behind the office's fence, handed the engine's socket and DOCKER_HOST, no token; ok(passed), the report the whole output; the worktree removed" {
        Run().use { run ->
            val commit = run.commit()
            run.socketIsThere()

            run.perform(commit) shouldBe Performed.Ok(mapOf("outcome" to "passed", "exit" to "0", "report" to run.report.toString()))
            run.seen("args") shouldBe "spec lib:AContainerSpec lib:AnotherSpec"
            run.seen("docker-host") shouldBe "unix://${run.engine.socket}"
            run.seen("tokens") shouldBe "0"
            run.seen("fenced") shouldBe "1"
            run.seen("fence-args").let {
                it shouldContain "--ro-bind ${run.engine.socket} ${run.engine.socket}"
                it shouldContain "--tmpfs ${run.fenceHome}"
            }
            run.seen("at") shouldBe commit
            run.report.readText() shouldContain "2 tests completed"
            run.started shouldBe emptyList()
            run.left().shouldBeEmpty()
        }
    }

    "the tests fail: ok(failed) with just's exit and the report — they ran; a failure is the report's, not the operation's" {
        Run().use { run ->
            val commit = run.commit()
            run.socketIsThere()
            run.seen.resolve("fails").writeText("")

            run.perform(commit) shouldBe Performed.Ok(mapOf("outcome" to "failed", "exit" to "1", "report" to run.report.toString()))
            run.report.readText() shouldContain "AContainerSpec > reads nothing of the office FAILED"
            run.left().shouldBeEmpty()
        }
    }

    "the engine is not up: its unit is started and the run waits for its socket; a start that fails, or a socket that never comes, is failed — nothing run" {
        Run().use { run ->
            val commit = run.commit()
            (run.perform(commit, start = { unit -> run.started += unit; run.socketIsThere(); true }) is Performed.Ok) shouldBe true
            run.started shouldBe listOf("kp-engine.service")
        }
        Run().use { run ->
            val commit = run.commit()
            (run.perform(commit, start = { false }) as Performed.Failed).reason shouldBe
                "the office's container engine is not up and `systemctl --user start kp-engine.service` failed: its wrapper may not be installed (the Admin's root step) — nothing was run"
            (run.perform(commit, start = { true }) as Performed.Failed).reason shouldStartWith
                "the office's container engine was started and its socket ${run.engine.socket} did not come within PT1M"
            run.seen.resolve("args").exists() shouldBe false
            run.left().shouldBeEmpty()
        }
    }

    "no commit, no test named: failed, and nothing run" {
        Run().use { run ->
            run.socketIsThere()
            (run.perform(null) as Performed.Failed).reason shouldBe "no commit is named for KP/P5/S5.11: there is nothing to run the tests at — nothing was run"
            (run.perform(run.commit(), tests = emptyList()) as Performed.Failed).reason shouldBe "no test is named: `just spec` would run none — nothing was run"
            run.seen.resolve("args").exists() shouldBe false
        }
    }

    "the engine's socket is under the office user's home, which every fence hides: a seat never sees it (architecture.md §10.8)" {
        val engine = ContainerEngine.of(Path.of("/home/office"))
        engine.socket shouldBe Path.of("/home/office/.local/share/keporkak/engine/run/engine.sock")
        Fence(emptyList(), emptyList(), emptyList(), Path.of("/home/office"), null).arguments(Path.of("/w")).joinToString(" ").let {
            it shouldContain "--tmpfs /home/office"
            it shouldNotContain "engine.sock"
        }
    }
})

/**
 * The stage's repository: its main checkout cloned from [remote]; a tools' folder holding a `just` that notes its arguments, the commit
 * it runs at, its `DOCKER_HOST`, how many names of its environment say token and whether it is fenced, says two tests ran and ends 1
 * when `seen/fails` is there; a fence whose program notes its arguments and runs what follows its `--`; the engine's folder.
 */
private class Run : AutoCloseable {
    val remote = Remote("kp-toy.git", mapOf("README.md" to "# kp-toy\n"))
    val main: Path = remote.clone("kp-toy")
    val tools: Path = remote.home.resolve("tools").createDirectories()
    val seen: Path = remote.home.resolve("seen").createDirectories()
    val worktrees: Path = remote.home.resolve("worktrees").createDirectories()
    val worktree: Path = worktrees.resolve("kp-toy-kp-p5-s5.11-containers")
    val report: Path = remote.home.resolve("scratch/containers/kp-p5-s5.11/m-1.log")
    val engine = ContainerEngine(remote.home.resolve("engine"))
    val fenceHome: Path = remote.home.resolve("fence-home").createDirectories()
    val started = mutableListOf<String>()

    init {
        tools.resolve("just").apply {
            writeText("""
                |#!/bin/sh
                |echo "$@" > '$seen/args'; git rev-parse HEAD > '$seen/at'; echo "${'$'}{DOCKER_HOST:-}" > '$seen/docker-host'
                |echo "${'$'}{FAKE_FENCE:-0}" > '$seen/fenced'; env | cut -d= -f1 | grep -ci token > '$seen/tokens'
                |if [ -f '$seen/fails' ]; then echo 'AContainerSpec > reads nothing of the office FAILED'; echo '2 tests completed, 1 failed'; exit 1; fi
                |echo '2 tests completed'; exit 0
            """.trimMargin() + "\n")
            toFile().setExecutable(true)
        }
    }

    val fence: Fence = Fence(emptyList(), emptyList(), emptyList(), fenceHome, null,
        program = remote.home.resolve("fence").apply {
            writeText("""
                |#!/bin/sh
                |chdir=
                |echo "$*" > '$seen/fence-args'
                |while [ ${'$'}# -gt 0 ]; do
                |  case "${'$'}1" in --chdir) chdir=${'$'}2; shift 2 ;; --) shift; break ;; *) shift ;; esac
                |done
                |[ -n "${'$'}chdir" ] && cd "${'$'}chdir"
                |FAKE_FENCE=1 exec "${'$'}@"
            """.trimMargin() + "\n")
            toFile().setExecutable(true)
        }.toString())

    fun commit(): String {
        remote.moves(mapOf("lib/src/test/AContainerSpec.kt" to "// copies its files into the container\n"), "a test with a container")
        return remote.head()
    }

    fun socketIsThere() {
        engine.socket.parent.createDirectories()
        if (!engine.socket.exists()) engine.socket.writeText("")
    }

    fun perform(commit: String?, tests: List<String> = listOf("lib:AContainerSpec", "lib:AnotherSpec"), start: (String) -> Boolean = { started += it; false }): Performed =
        ContainerRun(engine, environment = System.getenv() + mapOf("GH_TOKEN" to "ghs_notarealtoken0123456789"), start = start, sleep = {})
            .perform(ContainersAsked("KP/P5/S5.11", main, worktree, commit, tests, report, listOf(tools), Duration.ofMinutes(1), fence))

    fun seen(name: String): String = seen.resolve(name).readText().trim()

    fun left(): List<String> = worktrees.toFile().list().orEmpty().toList() +
        git(main, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1)

    override fun close() = Unit
}
