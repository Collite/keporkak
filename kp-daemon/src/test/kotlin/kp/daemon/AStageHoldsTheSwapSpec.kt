package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kp.engine.Datum
import kp.facts.OwnInstall
import kp.log.LogWriter
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.model.OfficeId
import kp.model.StageId
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.26, review-064 B1 — `office.swap` is held while a stage is in an active state or `paused` (contracts.md §7 "For
 * S4.26", Amendment 104): a swap that went ahead then would end the daemon under that stage's seats. KP/P5/S5.6 T4 (§7 "For S5.6",
 * Amendment 130): the waits are the rules' now; the performer keeps only its check for the race and answers `waiting` at once,
 * naming on what — no hour of waiting — and goes on when it is tried again once nothing holds it. The seam: the daemon's
 * performers ([OfficeOperations]) on an office on disk ([OfficeOnDisk]) whose log holds the swapped stage exited, its
 * `office.build` ended `ok`, and another stage in the state each case gives — a data home of the spec's, the launcher kept
 * there, and a `systemctl` of the spec's first on the path: the machine's is never reached.
 */
class AStageHoldsTheSwapSpec : StringSpec({
    "a stage in an active state holds the swap: the performer answers waiting on it at once, and nothing is left or started".config(timeout = 5.minutes) {
        Swapping("building").use { s ->
            val waiting = s.perform(wait = Duration.ofMinutes(60)) as OperationResult.Waiting
            waiting.on shouldBe "$OTHER, building"
            s.nothingLeft()
        }
    }

    "a stage paused holds the swap the same way".config(timeout = 5.minutes) {
        Swapping("paused").use { s ->
            (s.perform(wait = Duration.ofMinutes(60)) as OperationResult.Waiting).on shouldBe "$OTHER, paused"
            s.nothingLeft()
        }
    }

    // Taken out on Bora's word (D-312; KP S5.11 T11, the first-look's choice 7): it fails by timing — its two seconds of
    // `Thread.sleep` stand for "nothing was started" (build-support/allowed-waits.txt). Collite/keporkak#182 names it and what
    // puts it back; the office's nightly runs it apart, and writes its result there (specs.taken_out, D-384).
    "tried again once the stage has left that state, the swap goes on: the request left, the unit started, the daemon told to end".config(enabled = false, timeout = 5.minutes) {
        Swapping("paused").use { held ->
            Swapping("exited").use { left ->
                val swap = held.operations(Duration.ofMinutes(60))
                var first: OperationResult? = null
                swap.perform(held.request) { first = it }
                (first as OperationResult.Waiting).on shouldBe "$OTHER, paused"
                // An absence: having answered waiting, the performer starts nothing of itself — no hour of polling is left in it. The
                // mailroom tries it again; nothing else does.
                Thread.sleep(2_000)
                held.calls() shouldBe ""
                held.ended shouldBe false
                swap.reading(left.disk.office)
                var again: OperationResult? = null
                swap.perform(held.request) { again = it }
                again shouldBe null
                held.ended shouldBe true
                held.calls() shouldBe "--user start --no-block keporkak-swap.service\n"
                Json.parseToJsonElement(held.own.swap.resolve("request.json").readText()).jsonObject["to"].toString() shouldBe "\"$SHA\""
            }
        }
    }
})

private const val SWAPPED = "KP/P4/S4.26"
private const val OTHER = "KP/P4/S4.27"
private const val SHA = "5555555555555555555555555555555555555555"
private const val AT = "2026-12-14T12:00:00Z"

/** The office on disk, [SWAPPED] exited with its build kept, [OTHER] in [state]; the swap's own data home and fakes. */
private class Swapping(state: String) : AutoCloseable {
    val disk = OfficeOnDisk(states = mapOf(SWAPPED to "exited", OTHER to state), seeded = { project -> built(project) })
    private val base: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "swap-held-")
    private val bin: Path = base.resolve("bin").createDirectories()
    val own = OwnInstall(disk.keporkak, base.resolve("data"))
    val request = OperationRequest("office.swap", "m-panda-900200", Datum.Fields(mapOf("stage" to Datum.Text(SWAPPED))))
    @Volatile var ended = false

    init {
        own.next.resolve("$SHA/bin").createDirectories().resolve("kp-daemon").writeText("#!/bin/sh\n")
        bin.resolve("systemctl").apply { writeText("#!/bin/sh\necho \"\$@\" >> '$base/systemctl-calls'\n"); toFile().setExecutable(true) }
    }

    fun operations(wait: Duration): OfficeOperations =
        OfficeOperations(disk.root, "panda", disk.project, git = kp.ops.GitCommand(), own = own, environment = mapOf("PATH" to "$bin:/usr/bin:/bin"), swapWait = wait) { disk.journal += it }
            .also { it.reading(disk.office); it.ending = { ended = true } }

    /** The swap performed to its answer, waiting at most [wait]: its result, or null when it gave none — the daemon ends. */
    fun perform(wait: Duration): OperationResult? {
        var answer: OperationResult? = null
        operations(wait).perform(request) { answer = it }
        return answer
    }

    fun calls(): String = base.resolve("systemctl-calls").let { if (it.exists()) it.readText() else "" }

    fun nothingLeft() {
        own.swap.resolve("request.json").exists() shouldBe false
        calls() shouldBe ""
        ended shouldBe false
    }

    override fun close() {
        disk.close()
        base.toFile().deleteRecursively()
    }

    companion object {
        /** [SWAPPED]'s `office.build`, requested and ended `ok` with [SHA], on the log. */
        fun built(project: Path) {
            LogWriter.open(project, OfficeId("panda")).use { log ->
                val judgement = log.judgement()
                listOf(
                    """{"v":1,"at":"$AT","event":"op","op":"office.build","phase":"requested","cause":"m-panda-900100","with":{"stage":"$SWAPPED"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"office.build","phase":"ok","cause":"m-panda-900100","result":{"sha":"$SHA"}}""",
                ).forEach { judgement.add(Json.parseToJsonElement(it).jsonObject, StageId(SWAPPED)) }
                judgement.close(AT)
            }
        }
    }
}
