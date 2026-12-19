package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Delivered
import kp.model.Message
import kp.model.Op
import kp.model.Transition
import kp.ops.git
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.2 T7 — the whole tail on the fixture office, a stage that rolls (D-27, D-31, D-260; `T-47`, `T-50`, `T-70` to
 * `T-73`, `T-101`, `T-102`; contracts.md §7 "For S4.2", Amendment 99). The seam is S3.5's fixture office started as the service
 * starts ([Serviced]) — the real mailroom, facts and operations, S2.1's fake agent as every seat, S4.0's standing seats and
 * the office's QA seat — its toy's list rolling `toy-image` on `bp-dsk` ([FixtureOffice] with `rolls` and `gitops`): a faked
 * GitOps repository `olymp`, whose `just pin` and `just verify-deploy` — the faked cluster — are the faked `just` on the office's
 * `seat_path`, as is the toy's `just smoke`. The fake TeamLead releases and asks the deploy; the fake QA works it as its
 * persona says and runs the smoke with its tool. Each case is a stage of its own. No case reaches a cluster or GitHub.
 *
 * S4.25 T2 (D-265, D-266; `T-42`, `T-71`, `T-73`, `T-103`; Amendment 101): no fake seat reads the stage's log to know its turn —
 * each acts on the nudge delivered to it, through the fixture's one helper `nudges` ([FakeScripts]): the TeamLead asks for the
 * deploy on `T-42`'s; QA smokes on `T-71`'s, reports `deploy-failed` on `T-73`'s, rolls again on `T-101`'s and reverts again
 * on `T-103`'s — Bora's ruling `revert`. Each nudge of the tail reaches its seat and the board.
 */
