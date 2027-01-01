package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kp.engine.Datum
import kp.model.Delivered
import kp.model.Op
import kp.model.Rules

/**
 * KP/P5/S5.8 T1, T2, T7, T12 (contracts.md §3, §4 "For S5.8", Amendment 132; D-422, D-429, D-449): the mailroom reads the rules with
 * the settings at the commits the log names — the `ok` of each scope's last `settings.write` — at its start and at each reload, and
 * its `rules` record names those commits beside the hash, which covers the settings. The Admin's signed `gauge` asks the office to
 * write the file; its `ok` is the switch: the rules are read again at its commit, and the next judgement sees the new position. The
 * company's zone is a setting: `clock.zone` and `clock.today` answer from it. The seam: the mailroom, its rule texts and its
 * performer faked.
 */
class TheSettingsAreReadAtTheirCommitSpec : StringSpec({
    val careful = "version: 1\nzone: Europe/Prague\ngauges:\n  stops: {position: careful, by: bora, at: '2026-11-15T10:00:00Z'}\n"

    fun Office.moveToCareful(): Answer {
        texts.held["c0ffee01"] = careful
        operations.results["settings.write"] = OperationResult.Ok(Datum.Fields(mapOf("scope" to Datum.Text("company"), "commit" to Datum.Text("c0ffee01"),
            "pushed" to Datum.Bool(true))))
        return bora("""{"kind": "gauge-move", "subject": "stops to careful", "args": {"gauge": "stops", "position": "careful", "scope": "company", "now": true}}""")
    }

    "T7: the Admin's gauge asks settings.write by PRESENCE-04; its ok is the switch — the rules are read again at its commit and recorded" {
        val office = Office(seed = "building")
        val before = office.readBack().records<Rules>().last()
        val moved = office.moveToCareful()

        moved.status shouldBe Status.DELIVERED
        office.operations.requested.single { it.operation == "settings.write" }.with.fields.mapValues { (it.value as? Datum.Text)?.value } shouldBe
            mapOf("gauge" to "stops", "position" to "careful", "scope" to "company", "phase" to null, "now" to null)
        office.texts.askedAt.last() shouldBe mapOf("company" to "c0ffee01")
        val after = office.readBack().records<Rules>().last()
        after.hash shouldNotBe before.hash
        after.settings shouldBe mapOf("company" to "c0ffee01")
        after.files.keys shouldContain kp.rules.COMPANY_SETTINGS
        office.mailroom.state.settings shouldBe mapOf("company" to "c0ffee01")
    }

    "T6: the next judgement sees the new position, and its record names it" {
        val office = Office(seed = "building")
        office.moveToCareful()
        office.facts.set("list.stop_conditions", listOf("SC-3"))
        val stop = office.send("coder-1", """{"kind": "stop", "stage": "$STAGE", "subject": "a stop", "args": {"sc": "SC-3"}}""")

        office.readBack().records<Delivered>().single { it.id == stop.id }.observed!!["gauge stops"].toString() shouldBe "\"careful (company)\""
    }

    "T2: a start reads the settings at the commits the log names, before it folds — and records them as the reload did" {
        val office = Office(seed = "building")
        office.moveToCareful()
        val hash = office.readBack().records<Rules>().last().hash
        office.restart()

        office.texts.askedAt.last() shouldBe mapOf("company" to "c0ffee01")
        office.readBack().records<Rules>().last().let { listOf(it.hash, it.settings) } shouldBe listOf(hash, mapOf("company" to "c0ffee01"))
    }

    "T7: a settings write that fails names no commit: nothing is read again, the set in force stays" {
        val office = Office(seed = "building")
        office.operations.failing["settings.write"] = "the company's settings would not load, and nothing was written"
        val records = office.readBack().records<Rules>().size
        office.bora("""{"kind": "gauge-move", "subject": "approves to autonomous", "args": {"gauge": "approves", "position": "autonomous", "scope": "company", "now": true}}""")

        office.readBack().records<Op>().last { it.op == "settings.write" }.phase shouldBe "failed"
        office.readBack().records<Rules>().size shouldBe records
        office.mailroom.state.settings shouldBe emptyMap()
    }

    "T7: a move to a phase needs the phase it is for" {
        val office = Office(seed = "building")
        office.bora("""{"kind": "gauge-move", "subject": "a phase", "args": {"gauge": "stops", "position": "careful", "scope": "phase"}}""") should refusedBy("gauge-move", "{any: [{not: {arg: scope, eq: phase}}, {arg: phase}]}")
        office.bora("""{"kind": "gauge-move", "subject": "a phase", "args": {"gauge": "stops", "position": "careful", "scope": "phase", "phase": "KP/P5", "now": true}}""").status shouldBe Status.DELIVERED
    }

    "the Admin's ruling m-dsk-036048: until S5.9's hand-over record a company's or a project's move without --now is refused, and nothing is asked; a phase's waits, delivered" {
        val office = Office(seed = "building")
        for (scope in listOf("company", "project"))
            office.bora("""{"kind": "gauge-move", "subject": "not now", "args": {"gauge": "stops", "position": "careful", "scope": "$scope"}}""") should
                refusedBy("gauge-move", "{any: [{arg: now, eq: true}, {arg: scope, eq: phase}]}")
        office.readBack().records<Op>().none { it.op == "settings.write" } shouldBe true
        office.bora("""{"kind": "gauge-move", "subject": "a phase, at its hand-over", "args": {"gauge": "stops", "position": "careful", "scope": "phase", "phase": "KP/P5"}}""").status shouldBe Status.DELIVERED
    }

    "T12 (D-429): the company's zone is its settings' — clock.zone and clock.today answer from it, whatever the machine's zone" {
        val office = Office(seed = "building", at = "2026-11-15T23:30:00Z")
        office.moveToCareful()
        office.facts.set("ci.state", "green")
        val report = office.send("teamlead", """{"kind": "status-report", "subject": "the day", "args": {"doing_now": "a", "after_approval": "b"}}""")

        val observed = office.readBack().records<Delivered>().single { it.id == report.id }.observed
        observed!!["clock.zone"].toString() shouldBe "\"Europe/Prague\""
        // 23:30 UTC is half past midnight in Prague: the company's day is the next one.
        observed["clock.today"].toString() shouldBe "\"2026-11-16\""
    }
})
