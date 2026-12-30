package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kp.engine.Datum
import kp.engine.FactRef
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
 * KP/P4/S4.34 T5 — a wake that cannot be given holds no swap (contracts.md §7 "For S4.34", Amendment 121; D-342). The evening of
 * 21 December: `RET-1` woke the Retro's role for a stage-retro; its scheduled seat `retro-1` could not be started — the
 * `session-report` was refused on the day's count — so the wake stayed kept, an operation in flight, and `office.swap` waited an
 * hour on it and failed (since S5.6 T4 the performer answers `waiting` at once, and the swap's `wait:` is the rules'). A robot's `seat.wake` kept for a scheduled seat the log does not hold live is left out of what holds a
 * swap: the start after the swap finds it again (S4.6). A wake of a live seat holds as before; so does every other operation
 * (TheOfficeDoesItsOwnChoresSpec, held back by `run.keep`). The seam: the daemon's performers ([OfficeOperations]) on an office on
 * disk ([OfficeOnDisk]) whose operations never end, its log holding the swapped stage exited with its build kept. A robot's wake
 * is asked while the office runs — one the log held at a start would be `interrupted` by it: `TL-1`'s, on a report of
 * `plan.proposable`, of the role `teamlead`, which the spec's pool names a scheduled seat of, `teamlead-1`, as dsk names
 * `retro-1` the Retro's. A data home and a `systemctl` of the spec's.
 */
class AWakeThatCannotBeGivenSpec : StringSpec({
    "the evening of 21 December: a robot's wake of a scheduled seat that could not be started holds no swap — the unit is started".config(timeout = 5.minutes) {
        Waking(live = false).use { w ->
            w.perform() shouldBe null
            w.calls() shouldBe "--user start --no-block keporkak-swap.service\n"
            w.ended shouldBe true
        }
    }

    "a wake of the scheduled seat once it is live holds the swap, as before: a swap under a turn just asked waits (S5.6: answers waiting)".config(timeout = 5.minutes) {
        Waking(live = true).use { w ->
            val waiting = w.perform() as OperationResult.Waiting
            waiting.on shouldStartWith "seat.wake for "
            w.calls() shouldBe ""
        }
    }

    // review-079 B3: only the wake of a scheduled seat's role is left out. A robot's wake of a role the pool names no scheduled seat
    // of — a standing seat's, the TeamLead's on dsk — holds the swap as before, though the pool names another role's seat scheduled.
    "a robot's wake of a role with no scheduled seat holds the swap, as before".config(timeout = 5.minutes) {
        Waking(live = false, scheduled = "retro").use { w ->
            val waiting = w.perform() as OperationResult.Waiting
            waiting.on shouldStartWith "seat.wake for "
            w.calls() shouldBe ""
            w.ended shouldBe false
        }
    }
})

private const val SWAPPED = "KP/P4/S4.33"
private const val SHA = "3333333333333333333333333333333333333333"
private const val AT = "2026-12-21T16:59:00Z"

/**
 * The office on disk, its operations never ended, its pool naming one scheduled seat, of the role [scheduled] — `teamlead-1` of
 * `teamlead` by default, else `<role>-1`: [SWAPPED] exited, its build kept; `teamlead-1` `ready` on the log when [live], else never
 * started; and `TL-1`'s wake of the role `teamlead` in flight.
 */
private class Waking(live: Boolean, scheduled: String = "teamlead") : AutoCloseable {
    val disk = OfficeOnDisk(states = mapOf(SWAPPED to "exited"), performs = false, seeded = { project -> log(project, live) }, edit = { root ->
        root.resolve("pool/offices.yaml").let { offices ->
            val text = offices.readText()
            val panda = "\n    live_targets: [bp-dsk]\n"
            check(text.contains(panda)) { "panda's entry names no live target" }
            offices.writeText(text.replaceFirst(panda, "$panda    scheduled:\n      linger: 10m\n      seats:\n        - {seat: $scheduled-1, role: $scheduled}\n"))
        }
    })
    private val base: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "wake-held-")
    private val bin: Path = base.resolve("bin").createDirectories()
    val own = OwnInstall(disk.keporkak, base.resolve("data"))
    @Volatile var ended = false

    init {
        own.next.resolve("$SHA/bin").createDirectories().resolve("kp-daemon").writeText("#!/bin/sh\n")
        bin.resolve("systemctl").apply { writeText("#!/bin/sh\necho \"\$@\" >> '$base/systemctl-calls'\n"); toFile().setExecutable(true) }
        // TL-1 hears the plan hold a stage to propose, and wakes the TeamLead's role: its wake is asked, and never ends here.
        disk.office.recorded(FactRef("plan.proposable", mapOf("effort" to Datum.Text("KP"))), Datum.of(1), null, "the spec's report")
        disk.office.settle()
        check(disk.office.state.operations.any { it.op == "seat.wake" && (it.with.fields["role"] as? Datum.Text)?.value == "teamlead" }) { "TL-1's wake is not in flight" }
    }

    /** The swap for [SWAPPED], waiting two seconds at most: its result, or null when it gave none — the daemon ends. */
    fun perform(): OperationResult? {
        var answer: OperationResult? = null
        OfficeOperations(disk.root, "panda", disk.project, git = kp.ops.GitCommand(), own = own, environment = mapOf("PATH" to "$bin:/usr/bin:/bin"), swapWait = Duration.ofSeconds(2)) { disk.journal += it }
            .also { it.reading(disk.office); it.ending = { ended = true } }
            .perform(OperationRequest("office.swap", "m-panda-900200", Datum.Fields(mapOf("stage" to Datum.Text(SWAPPED))))) { answer = it }
        return answer
    }

    fun calls(): String = base.resolve("systemctl-calls").let { if (it.exists()) it.readText() else "" }

    override fun close() {
        disk.close()
        base.toFile().deleteRecursively()
    }

    companion object {
        fun log(project: Path, live: Boolean) {
            LogWriter.open(project, OfficeId("panda")).use { log ->
                fun judged(stage: String?, vararg lines: String) {
                    val judgement = log.judgement()
                    lines.forEach { judgement.add(Json.parseToJsonElement(it).jsonObject, stage?.let(::StageId)) }
                    judgement.close(AT)
                }
                judged(SWAPPED,
                    """{"v":1,"at":"$AT","event":"op","op":"office.build","phase":"requested","cause":"m-panda-900100","with":{"stage":"$SWAPPED"}}""",
                    """{"v":1,"at":"$AT","event":"op","op":"office.build","phase":"ok","cause":"m-panda-900100","result":{"sha":"$SHA"}}""")
                if (live) judged(null, """{"v":1,"at":"$AT","event":"transition","machine":"seat","subject":"teamlead-1","from":"provisioned","to":"ready","cause":"seeded"}""")
            }
        }
    }
}