class TheTailOnTheOfficeSpec : StringSpec({
    // [T-42 · deploy-request · T-70 · gitops.roll · T-71 · live.rollout_complete · smoke · T-47 · stage-exit · T-51 · T-52]
    // Taken out on Bora's word (D-312): it fails by chance in CI. Collite/keporkak#182 names it and what puts it back.
    "released → deploy-request → rolled → the smoke passes → deploy-done → deployed → exited; the GitOps branch holds the roll, no worktree of it is left".config(enabled = false, timeout = 15.minutes) {
        Tail().use { r ->
            r.s.until("the stage exited", seconds = 600) { r.s.fold().stage(CARRIED) == "exited" }

            r.ops() shouldBe listOf("gitops.roll requested", "gitops.roll ok")
            r.tail() shouldBe listOf("T-42 merged→released", "T-70 released→released", "T-71 released→released", "T-47 released→deployed", "T-51 deployed→deployed", "T-65 deployed→deployed", "T-66 deployed→deployed", "T-52 deployed→exited")
            r.kinds() shouldBe listOf("deploy-request delivered", "roll delivered", "deploy-done delivered")
            r.nudges() shouldBe listOf("T-42 teamlead → teamlead-1,board", "T-71 qa → qa-1,board")
            r.branch() shouldBe listOf("kp-merger gitops: $CARRIED rolls toy-image to v0.2.0 on bp-dsk", "Fixture toy-image at v0.1.0", "Fixture the first commit")
            r.pinned() shouldBe "image: toy-image:v0.2.0"
            r.pins().map { it.drop(3) } shouldBe listOf(listOf("bp-dsk", "toy-image", "v0.2.0", "0"))
            // S4.25 T4: the smoke ran at the merge commit the release was built at, in a detached worktree beside the stage's own.
            r.smokes().map { it.drop(1) } shouldBe listOf(listOf(r.office.github.merged()!!.first, r.office.worktrees.toRealPath().resolve("kp-toy-toy-p0-s0.2-smoke").toString(), "bp-dsk", "smoke"))
            r.verifies() shouldBe listOf(listOf(r.okSha("gitops.roll"), "bp-dsk", "v0.2.0", "bp-dsk"))
            r.left().shouldBeEmpty()
            r.s.refusedByTheirRenders().shouldBeEmpty()
        }
    }

    // [the kind's and T-47's live.rollout_complete: false while the faked cluster's rollout is pending]
    "a deploy-done while the rollout is not complete is refused, naming live.rollout_complete; complete, it is delivered".config(timeout = 15.minutes) {
        Tail { it.release.resolve(ROLLOUT).writeText("pending") }.use { r ->
            r.s.until("the first deploy-done judged", seconds = 600) { r.judged("deploy-done").isNotEmpty() }

            r.judged("deploy-done") shouldBe listOf("refused")
            r.refusedBy("deploy-done") shouldBe "deploy-done: live.rollout_complete"
            r.s.fold().stage(CARRIED) shouldBe "released"
            r.verifies().map { it.drop(1) }.distinct() shouldBe listOf(listOf("bp-dsk", "v0.2.0", "bp-dsk"))
            r.office.release.resolve(ROLLOUT).writeText("done")
            r.qaMay(FakeScripts.DEPLOY_AGAIN)
            r.s.until("the stage deployed", seconds = 300) { r.s.fold().stage(CARRIED) in setOf("deployed", "exited") }
            r.judged("deploy-done") shouldBe listOf("refused", "delivered")
            r.nudges() shouldBe listOf("T-42 teamlead → teamlead-1,board", "T-71 qa → qa-1,board")
            r.left().shouldBeEmpty()
        }
    }

    // [smoke fails · T-72 · gitops.revert · T-73 · T-50]
    "the smoke fails: the revert, deploy-failed, tail_failed; the GitOps branch holds the roll and its revert".config(timeout = 15.minutes) {
        Tail { it.release.resolve(SMOKE_OUTCOMES).writeText("fail\n") }.use { r ->
            r.s.until("the stage tail_failed", seconds = 600) { r.s.fold().stage(CARRIED) == "tail_failed" }

            r.ops() shouldBe listOf("gitops.roll requested", "gitops.roll ok", "gitops.revert requested", "gitops.revert ok")
            r.tail() shouldBe listOf("T-42 merged→released", "T-70 released→released", "T-71 released→released", "T-72 released→released", "T-73 released→released", "T-50 released→tail_failed")
            r.kinds() shouldBe listOf("deploy-request delivered", "roll delivered", "roll delivered", "deploy-failed delivered")
            val rolled = r.okSha("gitops.roll")
            r.branch() shouldBe listOf("kp-merger gitops: $CARRIED reverts its roll ${rolled.take(12)}", "kp-merger gitops: $CARRIED rolls toy-image to v0.2.0 on bp-dsk", "Fixture toy-image at v0.1.0", "Fixture the first commit")
            r.pinned() shouldBe "image: toy-image:v0.1.0"
            r.nudges() shouldBe listOf("T-42 teamlead → teamlead-1,board", "T-71 qa → qa-1,board", "T-73 qa → qa-1,board")
            r.left().shouldBeEmpty()
        }
    }

    // [T-101 once · T-70 again · T-71 · T-47]
    "the roll fails once: QA is told (T-101) and rolls again; the second holds and the stage is deployed".config(timeout = 15.minutes) {
        Tail { it.release.resolve(PIN_OUTCOMES).writeText("fail\n") }.use { r ->
            r.s.until("the stage deployed", seconds = 600) { r.s.fold().stage(CARRIED) in setOf("deployed", "exited") }

            r.ops().map { it.substringBefore(" just pin") } shouldBe listOf("gitops.roll requested", "gitops.roll failed", "gitops.roll requested", "gitops.roll ok")
            r.failure("gitops.roll") shouldContain "the pin of toy-image could not be written"
            r.tail().take(6) shouldBe listOf("T-42 merged→released", "T-70 released→released", "T-101 released→released", "T-70 released→released", "T-71 released→released", "T-47 released→deployed")
            r.nudges() shouldBe listOf("T-42 teamlead → teamlead-1,board", "T-101 qa → qa-1,board", "T-71 qa → qa-1,board")
            r.branch().size shouldBe 3
            r.left().shouldBeEmpty()
        }
    }

    // [T-101 twice · a third forward refused by T-70 · T-72 with nothing rolled · T-73 · T-50]
    "the roll fails twice: a third forward roll is refused, the revert answers there is nothing to revert, deploy-failed is delivered".config(timeout = 15.minutes) {
        Tail(triesAThird = true) { it.release.resolve(PIN_OUTCOMES).writeText("fail\nfail\n") }.use { r ->
            r.s.until("the stage tail_failed", seconds = 600) { r.s.fold().stage(CARRIED) == "tail_failed" }

            r.ops().map { it.substringBefore(" just pin") } shouldBe listOf("gitops.roll requested", "gitops.roll failed", "gitops.roll requested", "gitops.roll failed",
                "gitops.revert requested", "gitops.revert ok")
            r.kinds() shouldBe listOf("deploy-request delivered", "roll delivered", "roll delivered", "roll refused", "roll delivered", "deploy-failed delivered")
            r.refusedBy("roll") shouldBe "T-70: roll_attempts"
            r.lastResult("gitops.revert", "reverted") shouldStartWith "nothing to revert"
            r.nudges() shouldBe listOf("T-42 teamlead → teamlead-1,board", "T-101 qa → qa-1,board", "T-101 qa → qa-1,board", "T-73 qa → qa-1,board")
            r.tail().last() shouldBe "T-50 released→tail_failed"
            r.branch() shouldBe listOf("Fixture toy-image at v0.1.0", "Fixture the first commit")
            r.left().shouldBeEmpty()
        }
    }

    // [the revert conflicts · T-102 · ruling-request · kp rule proceed: nothing to QA · kp rule revert · T-103 · T-72 again · T-73 · T-50]
    "the revert fails: QA and the TeamLead are told (T-102), the TeamLead's ruling-request reaches Bora; his ruling of another outcome tells QA nothing, his revert tells QA (T-103) and the second revert holds".config(timeout = 15.minutes) {
        Tail { it.release.resolve(SMOKE_OUTCOMES).writeText("move\n") }.use { r ->
            r.s.until("the TeamLead's ruling-request about the revert delivered", seconds = 600) {
                r.s.messages().any { it.kind == "ruling-request" && it.from.value == "teamlead-1" && r.delivered(it) }
            }

            r.ops().map { it.substringBefore(":") } shouldBe listOf("gitops.roll requested", "gitops.roll ok", "gitops.revert requested", "gitops.revert failed the revert of ${r.okSha("gitops.roll")} conflicts on deploy of olymp")
            r.nudges() shouldBe listOf("T-42 teamlead → teamlead-1,board", "T-71 qa → qa-1,board", "T-102 qa → qa-1,board", "T-102 teamlead → teamlead-1,board")
            // S4.28 T4 (Amendment 108): the seats read why the revert failed — each of T-102's nudges carries the revert's reason as
            // its body; the nudges of arrows on a result `ok` carry none.
            val why = r.failure("gitops.revert")
            r.s.messages().filter { it.kind == "nudge" && it.arg("rule") in setOf("T-42", "T-71", "T-102") }.map { "${it.arg("rule")} ${it.body}" } shouldBe
                listOf("T-42 null", "T-71 null", "T-102 $why", "T-102 $why")
            val request = r.s.messages().single { it.kind == "ruling-request" && it.from.value == "teamlead-1" }
            listOf(request.to.value, request.arg("citation"), request.arg("default")) shouldBe listOf("bora", "T-102", "revert")
            request.body!! shouldContain "T-102"
            r.judged("deploy-failed").shouldBeEmpty()
            r.s.fold().stage(CARRIED) shouldBe "released"

            // Bora mends the branch — the change by hand undone.
            r.office.gitopsRemote!!.moves(mapOf("clusters/bp-dsk/toy-image.yaml" to "image: toy-image:v0.2.0\n"), "the change by hand undone", branch = "deploy")
            // A ruling of another outcome in released — on the TeamLead's deploy-request — is delivered, and tells QA nothing.
            val deployment = r.s.messages().single { it.kind == "deploy-request" }
            r.s.kp("rule", deployment.id.value, "proceed", "go", "on", root = true).text shouldContain "delivered"
            val proceed = r.s.messages().single { it.kind == "ruling" && it.arg("outcome") == "proceed" }
            r.s.until("the ruling proceed judged") { r.delivered(proceed) }
            // Bora's revert on the ticket tells QA to revert again (T-103).
            val ticket = r.s.fold().tickets.entries.single { it.value.item == request.id.value }.key
            r.s.kp("rule", ticket.toString(), "revert", "branch", "mended", root = true).text shouldContain "delivered"
            val revert = r.s.messages().single { it.kind == "ruling" && it.arg("outcome") == "revert" }

            r.s.until("the stage tail_failed", seconds = 300) { r.s.fold().stage(CARRIED) == "tail_failed" }
            r.s.lines().filterIsInstance<Delivered>().filter { "qa-1" in it.to && it.seq.toLong() in proceed.seq.toLong()..revert.seq.toLong() }.shouldBeEmpty()
            r.s.lines().filterIsInstance<Transition>().filter { it.cause == proceed.id.value && it.machine == "stage" }.shouldBeEmpty()
            r.ops().drop(4) shouldBe listOf("gitops.revert requested", "gitops.revert ok")
            r.tail() shouldBe listOf("T-42 merged→released", "T-70 released→released", "T-71 released→released", "T-72 released→released", "T-102 released→released",
                "T-103 released→released", "T-72 released→released", "T-73 released→released", "T-50 released→tail_failed")
            r.nudges() shouldBe listOf("T-42 teamlead → teamlead-1,board", "T-71 qa → qa-1,board", "T-102 qa → qa-1,board", "T-102 teamlead → teamlead-1,board",
                "T-103 qa → qa-1,board", "T-73 qa → qa-1,board")
            r.pinned() shouldBe "image: toy-image:v0.1.0"
            r.left().shouldBeEmpty()
        }
    }
})

