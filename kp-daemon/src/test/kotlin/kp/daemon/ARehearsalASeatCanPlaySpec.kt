package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories

/**
 * KP/P4/S4.16 T1, T6 — a rehearsal a seat can play (D-197, D-201; contracts.md §12, Amendment 79; Collite/keporkak#103). The
 * seam: `kp-daemon rehearse` as `just rehearse` starts it — the launcher `just install` installs — on a throwaway project,
 * its runtime folder the spec's own, beside a daemon on the office's socket there, as the running service would be.
 */
class ARehearsalASeatCanPlaySpec : FreeSpec({
    "Bora's ruling is printed with its step's arguments, on the rehearsal's own socket (#103)" {
        val runtime = Files.createTempDirectory("kp-rt-")
        val rehearsing = RehearsingAlongside("a-seat-paused-for-its-refusals-reaches-bora", runtime)
        try {
            val waiting = rehearsing.awaitLine("waiting for Bora's ruling")
            val own = runtime.resolve("keporkak/rehearse.sock")
            waiting shouldContain "KP_SOCKET=$own kp inbox, then sudo env KP_SOCKET=$own kp rule "
            waiting.substringAfter(" kp rule ").split(' ').drop(1) shouldBe listOf("cleared", "seat=reviewer-1")
        } finally {
            rehearsing.stop()
        }
    }

    "beside the running service: a daemon answers on the office's socket, and the rehearsal on a socket of its own" {
        val runtime = Files.createTempDirectory("kp-rt-")
        val office = runtime.resolve("keporkak/kp.sock").also { it.parent.createDirectories() }
        val service = Launched(Files.createTempDirectory(checkout.resolve("build").createDirectories(), "service-"), office)
        service.awaitLine("started: office panda")
        val rehearsing = RehearsingAlongside("a-seat-paused-for-its-refusals-reaches-bora", runtime)
        try {
            rehearsing.awaitLine("waiting for Bora's ruling")
            kp(runtime.resolve("keporkak/rehearse.sock"), "status").text shouldStartWith "office panda · rules "
            kp(office, "status").code shouldBe 0
        } finally {
            rehearsing.stop()
            service.process.toHandle().destroy()
            service.ended()
        }
    }

    "a walk with no step of Bora's is played to its end, and the rehearsal ends with it: exit 0, its last word said" {
        val rehearsing = RehearsingAlongside("a-standing-seat-is-compacted-at-a-stages-exit", Files.createTempDirectory("kp-rt-"))
        try {
            rehearsing.process.waitFor(120, TimeUnit.SECONDS) shouldBe true
            rehearsing.process.exitValue() shouldBe 0
            rehearsing.awaitLine("the rehearsal ends") shouldBe "the rehearsal ends: the walk was played to its end"
        } finally {
            rehearsing.stop()
        }
    }

    "while it waits for a seat's own step it says what it waits for, once" {
        // The thin thread with fake seats (`just rehearse thin-thread --seats fake`): its coder takes four seconds before `started`.
        val scratch = Files.createTempDirectory("kp-s4.16-scratch-")
        val coder = """{"turns": [[{"do": "run", "seconds": 4}, {"do": "mcp", "tool": "send", "arguments": {"kind": "started", "subject": "started"}}, {"do": "end"}]]}"""
        kp.daemon.hero.Hero("thin-thread", fake = FakeSeating(System.getProperty("kp.driver.fake.classpath"), tmux = "kp-no-tmux-here", panes = "kp-s4.16",
            evidence = scratch, scripts = mapOf("coder-1" to coder))).use { hero ->
            hero.through(5)
            hero.said.filter { "waiting for coder-1's" in it } shouldBe listOf("walk thin-thread step 5 (started · coder-1 · started): waiting for coder-1's started")
        }
    }
})

/** `kp-daemon rehearse rules/walks/<walk>.yaml` through its launcher, as office panda, its runtime folder [runtime]. */
private class RehearsingAlongside(walk: String, runtime: Path) {
    private val lines = LinkedBlockingQueue<String>()
    private val seen = StringBuilder()
    val process: Process = ProcessBuilder(
        checkout.resolve("kp-daemon/build/install/kp-daemon/bin/kp-daemon").toString(), "rehearse",
        checkout.resolve("rules/walks/$walk.yaml").toString(), "--root", checkout.toString(), "--office", "panda",
    ).redirectErrorStream(true).apply { environment()["XDG_RUNTIME_DIR"] = runtime.toString() }.start().also { process ->
        Thread.ofVirtual().start { process.inputStream.bufferedReader().forEachLine { lines += it } }
    }

    fun awaitLine(part: String): String {
        while (true) {
            val line = lines.poll(120, TimeUnit.SECONDS) ?: error("no line with '$part' in:\n$seen")
            seen.appendLine(line)
            if (part in line) return line
        }
    }

    fun stop() {
        if (process.isAlive) process.toHandle().destroy()
        if (!process.waitFor(60, TimeUnit.SECONDS)) process.destroyForcibly()
    }
}
