package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.26 T5 — `office.swap`'s performer (contracts.md §7, Amendment 104): it waits, up to its hour, for nothing to hold it;
 * then it leaves the helper its request in `<data home>/keporkak/swap/`, the result of a swap before removed, and queues the
 * second unit's start with `systemctl --user start --no-block keporkak-swap.service`. The seam is `kp-ops`' performer on a data
 * home of the spec's, a `systemctl` of the spec's first on the path — the machine's is never reached — and a clock the spec
 * moves: no case waits for the hour.
 */
class OfficeSwapSpec : FreeSpec({
    "with nothing holding it, the request is left for the helper, a swap's result before removed, and the second unit started with --no-block: ok(sha)" {
        val swapping = Swapping(tempdir().toPath())
        swapping.swap.folder.createDirectories()
        swapping.swap.last.writeText("{\"to\":\"old\",\"ok\":true}\n")

        swapping.perform { null } shouldBe Performed.Ok(mapOf("sha" to swapping.to))
        swapping.calls() shouldBe "--user start --no-block keporkak-swap.service\n"
        swapping.swap.last.exists() shouldBe false
        val request = Json.parseToJsonElement(swapping.swap.request.readText()).jsonObject
        listOf("stage", "cause", "checkout", "to", "launcher", "from").associateWith { request.getValue(it).jsonPrimitive.content } shouldBe mapOf(
            "stage" to "KP/P4/S4.26", "cause" to "m-dsk-000001", "checkout" to swapping.swap.checkout.toString(), "to" to swapping.to,
            "launcher" to swapping.swap.launcher.toString(), "from" to swapping.from,
        )
        swapping.slept shouldBe emptyList()
    }

    "a swap held back waits, asking again each poll, and goes on once nothing holds it" {
        val swapping = Swapping(tempdir().toPath())
        val answers = ArrayDeque(listOf("worktree.create for m-1 in flight", "KP/P4/S4.27 in building", null))
        swapping.perform { answers.removeFirst() } shouldBe Performed.Ok(mapOf("sha" to swapping.to))
        swapping.slept shouldBe listOf(Duration.ofSeconds(30), Duration.ofSeconds(30))
        swapping.calls() shouldBe "--user start --no-block keporkak-swap.service\n"
    }

    "held past its wait, it fails saying what held it last; no request is left and no unit started" {
        val swapping = Swapping(tempdir().toPath())
        val failed = swapping.perform { "KP/P4/S4.27 in paused" } as Performed.Failed
        failed.reason shouldBe "held back past PT1H by KP/P4/S4.27 in paused — nothing was swapped"
        swapping.slept.fold(Duration.ZERO, Duration::plus) shouldBe Duration.ofHours(1)
        swapping.swap.request.exists() shouldBe false
        swapping.calls() shouldBe ""
    }

    "no launcher kept for the commit, or a systemctl that fails: failed, the request removed" {
        val gone = Swapping(tempdir().toPath(), launcher = false)
        (gone.perform { null } as Performed.Failed).reason shouldStartWith "no launcher of ${gone.to} is kept at ${gone.swap.launcher}"
        gone.calls() shouldBe ""

        val refused = Swapping(tempdir().toPath(), systemctl = "echo 'Unit keporkak-swap.service not found.' >&2\nexit 5")
        val failed = refused.perform { null } as Performed.Failed
        failed.reason shouldContain "start --no-block keporkak-swap.service exited 5: Unit keporkak-swap.service not found. — nothing was swapped"
        refused.swap.request.exists() shouldBe false
    }
})

/** A swap on [base]: a data home, a checkout's path, a kept launcher unless not [launcher], and a `systemctl` of the spec's. */
private class Swapping(base: Path, launcher: Boolean = true, systemctl: String = "exit 0") {
    val to = "a".repeat(40)
    val from = "b".repeat(40)
    private val bin = base.resolve("bin").createDirectories()
    private val home = base.resolve("home").createDirectories()
    private val keporkak = base.resolve("data/keporkak")
    val swap = Swap("KP/P4/S4.26", "m-dsk-000001", base.resolve("checkout"), to, keporkak.resolve("next/$to"), from, keporkak.resolve("swap"))
    val slept = mutableListOf<Duration>()
    private var clock = Instant.parse("2026-12-14T12:00:00Z")

    init {
        if (launcher) swap.launcher.resolve("bin").createDirectories().resolve("kp-daemon").writeText("#!/bin/sh\n")
        bin.resolve("systemctl").apply {
            writeText("#!/bin/sh\necho \"\$@\" >> \"$home/systemctl-calls\"\n$systemctl\n")
            toFile().setExecutable(true)
        }
    }

    fun perform(held: () -> String?): Performed =
        OfficeSwap(mapOf("PATH" to "$bin:/usr/bin:/bin", "HOME" to home.toString()), sleep = { slept += it; clock = clock.plus(it) }, now = { clock })
            .perform(swap, held)

    fun calls(): String = home.resolve("systemctl-calls").let { if (it.exists()) it.readText() else "" }
}
