package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.model.Held
import kp.model.Released
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P5/S5.6 T7 — a release is a consequence (contracts.md §4 "For S5.6", Amendment 130; architecture.md §10.2): when a later judgement
 * makes what a hold waits for true, the mailroom tries once more what the office kept and writes `released`, naming the hold, by what
 * and who solved it. A walk from `held` to `released` for every source of T2 to T4 — a `wait:` (a result's rule, Bora's message, a
 * robot's rule), what the mailroom keeps itself (a robot's message, a wake), a performer that waits — and nothing done twice.
 */
class AReleaseIsAConsequenceSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }
    val green = "    wait:\n    - fact: ci.state\n      eq: green\n"

    "a result's rule kept back by its wait is let go when the fact it waits for is reported: done once, released by that report" {
        val nudge = "  - emit: nudge\n    to: teamlead\n    args:\n      rule: T-45\n      failed_guard: \"exited: ask the Pool Manager to remove the stage's seats\"\n"
        val office = Office(seed = "merged", rules = { edit("rules/stage-lifecycle.yaml", nudge, nudge + green) })
        office.facts.set("list.found_untriaged", 0)
        office.facts.set(STAGE, "ci.state", "red")
        office.play("stage-exit") shouldBe listOf("merged")
        val held = office.readBack().records<Held>().single()

        office.changed("ci.state", "green", stage = STAGE)
        office.changed("ci.state", "green", stage = STAGE)

        val released = office.readBack().records<Released>().single()
        listOf(released.held, released.id, released.solved, released.reason) shouldBe listOf(held.seq.toLong(), held.id, "office", null)
        released.by shouldBe "ci.state"
        office.stage() shouldBe "exited"
        office.readBack().sent("nudge").map { it.args?.get("rule").toString() } shouldBe listOf("\"T-45\"")
        office.mailroom.state.holds shouldBe emptyMap()
    }

    "Bora's message kept back is delivered when what it waits for holds, and its effects done then" {
        val office = Office(rules = { edit("rules/stage-lifecycle.yaml", "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n",
            "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n$green") })
        office.facts.set(STAGE, "ci.state", "red")
        office.play("assignment-proposal")
        val approval = office.bora("""{"kind": "approval", "stage": "$STAGE", "re": "${office.idOf("proposal")}", "subject": "yes"}""")

        office.changed("ci.state", "green", stage = STAGE)

        office.readBack().records<Released>().single().id shouldBe approval.id
        office.readBack().records<kp.model.Delivered>().filter { it.id == approval.id }.size shouldBe 1
        office.stage() shouldBe "assigned"
        office.operations.requested.filter { it.operation == "worktree.create" }.size shouldBe 1
    }

    "one fact that frees two of Bora's messages kept back lets both go in its own judgement: each released by that fact, nothing done twice (review-090 B1)" {
        val office = Office(rules = { edit("rules/stage-lifecycle.yaml", "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n",
            "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n$green") })
        office.facts.set(STAGE, "ci.state", "red")
        office.play("assignment-proposal")
        val first = office.bora("""{"kind": "approval", "stage": "$STAGE", "re": "${office.idOf("proposal")}", "subject": "yes"}""")
        val second = office.bora("""{"kind": "approval", "stage": "$STAGE", "re": "${office.idOf("proposal")}", "subject": "yes, again"}""")
        office.readBack().records<Held>().map { it.id } shouldBe listOf(first.id, second.id)

        office.changed("ci.state", "green", stage = STAGE)

        val released = office.readBack().records<Released>()
        released.map { it.id } shouldBe listOf(first.id, second.id)
        released.map { it.by } shouldBe listOf("ci.state", "ci.state")
        office.mailroom.state.holds shouldBe emptyMap()
        office.readBack().records<kp.model.Delivered>().count { it.id == first.id } shouldBe 1
        // The second approval, let go after the first, is refused once by the kind's cap — one approval a stage — and never delivered.
        office.readBack().records<kp.model.Refused>().single { it.id == second.id } should refusedBy("approval", "max_fires: 1, window: stage")
        office.readBack().records<kp.model.Delivered>().none { it.id == second.id } shouldBe true
        office.operations.requested.filter { it.operation == "worktree.create" }.size shouldBe 1
    }

    "Bora's message kept back whose stage has since ended can no longer come true: its hold is closed with the reason, and nothing is delivered" {
        val office = Office(rules = { edit("rules/stage-lifecycle.yaml", "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n",
            "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n$green") })
        office.facts.set(STAGE, "ci.state", "red")
        office.play("assignment-proposal")
        val approval = office.bora("""{"kind": "approval", "stage": "$STAGE", "re": "${office.idOf("proposal")}", "subject": "yes"}""")
        office.stop()
        office.clock.advance(1.minutes)
        // What a recut and its close would have left: the stage closed, after the hold.
        kp.log.LogWriter.open(office.project, panda).use { log ->
            val judgement = log.judgement()
            judgement.add(json("""{"v":1,"at":"${office.clock.now}","event":"transition","machine":"stage","subject":"$STAGE","from":"proposed","to":"closed","cause":"seeded"}"""))
            judgement.close(office.clock.now.toString())
        }
        office.start()

        office.changed("ci.state", "green", stage = STAGE)

        val released = office.readBack().records<Released>().single()
        listOf(released.id, released.solved, released.reason) shouldBe listOf(approval.id, null, "$STAGE closed: what it waited for can no longer come true")
        office.readBack().records<kp.model.Delivered>().none { it.id == approval.id } shouldBe true
        office.submitted.remove(approval.id)
    }

    "a robot's rule kept back is carried when what it waits for holds: its wake asked once" {
        val office = Office(robots = true, rules = { edit("robots/teamlead.yaml", "- id: TL-1\n", "- id: TL-1\n  wait:\n  - fact: register.fresh\n") })
        office.facts.set("office.install_owed", false)
        office.facts.set("register.fresh", false)
        office.changed("plan.proposable", 1, params = mapOf("effort" to "KP"))

        office.changed("register.fresh", true)

        office.readBack().records<Released>().single().solved shouldBe "office"
        office.operations.requested.filter { it.operation == "seat.wake" && (it.with.fields["mode"] as? kp.engine.Datum.Text)?.value == "propose" }.size shouldBe 1
    }

    "a message the Deputy kept is let go at Bora's return: released, solved by Bora" {
        val office = Office(walk = "H-2-prime", seed = "passed", robots = true, at = "2026-11-13T22:00:00Z").apply { bora("""{"kind": "away"}""") }
        val asked = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "one?", "default": "follow-up"}}""")

        office.command(signed = true)

        val released = office.readBack().records<Released>().single()
        listOf(released.id, released.solved) shouldBe listOf(asked.id, "bora")
        office.readBack().records<kp.model.Delivered>().filter { it.id == asked.id }.size shouldBe 1
    }

    "a wake kept for a seat that is not live is let go when the seat is started, solved by who asked the start" {
        val office = Office(seed = "assigned", seatStates = mapOf("coder-1" to "provisioned"))
        office.seats.busy += "coder-1"
        // Bora's break wakes no seat by a rule of its own: the mailroom keeps the wake.
        office.bora("""{"kind": "break", "to": "coder-1", "subject": "a word", "args": {"seat": "coder-1"}}""").status shouldBe Status.DELIVERED
        office.facts.set("budget.slot_open", true)
        office.facts.set("roster.model_allowed", mapOf("coder-1" to true))
        val request = office.send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "args": {"action": "add", "role": "coder", "seat": "coder-1"}}""")
        office.seats.busy -= "coder-1"

        office.send("pool", """{"kind": "session-report", "stage": "$STAGE", "re": "${request.id}", "args": {"seat": "coder-1", "role": "coder"}}""")

        val released = office.readBack().records<Released>().single { it.id == "coder-1" }
        listOf(released.solved, released.reason) shouldBe listOf("pool", null)
        office.mailroom.state.holds shouldBe emptyMap()
    }

    "an operation whose performer waits is held, tried again after the next judgement, and let go by its result: performed twice, ended once" {
        val office = Office()
        office.operations.waiting["worktree.create"] = "the spec's race"
        office.play("assignment-proposal", "approval")
        val held = office.readBack().records<Held>().single()
        listOf(held.source, held.by, held.until, held.what) shouldBe listOf("waiting", "worktree.create", "the spec's race", "worktree.create for $STAGE")

        office.operations.waiting.clear()
        office.bora("""{"kind": "away"}""")

        office.readBack().records<Released>().single().let { listOf(it.held, it.solved) } shouldBe listOf(held.seq.toLong(), "office")
        office.readBack().records<kp.model.Op>().filter { it.op == "worktree.create" }.map { it.phase } shouldBe listOf("requested", "ok")
        office.mailroom.state.operations.none { it.op == "worktree.create" } shouldBe true
    }
})
