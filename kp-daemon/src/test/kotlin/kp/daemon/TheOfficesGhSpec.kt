package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.daemon.seats.GitOverHttps
import kp.daemon.seats.IdentityOffice
import java.nio.file.Files
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * KP/P4/S4.11 T1 — the suite run with a seat's `PATH` (S4.9's run, finding 3). `AfterTheThirdWaveSpec`'s `gh` case runs
 * the office's `gh` by its full path, as a seat that skips its home's would: on master, the first `gh` on the caller's
 * path — in a seat, its own wrapper (`seat/gh`), which asks the daemon for a token and so is logged in. The office's
 * `gh` is the first on the path that is no seat's wrapper ([officeGh]), and the seat's run is given none of the caller's
 * `GH_CONFIG_DIR` and `GH_TOKEN`.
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

    "the gh case's seat runs the office's gh with none of the caller's GH_CONFIG_DIR and GH_TOKEN" {
        GitOverHttps().use { github ->
            IdentityOffice().use { office ->
                val coder = office.seat("coder-1", "coder", kp.facts.TOY_STAGE)

                val env = coder.run("/usr/bin/env", network = github.network()).out.lines()

                env.filter { it.startsWith("GH_TOKEN=") }.shouldBeEmpty()
                listOfNotNull(System.getenv("GH_CONFIG_DIR")).filter { "GH_CONFIG_DIR=$it" in env }.shouldBeEmpty()
                (officeGh(System.getenv()) ?: "none") shouldContain "gh"
            }
        }
    }
})
