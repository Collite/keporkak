package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Message
import kp.model.Op
import kp.model.Transition
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.24 T4 — the tail on the fixture office, a stage that rolls (D-258; `T-40` to `T-43`, `T-46`; contracts.md §7 "For
 * S4.24", Amendment 97). Until now the daemon answered `release.build` and `tag.create` with "no performer … yet". The seam
 * is S3.5's fixture office started as the service starts ([Serviced]) — the real mailroom, facts and operations, S2.1's fake
 * agent as every seat, S4.0's standing seats — its toy's list rolling `toy-image` ([FixtureOffice] with `rolls`): the
 * office's `seat_path` names the toy's faked recipe, a `just` whose `release` builds as the case plans, and the fixture's
 * GitHub keeps the toy's tags. The fake TeamLead sends `release` on `T-36`'s nudge, and again when the spec says so. Each
 * case is a stage of its own: `release` may be sent twice a stage. No case reaches GitHub or a cluster.
 */
class AReleaseIsBuiltAndTaggedSpec : StringSpec({
    // [T-40 · T-41 · T-42 · release.build · tag.create]
    "merge, then release: built once at the merge's commit in a release worktree, tagged once there as kp-merger — the stage is released, and no release worktree is left".config(timeout = 10.minutes) {
        Released(releases = 1).use { r ->
            r.s.until("the stage released", seconds = 400) { r.s.fold().stage(CARRIED) == "released" }

            r.ops() shouldBe listOf("release.build requested", "release.build ok", "tag.create requested", "tag.create ok")
            val merge = r.office.github.merged()!!.first
            r.builds().map { it.drop(1) } shouldBe listOf(listOf(merge, "-", r.office.worktrees.toRealPath().resolve("kp-toy-toy-p0-s0.2-release").toString(), "0"))
            r.office.github.tags() shouldBe listOf("v0.2.0 $merge")
            r.office.github.requests.filter { it.method == "POST" && it.target.endsWith("/git/refs") }.map { it.app } shouldBe listOf("kp-merger")
            r.s.transitions() shouldBe listOf("T-40 merged→merged", "T-41 merged→merged", "T-42 merged→released")
            r.releaseWorktrees().shouldBeEmpty()
            r.s.refusedByTheirRenders().shouldBeEmpty()
        }
    }

    // [T-43 · T-40 again · T-42]
    "the build fails once: the stage stays merged; a second release builds again and tags".config(timeout = 10.minutes) {
        Released(releases = 2, outcomes = "fail\nv0.2.0\n").use { r ->
            r.s.until("the first build failed", seconds = 400) { r.ops().any { it.startsWith("release.build failed") } }
            r.s.fold().stage(CARRIED) shouldBe "merged"
            r.releaseWorktrees().shouldBeEmpty()
            r.again(2)
            r.s.until("the stage released", seconds = 300) { r.s.fold().stage(CARRIED) == "released" }

            r.ops().map { it.substringBefore(" just release") } shouldBe listOf("release.build requested", "release.build failed", "release.build requested", "release.build ok", "tag.create requested", "tag.create ok")
            r.failure("release.build") shouldContain "the toy's image did not build"
            r.builds().size shouldBe 2
            r.office.github.tags() shouldBe listOf("v0.2.0 ${r.office.github.merged()!!.first}")
            r.releaseWorktrees().shouldBeEmpty()
        }
    }

    // [T-43 · T-46 · release: max_fires 2]
    "the build fails twice: the stage ends tail_failed, nothing is tagged, and a third release is refused by the kind".config(timeout = 10.minutes) {
        Released(releases = 3, outcomes = "fail\nfail\n").use { r ->
            r.s.until("the first build failed", seconds = 400) { r.ops().count { it.startsWith("release.build failed") } == 1 }
            r.again(2)
            r.s.until("the stage tail_failed", seconds = 300) { r.s.fold().stage(CARRIED) == "tail_failed" }
            r.again(3)
            r.s.until("the third release judged", seconds = 300) { r.s.releases().size == 3 && r.s.outcome(r.s.releases()[2]) != "none" }

            r.s.releases().map { r.s.outcome(it) } shouldBe listOf("delivered", "delivered", "refused")
            r.s.refusedBy(r.s.releases()[2]) shouldStartWith "release: max_fires: 2"
            r.ops().filter { it.startsWith("tag.create") }.shouldBeEmpty()
            r.builds().size shouldBe 2
            r.office.github.tags().shouldBeEmpty()
            r.s.transitions() shouldBe listOf("T-40 merged→merged", "T-43 merged→merged", "T-40 merged→merged", "T-46 merged→tail_failed")
            r.releaseWorktrees().shouldBeEmpty()
        }
    }

    // [T-43 on tag.create · T-40 · T-41 · T-42: the same tag at the same commit is ok]
    "the tag fails after a good build: the second release builds again, and the same tag at the same commit is ok".config(timeout = 10.minutes) {
        Released(releases = 2) { it.github.tagsToFail = 1 }.use { r ->
            r.s.until("the tag failed", seconds = 400) { r.ops().any { it.startsWith("tag.create failed") } }
            r.s.fold().stage(CARRIED) shouldBe "merged"
            r.failure("tag.create") shouldContain "GitHub answered 502"
            r.again(2)
            r.s.until("the stage released", seconds = 300) { r.s.fold().stage(CARRIED) == "released" }

            r.ops().map { it.substringBefore(" GitHub") } shouldBe listOf("release.build requested", "release.build ok", "tag.create requested", "tag.create failed",
                "release.build requested", "release.build ok", "tag.create requested", "tag.create ok")
            r.builds().size shouldBe 2
            val merge = r.office.github.merged()!!.first
            r.office.github.tags() shouldBe listOf("v0.2.0 $merge")
            r.office.github.requests.count { it.method == "POST" && it.target.endsWith("/git/refs") } shouldBe 1
            r.releaseWorktrees().shouldBeEmpty()
        }
    }

    // [the release kind's requirement stage.rolls ≠ none]
    "a release for a stage with rolls: none is refused, as today, and nothing is built".config(timeout = 10.minutes) {
        Released(releases = 1, rolls = null).use { r ->
            r.s.until("the release judged", seconds = 400) { r.s.releases().isNotEmpty() && r.s.outcome(r.s.releases()[0]) != "none" }

            r.s.outcome(r.s.releases()[0]) shouldBe "refused"
            r.s.refusedBy(r.s.releases()[0]) shouldBe "release: stage.rolls"
            r.ops().shouldBeEmpty()
            r.s.fold().stage(CARRIED) shouldBe "merged"
        }
    }
})

/**
 * One case's office and service: the fixture office with four standing seats, its toy's list rolling `toy-image` unless
 * [rolls] is null, the faked recipe's builds ending as [outcomes] say; the fake TeamLead [releases] that many times; [setUp]
 * before the start.
 */
private class Released(releases: Int, outcomes: String = "", rolls: String? = "toy-image", setUp: (FixtureOffice) -> Unit = {}) : AutoCloseable {
    val office = FixtureOffice(standing = true, rolls = rolls).also(setUp)
    private val markers: Path = office.folder.resolve("markers").createDirectories()
    val s = Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, releases = releases)))

    init {
        office.release.resolve(RELEASE_OUTCOMES).writeText(outcomes)
        s.start()
    }

    /** The release's and the tag's operations, in order, each `<op> <phase>` and a failure's reason. */
    fun ops(): List<String> = s.lines().filterIsInstance<Op>().filter { it.op in setOf("release.build", "tag.create") }
        .map { listOfNotNull(it.op, it.phase, it.reason).joinToString(" ") }

    /** The reason of [operation]'s first failure. */
    fun failure(operation: String): String = s.lines().filterIsInstance<Op>().first { it.op == operation && it.phase == "failed" }.reason!!

    /** Each build the faked recipe kept: its number, the commit, its branch (`-`: none), its folder and how many variables named a token. */
    fun builds(): List<List<String>> = office.release.resolve(RELEASE_BUILDS).takeIf { it.exists() }?.readLines().orEmpty().map { it.split(' ') }

    /** The spec says the TeamLead may send its [n]-th release. */
    fun again(n: Int) {
        markers.resolve("teamlead-1").resolve(FakeScripts.releaseAgain(n)).toFile().createNewFile()
    }

    /** The release worktrees under the worktrees' root, and those the toy's main checkout still lists. */
    fun releaseWorktrees(): List<String> = (office.worktrees.toFile().list().orEmpty().filter { it.endsWith("-release") } +
        kp.ops.git(office.toy, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") && it.endsWith("-release") })

    /** The service stopped; it closes the office. */
    override fun close() = s.close()
}

/** The `release`s teamlead-1 sent, in order. */
private fun Serviced.releases(): List<Message> = messages().filter { it.kind == "release" && it.by == "seat:teamlead-1" }

/** The stage's transitions after `merged`, each `<rule> <from>→<to>`. */
private fun Serviced.transitions(): List<String> = lines().filterIsInstance<Transition>()
    .filter { it.machine == "stage" && (it.from == "merged" || it.to == "released") }.map { "${it.rule} ${it.from}→${it.to}" }

/** The record that judged [message]: the last of its `delivered` or `refused`, or null yet. */
private fun Serviced.judgement(message: Message): JsonObject? =
    lines().map { it.json }.lastOrNull { it.text("id") == message.id.value && it.text("event") in setOf("delivered", "refused") }

/** What became of [message]: `delivered`, `refused`, or `none` yet. */
private fun Serviced.outcome(message: Message): String = judgement(message)?.text("event") ?: "none"

/** The rule that refused [message] and the fact or counter its failed requirement names — or, a cap, its words. */
private fun Serviced.refusedBy(message: Message): String {
    val judged = judgement(message) ?: return "not judged"
    val failed = judged["failed"] as? JsonObject
    val named = failed?.let { it.text("fact") ?: it.text("counter") ?: "$it" } ?: judged.text("requirement")
    return "${judged.text("rule")}: $named"
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
