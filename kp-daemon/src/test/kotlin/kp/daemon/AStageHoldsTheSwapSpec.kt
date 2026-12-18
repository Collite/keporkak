package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.26, review-064 B1 — `office.swap` waits while a stage is in an active state or `paused` (contracts.md §7 "For
 * S4.26", Amendment 104): a swap that went ahead then would end the daemon under that stage's seats. The seam: the daemon's
 * performers ([OfficeOperations]) on an office on disk ([OfficeOnDisk]) whose log holds the swapped stage exited, its
 * `office.build` ended `ok`, and another stage in the state each case gives — a data home of the spec's, the launcher kept
 * there, and a `systemctl` of the spec's first on the path: the machine's is never reached.
 */
class AStageHoldsTheSwapSpec : StringSpec({
    "a stage in an active state holds the swap: no request is left, no unit started, and past the wait it fails naming the stage and its state".config(timeout = 5.minutes) {
        Swapping("building").use { s ->
            val failed = s.perform(wait = Duration.ofSeconds(2)) as OperationResult.Failed
            failed.reason shouldStartWith "held back past PT2S by $OTHER, building"
            s.nothingLeft()
        }
    }

    "a stage paused holds the swap the same way".config(timeout = 5.minutes) {
        Swapping("paused").use { s ->
            val failed = s.perform(wait = Duration.ofSeconds(2)) as OperationResult.Failed
            failed.reason shouldStartWith "held back past PT2S by $OTHER, paused"
            s.nothingLeft()
        }
    }

    "once the stage has left that state the swap goes on: the request left, the unit started, the daemon told to end".config(timeout = 5.minutes) {
        Swapping("paused").use { held ->
            Swapping("exited").use { left ->
                val answered = CompletableFuture<OperationResult?>()
                val swap = held.operations(Duration.ofMinutes(2))
                Thread { swap.perform(held.request) { answered.complete(it) } ; answered.complete(null) }.start()
                // The swap has asked once and is waiting; the fold it reads from now on holds the stage exited.
                Thread.sleep(2_000)
                held.calls() shouldBe ""
                swap.reading(left.disk.office)
                answered.get(90, TimeUnit.SECONDS) shouldBe null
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