/**
 * One case's office and service: the fixture office with dsk's standing seats and `qa-1`, its toy's list rolling `toy-image` on
 * `bp-dsk` with a faked GitOps repository; the fake TeamLead releases once and asks the deploy, the fake QA deploys — one that
 * [triesAThird] sends a third forward roll; [setUp] before the start.
 */
private class Tail(triesAThird: Boolean = false, setUp: (FixtureOffice) -> Unit = {}) : AutoCloseable {
    val office = FixtureOffice(standing = true, standingSeats = STANDING_WITH_QA, rolls = "toy-image", gitops = true).also(setUp)
    private val markers: Path = office.folder.resolve("markers").createDirectories()
    val s = Serviced(office, mapOf(
        "teamlead-1" to FakeScripts.teamlead(office, markers, releases = 1, deploys = true),
        "qa-1" to FakeScripts.qa(office, markers, deploys = true, triesAThird = triesAThird),
    ))

    init {
        s.start()
    }

    /** The roll's and the revert's operations, in order, each `<op> <phase>` and a failure's reason. */
    fun ops(): List<String> = s.lines().filterIsInstance<Op>().filter { it.op in setOf("gitops.roll", "gitops.revert") }
        .map { listOfNotNull(it.op, it.phase, it.reason).joinToString(" ") }

