package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.daemon.OnTheOffice
import java.time.Duration

/**
 * S3.5 T1 — the walk's two bounds on the office (`Player`, `SeatsAtPlay`; contracts.md §12, Amendments 27, 46): silence past
 * the walk's `wait`, and the seats' usage past its `tokens`, each end the rehearsal as failed, naming the step, with the
 * stage left where the office's log has it — nothing is taken back. S3.16 T5 (Collite/keporkak#80, 6): each holds the one
 * state the log has when its bound is heard.
 */
class TheWalksBoundsSpec : StringSpec({
    "silence past the walk's wait ends it as failed, naming the step, with the stage left where the log has it" {
        // The coder, assigned, says nothing: its turn stays in flight. (S3.17: a coder whose turn ends without its step ends
        // the run at once — ASeatCanBuildSpec — so the silence the walk's wait bounds is a turn that does not end.)
        val held = """{"do": "hold", "until": "/nonexistent/kp-the-turn-never-ends"}"""
        Carried(coder = """{"turns": [[$held]], "loaded_turns": [[$held]]}""").use { carried ->
            val rehearsal = carried.start()
            val end = System.nanoTime() + 120_000_000_000
            while (rehearsal.playing?.awaiting != "coder-1") {
                check(System.nanoTime() < end && rehearsal.passed == null) { "the walk did not wait for coder-1:\n" + carried.said.joinToString("\n") }
                Thread.sleep(200)
            }
            carried.clock.pass(Duration.ofMinutes(60).plusSeconds(1))
            rehearsal.office.changes.signal()
            rehearsal.awaitPlayed(60_000) shouldBe true
            rehearsal.passed shouldBe false
            // The failure points at the record, beside the evidence (Amendment 38).
            carried.said.joinToString("\n") shouldContain Regex(Regex.escape("the walk stops here: walk first-carried-stage step 13 (started · coder-1 · started): coder-1 sent nothing in 60m — its transcript: " +
                "${carried.evidence}/first-carried-stage-") + "[0-9TZ]+/transcripts/coder-1.log")
            rehearsal.close()
            kp.engine.fold(OnTheOffice.lines(carried.office.project, FIXTURE_OFFICE)).stage(CARRIED) shouldBe "assigned"
        }
    }

    "usage past the walk's tokens ends it as failed, naming the step, with the stage left where the log has it" {
        // The coder's turn on its assign uses more than the walk's 2 000 000 alone, and sends nothing: the bound is heard at
        // that turn's end, while the walk waits for the coder's `started` — the stage is assigned, and the log says so (S3.16).
        val over = """{"do": "end", "usage": {"input": 2700000, "output": 300000, "total": 3000000}}"""
        Carried(coder = """{"turns": [[$over]], "loaded_turns": [[$over]]}""").use { carried ->
            carried.play() shouldBe false
            val told = carried.said.joinToString("\n")
            told shouldContain Regex(Regex.escape("the walk stops here: walk first-carried-stage step 13 (started · coder-1 · started): the seats have used ") +
                "[0-9]+ tokens, more than the walk's 2000000 \\(")
            told shouldContain "the last turn was coder-1's — its transcript: "
            kp.engine.fold(OnTheOffice.lines(carried.office.project, FIXTURE_OFFICE)).stage(CARRIED) shouldBe "assigned"
        }
    }
})
