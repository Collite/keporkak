package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kp.model.Message
import kp.model.Op
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.14 T1, T4–T6 — the push of the project mends itself, on the office (contracts.md §4.4, §7, Amendment 73). The seam:
 * an office in this process on the real rules, its performers the service's ([OfficeOnDisk]) — the project checkout, its
 * origin on disk and a second clone that pushes to it — and a stage `merged` that the TeamLead's `stage-exit` takes through
 * its tail to `project.commit_push`.
 */
class ThePushMendsItselfSpec : FreeSpec({
    /** A `stage-exit` of the office's stage, with [args]. */
    fun exit(args: String = "{}") = """{"kind": "stage-exit", "stage": "$OFFICE_STAGE", "subject": "S3.3 exits", "args": $args}"""

    /** Each nudge on the log as `<to> <rule>: <the guard's first word>`. */
    fun OfficeOnDisk.nudges(): List<String> = office.lines().map { it.entry }.filterIsInstance<Message>().filter { it.kind == "nudge" }.map { nudge ->
        fun arg(name: String) = (nudge.args?.get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
        "${nudge.to.value} ${arg("rule")}: ${arg("failed_guard").substringBefore(':')}"
    }

    /** How the push [cause] asked for ended: `project.commit_push <phase>`, and its reason when it failed. */
    fun OfficeOnDisk.pushed(cause: String): String = ops(cause).last { it.startsWith("project.commit_push") }

    /** The push's records for [cause]: its last result. */
    fun OfficeOnDisk.push(cause: String): Op = office.lines().map { it.entry }.filterIsInstance<Op>().last { it.cause == cause && it.op == "project.commit_push" }

    /** STATUS.md's `updated:` line changed on both sides — the office's and origin's — and a line origin added at its end. */
    fun OfficeOnDisk.statusOnBothSides() {
        val status = project.resolve("STATUS.md").readText()
        projectRemote.moves(mapOf("STATUS.md" to status.replace("updated: 2026-11-22", "updated: 2026-12-05") + "- origin's line\n"))
        project.resolve("STATUS.md").writeText(status.replace("updated: 2026-11-22", "updated: 2026-12-06"))
    }

    /** contracts.md changed on both sides: a file the office does not write. */
    fun OfficeOnDisk.contractsOnBothSides() {
        projectRemote.moves(mapOf("contracts.md" to "# contracts\nchanged elsewhere\n"))
        project.resolve("contracts.md").writeText("# contracts\nchanged here\n")
    }

    "a conflict in STATUS.md: the push ends ok, the office's line stands beside origin's other line, the record names the file and origin's commit, and T-45 nudges the TeamLead twice" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            office.statusOnBothSides()
            val origins = office.projectRemote.head()

            val sent = office.send("teamlead", exit())

            office.ops(sent.id).filter { it.startsWith("project.commit_push") } shouldContainExactly listOf("project.commit_push requested", "project.commit_push ok")
            val status = office.projectRemote.show("STATUS.md")
            status.lines().filter { it.startsWith("updated:") } shouldBe listOf("updated: 2026-12-06")
            status.lines().last() shouldBe "- origin's line"
            office.push(sent.id).result!!.let { result ->
                result["settled"]?.jsonPrimitive?.content shouldBe "STATUS.md"
                result["origin_commit"]?.jsonPrimitive?.content shouldBe origins
            }
            kp.ops.git(office.projectRemote.dir, "log", "-1", "--format=%B", "master").lines().filter { it.isNotBlank() }.drop(1) shouldBe
                listOf("settled — where both changed the same lines the office's stand: STATUS.md", "origin's commit: $origins")
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
            office.nudges() shouldBe listOf("teamlead T-45: exited", "teamlead T-45: settled")
        }
    }

    "a conflict in contracts.md: the push ends failed, no merge is left in progress, T-89 nudges the Principal and T-86 does not fire" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            office.contractsOnBothSides()

            val sent = office.send("teamlead", exit())

            office.pushed(sent.id) shouldBe "project.commit_push failed conflict: contracts.md"
            office.project.resolve(".git/MERGE_HEAD").exists() shouldBe false
            office.project.resolve("contracts.md").readText() shouldBe "# contracts\nchanged here\n"
            office.office.state.stage(OFFICE_STAGE) shouldBe "merged"
            office.nudges() shouldBe listOf("principal T-89: conflict")
        }
    }

    "a failure that is no conflict fires T-86 and not T-89" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            office.refusePushes()

            office.send("teamlead", exit())

            office.nudges() shouldBe listOf("teamlead T-86: the push of the project failed")
        }
    }

    "a stage-exit with office: [contracts.md] after the conflict: that file is the office's whole, the push ends ok, the stage exits" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            office.contractsOnBothSides()
            office.send("teamlead", exit())

            val again = office.send("teamlead", exit("""{"office": ["contracts.md"]}"""))

            office.pushed(again.id) shouldBe "project.commit_push ok"
            office.projectRemote.show("contracts.md") shouldBe "# contracts\nchanged here"
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
            office.push(again.id).result!!.containsKey("settled") shouldBe false
            office.nudges() shouldBe listOf("principal T-89: conflict", "teamlead T-45: exited")
        }
    }

    "with origin: [contracts.md] it is origin's whole" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            office.contractsOnBothSides()

            val sent = office.send("teamlead", exit("""{"origin": ["contracts.md"]}"""))

            office.pushed(sent.id) shouldBe "project.commit_push ok"
            office.projectRemote.show("contracts.md") shouldBe "# contracts\nchanged elsewhere"
            office.project.resolve("contracts.md").readText() shouldBe "# contracts\nchanged elsewhere\n"
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
        }
    }

    "a file named in neither list still fails" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            office.contractsOnBothSides()

            val sent = office.send("teamlead", exit("""{"office": ["plan.md"]}"""))

            office.pushed(sent.id) shouldBe "project.commit_push failed conflict: contracts.md"
            office.office.state.stage(OFFICE_STAGE) shouldBe "merged"
        }
    }

    "a stage-exit with no list hands the push two empty lists, not a refusal: its request carries neither, and the stage exits" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            val sent = office.send("teamlead", exit())

            val requested = office.office.lines().map { it.entry }.filterIsInstance<Op>().single { it.cause == sent.id && it.op == "project.commit_push" && it.phase == "requested" }
            listOf("office", "origin").map { requested.with?.get(it) ?: JsonNull } shouldBe listOf(JsonNull, JsonNull)
            office.pushed(sent.id) shouldBe "project.commit_push ok"
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
        }
    }

    // S4.22 T4 (Amendment 93) [Seats.officeFiles gains fixtures/** of each effort's folder · OfficeOperations.push · ProjectPush's own]
    "S4.22: a conflict in a fixture under the toy's fixtures folder is settled for the office's side: the push ends ok naming it, and the stage exits" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            val fixture = "toy/fixtures/toy/p0/s0.2/hello.txt"
            office.projectRemote.moves(mapOf(fixture to "hello: 0 pods ready\n"))
            kp.ops.git(office.project, "pull", "--quiet", "--no-rebase", "origin", "master")
            office.projectRemote.moves(mapOf(fixture to "hello: origin's line\n"))
            office.project.resolve(fixture).writeText("hello: 1 pod ready, 0 restarts\n")

            val sent = office.send("teamlead", exit())

            office.pushed(sent.id) shouldBe "project.commit_push ok"
            office.projectRemote.show(fixture) shouldBe "hello: 1 pod ready, 0 restarts"
            office.push(sent.id).result!!["settled"]?.jsonPrimitive?.content shouldBe fixture
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
        }
    }

    "S4.22: a fixture written under KP's fixtures folder before the stage's exit is in the commit the exit pushes" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            val fixture = "fixtures/kp/p3/s3.3/hello.txt"
            office.project.resolve(fixture).also { it.parent.toFile().mkdirs() }.writeText("hello: 1 pod ready, 0 restarts\n")

            val sent = office.send("teamlead", exit())

            office.pushed(sent.id) shouldBe "project.commit_push ok"
            office.projectRemote.show(fixture) shouldBe "hello: 1 pod ready, 0 restarts"
            // The exit's one commit holds it, beside the register and the log the exit wrote.
            kp.ops.git(office.projectRemote.dir, "show", "--name-only", "--format=", "master").lines().filter { "fixtures" in it } shouldBe listOf(fixture)
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
        }
    }
})