    fun failure(operation: String): String = s.lines().filterIsInstance<Op>().first { it.op == operation && it.phase == "failed" }.reason!!

    /** The text [field] of [operation]'s last `ok`. */
    fun lastResult(operation: String, field: String): String =
        (s.lines().filterIsInstance<Op>().last { it.op == operation && it.phase == "ok" }.result!![field] as JsonPrimitive).content

    fun okSha(operation: String): String = lastResult(operation, "sha")

    /** The stage's transitions from `released` on, and the one into it, each `<rule> <from>→<to>`. */
    fun tail(): List<String> = s.lines().filterIsInstance<Transition>()
        .filter { it.machine == "stage" && (it.from in TAIL || it.to == "released") }.map { "${it.rule} ${it.from}→${it.to}" }

    /** The tail's messages, in order, each `<kind> <delivered | refused | none>`. */
    fun kinds(): List<String> = s.messages().filter { it.kind in setOf("deploy-request", "roll", "deploy-done", "deploy-failed") }
        .map { "${it.kind} ${outcome(it)}" }

    /** What became of each [kind] message, in order, judged ones only. */
    fun judged(kind: String): List<String> = s.messages().filter { it.kind == kind }.map(::outcome).filter { it != "none" }

    /** The rule that refused the last refused [kind] and the fact or counter its failed requirement names. */
    fun refusedBy(kind: String): String {
        val judged = s.messages().filter { it.kind == kind }.mapNotNull(::judgement).last { it.text("event") == "refused" }
        val failed = judged["failed"] as? JsonObject
        return "${judged.text("rule")}: ${failed?.let { it.text("fact") ?: it.text("counter") ?: "$it" } ?: judged.text("requirement")}"
    }

