package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kp.mailroom.Sender
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.11 T1 — after the first carried stage (contracts.md §2.2, Amendment 68). Seam: a seat's home as `Seats`
 * builds it for a stage the TeamLead asks a seat for, judged as Claude Code and the driver judge a call — by the `deny`
 * hook with the seat's `permissions.json` and by `CompiledAnswerer` ([asks]), with the path as the hook reads it: resolved,
 * never with a `.` in it. On 2026-12-04 the daemon named a KP coder's list `<project>/./tasks-…`, which no path the hook
 * reads is: the coder and the reviewer of S4.9 were fenced off from their own files (S4.9's run, finding 1; D-161).
 */
class AfterTheFirstCarriedStageSpec : StringSpec({
    // [Seats.layout: the effort's folder normalized · Seats.record · ConfigHomes · permissions.json · hooks/deny · CompiledAnswerer]
    "writes: for an effort whose folder is `.` and for one whose folder is `toy`, a coder's seat may write its stage's list and not STATUS.md beside it, and a reviewer's seat its record and not the list".config(timeout = 6.minutes) {
        val office = FixtureOffice(standing = true)
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, office.folder.resolve("markers").createDirectories(), proposes = false))).use { s ->
            // KP's effort folder is the project's root (`KP: "."`): a list of a KP stage there, as the project holds KP's lists.
            office.project.resolve(KP_LIST).writeText("# KP-keporkak-P3 · S3.5 — the first carried stage\n")
            // S5.17 (D-480): the stages are approved — a seat is asked for a stage only once Bora approved it.
            office.assigned(CARRIED, KP_STAGE)
            s.start()
            s.until("the three standing seats ready") { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            // The stages' worktrees, made here by hand, where the approval's worktree.create would have made them.
            listOf("toy-p0-s0.2", "kp-p3-s3.5").forEach { office.worktrees.resolve(it).createDirectories() }
            listOf(CARRIED to "coder-1", CARRIED to "reviewer-1", KP_STAGE to "coder-2", KP_STAGE to "reviewer-2").forEach { (stage, seat) ->
                val role = seat.substringBefore('-')
                s.asTheTeamLead("""{"kind": "session-request", "stage": "$stage", "subject": "a $role", "args": {"action": "add", "role": "$role", "level": "senior S", "seat": "$seat"}}""")
                // S5.17: the stage approved, the fake TeamLead may assign the coder at once — ready, or busy already.
                s.until("$seat ready") { s.fold().machine("seat", seat)?.state in setOf("ready", "busy") }
            }

            listOf(
                "coder-2" to KP_LIST, "coder-2" to "STATUS.md", "reviewer-2" to "review-001.md", "reviewer-2" to KP_LIST,
                "coder-1" to TOY_LIST, "coder-1" to "toy/STATUS.md", "reviewer-1" to "toy/review-001.md", "reviewer-1" to TOY_LIST,
            ).map { (seat, file) -> "$seat writes $file: ${s.asks(seat, file)}" } shouldBe listOf(
                "coder-2 writes $KP_LIST: allowed",
                "coder-2 writes STATUS.md: refused by outside-worktree",
                "reviewer-2 writes review-001.md: allowed",
                "reviewer-2 writes $KP_LIST: refused by outside-worktree",
                "coder-1 writes $TOY_LIST: allowed",
                "coder-1 writes toy/STATUS.md: refused by outside-worktree",
                "reviewer-1 writes toy/review-001.md: allowed",
                "reviewer-1 writes $TOY_LIST: refused by outside-worktree",
            )
        }
    }
})

/** A stage of the effort KP, whose folder is the project's root, and its list there. */
private const val KP_STAGE = "KP/P3/S3.5"
private const val KP_LIST = "tasks-p3-s3.5-the-first-carried-stage.md"
private const val TOY_LIST = "toy/tasks-p0-s0.2-smoke.md"

/** [json] sent by the TeamLead's seat, as its `send` sends it. */
private fun Serviced.asTheTeamLead(json: String) {
    running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement(json) as JsonObject)
}
