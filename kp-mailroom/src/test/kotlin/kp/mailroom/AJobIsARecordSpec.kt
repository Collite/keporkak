package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.model.Envelope
import kp.model.Message
import kp.model.Op
import kp.model.Record
import kp.model.plain
import java.time.Instant
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P5/S5.3 T1 (level 1) — a job is a record of the log (contracts.md §2.2, §4.2, §9 "For S5.3", Amendment 124; D-434, D-435):
 * `asked` at the delivery of a kind whose row `opens` one, at a robot's wake of a scheduled seat's role and at Bora's `tell` to
 * a scheduled seat; `closed` at the delivery, from that seat, of a kind its `closes` names — the oldest open job it fits; each
 * in the judgement of what caused it. The promised time: the message's own deadline, else the kind's, else `promised`; a
 * report of the seat that carries a deadline moves it; passed with the job open, one `expired` naming the job, a class-C
 * ticket to Bora, and the job stays open.
 *
 * The seam: the mailroom on a throwaway project with the robots host on, facts from a walk's table, operations and seats
 * faked, the clock the spec's. The rules are master's with this spec's own edits ([withJobs]): the pool's office gives its
 * three scheduled seats a `job`, and three kinds `opens` one — `qa-request`, `review-bind` and `repair-done`. The review's
 * job is on `review-bind`, the bound reviewer's, not on `review-request` (triage m-dsk-025015).
 */
class AJobIsARecordSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    // (a) [REAP-1 · Mailroom.carry → job asked · the pool's job.promised · Mailroom.settle → job closed by attack-plan]
    "REAP-1's wake of the Reaper writes job asked for reaper-1, promised 30 minutes on, with its notes; its attack-plan writes closed — each in the judgement of its cause" {
        val office = Office(walk = "H-2-prime", robots = true, rules = { withJobs() })
        office.changed("clock.due", true, params = mapOf("name" to "reaper-scan"))

        val wake = office.readBack().records<Op>().single { it.op == "seat.wake" && it.phase == "requested" && it.plain()["with"].let { w -> (w as Map<*, *>)["role"] == "reaper" } }
        val asked = office.jobs().single()
        asked.fields("phase", "seat", "cause", "notes") shouldBe listOf("asked", "reaper-1", wake.cause, "notes/reaper-1.md")
        asked.deadline() shouldBe asked.at().plusSeconds(30 * 60)
        office.sameJudgement(wake, asked) shouldBe true

        office.clock.advance(5.minutes)
        val plan = office.send("reaper-1", ATTACK_PLAN)
        plan.status shouldBe Status.DELIVERED
        val closed = office.jobs().last()
        closed.fields("job", "phase", "seat", "cause") shouldBe listOf(asked.plain()["job"], "closed", "reaper-1", plan.id)
        office.sameJudgement(office.delivered(plan.id), closed) shouldBe true
        office.openJobs() shouldBe emptyList()
    }

    // (d) [the tell's delivery to a scheduled seat → job asked · promised: the seat's, the tell having no deadline]
    "Bora's tell to a scheduled seat opens a job: its cause the tell, promised by the seat's 30 minutes; a tell to a seat that is not scheduled opens none" {
        val office = Office(walk = "H-2-prime", robots = true, rules = { withJobs() })
        val tell = office.bora("""{"kind": "tell", "to": "reaper-1", "subject": "scan now", "args": {"seat": "reaper-1"}, "body": "scan now"}""")
        office.bora("""{"kind": "tell", "to": "coder-1", "subject": "a word", "args": {"seat": "coder-1"}, "body": "a word"}""")

        val asked = office.jobs().single()
        asked.fields("phase", "seat", "cause", "notes") shouldBe listOf("asked", "reaper-1", tell.id, "notes/reaper-1.md")
        asked.deadline() shouldBe asked.at().plusSeconds(30 * 60)
        office.sameJudgement(office.delivered(tell.id), asked) shouldBe true
    }

    // (g) [a delivery from the seat of a kind no open job of it names closes nothing · the tell's job closes by its turn's end only]
    "a report of a kind the job's closes does not name closes nothing: the Reaper's attack-plan closes REAP-1's job and leaves the tell's open" {
        val office = Office(walk = "H-2-prime", robots = true, rules = { withJobs() })
        val tell = office.bora("""{"kind": "tell", "to": "reaper-1", "subject": "scan now", "args": {"seat": "reaper-1"}, "body": "scan now"}""")
        office.changed("clock.due", true, params = mapOf("name" to "reaper-scan"))
        val plan = office.send("reaper-1", ATTACK_PLAN)

        val (byTell, byWake) = office.jobs().filter { it.plain()["phase"] == "asked" }
        byTell.plain()["cause"] shouldBe tell.id
        office.jobs().filter { it.plain()["phase"] == "closed" }.map { it.fields("job", "cause") } shouldBe listOf(listOf(byWake.plain()["job"], plan.id))
        office.openJobs() shouldBe listOf(byTell.plain()["job"])
    }

    // (d) [a tell's job closes at the end of the turn that read it: a turn that ends with the tell unread closes nothing]
    "a turn of the seat that ends with Bora's tell still unread leaves the tell's job open; the turn after it is read closes it, its cause the tell" {
        val office = Office(walk = "H-2-prime", robots = true, rules = { withJobs() })
        office.seats.busy += "reaper-1" // in a turn: the tell waits in its inbox, unread
        val tell = office.bora("""{"kind": "tell", "to": "reaper-1", "subject": "scan now", "args": {"seat": "reaper-1"}, "body": "scan now"}""")
        val job = office.jobs().single().plain()["job"]

        office.mailroom.turnEnded("reaper-1")
        office.openJobs() shouldBe listOf(job)

        office.mailroom.inbox("reaper-1").messages.map { it.id.value } shouldBe listOf(tell.id)
        office.mailroom.turnEnded("reaper-1")
        office.openJobs() shouldBe emptyList()
        office.jobs().single { it.plain()["phase"] == "closed" }.fields("job", "cause") shouldBe listOf(job, tell.id)
    }

    // (f) [qa-request · review-bind · repair-done: opens → asked for the addressed seat; qa-report · verdict · re-verdict from it → closed]
    "a qa-request opens a job for QA closed by its qa-report; a review-bind one for the bound reviewer closed by the verdict; a repair-done one closed by the re-verdict" {
        val office = fixRound()
        val request = office.play("qa-request").let { office.idOf("candidate-check") }
        office.play("qa-report")
        office.play("review-request", "review-bind")
        val bind = office.idOf("bind")
        office.play("verdict")
        val verdict = office.idOf("verdict")
        office.play("qa-request", "qa-report", "qa-request", "qa-report")
        office.play("repair-done", "re-verdict")
        val repair = office.idOf("repair")
        val reVerdict = office.readBack().sent("re-verdict").single().id.value

        val asked = office.jobs().filter { it.plain()["phase"] == "asked" }
        asked.map { it.fields("seat", "cause") }.filter { it[1] in setOf(request, bind, repair) } shouldBe listOf(listOf("qa", request), listOf("reviewer-1", bind), listOf("reviewer-1", repair))
        val closedBy = office.jobs().filter { it.plain()["phase"] == "closed" }.associate { it.plain()["job"] to it.plain()["cause"] }
        closedBy[asked.single { it.plain()["cause"] == request }.plain()["job"]] shouldBe office.readBack().sent("qa-report").first().id.value
        closedBy[asked.single { it.plain()["cause"] == bind }.plain()["job"]] shouldBe verdict
        closedBy[asked.single { it.plain()["cause"] == repair }.plain()["job"]] shouldBe reVerdict
        office.openJobs() shouldBe emptyList()
        // No job for the review-request's addressee: the TeamLead keeps none, and no other kind of master opens one.
        office.jobs().none { it.plain()["seat"] == "teamlead" } shouldBe true
    }

    // (g) [a delivery from another seat closes nothing]
    "a report from another seat closes nothing: QA's job stays open through the reviewer's verdict and the coder's mail" {
        val office = fixRound()
        office.play("qa-request")
        office.play("review-request", "review-bind", "verdict")

        val qa = office.jobs().single { it.plain()["seat"] == "qa" }
        office.jobs().none { it.plain()["phase"] == "closed" && it.plain()["job"] == qa.plain()["job"] } shouldBe true
        office.openJobs().first() shouldBe qa.plain()["job"]
    }

    // (g) [a delivery from another seat, of a kind the job closes, closes nothing: from that seat only (B1, review-083)]
    "a report from another seat of a kind the job closes closes nothing: reaper-2's attack-plan leaves reaper-1's job open; reaper-1's own closes it" {
        val office = Office(walk = "H-2-prime", robots = true, rules = {
            withJobs()
            // A second seat of the role, after the first: the wake asks the first one's job.
            edit("pool/offices.yaml", "        - {seat: deputy-1,", "        - {seat: reaper-2, role: reaper, job: {closes: [attack-plan], promised: 30m, notes: notes/reaper-2.md}}\n        - {seat: deputy-1,")
        })
        office.changed("clock.due", true, params = mapOf("name" to "reaper-scan"))
        val asked = office.jobs().single()
        asked.plain()["seat"] shouldBe "reaper-1"

        office.send("reaper-2", ATTACK_PLAN).status shouldBe Status.DELIVERED
        office.jobs().none { it.plain()["phase"] == "closed" } shouldBe true
        office.openJobs() shouldBe listOf(asked.plain()["job"])

        val plan = office.send("reaper-1", ATTACK_PLAN)
        plan.status shouldBe Status.DELIVERED
        office.jobs().single { it.plain()["phase"] == "closed" }.fields("job", "seat", "cause") shouldBe listOf(asked.plain()["job"], "reaper-1", plan.id)
        office.openJobs() shouldBe emptyList()
    }

    // (h) [two jobs open for one seat · each qa-report closes the oldest open one it fits]
    "two jobs open for one seat close each by its own report, oldest first" {
        val office = fixRound()
        office.play("qa-request")
        office.play("review-request", "review-bind", "verdict", "qa-request")
        val (first, second) = office.jobs().filter { it.plain()["seat"] == "qa" }
        office.play("qa-report")
        office.play("qa-request", "qa-report")
        val third = office.jobs().filter { it.plain()["seat"] == "qa" && it.plain()["phase"] == "asked" }.last()

        office.jobs().filter { it.plain()["phase"] == "closed" && it.plain()["seat"] == "qa" }.map { it.plain()["job"] } shouldBe listOf(first.plain()["job"], second.plain()["job"])
        office.openJobs().filter { it == third.plain()["job"] } shouldBe listOf(third.plain()["job"])
    }

    // T8 [deadline: the message's own · else the kind's · else promised — promised only where the kind has none (triage m-dsk-025015)]
    "the promised time is the message's own deadline, else the kind's — review-bind's 8 h, not the 2 h it promises — else the promised" {
        val office = fixRound()
        office.play("qa-request")
        office.play("review-request", "review-bind")
        val qa = office.jobs().single { it.plain()["seat"] == "qa" }
        val bind = office.jobs().single { it.plain()["seat"] == "reviewer-1" }

        qa.deadline() shouldBe office.delivered(office.idOf("candidate-check")).plain()["deadline"].let { Instant.parse(it as String) }
        bind.deadline() shouldBe bind.at().plusSeconds(8 * 3600)
    }

    // T8 [… else promised: a kind with no deadline that opens a job promises its own]
    "a kind with no deadline promises what its opens says: a verdict that opens the coder's job, promised 3 h, closed by its repair-done" {
        val office = Office(walk = "a-live-stage-with-a-fix-round-is-verified-again", seed = "building", robots = false, rules = {
            withJobs()
            opens("verdict", "[repair-done]", "3h")
        }).apply {
            facts.set("bora.present", true)
            facts.set("pr.head", "head-1")
        }
        office.play("qa-request", "qa-report")
        office.play("review-request", "review-bind", "verdict")
        val coder = office.jobs().single { it.plain()["seat"] == "coder-1" }
        coder.plain()["cause"] shouldBe office.idOf("verdict")
        coder.deadline() shouldBe coder.at().plusSeconds(3 * 3600)
        office.play("qa-request", "qa-report", "qa-request", "qa-report", "repair-done")
        office.jobs().single { it.plain()["phase"] == "closed" && it.plain()["job"] == coder.plain()["job"] }.plain()["cause"] shouldBe office.idOf("repair")
    }

    // T5 T8 [a start asks again only a job whose seat is not live · asked again, it promises its kind's deadline, else its opens' promise]
    "a start with the reviewer live asks nothing again; a start without it asks its job again once, promised by review-bind's 8 h from then, not the 2 h it promises" {
        val office = fixRound()
        office.play("qa-request", "qa-report")
        office.play("review-request", "review-bind")
        val bind = office.jobs().single { it.plain()["seat"] == "reviewer-1" }.plain()["job"]

        office.mailroom.askAgain(setOf("reviewer-1")) shouldBe emptyList()
        office.jobs().filter { it.plain()["phase"] == "asked_again" } shouldBe emptyList()

        office.clock.advance(1.hours)
        office.mailroom.askAgain(emptySet()) shouldBe listOf(bind)
        val again = office.jobs().single { it.plain()["phase"] == "asked_again" }
        again.fields("job", "seat", "cause") shouldBe listOf(bind, "reviewer-1", "start")
        again.deadline() shouldBe again.at().plusSeconds(8 * 3600)
    }

    // T8 [a report of the seat that carries a deadline moves its job's]
    "a report of the seat that carries a deadline moves it: the reviewer's classify-request, due in 24 h, moves its job's 8 h" {
        val office = fixRound()
        office.play("qa-request", "qa-report")
        office.play("review-request", "review-bind")
        val bind = office.jobs().single { it.plain()["seat"] == "reviewer-1" }
        office.clock.advance(1.hours)
        val asked = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "subject": "blocker or follow-up?", "args": {"question": "is B1 a blocker?", "default": "blocker"}}""")
        asked.status shouldBe Status.DELIVERED

        office.clock.advance(8.hours)
        office.mailroom.tick()
        office.jobExpiries(bind.plain()["job"] as String) shouldBe 0
        office.clock.advance(16.hours)
        office.mailroom.tick()
        office.jobExpiries(bind.plain()["job"] as String) shouldBe 1
    }

    // (i) [the Retro's second retro-report of a session refused → the job stays open · its promised 60 min pass → one expired naming the job, a class-C ticket to Bora · the job open]
    "the Retro's report refused as a second of its session closes nothing: past its promised hour one expired names the job, Bora has a class-C ticket, and the job stays open" {
        val office = Office(walk = "H-2-prime", seed = "merged", counters = """{"fix_rounds": 1}""", robots = true, rules = { withJobs() })
        office.facts.set("status.entry_present", true)
        office.facts.set("status.entries", 5)
        office.send("retro-1", RETRO_REPORT).status shouldBe Status.DELIVERED
        val exit = office.send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")
        val job = office.jobs().single()
        job.fields("phase", "seat", "cause", "notes") shouldBe listOf("asked", "retro-1", exit.id, "notes/retro-1.md")
        job.deadline() shouldBe job.at().plusSeconds(60 * 60)

        office.send("retro-1", RETRO_REPORT) should refusedBy("retro-report", "max_fires: 1, window: session")
        office.jobs().size shouldBe 1
        office.clock.advance(59.minutes)
        office.mailroom.tick()
        office.jobExpiries(job.plain()["job"] as String) shouldBe 0
        office.clock.advance(2.minutes)
        office.mailroom.nextDeadline()?.let { !it.isAfter(office.clock.now) } shouldBe true
        office.mailroom.tick()
        office.clock.advance(3.hours)
        office.mailroom.tick()

        val expired = office.readBack().expired(job.plain()["job"] as String).single()
        listOf(expired.report, expired.deliveryClass, expired.ticket?.toLong(), expired.deadline) shouldBe listOf("bora", "C", expired.seq.toLong(), null)
        office.mailroom.state.openTickets().getValue(expired.seq.toLong()).item shouldBe job.plain()["job"]
        office.openJobs() shouldBe listOf(job.plain()["job"])
    }

    // T8 [beside the opening kind's own expiry, as master has it]
    "a qa-request's job past its 2 h: the request's own expiry as master writes it, and beside it one expired that names the job" {
        val office = fixRound()
        val request = office.play("qa-request").let { office.idOf("candidate-check") }
        val job = office.jobs().single().plain()["job"] as String
        office.clock.advance(2.hours)
        office.mailroom.tick()

        office.readBack().expired(request).size shouldBe 1
        office.readBack().expired(job).size shouldBe 1
    }
})

private const val ATTACK_PLAN = """{"kind": "attack-plan", "to": "bora", "subject": "attack-plan", "args": {"attention_budget": "five minutes", "items": []}}"""
private const val RETRO_REPORT = """{"kind": "retro-report", "stage": "$STAGE", "subject": "retro", "args": {"mode": "stage-retro", "report": "project:retro/s2.1.md", "candidates": []}}"""

/** The walk with a fix round, played with this spec's rules: QA's, the reviewer's and the coder's jobs. */
private fun fixRound(): Office = Office(walk = "a-live-stage-with-a-fix-round-is-verified-again", seed = "building", robots = false, rules = { withJobs() }).apply {
    facts.set("bora.present", true)
    // The head the walk's first qa-report names: a case that leaves that report out still has a pull request's head.
    facts.set("pr.head", "head-1")
}

/**
 * This spec's rules (S5.3; triage m-dsk-025015): the pool's office `panda` names dsk's three scheduled seats, each with its
 * `job`, and the Reaper's scan; `qa-request`, `review-bind` and `repair-done` each `opens` a job — where master's rules do not
 * already give one.
 */
fun Texts.withJobs() {
    edit("pool/offices.yaml", "    watch: {every: 30s, origin_every: 2m}\n  dsk:", """    watch: {every: 30s, origin_every: 2m}
    scheduled:
      linger: 10m
      seats:
        - {seat: retro-1, role: retro, job: {closes: [retro-report], promised: 60m, notes: notes/retro-1.md}}
        - {seat: reaper-1, role: reaper, job: {closes: [attack-plan], promised: 30m, notes: notes/reaper-1.md}}
        - {seat: deputy-1, role: deputy, job: {closes: [shadow-ruling, digest], promised: 30m, notes: notes/deputy-1.md}}
    schedule:
      reaper-scan: "06:30"
  dsk:""")
    opens("qa-request", "[qa-report]", null)
    opens("review-bind", "[verdict]", "2h")
    opens("repair-done", "[re-verdict]", "1h")
}

/** [kind] `opens: {job: {closes, promised}}`, written after its `reply:` line — unless its row gives one already. */
fun Texts.opens(kind: String, closes: String, promised: String?) {
    val file = "rules/message-kinds.yaml"
    val text = read().getValue(file)
    val at = text.indexOf("\n  $kind:\n").also { check(it >= 0) { "$file has no kind $kind" } }
    val end = Regex("\n  [a-z-]+:\n").find(text, at + 1)?.range?.first ?: text.length
    val block = text.substring(at, end)
    if ("\n    opens:" in block) return
    val reply = Regex("\n    reply: .*\n").find(block) ?: error("$kind has no reply line")
    val opens = "    opens:\n      job:\n        closes: $closes\n" + (promised?.let { "        promised: $it\n" } ?: "")
    edit(file, block, block.substring(0, reply.range.last + 1) + opens + block.substring(reply.range.last + 1))
}

/** The log's `job` records, in order. */
private fun Office.jobs(): List<Record> = readBack().lines.filterIsInstance<Record>().filter { it.event == "job" }

/** The `delivered` record of [id]. */
private fun Office.delivered(id: String): Record = readBack().lines.filterIsInstance<Record>().single { it.event == "delivered" && it.plain()["id"] == id }

/** How many `expired` records name the job [job]. */
private fun Office.jobExpiries(job: String): Int = readBack().expired(job).size

/** Whether [a] and [b] are lines of one judgement: no `judged` line between them. */
private fun Office.sameJudgement(a: Envelope, b: Envelope): Boolean {
    val (low, high) = listOf(a.seq.toLong(), b.seq.toLong()).sorted()
    return readBack().lines.none { it is Record && it.event == "judged" && it.seq.toLong() in low until high }
}

/** The jobs the log holds open, oldest first — an `asked` with no `closed` after it: what `job.open` reads. */
private fun Office.openJobs(): List<Any?> = jobs().let { all -> all.filter { it.plain()["phase"] == "asked" }.map { it.plain()["job"] }.filter { job -> all.none { it.plain()["phase"] == "closed" && it.plain()["job"] == job } } }

private fun Record.fields(vararg names: String): List<Any?> = plain().let { all -> names.map { all[it] } }
private fun Record.at(): Instant = Instant.parse(at.value)
private fun Record.deadline(): Instant? = (plain()["deadline"] as? String)?.let(Instant::parse)
