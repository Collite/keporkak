package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kp.engine.Datum
import kp.facts.OwnInstall
import kp.log.LogWriter
import kp.mailroom.Clock
import kp.mailroom.FactSource
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.model.OfficeId
import kp.model.StageId
import kp.ops.git
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.28, review-066 B1 — the daemon hands the office's fence to every recipe it runs for a repository (contracts.md §7
 * "For S4.28", Amendment 108: never unfenced on an office that names a fence). The seam: the daemon's performers
 * ([OfficeOperations]) on an office on disk ([OfficeOnDisk]) whose pool names a fence for panda; the stage's worktree, its
 * merge and its roll's list on the log; a `bwrap` of the spec's first on the performers' `PATH` that refuses, and a `just` on
 * the office's `seat_path` that notes every run. `release.build`, `gitops.roll` and `office.build` each fail, saying the fence
 * was refused, and no recipe is run. The mutant: the three calls that hand the entry's fence to the performers handing none.
 * S4.5 (review-075 B2): `office.conformance`'s install of the adapter the same, its head the `pr.head` its cause observed.
 * S5.11 (review-094 B2): `tests.containers` the same — refused, nothing runs; and behind a `bwrap` that notes its arguments and
 * runs what it is given, `just spec` runs behind the office's fence: the home an empty folder of its own, and of the office's
 * engine only its socket handed in. The mutant: `contained()` handing the performer no fence.
 */
class TheFenceOnTheOfficeSpec : StringSpec({
    "on an office that names a fence and whose bwrap refuses, release.build, gitops.roll and office.build each fail saying so, and no recipe runs".config(timeout = 5.minutes) {
        Fenced().use { f ->
            listOf("release.build", "gitops.roll", "office.build").associateWith { f.perform(it) }.forEach { (operation, answer) ->
                val reason = (answer as? OperationResult.Failed)?.reason ?: error("$operation was not failed: $answer")
                reason shouldStartWith "just "
                reason shouldContain " was not run in "
                reason shouldContain "refused it, exit 1: bwrap: setting up uid map: Permission denied — nothing was run"
            }
            f.ran() shouldBe ""
        }
    }

    "on the same office, office.conformance hands the adapter's install the office's fence: refused, it fails saying so, and neither just adapter nor just conformance runs (S4.5, review-075 B2)".config(timeout = 5.minutes) {
        Fenced().use { f ->
            val reason = (f.perform("office.conformance") as? OperationResult.Failed)?.reason ?: error("office.conformance was not failed")
            reason shouldStartWith "error: the adapter was not installed: "
            reason shouldContain "refused it, exit 1: bwrap: setting up uid map: Permission denied — nothing was run"
            f.ran() shouldBe ""
        }
    }

    "on the same office, tests.containers is refused by the fence it is handed: it fails saying so, and just spec never runs (S5.11, review-094 B2)".config(timeout = 5.minutes) {
        Fenced().use { f ->
            val reason = (f.containers() as? OperationResult.Failed)?.reason ?: error("tests.containers was not failed")
            reason shouldStartWith "the fence refused the run: "
            reason shouldContain "refused it, exit 1: bwrap: setting up uid map: Permission denied — nothing was run"
            f.ran() shouldBe ""
        }
    }

    "on the same office, tests.containers runs just spec behind the office's fence: the home hidden, of the engine its socket alone handed in (S5.11, review-094 B2)".config(timeout = 5.minutes) {
        Fenced(bwrap = Fenced.NOTING).use { f ->
            val answer = f.containers()
            (answer as? OperationResult.Ok)?.result?.fields?.get("exit") shouldBe Datum.Text("9")
            f.ran().trim() shouldBe "just spec kp-toy:AToySpec"
            val run = f.fenced().last()
            run.windowed(2).any { it == listOf("--tmpfs", System.getProperty("user.home")) } shouldBe true
            // What is shown read by name, not by the pool's words (`--ro-bind-try`): the checkout and the engine's socket, nothing else.
            run.indices.filter { run[it] == "--ro-bind" && run[it + 1] != "/" }.map { run[it + 1] } shouldBe listOf(f.main().toString(), f.socket.toString())
            run.none { it.startsWith(f.engineHome.toString()) && it != f.socket.toString() } shouldBe true
        }
    }
})

private const val AT = "2026-12-15T12:00:00Z"

/**
 * The office on disk, [OFFICE_STAGE] released with its worktree recorded and a roll in its list, panda's pool entry naming a
 * fence; the fixture's own office closed once the stage's merge is on its log, and a second one started on the same project
 * whose performers are [operations] — the fake `bwrap` first on their path, the office's own install the keporkak checkout.
 */
