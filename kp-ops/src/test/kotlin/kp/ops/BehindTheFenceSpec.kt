package kp.ops

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

/**
 * KP/P4/S4.28 T3 — the fence on the real `bwrap` (contracts.md §7 "For S4.28", Amendment 108), every folder under the spec's
 * own temporary folder — never the machine's `~/.config/keporkak`, its seats' homes or the office's checkouts. The seam is
 * the one runner, [Recipe], given a [Fence] whose office user's home is the fixture's [FencedHome.home]: in it the office's
 * secrets, a seat's home, a file nobody named, the repository's main checkout, the recipe's worktree, a cache the office
 * names under `writes`, the tools' folder (`seat_path`), a file handed by path, and a runtime folder with a socket. The
 * recipe is a `just` of the spec's that prints what it sees from inside. Where `bwrap` cannot run, each case is skipped with
 * one printed line that says why — except in CI, where it runs and fails (S4.29 T5). The cases that need no `bwrap` are
 * [FenceSpec]'s.
 */
class BehindTheFenceSpec : StringSpec({
    "from inside: the secrets, the seat's home and the rest of the home are not there; the runtime folder is empty; the handed file is read".config(enabledIf = { runs("the home hidden") }) {
        FencedHome().use { o ->
            val ran = o.run("""
                for p in '${o.secrets}' '${o.seat}' '${o.unnamed}'; do [ -e "${'$'}p" ] && echo "seen ${'$'}p" || echo "hidden ${'$'}p"; done
                echo "home: ${'$'}(ls -A '${o.home}' | LC_ALL=C sort | tr '\n' ' ')"
                echo "runtime: ${'$'}(ls -A '${o.runtime}' | wc -l)"
                echo "handed: ${'$'}(cat '${o.handed}')"
            """)
            ran.exit shouldBe 0
            ran.lines shouldBe listOf("hidden ${o.secrets}", "hidden ${o.seat}", "hidden ${o.unnamed}",
                "home: Dev cache kube.yaml mise tools", "runtime: 0", "handed: contexts: [bp-dsk]")
        }
    }

    "the checkout is read and cannot be written; the worktree and a writes folder are written, and the home is gone at the end".config(enabledIf = { runs("what is written") }) {
        FencedHome().use { o ->
            val ran = o.run("""
                cat '${o.main}/README.md'
                touch '${o.main}/written' 2>/dev/null && echo 'checkout written' || echo 'checkout read-only'
                touch '${o.worktree}/written' && echo 'worktree written'
                touch '${o.cache}/written' && echo 'cache written'
                touch '${o.home}/left' && echo 'home written'
                touch '${o.tools}/written' 2>/dev/null && echo 'tools written' || echo 'tools read-only'
            """)
            ran.lines shouldBe listOf("# kp-toy", "checkout read-only", "worktree written", "cache written", "home written", "tools read-only")
            listOf(o.main.resolve("written"), o.worktree.resolve("written"), o.cache.resolve("written"), o.home.resolve("left")).map { it.exists() } shouldBe
                listOf(false, true, true, false)
        }
    }

    "no process of the machine is seen from inside".config(enabledIf = { runs("the process space") }) {
        FencedHome().use { o ->
            val ran = o.run("""
                [ -e /proc/${ProcessHandle.current().pid()} ] && echo 'the daemon is seen' || echo 'the daemon is not seen'
                echo "processes: ${'$'}(ls /proc | grep -c '^[0-9][0-9]*${'$'}')"
            """)
            ran.lines.first() shouldBe "the daemon is not seen"
            ran.lines.last().removePrefix("processes: ").toInt() shouldBeLessThan 10
        }
    }

    "a process that left the recipe's session — a double fork with setsid — is ended at the recipe's end and at its limit".config(enabledIf = { runs("the escaped process") }) {
        FencedHome().use { o ->
            val atTheEnd = "299.${System.nanoTime() % 1000}"
            o.run("(setsid sh -c 'sleep $atTheEnd' > /dev/null 2>&1 &) ; sleep 0.3 ; echo left").lines shouldBe listOf("left")
            survivors(atTheEnd).shouldBeEmpty()

            val atTheLimit = "298.${System.nanoTime() % 1000}"
            o.run("(setsid sh -c 'sleep $atTheLimit' > /dev/null 2>&1 &) ; exec sleep 60", limit = Duration.ofSeconds(3)).exit shouldBe null
            survivors(atTheLimit).shouldBeEmpty()
        }
    }
}) {
    companion object {
        /** Why the real `bwrap` cannot run here, or null when it can: `bwrap --ro-bind / / true`. */
        private val cannot: String? by lazy {
            runCatching {
                val probe = ProcessBuilder("bwrap", "--ro-bind", "/", "/", "--unshare-pid", "true").redirectErrorStream(true).start()
                if (!probe.waitFor(30, TimeUnit.SECONDS)) "bwrap --ro-bind / / true did not end in 30 s".also { probe.destroyForcibly() }
                else if (probe.exitValue() != 0) "bwrap --ro-bind / / true exited ${probe.exitValue()}: ${probe.inputStream.bufferedReader().readText().trim()}"
                else null
            }.getOrElse { "bwrap could not be started: ${it.message}" }
        }

        /**
         * Whether the case [name] runs: when the real `bwrap` does; when it does not, skipped with one printed line that says why —
         * but in CI (`CI=true`; S4.29 T5, review-066 F2) it runs, and fails: there a skip is no pass.
         */
        fun runs(name: String): Boolean = when {
            cannot == null -> true
            System.getenv("CI") == "true" -> true.also { println("BehindTheFenceSpec: '$name' cannot run in CI — $cannot") }
            else -> false.also { println("BehindTheFenceSpec: '$name' skipped — $cannot") }
        }

        /** The processes of the machine whose command line names [marker]. */
        fun survivors(marker: String): List<Long> {
            Thread.sleep(300)
            return ProcessHandle.allProcesses().filter { it.isAlive && it.info().arguments().orElse(emptyArray()).any { a -> marker in a } }.map { it.pid() }.toList()
        }
    }
}

