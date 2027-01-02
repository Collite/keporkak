package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * For the next developer: the walks EngineJudgesSpec names are every walk that needs no robot — a new one is added there.
 * `seat-deaths-paused` lets the robot hear both deaths since S3.6 (T4): `just hero` plays it through the mailroom instead.
 */
class WalksCoveredSpec : StringSpec({
    "the walks the engine is compared on are every walk that needs no robot" {
        // S3.4: the two walks of D-118 that retire a seat by a message of the pool's, with no robot's rule fired. S4.8: three
        // of its walks — a retired seat not reported gone, eleven requests in a day, Bora's word four times in a stage. S4.13:
        // two — a failed push at an exit sent again, a retired seat's name refused. S4.14: two — a conflict that goes to the
        // Principal, a settled push told to the TeamLead. S4.12: one — a Retro note does not block a triage.
        // S4.15: one — the Reaper sends the attack plan. S4.17: one — a stage of the current wave without a list is told.
        // S4.21: one — an exit's tail that fails before the push tells the TeamLead.
        // S4.23: three — a failing qa-report, a second [QA] item, a live stage with a fix round verified again.
        // S4.2: three — a roll that fails is told and rolled once more, one that fails twice is reverted with nothing rolled, a
        // revert that fails reaches the TeamLead. S4.25: three — a released stage tells the TeamLead, a roll and a revert tell QA,
        // Bora's ruling on a failed revert reaches QA (T-103). S4.26: four — an exited stage keeps its run (T-104), a run not
        // kept and a daemon not built are told (T-105, T-107), the office swaps to its new daemon (T-106, T-108), a swap that
        // did not happen reaches Bora (T-109 to T-112). S4.27: the fifth, an install no longer owed, is taken out with its rule.
        // D-311, by hand: one — a stage stopped in its fix round gets a second full review, and its second verdict.
        // S4.5: three — a pin touched unannounced is not merged (T-35), the adapter's stage merged after its conformance
        // (T-113, T-114), a failing handshake blocks the pin (T-115).
        // S4.34: two — a build beside work in flight keeps its swap (T-106), another effort's exit asks the kept swap (T-45, T-108).
        // S5.6's two swap walks expect `held`, which this list reads as a robot's: TheSwapWaitsInTheRulesSpec compares them.
        // S5.17: six — a seat is asked for only after the approval, a seat whose start failed is told to the TeamLead, and T4's four:
        // a passed stage takes master in and is merged, twice and then asks Bora, a merge of master that changed more, a retired reviewer.
        // S5.5: three — a stage's fix rounds and its stops, a day's status reports: each a budget of the first set beside its cap.
        // S5.11: two — a component run asks the office for the tests with containers (T-118 to T-120), a merge waits for the office's
        // gate on a code repository (T-121, the guard of merge).
        // S5.7: two — a tell of the Admin's answered by its seat; the Admin speaks for the TeamLead.
        // S5.8: six — a stop, a status report and a fix round topped up by the Admin, each in Bora's column and in the careful one.
        // S6.6: one — a stage merged by the Admin's hand is recorded and exits (T-127, the guard of ruling).
        // S5.9 T3: four — a hand-over opens the phase, waits for the phase before to exit, and is refused sent by a seat, spoken for a
        // role or unsigned. T4: three — a move said without --now waits for the next hand-over and is in force from it; a position the
        // hand-over sets is the phase's own. T7, T9: two — a re-plan of a phase handed over is pushed and told, the Admin's completed
        // records a stage as done; a re-plan waits for a hand-over. T10: one — a changed done sentence stands until midnight.
        // T11: two — a phase handed over exits by the Principal's request, one never handed over by the TeamLead's. T12: one — a testing stage.
        // KP S5.10: one — a stage merged by the Admin's word is recorded and exits (ADMIN_MERGE-01, ADMIN_MERGE-03).
        // KP S5.9, the Admin's word on SC-10: two — a digest item's reverse delivered in a phase never handed over, a changed done
        // sentence's reverse refused in a phase neither handed over nor stopped (PRESENCE-08).
        walksThatNeedNoRobot().toSet() shouldBe setOf("a-conflict-outside-the-offices-files-goes-to-the-principal", "a-settled-push-is-told-to-the-teamlead",
            "a-stages-fix-rounds-are-a-budget-that-agrees-with-its-cap", "a-days-status-reports-turn-at-the-companys-midnight",
            "a-stages-stops-are-a-budget-that-agrees-with-its-cap", "a-component-run-asks-the-office-for-the-tests-with-containers",
            "a-merge-waits-for-the-offices-gate-on-a-code-repository",
            "a-topped-up-stop-in-boras-column", "a-topped-up-stop-in-the-careful-column", "a-topped-up-status-report-in-boras-column",
            "a-topped-up-status-report-in-the-careful-column", "a-topped-up-fix-round-in-boras-column", "a-topped-up-fix-round-in-the-careful-column",
            "a-failing-qa-report-is-taken-and-the-candidate-is-asked-again", "a-second-qa-item-is-reported", "a-live-stage-with-a-fix-round-is-verified-again",
            "a-roll-that-fails-is-told-and-rolled-once-more", "a-roll-that-fails-twice-is-reverted-with-nothing-rolled", "a-revert-that-fails-reaches-the-teamlead",
            "a-released-stage-tells-the-teamlead", "a-roll-and-a-revert-tell-qa", "boras-ruling-on-a-failed-revert-reaches-qa",
            "an-exited-stage-keeps-its-run", "a-run-that-is-not-kept-and-a-daemon-that-is-not-built-are-told", "the-office-swaps-to-its-new-daemon",
            "a-swap-that-did-not-happen-reaches-bora", "a-stage-stopped-in-its-fix-round-gets-a-second-full-review",
            "a-retro-note-does-not-block-a-triage",
            "a-stage-that-touches-a-pin-it-did-not-announce-is-not-merged", "a-stage-that-moves-the-adapter-is-merged-after-its-conformance",
            "a-failing-handshake-blocks-the-pin",
            "a-build-beside-work-in-flight-keeps-its-swap", "another-efforts-exit-builds-nothing-and-asks-the-kept-swap",
            "a-push-fails-at-the-exit-and-the-exit-is-sent-again", "an-exits-tail-fails-before-the-push-and-the-teamlead-is-told", "a-re-seated-seat-in-its-stage-is-not-retired",
            "a-retired-seats-name-is-not-asked-for-again", "a-retired-seat-is-not-reported-gone", "a-seat-is-asked-for-only-after-the-approval",
            "a-seat-whose-start-failed-is-told-to-the-teamlead", "a-passed-stage-takes-master-in-and-is-merged",
            "a-stage-takes-master-in-twice-and-then-asks-bora", "a-merge-of-master-that-changed-more-goes-to-a-fix-round",
            "a-passed-stage-whose-reviewer-retired-gets-one-to-confirm-master",
            "a-stage-merged-by-the-admins-hand-is-recorded-and-exits", "a-stage-merged-by-the-admins-word-is-recorded-and-exits",
            "a-hand-over-opens-the-phase", "a-hand-over-waits-for-the-phase-before-to-exit", "a-hand-over-sent-by-a-seat-is-refused",
            "a-hand-over-spoken-for-a-role-or-unsigned-is-refused", "a-move-said-without-now-waits-for-the-next-hand-over",
            "a-move-said-without-now-is-in-force-from-the-hand-over", "a-position-the-hand-over-sets-is-the-phases-own",
            "a-re-plan-of-a-phase-handed-over-is-pushed-and-told", "a-re-plan-waits-for-a-hand-over",
            "a-changed-done-sentence-stands-until-midnight",
            "a-phase-handed-over-exits-by-the-principals-request", "a-phase-never-handed-over-keeps-the-teamleads-exit",
            "a-testing-stage-has-no-cap-of-tasks-and-is-paid-from-the-reserve",
            "a-digest-item-reverse-is-delivered-in-a-phase-never-handed-over", "a-done-changed-reverse-is-refused-in-a-phase-neither-handed-over-nor-stopped",
            "a-seat-that-never-worked-is-retired", "a-teamlead-asks-eleven-times-in-a-day", "approval-create-failure", "body-lines-cap",
            "bora-answers-a-seat-four-times-in-a-stage", "a-tell-of-the-admins-is-answered-by-its-seat", "the-admin-speaks-for-the-teamlead", "the-reaper-sends-the-attack-plan", "a-stage-of-the-current-wave-without-a-list-is-told", "H-3", "H-3-rollback", "no-roll-live-D-42", "reserved-model")
    }
})
