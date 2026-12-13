package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kp.engine.Datum
import kp.log.LogWriter
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.model.OfficeId
import kp.model.StageId
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.25 T5 — two clauses of Amendment 99 that were built and that no spec held (contracts.md §7 "For S4.2"; #143, #144):
 * the roll's limit is the `roll` kind's `deadline` in the rules in force, and a revert reverts its own stage's last roll that
 * ended `ok`. The seam is S3.3's office on disk ([OfficeOnDisk]) with a GitOps repository for `bp-dsk` — the service's
 * performers, on remotes the spec builds; the operation asked of the performers as the mailroom asks it. No clause changes.
 */
class TheTailsClausesSpec : StringSpec({
    // [#143: OfficeOperations.rolled's limit — the roll kind's deadline; the mutant: a fixed one-day limit]
    "gitops.roll runs within the roll kind's deadline in the rules in force: a recipe past it is ended and the roll fails, naming that limit (#143)" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "released"), gitops = true, edit = ::rollsWithinThreeSeconds).use { office ->
            office.tools.resolve("hold").writeText("")
            val began = System.nanoTime()

            val answer = office.asked("gitops.roll", seconds = 45)

            (answer as OperationResult.Failed).reason shouldContain "did not end within PT3S"
            (TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 45) shouldBe true
            office.gitopsRemote!!.show("clusters/bp-dsk/toy-image.yaml", "deploy") shouldBe "image: toy-image:v0.1.0"
            office.worktrees.toFile().list().orEmpty().toList() shouldBe emptyList()
        }
    }

    // [#144: OfficeOperations.reverted — the stage's own last ok roll; the mutant: the last ok roll of any stage]
    "gitops.revert reverts its own stage's last roll that ended ok, not another stage's later roll on the same GitOps branch (#144)" {
        lateinit var ours: String
        lateinit var theirs: String
        OfficeOnDisk(mapOf(OFFICE_STAGE to "released"), gitops = true, seeded = { project ->
            // Two stages roll on one branch: this one first, another after it — each roll's commit on the remote and its record.
            gitopsRemote!!.moves(mapOf("clusters/bp-dsk/toy-image.yaml" to "image: toy-image:v0.2.0\n"), "gitops: $OFFICE_STAGE rolls toy-image", branch = "deploy")
            ours = gitopsRemote.head("deploy")
            gitopsRemote.moves(mapOf("clusters/bp-dsk/other-image.yaml" to "image: other-image:v1.1.0\n"), "gitops: $OTHER_STAGE rolls other-image", branch = "deploy")
            theirs = gitopsRemote.head("deploy")
            rolled(project, OFFICE_STAGE, "m-panda-900101", ours)
            rolled(project, OTHER_STAGE, "m-panda-900102", theirs)
        }).use { office ->
            val answer = office.asked("gitops.revert")

            ((answer as OperationResult.Ok).result.fields["reverted"] as Datum.Text).value shouldBe ours
            office.gitopsRemote!!.show("clusters/bp-dsk/toy-image.yaml", "deploy") shouldBe "image: toy-image:v0.1.0"
            office.gitopsRemote.show("clusters/bp-dsk/other-image.yaml", "deploy") shouldBe "image: other-image:v1.1.0"
            kp.ops.git(office.gitopsRemote.dir, "log", "-1", "--format=%s", "deploy") shouldBe "gitops: $OFFICE_STAGE reverts its roll ${ours.take(12)}"
            office.worktrees.toFile().list().orEmpty().toList() shouldBe emptyList()
        }
    }
})

/** Another stage of the office, rolling on the same GitOps branch. */
private const val OTHER_STAGE = "KP/P3/S3.4"

/** [operation] asked of the office's performers for its stage, pin `v0.2.0`, as the mailroom asks it; its answer within [seconds]. */
private fun OfficeOnDisk.asked(operation: String, seconds: Long = 60): OperationResult {
    val answered = CompletableFuture<OperationResult>()
    operations.perform(OperationRequest(operation, "m-panda-000001", Datum.Fields(mapOf("stage" to Datum.Text(OFFICE_STAGE), "pin" to Datum.Text("v0.2.0"))))) { answered.complete(it) }
    return answered.get(seconds, TimeUnit.SECONDS)
}

/** The rules' `roll` kind with a deadline of three seconds: the limit the performer must take from the rules in force. */
private fun rollsWithinThreeSeconds(root: Path) {
    val kinds = root.resolve("rules/message-kinds.yaml")
    val text = kinds.readText()
    val roll = Regex("(?ms)^  roll:\n.*?^    deadline: 30m$").find(text) ?: error("rules/message-kinds.yaml gives roll no deadline of 30m")
    kinds.writeText(text.replaceRange(roll.range, roll.value.replace("    deadline: 30m", "    deadline: 3s")))
}

/** [stage]'s `gitops.roll`, caused by [cause], ended `ok` at [sha] on `olymp`'s `deploy` for `bp-dsk` — as the performer records one. */
private fun rolled(project: Path, stage: String, cause: String, sha: String) {
    LogWriter.open(project, OfficeId("panda")).use { log ->
        val judgement = log.judgement()
        listOf(
            """{"v":1,"at":"$RECORDED_AT","event":"op","op":"gitops.roll","phase":"requested","cause":"$cause","with":{"stage":"$stage","pin":"v0.2.0"}}""",
            """{"v":1,"at":"$RECORDED_AT","event":"op","op":"gitops.roll","phase":"ok","cause":"$cause","result":{"sha":"$sha","target":"bp-dsk","pin":"v0.2.0","repository":"olymp","branch":"deploy"}}""",
        ).forEach { judgement.add(Json.parseToJsonElement(it).jsonObject, StageId(stage)) }
        judgement.close(RECORDED_AT)
    }
}