    /** The nudges of the tail — `T-42`, `T-71`, `T-73`, `T-101`, `T-102`, `T-103` — each `<rule> <to> → <the seats it reached>`. */
    fun nudges(): List<String> = s.messages().filter { it.kind == "nudge" && it.arg("rule") in TOLD }.map { nudge ->
        val reached = s.lines().filterIsInstance<Delivered>().firstOrNull { it.id == nudge.id.value }?.to.orEmpty()
        "${nudge.arg("rule")} ${nudge.to.value} → ${reached.joinToString(",").ifEmpty { "nobody" }}"
    }

    /** Each `just verify-deploy` the faked cluster kept: `<commit> <target> <pin> <KP_LIVE_TARGET>`. */
    fun verifies(): List<List<String>> = kept(VERIFIES)

    /** The GitOps branch `deploy` as the remote holds it: each commit `<author> <subject>`, newest first. */
    fun branch(): List<String> = git(office.gitopsRemote!!.dir, "log", "--format=%an %s", "deploy").lines()

    /** `toy-image`'s pin on `bp-dsk` as the branch holds it. */
    fun pinned(): String = office.gitopsRemote!!.show("clusters/bp-dsk/toy-image.yaml", "deploy")

    /** Each `just pin` the faked recipe kept: `<n> <commit> <folder> <target> <what> <pin> <variables naming a token>`. */
    fun pins(): List<List<String>> = kept(PINS)

    /** Each smoke the faked recipe kept: `<n> <commit> <folder> <KP_LIVE_TARGET> <recipe…>`. */
    fun smokes(): List<List<String>> = kept(SMOKES)

    private fun kept(name: String): List<List<String>> = office.release.resolve(name).takeIf { it.exists() }?.readLines().orEmpty().map { it.split(' ') }

    /** The spec says the QA seat may go on: the marker [name] under its folder. */
    fun qaMay(name: String) {
        markers.resolve("qa-1").resolve(name).toFile().createNewFile()
    }

    /**
     * The GitOps worktrees under the worktrees' root, and those its main checkout still lists; S4.25 T4: and a smoke's worktree
     * of the toy, on disk or listed by the toy's main checkout.
     */
    fun left(): List<String> = office.worktrees.toFile().list().orEmpty().filter { it.startsWith("olymp-") || it.endsWith("-smoke") } +
        git(office.olymp!!, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1) +
        git(office.toy, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") && it.endsWith("-smoke") }

    fun delivered(message: Message): Boolean = s.lines().any { it is Delivered && it.id == message.id.value }

    private fun judgement(message: Message): JsonObject? =
        s.lines().map { it.json }.lastOrNull { it.text("id") == message.id.value && it.text("event") in setOf("delivered", "refused") }

    private fun outcome(message: Message): String = judgement(message)?.text("event") ?: "none"

    override fun close() = s.close()

    private companion object {
        val TAIL = setOf("released", "deployed")
        val TOLD = setOf("T-42", "T-71", "T-73", "T-101", "T-102", "T-103")
    }
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