/**
 * An office user's [home] under the spec's own temporary folder, and what a fence on it names: the [secrets] and a [seat]'s
 * home, which nobody names, a file nobody names, [unnamed]; the repository's [main] checkout and the recipe's [worktree] of it
 * under `Dev/`; a [cache] named under `writes`; a mise folder named under `reads`; the [tools] — `seat_path` — whose `just`
 * runs the script a case gives; a [handed] kubeconfig; and a [runtime] folder holding a socket's file.
 */
private class FencedHome : AutoCloseable {
    val home: Path = folder("fenced-home-").toRealPath()
    val runtime: Path = folder("fenced-runtime-").toRealPath().also { it.resolve("bus").writeText("") }
    val secrets: Path = home.resolve(".config/keporkak/secrets").createDirectories().resolve("claude-token").also { it.writeText("not a token") }
    val seat: Path = home.resolve(".local/share/keporkak/seats/coder-1").createDirectories().resolve(".claude.json").also { it.writeText("{}") }
    val unnamed: Path = home.resolve(".netrc").also { it.writeText("machine example.org\n") }
    val main: Path = home.resolve("Dev/kp-toy").createDirectories()
    val worktree: Path = home.resolve("Dev/_wt/kp-toy-toy-p0-s0.2-release").createDirectories()
    val cache: Path = home.resolve("cache").createDirectories()
    val tools: Path = home.resolve("tools").createDirectories()
    val handed: Path = home.resolve("kube.yaml").also { it.writeText("contexts: [bp-dsk]\n") }
    private val fence = Fence(reads = listOf("~/mise", "~/not-there"), writes = listOf("~/cache"), tools = listOf(tools.toString()), home = home, runtime = runtime)

    init {
        home.resolve("mise").createDirectories()
        main.resolve("README.md").writeText("# kp-toy\n")
    }

    /** `just release` behind the fence, its `just` running [script], for at most [limit]. */
    fun run(script: String, limit: Duration = Duration.ofMinutes(1)): RecipeRan {
        tools.resolve("just").apply { writeText("#!/bin/sh\n" + script.trimIndent() + "\n"); toFile().setExecutable(true) }
        return Recipe(System.getenv(), fence).run(worktree, listOf("release"), listOf(tools), limit, behind = Behind(checkout = main, handed = listOf(handed)))
    }

    override fun close() {
        Files.walk(home).sorted(Comparator.reverseOrder()).forEach { runCatching { Files.delete(it) } }
    }
}
