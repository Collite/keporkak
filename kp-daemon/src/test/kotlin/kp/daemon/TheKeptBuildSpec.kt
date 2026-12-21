package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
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
 * KP/P4/S4.34 T4 — which build a swap goes to (contracts.md §7, §9 "For S4.34", Amendment 121): the asking stage's own
 * `office.build` that ended `ok`, else the kept one — the last of any stage's. Two KP exits before a gap: both built, the second
 * build kept, and `office.build` removed the first launcher when it kept the second (`OfficeBuild`: every other launcher under
 * `next/` is removed); the swap a third stage's exit asks goes to the newer, the helper's request naming its stage and the asking
 * message, and the start after records it for that message. The seam: the daemon's performers ([OfficeOperations]) on an office
 * on disk ([OfficeOnDisk]) whose log holds the builds, a data home of the spec's and a `systemctl` of the spec's.
 */
class TheKeptBuildSpec : StringSpec({
    "two KP exits before a gap: a stage with no build of its own is swapped to the newer build, the request naming its stage and the asker".config(timeout = 5.minutes) {
        Kept().use { k ->
            k.perform(k.ask(ASKER)) shouldBe null
            k.calls() shouldBe "--user start --no-block keporkak-swap.service\n"
            val request = Json.parseToJsonElement(k.own.swap.resolve("request.json").readText()).jsonObject
            listOf("stage", "cause", "to").map { (request[it] as JsonPrimitive).content } shouldBe listOf(SECOND, ASKED, NEWER)
            k.said.joinToString("\n") shouldContain "$ASKER built no daemon of its own — the kept one, $SECOND's of $NEWER, is swapped to"
        }
    }

    "a stage with a build of its own — Bora's ruling swap for it — is swapped to its own build, as before".config(timeout = 5.minutes) {
        Kept().use { k ->
            k.perform(k.ask(FIRST)) shouldBe null
            val request = Json.parseToJsonElement(k.own.swap.resolve("request.json").readText()).jsonObject
            listOf("stage", "to").map { (request[it] as JsonPrimitive).content } shouldBe listOf(FIRST, OLDER)
        }
    }

    "the start after records the helper's result for the asking message, and for no other" {
        Kept().use { k ->
            k.own.swap.createDirectories().resolve("last.json").writeText("""{"stage": "$SECOND", "cause": "$ASKED", "to": "$NEWER", "ok": true, "check": "RESULT: READY"}""" + "\n")
            val recorded = k.operations().ended(k.ask(ASKER)) as OperationResult.Ok
            (recorded.result as Datum.Fields).fields["sha"] shouldBe Datum.Text(NEWER)
            k.operations().ended(OperationRequest("office.swap", "m-panda-900999", Datum.Fields(mapOf("stage" to Datum.Text(ASKER))))) shouldBe null
        }
    }

    "no build of any stage ended ok: the swap fails, saying so, and nothing is left".config(timeout = 5.minutes) {
        Kept(built = false).use { k ->
            val failed = k.perform(k.ask(ASKER)) as OperationResult.Failed
            failed.reason shouldContain "no office.build of $ASKER or of any stage ended ok"
            k.own.swap.resolve("request.json").exists() shouldBe false
            k.calls() shouldBe ""
        }
    }
})

private const val FIRST = "KP/P4/S4.40"
private const val SECOND = "KP/P4/S4.41"
private const val ASKER = "KT/P0/S0.1"
private const val ASKED = "m-panda-900300"
private const val OLDER = "1111111111111111111111111111111111111111"
private const val NEWER = "2222222222222222222222222222222222222222"
private const val AT = "2026-12-21T12:00:00Z"

/** The office on disk: [FIRST] and [SECOND] exited, each with its build ended ok — unless not [built] — and [ASKER] exited with none. */
private class Kept(built: Boolean = true) : AutoCloseable {
    val disk = OfficeOnDisk(states = mapOf(FIRST to "exited", SECOND to "exited", ASKER to "exited"), seeded = { project -> if (built) builds(project) })
    private val base: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "kept-build-")
    private val bin: Path = base.resolve("bin").createDirectories()
    val own = OwnInstall(disk.keporkak, base.resolve("data"))
    val said = java.util.concurrent.CopyOnWriteArrayList<String>()

    init {
        // Both launchers at hand, so that the case of a stage's own build can swap to the older: on an office, office.build
        // keeps only the newer — it removed the older when it kept the newer.
        own.next.resolve("$NEWER/bin").createDirectories().resolve("kp-daemon").writeText("#!/bin/sh\n")
        own.next.resolve("$OLDER/bin").createDirectories().resolve("kp-daemon").writeText("#!/bin/sh\n")
        bin.resolve("systemctl").apply { writeText("#!/bin/sh\necho \"\$@\" >> '$base/systemctl-calls'\n"); toFile().setExecutable(true) }
    }

    fun ask(stage: String) = OperationRequest("office.swap", ASKED, Datum.Fields(mapOf("stage" to Datum.Text(stage))))

    fun operations(): OfficeOperations =
        OfficeOperations(disk.root, "panda", disk.project, git = kp.ops.GitCommand(), own = own, environment = mapOf("PATH" to "$bin:/usr/bin:/bin"), swapWait = Duration.ofSeconds(2)) { said += it }
            .also { it.reading(disk.office); it.ending = {} }

    /** The swap performed to its answer: its result, or null when it gave none — the daemon ends. */
    fun perform(request: OperationRequest): OperationResult? {
        var answer: OperationResult? = null
        operations().perform(request) { answer = it }
        return answer
    }

    fun calls(): String = base.resolve("systemctl-calls").let { if (it.exists()) it.readText() else "" }

    override fun close() {
        disk.close()
        base.toFile().deleteRecursively()
    }

    companion object {
        /** [FIRST]'s build of [OLDER], then [SECOND]'s of [NEWER], each requested and ended `ok` on the log. */
        fun builds(project: Path) {
            LogWriter.open(project, OfficeId("panda")).use { log ->
                listOf(Triple(FIRST, "m-panda-900100", OLDER), Triple(SECOND, "m-panda-900200", NEWER)).forEach { (stage, cause, sha) ->
                    val judgement = log.judgement()
                    listOf(
                        """{"v":1,"at":"$AT","event":"op","op":"office.build","phase":"requested","cause":"$cause","with":{"stage":"$stage"}}""",
                        """{"v":1,"at":"$AT","event":"op","op":"office.build","phase":"ok","cause":"$cause","result":{"sha":"$sha"}}""",
                    ).forEach { judgement.add(Json.parseToJsonElement(it).jsonObject, StageId(stage)) }
                    judgement.close(AT)
                }
            }
        }
    }
}
