package kp.driver.home

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.driver.ok
import kp.model.SeatId
import java.nio.file.Path

/**
 * KP/P4/S4.5 T3, the driver's half — a pin stage's coder (contracts.md §10, §7 "For S4.5", Amendment 118): a home built
 * for one is compiled without `pin-files`, and the hook and the answerer let it write a pin file of the profile; built for
 * any other, the same write of the same file is refused by `pin-files`. Every other word of the persona stands. Who is a
 * pin stage's coder is the daemon's to say, from the stage's list (`kp-daemon`'s `APinStagesCoderOnTheOfficeSpec`).
 */
class APinStagesCoderSpec : StringSpec({
    "the same pin file: written by a pin stage's coder, refused by pin-files to a coder of any other stage — by the hook and by the answerer — and every other word stands" {
        Sources().use { sources ->
            fun home(seat: String, pinStage: Boolean): Path =
                ConfigHomes(sources.root, sources.seats).build(SeatId(seat), "coder", "keporkak", sources.places, MASTER_DEFAULTS, pinStage).ok().path
            val pins = home("coder-1", pinStage = true)
            val others = home("coder-2", pinStage = false)

            for (file in listOf("pool/roster.yaml", "office/adapter/package-lock.json", ".github/workflows/check.yml")) {
                val written = write(sources.places.worktree.resolve(file).toString())
                "${Hooks.deny(pins, written)} · ${sources.answer("coder-1", written)}" shouldBe "allow · allow"
                "${Hooks.deny(others, written)} · ${sources.answer("coder-2", written)}" shouldBe "deny pin-files · deny pin-files"
            }
            Hooks.deny(pins, bash("git push origin master")) shouldBe "deny push-master"
            Hooks.deny(pins, write("/etc/passwd")) shouldBe "deny outside-worktree"
        }
    }
})
