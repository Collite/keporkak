package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.daemon.checkout
import kp.daemon.rewrite
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Message
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.isSymbolicLink

/**
 * KP/P5/S5.4 T11 (D-483; contracts.md §4 "For S5.4", Amendment 129) — a retro lands in a fresh session. The Retro sends one
 * `retro-report` a session (its `max_fires` 1, window `session`); RET-1 and RET-3 woke `retro-1` for one exit, and the second wake
 * landed in the session that had sent its report: refused, the job left open, and the Admin re-seated the seat by hand. A
 * scheduled seat whose session has spent its report is given no wake: the wake stays kept, and the session ends — the log holds
 * the seat gone, which is `seat.job_done`; POOL-24 retires it and POOL-23 starts it fresh for the wake (master's walk
 * `a-scheduled-seat-is-started-for-its-job-and-retired-after-it` plays that chain). The seam: the seats' fixture office ([SeatsOffice]) on a pool whose
 * office schedules `retro-1`, its fake agent sending a `retro-report` a turn, two robots' wakes of the Retro's role asked of the
 * seats in turn.
 */
class ARetroLandsInAFreshSessionSpec : StringSpec({
    "two retros owed at once: the first wake's session sends its report; the second wake is kept, not given it, and that session ends" {
        val root = withRetroScheduled()
        val report = """{"do": "mcp", "tool": "send", "arguments": {"kind": "retro-report", "subject": "retro", "args": {"mode": "%s", "report": "project:retro/s2.4.md", "candidates": []}}}"""
        val retro = """{"turns": [[${report.format("stage-retro")}, {"do": "end"}], [${report.format("phase-retro")}, {"do": "end"}]]}"""
        try {
            SeatsOffice(walk = "a-retro-seat", root = root, scripts = mapOf("retro-1" to retro)).use { office ->
                val performer = office.seats.operations(Operations { _, done -> done(OperationResult.Ok()) })
                fun wake(rule: String, mode: String) = performer.perform(OperationRequest("seat.wake", "m-panda-000001",
                    Datum.Fields(mapOf("role" to Datum.Text("retro"), "rule" to Datum.Text(rule), "mode" to Datum.Text(mode))))) { }

                wake("RET-1", "stage-retro")
                office.until("retro-1's first report") { office.lines().filterIsInstance<Message>().any { it.kind == "retro-report" } }
                office.until("retro-1's first turn over") { office.seats.now("retro-1")?.busy == false }
                wake("RET-3", "phase-retro")
                // Its end is reported as any session's that ends — the log then holds the seat gone, which is `seat.job_done`.
                office.until("retro-1's spent session ended") { office.office.state.machine("seat", "retro-1")?.state == "gone" }

                office.prompts("retro-1").size shouldBe 1
                office.lines().filterIsInstance<Message>().filter { it.kind == "retro-report" }.size shouldBe 1
                office.told().filter { it.startsWith("refused retro-report") } shouldBe emptyList() // the second report is never sent
                office.seats.now("retro-1")?.kept shouldBe 1
            }
        } finally {
            remove(root)
        }
    }
})

/**
 * A root for the office: the checkout — its rules, personas, renders, hooks and the rest, each a link — but its own `pool/`, whose
 * office panda schedules `retro-1`, its job closed by its `retro-report`. [remove] takes it away: the links themselves, never what
 * they name.
 */
private fun withRetroScheduled(): Path {
    val root = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "retro-")
    Files.list(checkout).use { entries ->
        entries.filter { it.fileName.toString() !in setOf("pool", "build", ".git", ".gradle") }.forEach { root.resolve(it.fileName.toString()).createSymbolicLinkPointingTo(it) }
    }
    val pool = root.resolve("pool").createDirectories()
    Files.list(checkout.resolve("pool")).use { files -> files.filter { Files.isRegularFile(it) }.forEach { Files.copy(it, pool.resolve(it.fileName.toString())) } }
    pool.resolve("offices.yaml").rewrite { text ->
        val watch = "    watch: {every: 30s, origin_every: 2m}\n"
        check(watch in text) { "panda's watch is not as the spec reads it" }
        text.replaceFirst(watch, watch + "    scheduled:\n      linger: 10m\n      seats:\n" +
            "        - {seat: retro-1, role: retro, job: {closes: [retro-report], promised: 60m, notes: notes/retro-1.md}}\n")
    }
    return root
}

/** [root] taken away: each link deleted as a link, the copied `pool/`'s files, then the folders. Nothing a link names is touched. */
private fun remove(root: Path) {
    Files.list(root).use { entries ->
        entries.toList().forEach { entry ->
            if (entry.isSymbolicLink()) Files.delete(entry)
            else Files.list(entry).use { files -> files.toList().forEach { check(!it.isSymbolicLink() && Files.isRegularFile(it)); Files.delete(it) } }.also { Files.delete(entry) }
        }
    }
    Files.delete(root)
}
