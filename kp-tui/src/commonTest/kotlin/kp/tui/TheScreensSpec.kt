package kp.tui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** The screens of the detailed design, §7 and §8: these frames, these keys, this drawing — pasted, never built. */
class TheScreensSpec : FunSpec({
    test("the first screen: the inbox, the open holds and the stages, one list with one cursor (§7.2)") {
        heard(FIRST_SCREEN, size = Size(120, 13)).signedIn().shows(
            """
            office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · signed in

            inbox · 2
            > #4127 · B · ruling-request · KP/P5/S5.9 · from principal
              m-0512 · status-report · KP/P5/S5.9 · from teamlead-1

            holds · 1
              reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04

            stages · 1
              KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100

            <enter> open   <d> what kp prints   <R> rule   <:> kind   </> narrow   <?> keys
            """,
        )
    }
})
