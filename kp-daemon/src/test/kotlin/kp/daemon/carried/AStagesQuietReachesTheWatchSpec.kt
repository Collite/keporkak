package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Fact
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.17 T6 — what S4.16 left of #98's item 2 (review-048): the service's wiring of `stage.quiet_for`. S4.16's
 * AStagesQuietIsWhatItsSeatsWroteSpec drives the daemon's real seats, not the service that hands their reading to the watch
 * (`Service`: `quiet = { stage -> driving?.quiet(stage) }`). The seam: S3.5's fixture office started as the service starts
 * ([Serviced]) — the real watch, seats and driver, S2.1's fake agent as every seat — with the toy's coder done after its turn on
 * the assign — it sends `started` and nothing more — and the service's clock moved on.
 */
class AStagesQuietReachesTheWatchSpec : StringSpec({
    "the coder sends started and nothing more, its turn ended; the clock passes: the watch reports the stage's quiet as the seats read it — ten minutes, read by the seats' StageQuiet (#98 item 2)".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, step = null))).use { s ->
            s.start()
            s.until("the coder started and its turn ended", seconds = 300) { s.messages().any { it.kind == "started" } && s.running!!.seated.seats.idle("coder-1") }
            s.until("the stage's quiet reported past zero", seconds = 120) {
                s.clock.pass(Duration.ofSeconds(30))
                s.quiets().any { (value, _) -> value != "0s" }
            }

            val (value, evidence) = s.quiets().first { (value, _) -> value != "0s" }
            // Reported once it has reached ten minutes (Reports' sameTen), written to the second.
            kp.rules.duration(value!!)!!.inWholeMinutes shouldBe 10
            evidence shouldEndWith "; no ticket for Bora and no operation of it in flight"
        }
    }
})

/** Each `stage.quiet_for` the service reported for the toy's stage, in order: its value and its evidence. */
private fun Serviced.quiets(): List<Pair<String?, String?>> = lines().filterIsInstance<Fact>()
    .filter { it.fact == "stage.quiet_for" && it.stage == CARRIED }.map { (it.value as? JsonPrimitive)?.contentOrNull to it.evidence }