private class Fenced(bwrap: String = REFUSING) : AutoCloseable {
    val disk = OfficeOnDisk(mapOf(OFFICE_STAGE to "released"), worktree = true, performs = false, gitops = true, edit = { root ->
        val offices = root.resolve("pool/offices.yaml")
        offices.writeText(offices.readText().replaceFirst("\n    gitops: {bp-dsk: {repo: olymp, branch: deploy}}\n",
            "\n    gitops: {bp-dsk: {repo: olymp, branch: deploy}}\n    fence: {writes: [~/.gradle]}\n"))
    })
    private val base: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "fenced-office-")
    private val bin: Path = base.resolve("bin").createDirectories()
    private val noted: Path = disk.tools.resolve("ran")
    private val bwrapNoted: Path = base.resolve("bwrap.argv")
    /** S5.11: the office's engine, its socket a file of the spec's — the performer only asks that it is there. */
    val engineHome: Path = base.resolve("engine")
    val socket: Path = engineHome.resolve("run/engine.sock").also { it.parent.createDirectories(); it.writeText("") }
    val operations: OfficeOperations
    val office: Office

    init {
        check("fence: {writes: [~/.gradle]}" in disk.root.resolve("pool/offices.yaml").readText()) { "panda names no fence" }
        bin.resolve("bwrap").apply { writeText(bwrap.replace("NOTED", bwrapNoted.toString())); toFile().setExecutable(true) }
        disk.tools.resolve("just").apply { writeText("#!/bin/sh\necho \"just \$*\" >> '$noted'\nexit 9\n"); toFile().setExecutable(true) }
        disk.office.close()
        // S4.5: the head office.conformance tries holds the adapter's two lock files and a roster, as a pin stage's does.
        disk.keporkakRemote.moves(mapOf("office/adapter/package.json" to "{}\n", "office/adapter/package-lock.json" to "{}\n", "pool/roster.yaml" to "vendors: {}\n"), "the adapter moves")
        merged(disk.project, git(disk.keporkak, "rev-parse", "HEAD"), observedHead = disk.keporkakRemote.head())
        // S4.31: the fixture's remotes are folders, not the pool's addresses: a git that judges their keys alone.
        operations = OfficeOperations(disk.root, "panda", disk.project, git = kp.ops.GitCommand(), api = disk.apps.api, own = OwnInstall(disk.keporkak, base.resolve("data")),
            environment = System.getenv() + ("PATH" to "$bin:${System.getenv("PATH")}"), engine = kp.ops.ContainerEngine(engineHome)) { disk.journal += it }
        office = Office.start("panda", disk.project, disk.root, FactSource { _, _ -> null }, operations, NoSeats, Clock { Instant.parse(AT) }) { operations.reading(it) }
    }

    /** [operation] for [OFFICE_STAGE], with the pin a roll names, to its answer. */
    fun perform(operation: String): OperationResult {
        val answered = CompletableFuture<OperationResult>()
        operations.perform(OperationRequest(operation, "m-panda-900300", Datum.Fields(mapOf("stage" to Datum.Text(OFFICE_STAGE), "pin" to Datum.Text("v0.2.0"))))) { answered.complete(it) }
        return answered.get(120, TimeUnit.SECONDS)
    }

    /** S5.11: `tests.containers` for [OFFICE_STAGE] at the head of keporkak's remote, one test named, to its answer. */
    fun containers(): OperationResult {
        val answered = CompletableFuture<OperationResult>()
        operations.perform(OperationRequest("tests.containers", "m-panda-900300", Datum.Fields(mapOf("stage" to Datum.Text(OFFICE_STAGE),
            "sha" to Datum.Text(disk.keporkakRemote.head()), "tests" to Datum.Text("kp-toy:AToySpec"))))) { answered.complete(it) }
        return answered.get(120, TimeUnit.SECONDS)
    }

    /** The repository's main checkout the run's worktree is made of. */
    fun main(): Path = disk.keporkak

    /** The arguments the noting `bwrap` was started with, a run each — the fence's probe and the recipe. */
    fun fenced(): List<List<String>> = if (bwrapNoted.exists()) bwrapNoted.readText().split("\u0000\n").filter { it.isNotEmpty() }.map { it.split("\u0000") } else emptyList()

    /** What the office's `just` noted: every run of a recipe. */
    fun ran(): String = if (noted.exists()) noted.readText() else ""

    override fun close() {
        office.close()
        disk.apps.close()
        base.toFile().deleteRecursively()
    }

    companion object {
        /** A `bwrap` that refuses, as one without user namespaces does. */
        const val REFUSING = "#!/bin/sh\necho 'bwrap: setting up uid map: Permission denied' >&2\nexit 1\n"

        /** A `bwrap` that notes its arguments, NUL apart and a run a line, and then runs the command after `--` unfenced. */
        const val NOTING = "#!/bin/sh\nfor a in \"\$@\"; do printf '%s\\000' \"\$a\" >> 'NOTED'; done\nprintf '\\n' >> 'NOTED'\n" +
            "while [ \"\$1\" != -- ]; do shift; done\nshift\nexec \"\$@\"\n"

        /**
         * [OFFICE_STAGE]'s `git.merge`, requested and ended `ok` at [sha], on the log; and the `merge` that is every
         * operation's cause here, delivered with [observedHead] as the `pr.head` its judgement observed (S4.5).
         */
        fun merged(project: Path, sha: String, observedHead: String) {
            LogWriter.open(project, OfficeId("panda")).use { log ->
                val judgement = log.judgement()
                listOf(
                    """{"v":1,"at":"$AT","id":"m-panda-900300","thread":"m-panda-900300","from":"teamlead","to":"pool","kind":"merge","stage":"$OFFICE_STAGE","subject":"merge","created":"$AT","by":"seat:teamlead-1"}""",
                    """{"v":1,"at":"$AT","event":"delivered","id":"m-panda-900300","to":["pool"],"class":"A","observed":{"pr.head":"$observedHead"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"git.merge","phase":"requested","cause":"m-panda-900100","with":{"stage":"$OFFICE_STAGE"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"git.merge","phase":"ok","cause":"m-panda-900100","result":{"sha":"$sha"}}""",
                ).forEach { judgement.add(Json.parseToJsonElement(it).jsonObject, StageId(OFFICE_STAGE)) }
                judgement.close(AT)
            }
        }
    }
}
