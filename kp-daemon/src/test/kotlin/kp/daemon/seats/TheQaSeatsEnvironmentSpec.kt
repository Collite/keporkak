package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.daemon.AsSeat
import kp.daemon.InForceRules
import kp.daemon.RuleFiles
import kp.daemon.checkout
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines

/**
 * KP/P4/S4.1 T1 — a QA seat's environment (contracts.md §9, §2.2 "For S4.1", Amendment 85; D-207, D-208). The seam:
 * [SeatEnvironment.forRole], as `Seats.open` and `just as-seat` build a seat's environment, on the pool of the checkout —
 * dsk names `qa.kubeconfig` and one live target. A seat of the role `qa` is given the kubeconfig's path as `KUBECONFIG`, the
 * office's one live target as `KP_LIVE_TARGET`, and Keporkak's `tools/` — where `kp-qa` is — on its path; every other seat
 * none of them, whatever its agent's environment carries. No file is read: the path is handed over, never the file.
 */
class TheQaSeatsEnvironmentSpec : StringSpec({
    val pool = InForceRules.of(RuleFiles(checkout).read()).first!!.ruleSet.pool
    val base = mapOf("PATH" to "/node/bin:/usr/bin:/bin", "HOME" to HOME, "LANG" to "C.UTF-8")

    "a seat of the role qa on dsk is started with KUBECONFIG as the pool names it, the office's live target, and kp-qa on its path" {
        val home = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "qa-home-")
        val environment = SeatEnvironment.forRole(base, home, "qa", pool, "dsk", checkout)
        environment["KUBECONFIG"] shouldBe "$HOME/.config/keporkak/secrets/kube/live.yaml"
        environment["KP_LIVE_TARGET"] shouldBe "bp-dsk"
        environment.getValue("PATH") shouldBe "$home/bin:$checkout/tools:$HOME/.local/share/mise/shims:/node/bin:/usr/bin:/bin"
        checkout.resolve("tools/kp-qa").isRegularFile() shouldBe true
    }

    "a coder, a reviewer and each other role a persona declares is started without them, whatever its agent's environment carries" {
        val carried = base + mapOf("KUBECONFIG" to "/somewhere/kube.yaml", "KP_LIVE_TARGET" to "bp-dsk")
        val roles = checkout.resolve("agents").listDirectoryEntries().filter { it.resolve("AGENT.md").isRegularFile() }.map { it.name }.filter { it != "qa" }
        roles.toSet().containsAll(listOf("coder", "reviewer", "pool", "teamlead", "principal")) shouldBe true
        roles.forEach { role ->
            val home = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "$role-home-")
            val environment = SeatEnvironment.forRole(carried, home, role, pool, "dsk", checkout)
            listOf("KUBECONFIG", "KP_LIVE_TARGET").filter { it in environment }.shouldBeEmpty()
            environment.getValue("PATH").split(':').filter { it.endsWith("/tools") }.shouldBeEmpty()
        }
    }

    "an office that names no kubeconfig gives none; one with two live targets gives the kubeconfig and no KP_LIVE_TARGET" {
        val home = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "qa-home-")
        val dsk = pool.offices.getValue("dsk")
        val none = pool.copy(offices = pool.offices + ("dsk" to dsk.copy(qaKubeconfig = null)))
        SeatEnvironment.forRole(base, home, "qa", none, "dsk", checkout).keys.filter { it == "KUBECONFIG" }.shouldBeEmpty()
        val two = pool.copy(offices = pool.offices + ("dsk" to dsk.copy(liveTargets = listOf("bp-dsk", "bp-two"))))
        val environment = SeatEnvironment.forRole(base, home, "qa", two, "dsk", checkout)
        environment["KUBECONFIG"] shouldBe "$HOME/.config/keporkak/secrets/kube/live.yaml"
        environment.keys.filter { it == "KP_LIVE_TARGET" }.shouldBeEmpty()
    }

    // [`just as-seat qa -- <command>` → AsSeat.run · the same environment]
    "`just as-seat qa` gives the same: KUBECONFIG, KP_LIVE_TARGET and kp-qa found on the seat's path; `just as-seat coder` none of them" {
        val folder = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "as-seat-qa-")
        fun ran(role: String): Map<String, String> {
            val written = folder.resolve("$role.env")
            AsSeat.run(checkout, "dsk", role, folder, listOf("sh", "-c", "env > '$written'; command -v kp-qa >> '$written'; exit 0")) { } shouldBe 0
            return written.readLines().associate { if ('=' in it) it.substringBefore('=') to it.substringAfter('=') else "found" to it }
        }
        val qa = ran("qa")
        qa["KUBECONFIG"] shouldBe "$HOME/.config/keporkak/secrets/kube/live.yaml"
        qa["KP_LIVE_TARGET"] shouldBe "bp-dsk"
        qa["found"] shouldBe "$checkout/tools/kp-qa"
        val coder = ran("coder")
        listOf("KUBECONFIG", "KP_LIVE_TARGET", "found").filter { it in coder }.shouldBeEmpty()
    }
}) {
    private companion object {
        /** The office user's home: what `~/` names in pool/offices.yaml (contracts.md §9). */
        val HOME: String = System.getProperty("user.home")
    }
}
