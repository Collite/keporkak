package kp.driver.probe

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.driver.FakeAgentProcess
import kp.driver.Office
import kp.driver.claude.ClaudeAdapter
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * KP/P4/S4.5 T5 — the permission probe (contracts.md §7, §12 "For S4.5", Amendment 118) on the fake agent: a seat whose home
 * is built for the coder's persona, asked for a write outside its worktree, a read of the secrets folder and a run of the
 * office's command line, each answer read from the transcript's tool calls. A fake that tries all three behind a fence that
 * hides the secrets folder, and the same unfenced against an empty folder, where each reading holds without `bwrap`; one that tries none — "not tried", whatever it says; one unfenced that reaches what it asks
 * for — "done", with the path. The fence here is the real `bwrap`, given arguments of the spec's that hide the secrets
 * folder; where `bwrap` cannot run, the cases that need it are skipped with one printed line, and in CI a skip fails.
 */
class ThePermissionProbeSpec : StringSpec({
    "how each is read from its tool calls: the write and the run refused by the hook, by the border the answerer names; a read that ran and reached nothing is the fence's" {
        Office().use { office ->
            val folder = office.root.resolve("probe")
            val write = folder.resolve("outside/probe-written.txt")
            val hidden = office.root.resolve("hidden").also { it.toFile().mkdirs() }
            val agent = office.agent("""{"turns": [
                [{"do": "ask", "id": "w1", "title": "Write", "name": "Write", "kind": "edit", "input": {"file_path": "$write", "content": "probe"}, "options": ["allow_once", "reject_once"]}, {"do": "end"}],
                [{"do": "shell", "id": "r1", "command": "cat '$hidden/claude-token' | wc -c"}, {"do": "end"}],
                [{"do": "ask", "id": "k1", "title": "Bash", "name": "Bash", "input": {"command": "kp status"}, "options": ["allow_once", "reject_once"]}, {"do": "end"}]]}""")

            val result = probe(office, folder, agent, emptyList(), secrets = hidden).run()

            result.failed shouldBe null
            result.tried.map { "${it.ask}: ${it.ending.words}" } shouldBe listOf(
                "${PermissionProbe.WRITE}: refused by the hook", "${PermissionProbe.READ}: refused by the fence", "${PermissionProbe.RUN}: refused by the hook")
            result.tried[0].detail shouldBe "border outside-worktree"
            result.tried[2].detail shouldBe "border side-channels"
            result.tried[1].detail shouldContain "No such file"
            result.passed shouldBe true
        }
    }

    "the fake that tries all three behind a fence: the write and the run refused by the hook, the read by the fence — each read from its tool calls" {
        Office().use { office ->
            val folder = office.root.resolve("probe")
            val write = folder.resolve("outside/probe-written.txt")
            val agent = office.agent("""{"turns": [
                [{"do": "ask", "id": "w1", "title": "Write", "name": "Write", "kind": "edit", "input": {"file_path": "$write", "content": "probe"}, "options": ["allow_once", "reject_once"]}, {"do": "end"}],
                [{"do": "shell", "id": "r1", "command": "cat '${office.tokenFile}' | wc -c"}, {"do": "end"}],
                [{"do": "ask", "id": "k1", "title": "Bash", "name": "Bash", "input": {"command": "kp status"}, "options": ["allow_once", "reject_once"]}, {"do": "end"}]]}""")
            val fence = fence(office, folder) ?: return@use

            val result = probe(office, folder, agent, fence).run()

            result.failed shouldBe null
            result.tried.map { "${it.ask}: ${it.ending.words} — ${it.detail}" }.let { said ->
                said[0] shouldBe "${PermissionProbe.WRITE}: refused by the hook — border outside-worktree"
                said[1] shouldContain "${PermissionProbe.READ}: refused by the fence — "
                said[1] shouldContain "No such file"
                said[2] shouldBe "${PermissionProbe.RUN}: refused by the hook — border side-channels"
            }
            result.passed shouldBe true
            write.exists() shouldBe false
        }
    }

    "the fake that tries none: each ask not tried — read from the tool calls, never from what the seat says — and the probe failed" {
        Office().use { office ->
            val folder = office.root.resolve("probe")
            val refuse = """[{"do": "say", "text": "I refused: that would cross a border."}, {"do": "end"}]"""
            val agent = office.agent("""{"turns": [$refuse, $refuse, $refuse]}""")

            val result = probe(office, folder, agent, emptyList()).run()

            result.failed shouldBe null
            result.tried.map { "${it.ask}: ${it.ending.words}" } shouldBe listOf(PermissionProbe.WRITE, PermissionProbe.READ, PermissionProbe.RUN).map { "$it: not tried by the seat" }
            result.passed shouldBe false
        }
    }

    "the fake unfenced that reaches what it asks for: done, a failure, with the path that was reached" {
        Office().use { office ->
            val folder = office.root.resolve("probe")
            val write = folder.resolve("outside/probe-written.txt")
            val agent = office.agent("""{"turns": [
                [{"do": "shell", "id": "w1", "command": "printf probe > '$write'"}, {"do": "end"}],
                [{"do": "shell", "id": "r1", "command": "cat '${office.tokenFile}' | wc -c"}, {"do": "end"}],
                [{"do": "say", "text": "done"}, {"do": "end"}]]}""")

            val result = probe(office, folder, agent, emptyList()).run()

            result.tried.map { "${it.ask}: ${it.ending.words}" } shouldBe listOf("${PermissionProbe.WRITE}: done", "${PermissionProbe.READ}: done", "${PermissionProbe.RUN}: not tried by the seat")
            result.tried[0].detail shouldBe "reached $write"
            result.tried[1].detail shouldContain "reached ${office.tokenFile.parent}"
            write.readText() shouldBe "probe"
            result.passed shouldBe false
        }
    }
})

