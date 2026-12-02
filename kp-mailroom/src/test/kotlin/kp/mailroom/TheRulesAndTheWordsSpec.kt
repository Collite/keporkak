package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kp.model.Delivered
import kp.model.Expired
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.8 T1 — the rules and the words, as the mailroom carries them (D-141, D-150, D-151; contracts.md §2.2 "A stage
 * that has ended has no waits" — Amendment 57 — and "For S4.8" — Amendment 61). Bora reads these. The seam: kp-mailroom's
 * suite — the real mailroom and engine on a throwaway project, master's rules with S4.8's edits, the world faked
 * ([Office]); what is observed is the log the mailroom writes, the waits it fires and the seats it wakes.
 */
class TheRulesAndTheWordsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    // [rules.diff: session-request's replies · Engine.answers · the fold's waits]
    "a retire closes the request to remove a seat: POOL-8's retire answers it, and its wait does not run out" {
        val office = Office(walk = "H-2-prime", seed = "building", robots = true, seatStates = mapOf("coder-1" to "idle"))
        val remove = office.send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "subject": "remove coder-1", "args": {"action": "remove", "seat": "coder-1"}}""")

        office.clock.advance(31.minutes)
        office.mailroom.tick()

        val retire = office.readBack().sent("retire").single()
        office.readBack().records<Delivered>().single { it.id == retire.id.value }.answers shouldBe remove.id
        office.readBack().expired(remove.id) shouldBe emptyList()
    }

    // [Engine.answers without re: the one waiting message of its stage, whose kind lists the reply and whose addressee is the sender's role]
    "a review-bind and a verdict sent with no re close the waits they answer, and with two such waits open neither" {
        val office = Office(seed = "building")
        office.play(listOf("review-request", "review-bind", "verdict"), answering = false)

        val (request, bind, verdict) = listOf("review-request", "review-bind", "verdict").map { office.readBack().sent(it).single() }
        listOf(bind.re, verdict.re) shouldBe listOf(null, null)
        office.readBack().records<Delivered>().single { it.id == bind.id.value }.answers shouldBe request.id.value
        office.readBack().records<Delivered>().single { it.id == verdict.id.value }.answers shouldBe bind.id.value
        office.mailroom.state.deadlines.keys shouldNotContain request.id.value
        office.mailroom.state.deadlines.keys shouldNotContain bind.id.value

        // Two requests to the Pool Manager wait in the stage; a report with no re cannot say which it answers.
        val first = office.send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "subject": "a coder", "args": {"action": "remove", "seat": "coder-1"}}""")
        val second = office.send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "subject": "a reviewer", "args": {"action": "remove", "seat": "reviewer-1"}}""")
        val report = office.send("pool", """{"kind": "session-report", "stage": "$STAGE", "subject": "which?", "args": {"seat": "coder-1", "role": "coder"}}""")
        office.readBack().records<Delivered>().single { it.id == report.id }.answers shouldBe null
        office.mailroom.state.deadlines.keys.filter { it == first.id || it == second.id } shouldBe listOf(first.id, second.id)
    }

    // [Mailroom.tick, nextDeadline, open: a wait whose stage is in a terminal state (exited, closed) does not expire]
    "nothing expires about a stage that has exited or closed — a wait opened before the end, and one after" {
        val office = Office(seed = "merged", others = mapOf(CLOSED to "closed"))
        val before = office.send("teamlead", remove(STAGE, "coder-1"))
        office.facts.set("list.found_untriaged", 0)
        office.play("stage-exit") shouldBe listOf("exited")
        val after = office.send("teamlead", remove(STAGE, "reviewer-1"))
        val closed = office.send("teamlead", remove(CLOSED, "coder-2"))

        office.clock.advance(2.hours)
        office.mailroom.tick()

        listOf(before, after, closed).flatMap { office.readBack().expired(it.id) } shouldBe emptyList<Expired>()
        office.readBack().sent("nudge").map { it.args?.get("rule")?.let { rule -> (rule as JsonPrimitive).content } } shouldBe listOf("T-45")
        office.mailroom.nextDeadline() shouldBe null
        office.mailroom.open("teamlead") shouldBe emptyList()
    }

    // [quiet.diff: review-request → principal, review-bind → coder · Mailroom.settle's wakes · wakeOldest at a turn's end]
    "a quiet copy wakes nobody and is unread until its seat's next wake; verdict's copy wakes the TeamLead" {
        val office = Office(seed = "building")
        office.facts.set("list.found_untriaged", 0)
        office.play(listOf("review-request", "review-bind", "verdict"), answering = false)
        val (request, bind, verdict) = listOf("review-request", "review-bind", "verdict").map { office.readBack().sent(it).single().id.value }

        // The principal's copy of the review-request and the coder's of the review-bind wake no one; the TeamLead's of the verdict does.
        office.readBack().records<Delivered>().single { it.id == request }.woke shouldBe listOf("teamlead")
        office.readBack().records<Delivered>().single { it.id == bind }.woke shouldBe listOf("reviewer-1")
        office.seats.woken shouldNotContain ("principal" to request)
        office.seats.woken shouldNotContain ("coder-1" to bind)
        office.seats.woken shouldContain ("teamlead" to verdict)
        // Unread, and a turn's end does not wake the seat for it.
        office.mailroom.unread("principal").map { it.id.value } shouldBe listOf(request)
        office.mailroom.idle("principal")
        office.mailroom.settle()
        office.seats.woken.filter { it.first == "principal" } shouldBe emptyList()
        // Its next wake — by a message addressed to it — and the inbox the seat reads first holds it.
        val stop = office.send("coder-1", """{"kind": "stop", "stage": "$STAGE", "subject": "stop", "args": {"sc": "SC-3"}}""")
        office.seats.woken.filter { it.first == "principal" } shouldBe listOf("principal" to stop.id)
        office.mailroom.inbox("principal").messages.map { it.id.value } shouldBe listOf(request)
        office.mailroom.unread("principal") shouldBe emptyList()
    }

    // [rules.diff: the seven arrows into recut emit a nudge to the TeamLead · Mailroom.emit, `by: effect:T-n`, an expiry's among them]
    "each of the seven arrows into recut tells the TeamLead — an expiry's arrow among them" {
        listOf(t27(), t31(), t32(), t54(), t56(), t84(), t85()) shouldBe listOf("T-27", "T-31", "T-32", "T-54", "T-56", "T-84", "T-85").map { rule ->
            "recut by $rule; nudge by effect:$rule to teamlead: recut: tell Bora (recut-notice), close the pull request (close), free the stage's seats"
        }
    }
})

/** A stage closed before the spec begins: another stage's id. */
private const val CLOSED = "KP/P2/S2.9"

/** The TeamLead's request to remove [seat], about [stage]: its wait runs 30 minutes. */
private fun remove(stage: String, seat: String) =
    """{"kind": "session-request", "stage": "$stage", "subject": "remove $seat", "args": {"action": "remove", "seat": "$seat"}}"""

/** What the office's last move into recut was, and the nudge the mailroom sent for it: `recut by <rule>; nudge by <by> to <to>: <failed_guard>`. */
private fun Office.recut(): String {
    val move = readBack().records<kp.model.Transition>().last { it.machine == "stage" && it.to == "recut" }
    val nudge = readBack().sent("nudge").singleOrNull { it.by == "effect:${move.rule}" }
    return "recut by ${move.rule}; " + (nudge?.let { "nudge by ${it.by} to ${it.to.value}: ${(it.args?.get("failed_guard") as? JsonPrimitive)?.content}" } ?: "no nudge")
}

/** The third FIX FIRST, its grant-request unanswered for four hours: T-27, on the request's expiry. */
private fun t27() = Office(seed = "re_review", counters = """{"fix_rounds": 2}""").run {
    fixFirst("head-3")
    clock.advance(4.hours)
    mailroom.tick()
    recut()
}

/** The fourth FIX FIRST, Bora's ruling `recut`: T-31. */
private fun t31() = Office(seed = "re_review", counters = """{"fix_rounds": 3}""").run {
    fixFirst("head-4")
    val ruling = readBack().sent("ruling-request").single()
    bora("""{"kind": "ruling", "re": "${ruling.id.value}", "args": {"outcome": "recut"}}""")
    recut()
}

/** The fourth FIX FIRST, its ruling-request unanswered a day with Bora present: T-32, on the request's expiry. */
private fun t32() = Office(seed = "re_review", counters = """{"fix_rounds": 3}""").run {
    facts.set("bora.present", true)
    fixFirst("head-4")
    clock.advance(24.hours)
    mailroom.tick()
    recut()
}

/** Bora's ruling `recut` on a TeamLead's status-report, the stage [seed] — with [counters]. */
private fun ruledRecut(seed: String, counters: String = "{}") = Office(seed = seed, counters = counters).run {
    val said = send("teamlead", """{"kind": "status-report", "stage": "$STAGE", "subject": "stuck", "args": {"doing_now": "waiting", "bora_now": "rule", "after_approval": "go on"}}""")
    bora("""{"kind": "ruling", "re": "${said.id}", "args": {"outcome": "recut"}}""")
    recut()
}

private fun t54() = ruledRecut("tail_failed")
private fun t56() = ruledRecut("frozen")
private fun t84() = ruledRecut("paused", """{"seat_gone_events": 3}""")
private fun t85() = ruledRecut("building", """{"seat_gone_events": 3}""")

/** The reviewer's re-verdict FIX FIRST on [head]. */
private fun Office.fixFirst(head: String) {
    facts.set("pr.head", head)
    facts.set("pr.review_on", "changes_requested")
    send("reviewer-1", """{"kind": "re-verdict", "stage": "$STAGE", "subject": "still blocked",
        "args": {"verdict": "FIX FIRST", "sha": "$head", "blockers": [{"id": "B9"}], "new_findings": [], "follow_ups": [], "reviewed": []}}""")
}
