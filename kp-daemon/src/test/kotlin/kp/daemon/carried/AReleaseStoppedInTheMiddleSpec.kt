package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kp.mailroom.Sender
import kp.model.Op
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.24 T5 — a stop in the middle of a release (contracts.md §4.4, §7 "For S4.24", Amendment 97). The seam is T4's:
 * the fixture office, its toy's list rolling, started as the service starts ([Serviced]); `just stop` and `just run` are
 * [Serviced.stop] and [Serviced.start] — the build's recipe, in a session of its own, outlives the stop, as it outlives a
 * killed daemon. A build is cut by a recipe that holds; a tag by the fixture's GitHub holding the request that makes it.
 * After the start the second `release` is the TeamLead's, sent in its name: the fake's turn died with the stop.
 */
class AReleaseStoppedInTheMiddleSpec : StringSpec({
    // [§4.4: requested, no result at a start → failed interrupted · T-43 · OfficeOperations.left · T-40 again]
    "a build cut by a stop is failed: interrupted at the start and not performed again; the journal says what it left; the second release removes it, builds and tags".config(timeout = 10.minutes) {
        Stopped(outcomes = "hold\nv0.2.0\n").use { r ->
            r.s.until("the first build holding", seconds = 400) { r.office.release.resolve(RELEASE_HOLDING).exists() }
            val cut = r.office.release.resolve(RELEASE_HOLDING).readText().trim().toLong()
            try {
                r.releaseWorktree.exists() shouldBe true
                r.s.stop()
                // S4.25 T7: the mailroom's journal at a start is the service's — read where every other line of it is.
                val before = r.s.said.size
                r.s.start()
                r.s.until("the build failed interrupted", seconds = 120) { "release.build failed interrupted" in r.ops() }
                val journal = r.s.said.drop(before).joinToString("\n")

                val asked = r.s.lines().filterIsInstance<Op>().first { it.op == "release.build" }.cause
                journal shouldContain "release.build for $asked was interrupted: ${r.releaseWorktree} is a release worktree an interrupted build left: the next build removes it before its own"
                r.ops() shouldBe listOf("release.build requested", "release.build failed interrupted")
                r.afterTheReseat()

                r.releaseAgain()
                r.s.until("the stage released", seconds = 300) { r.s.fold().stage(CARRIED) == "released" }
                r.ops() shouldBe listOf("release.build requested", "release.build failed interrupted", "release.build requested", "release.build ok", "tag.create requested", "tag.create ok")
                r.builds() shouldBe 2
                r.releaseWorktrees().shouldBeEmpty()
            } finally {
                ProcessHandle.of(cut).ifPresent { it.destroyForcibly() }
            }
        }
    }

    // [§4.4 for tag.create · T-43 · T-40, T-41: the tag GitHub made meanwhile is there at the merge's commit → ok]
    "a tag cut by a stop is failed: interrupted at the start and not asked again; the second release builds again and finds the tag GitHub made, at the merge's commit".config(timeout = 10.minutes) {
        val hold = java.util.concurrent.CountDownLatch(1)
        Stopped { it.github.tagHold = hold }.use { r ->
            try {
                r.office.github.tagAsked.await(400, TimeUnit.SECONDS) shouldBe true
                r.s.stop()
                r.s.start()
                r.s.until("the tag failed interrupted", seconds = 120) { "tag.create failed interrupted" in r.ops() }

                r.ops() shouldBe listOf("release.build requested", "release.build ok", "tag.create requested", "tag.create failed interrupted")
                r.afterTheReseat()
                hold.countDown()
                val merge = r.office.github.merged()!!.first
                r.s.until("the held request made the tag") { r.office.github.tags() == listOf("v0.2.0 $merge") }

                r.releaseAgain()
                r.s.until("the stage released", seconds = 300) { r.s.fold().stage(CARRIED) == "released" }
                r.ops().drop(4) shouldBe listOf("release.build requested", "release.build ok", "tag.create requested", "tag.create ok")
                r.office.github.requests.count { it.method == "POST" && it.target.endsWith("/git/refs") } shouldBe 1
                r.builds() shouldBe 2
                r.releaseWorktrees().shouldBeEmpty()
            } finally {
                hold.countDown()
            }
        }
    }
})

/** One case's office and service, as T4's: the toy's list rolling `toy-image`, its builds ending as [outcomes] say; [setUp] before the start. */
private class Stopped(outcomes: String = "", setUp: (FixtureOffice) -> Unit = {}) : AutoCloseable {
    val office = FixtureOffice(standing = true, rolls = "toy-image").also(setUp)
    private val markers: Path = office.folder.resolve("markers").createDirectories()
    val s = Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, releases = 1)))
    val releaseWorktree: Path = office.worktrees.resolve("kp-toy-toy-p0-s0.2-release")

    init {
        office.release.resolve(RELEASE_OUTCOMES).writeText(outcomes)
        s.start()
    }

    fun ops(): List<String> = s.lines().filterIsInstance<Op>().filter { it.op in setOf("release.build", "tag.create") }
        .map { listOfNotNull(it.op, it.phase, it.reason).joinToString(" ") }

    /**
     * The stop took the stage's seats with it: the stage is paused (`T-59`) until the pool's re-seat brings it back to
     * `merged` (`T-60`). Nothing was built or tagged meanwhile.
     */
    fun afterTheReseat() {
        s.until("the stage back at merged after its seats' re-seat", seconds = 300) { s.fold().stage(CARRIED) == "merged" }
    }

    fun builds(): Int = office.release.resolve(RELEASE_BUILDS).takeIf { it.exists() }?.readLines().orEmpty().size

    /** The TeamLead's second `release`, sent in its name on the running service. */
    fun releaseAgain() {
        s.running!!.office.submit(Sender.Seat("teamlead-1"), Json.parseToJsonElement("""{"kind": "release", "stage": "$CARRIED", "subject": "release again"}""") as JsonObject)
    }

    fun releaseWorktrees(): List<String> = (Files.list(office.worktrees).use { it.map { p -> p.fileName.toString() }.toList() }.filter { it.endsWith("-release") } +
        kp.ops.git(office.toy, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") && it.endsWith("-release") })

    override fun close() = s.close()
}