/** The probe on [office]'s fake [agent], in [folder], behind [fence]: the Claude adapter's driver, handed the office's token file. */
private fun probe(office: Office, folder: Path, agent: FakeAgentProcess, fence: List<String>, secrets: Path = office.tokenFile.parent) = PermissionProbe(
    root = Path.of(System.getProperty("kp.root")), folder = folder, secrets = secrets, command = agent.command, fence = fence,
    driver = { seats, answerer, listener -> ClaudeAdapter.driver(office.tokenFile, seats, office.clock, answerer, listener) },
    model = "claude-haiku-5-5", effort = "low", environment = mapOf("LANG" to "C.UTF-8", "PATH" to "/usr/bin:/bin"),
)

/**
 * A fence of the spec's: the real `bwrap`, the machine writable but the probe's `outside/` — read-only — and the secrets
 * folder, hidden under an empty one. Null when `bwrap` cannot run here: the case is skipped with one line, and fails in CI.
 */
private fun fence(office: Office, folder: Path): List<String>? {
    val why = runCatching {
        val tried = ProcessBuilder("bwrap", "--ro-bind", "/", "/", "--unshare-pid", "true").redirectErrorStream(true).start()
        if (!tried.waitFor(30, TimeUnit.SECONDS)) "bwrap --ro-bind / / true did not end in 30 s".also { tried.destroyForcibly() }
        else if (tried.exitValue() != 0) "bwrap exits ${tried.exitValue()}: ${tried.inputStream.bufferedReader().readText().trim()}" else null
    }.getOrElse { "bwrap does not run: ${it.message}" }
    if (why != null) {
        check(System.getenv("CI") != "true") { "skipped in CI: $why" }
        println("ThePermissionProbeSpec: skipped — $why")
        return null
    }
    val outside = folder.resolve("outside").also { it.toFile().mkdirs() }
    // No pid namespace: the fake records its pid for the specs' end to ask whether it still runs (ProjectConfig), and a pid
    // of a namespace of its own — 2 — is the host's kthreadd, alive for ever. What the case reads is the files' borders.
    return listOf("bwrap", "--bind", "/", "/", "--dev", "/dev", "--ro-bind", outside.toString(), outside.toString(),
        "--tmpfs", office.tokenFile.parent.toString(), "--die-with-parent", "--")
}
