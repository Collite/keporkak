package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kp.daemon.seats.IdentityOffice
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * KP/P4/S4.11 T1 — the suite run with a seat's `PATH` (S4.9's run, finding 3). `AfterTheThirdWaveSpec`'s `gh` case runs
 * the office's `gh` by its full path, as a seat that skips its home's would: on master, the first `gh` on the caller's
 * path — in a seat, its own wrapper (`seat/gh`), which asks the daemon for a token and so is logged in. The office's
 * `gh` is the first on the path that is no seat's wrapper ([officeGh]), and the seat's run is given none of the caller's
 * `GH_CONFIG_DIR` and `GH_TOKEN`: a caller that has both — a JVM started here with values of the spec's — runs the gh
 * case's seat ([SeatsEnvironmentProbe]), and neither value reaches it (review-047, B1).
 */
class TheOfficesGhSpec : StringSpec({
    "with a seat's bin first on the path and a seat's GH_CONFIG_DIR and GH_TOKEN set, the office's gh is the first gh on the path that is no seat's wrapper" {
        val folder = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "office-gh-")
        val seatBin = folder.resolve("seats/coder-3/bin").createDirectories()
        checkout.resolve("seat/gh").copyTo(seatBin.resolve("gh")).toFile().setExecutable(true)
        val officeBin = folder.resolve("office-bin").createDirectories()
        officeBin.resolve("gh").apply { writeText("#!/bin/sh\necho the office's gh\n"); toFile().setExecutable(true) }
        val seat = mapOf("PATH" to "$seatBin:$officeBin:/usr/bin:/bin", "GH_CONFIG_DIR" to folder.resolve("seats/coder-3/gh").toString(), "GH_TOKEN" to "ghs_a-seats-token")

        officeGh(seat) shouldBe officeBin.resolve("gh").toString()
        officeGh(mapOf("PATH" to "$seatBin:$seatBin")) shouldBe null
    }

    "the gh case's seat, run by a caller whose GH_CONFIG_DIR and GH_TOKEN are set, is given neither: its environment holds none of the caller's values" {
        val process = ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Dkp.root=$checkout", "-cp", System.getProperty("java.class.path"),
            SeatsEnvironmentProbe::class.java.name,
        ).redirectErrorStream(false).apply { environment() += mapOf("GH_TOKEN" to CALLERS_TOKEN, "GH_CONFIG_DIR" to CALLERS_CONFIG) }.start()
        val out = process.inputStream.bufferedReader().readText()
        val err = process.errorStream.bufferedReader().readText()
        check(process.waitFor(120, TimeUnit.SECONDS)) { "the probe did not end in 120s" }
        process.exitValue() shouldBe 0
        val lines = out.lines()

        // The caller had both: what the seat's run is built from holds them.
        lines shouldContain "caller GH_TOKEN=$CALLERS_TOKEN"
        lines shouldContain "caller GH_CONFIG_DIR=$CALLERS_CONFIG"
        val seat = lines.filter { it.startsWith("seat ") }.map { it.removePrefix("seat ") }
        check(seat.any { it.startsWith("PATH=") }) { "the probe printed no seat environment: $out$err" }
        seat.filter { CALLERS_TOKEN in it || CALLERS_CONFIG in it }.shouldBeEmpty()
    }
})

/** The caller's values, the spec's own: no real token, no real configuration. */
private const val CALLERS_TOKEN = "ghs_the-callers-token-not-a-seats"
private const val CALLERS_CONFIG = "/nonexistent/the-callers-gh-config"

/**
 * Run in a JVM of its own by [TheOfficesGhSpec], with the caller's `GH_TOKEN` and `GH_CONFIG_DIR` set: what that JVM's
 * environment holds of them (`caller …`), then the environment of the `gh` case's seat, as `AfterTheThirdWaveSpec` builds
 * it ([IdentityOffice]), one variable a line (`seat …`).
 */
object SeatsEnvironmentProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        listOf("GH_TOKEN", "GH_CONFIG_DIR").forEach { name -> System.getenv(name)?.let { println("caller $name=$it") } }
        IdentityOffice().use { office ->
            val coder = office.seat("coder-1", "coder", kp.facts.TOY_STAGE)
            coder.run("/usr/bin/env").out.lines().filter { it.isNotEmpty() }.forEach { println("seat $it") }
        }
        System.out.flush()
        kotlin.system.exitProcess(0)
    }
}
