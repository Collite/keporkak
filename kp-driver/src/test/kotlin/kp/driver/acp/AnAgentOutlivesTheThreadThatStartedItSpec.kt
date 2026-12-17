package kp.driver.acp

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.time.Duration
import kotlin.concurrent.thread
import kotlin.io.path.exists

/**
 * D-305 — dsk, 17 December 2026: behind the fence (`bwrap --die-with-parent`, S4.29) every seat's agent was killed, exit
 * 137, sixty seconds after its start. Linux ends a process that asked to end with its parent when the *thread* that started
 * it ends, and the daemon starts seats from pooled threads that retire when idle. [AgentProcess.start] starts every agent
 * from one thread that never ends. The agent here asks what `bwrap --die-with-parent` asks, by `prctl` itself, so the case
 * needs no `bwrap`; where there is no Linux or no `python3` there is nothing to show, and one line says so.
 */
class AnAgentOutlivesTheThreadThatStartedItSpec : StringSpec({
    "an agent that ends with its parent is alive after the thread that asked for its start has ended" {
        val python = listOf("/usr/bin/python3", "/usr/local/bin/python3").firstOrNull { java.nio.file.Path.of(it).exists() }
        if (!System.getProperty("os.name").startsWith("Linux") || python == null) {
            println("AnAgentOutlivesTheThreadThatStartedItSpec: not run — it needs Linux and python3")
        } else {
            val folder = Files.createTempDirectory("kp-starter-")
            val asked = folder.resolve("asked")
            // PR_SET_PDEATHSIG (1) with SIGKILL (9), as bwrap's --die-with-parent sets it; then the file says it is set.
            val agent = "import ctypes, time, pathlib; ctypes.CDLL(None).prctl(1, 9); pathlib.Path('$asked').touch(); time.sleep(120)"
            var started: AgentProcess? = null
            val asking = thread(name = "a-thread-that-ends") {
                started = AgentProcess.start(listOf(python, "-c", agent), folder, mapOf("PATH" to "/usr/bin:/bin"))
                val until = System.nanoTime() + 30_000_000_000
                while (!asked.exists() && System.nanoTime() < until) Thread.sleep(10)
            }
            asking.join()
            val process = started!!
            try {
                asked.exists() shouldBe true
                // The asking thread has ended. Were it the agent's parent, the kernel's kill would be here at once: the two
                // seconds are how long the case looks for it, and a slow machine can only make it pass — never fail — by chance.
                runCatching { process.exit.get(2, java.util.concurrent.TimeUnit.SECONDS) }
                process.exitCode() shouldBe null
                process.alive() shouldBe true
            } finally {
                process.end(Duration.ofMillis(200))
            }
        }
    }
})
