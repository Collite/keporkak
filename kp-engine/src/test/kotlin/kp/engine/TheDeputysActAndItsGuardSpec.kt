package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival
import kp.model.Message
import kp.model.parseLine
import kp.rules.COMPANY_SETTINGS
import kp.rules.DELEGATIONS

private const val ITEM = "m-panda-000010"
private const val ACT = "m-panda-000011"

/**
 * KP/P5/S5.10 T5, T6, T7, T9 (D-432, D-433, D-370; architecture.md §10.6; contracts.md §4 "For S5.10", Amendment 137): the Deputy's
 * act is an ordinary kind the Admin sends, from the Deputy's seat, naming its delegation (`under`) and the item it answers (`re`).
 * The guard of `engagement.yaml:for_the_admin` holds it, not the model: through the real judgement, each of its requirements refuses
 * the act when it fails, named — the Admin answered first, a reserved kind, a delegation not in force, one two reversals ended, a
 * pattern that does not admit the item, a budget spent — and an act it admits stands over "who may send" and "signed by the Admin",
 * and answers the item's ticket. The walks of `rules/walks/` supply these facts; this spec computes them, as the office does.
 */
class TheDeputysActAndItsGuardSpec : StringSpec({
    val first = "version: 1\nid: first\nwords: |\n  Re-seat the top of the line when it is gone.\npattern:\n- item: kind\n  eq: ruling-request\n- item: seat\n  eq: pool\n"
    fun rules(delegation: String? = first, company: String? = null) = ruleSet(listOfNotNull(
        delegation?.let { "${DELEGATIONS}first.yaml" to it }, company?.let { COMPANY_SETTINGS to it },
    ).toMap())

    /** The item: the pool's ruling-request to the Admin about a gone TeamLead, delivered with ticket #1. [from] asks it. */
    fun item(from: String = "pool", body: String? = null, id: String = ITEM, ticket: Int = id.takeLast(2).toInt(), by: String = "robot:POOL-22") = arrayOf(
        """{"id":"$id","thread":"$id","from":"$from","to":"bora","kind":"ruling-request","subject":"a re-seat","created":"$NOW","by":"$by",""" +
            """${body?.let { "\"body\":${Datum.Text(it).json()}," }.orEmpty()}"args":{"seat":"teamlead-1","default":"reseat"}}""",
        """{"event":"delivered","id":"$id","to":["bora"],"class":"B","ticket":$ticket}""",
    )
    val gone = move("seat", "teamlead-1", "ready", "gone")
    val base = folded(log(gone, *item()))

    /** The Deputy's re-seat of the TeamLead for the Admin, under [under], in reply to [re]. */
    fun act(under: String? = "first", kind: String = "reseat", re: String = ITEM, id: String = ACT, from: String = "deputy-1"): Message = parseLine(
        """{"v":1,"seq":1,"at":"$NOW","id":"$id","thread":"$re","re":"$re","from":"$from","to":"teamlead-1","kind":"$kind","subject":"a re-seat",""" +
            """"created":"$NOW","by":"seat:$from","args":{"seat":"teamlead-1"}${under?.let { ",\"under\":\"$it\"" }.orEmpty()}}""",
    ) as Message
    val facts = table("now" to NOW, "clock.zone" to "UTC")

    "an act the guard admits stands over who may send and the Admin's signature, is delivered, and answers the item's ticket" {
        val decision = supervised(rules()).judge(base, Arrival(act()), facts)
        decision.outcome shouldBe Outcome.DELIVER
        decision.answers shouldBe ITEM
        base.recorded(act(), decision).tickets.getValue(10L).answeredBy shouldBe ACT
    }

    "the same act without a delegation is the Deputy's own, and the Deputy does not send a re-seat" {
        supervised(rules()).judge(base, Arrival(act(under = null)), facts) should refusedBy("reseat", "from: bora")
    }

    "only the Deputy's seat names a delegation" {
        supervised(rules()).judge(base, Arrival(act(from = "teamlead-1")), facts) should refusedBy("reseat", "under: only deputy's seat names a delegation")
    }

    "the Admin answered first: his word stands — the act is refused on delegation.item_open, which no refusal of the day counts" {
        val ruling = """{"id":"m-panda-000012","thread":"$ITEM","re":"$ITEM","from":"bora","to":"pool","kind":"ruling","subject":"r","created":"$NOW","by":"bora-cli","signed":true,"args":{"outcome":"reseat","seat":"teamlead-1"}}"""
        val answered = folded(log(gone, *item(), ruling, """{"event":"delivered","id":"m-panda-000012","to":["pool"],"class":"B"}"""))
        supervised(rules()).judge(answered, Arrival(act()), facts) should refusedBy("for_the_admin", "{fact: delegation.item_open}")
        master.engagement.refusalsNotCounted.contains("delegation.item_open") shouldBe true
    }

    "refusal 1 — a reserved kind: never the Deputy's, whatever the delegation" {
        val reserved = act(kind = "reset-day")
        supervised(rules()).judge(base, Arrival(reserved), facts) should refusedBy("for_the_admin", "{not: {fact: kind.reserved}}")
    }

    "refusal 2 — not in force: a delegation not signed, and one whose end has come" {
        supervised(rules(delegation = null)).judge(base, Arrival(act()), facts) should refusedBy("for_the_admin", "{fact: delegation.in_force}")
        supervised(rules(first + "ends: '2026-11-15'\n")).judge(base, Arrival(act()), facts) should refusedBy("for_the_admin", "{fact: delegation.in_force}")
        supervised(rules(first + "ends: '2026-11-15T09:00:00Z'\n")).judge(base, Arrival(act()), facts) should refusedBy("for_the_admin", "{fact: delegation.in_force}")
        supervised(rules(first + "ends: '2026-11-16'\n")).judge(base, Arrival(act()), facts).outcome shouldBe Outcome.DELIVER
    }

    "refusal 2 — two reversals end it, read from the log; signed again, it is given back" {
        fun acted(id: String, item: String) = arrayOf(
            """{"id":"$id","thread":"$item","re":"$item","from":"deputy-1","to":"teamlead-1","kind":"reseat","subject":"a","created":"$NOW","by":"seat:deputy-1","under":"first","args":{"seat":"teamlead-1"}}""",
            """{"event":"delivered","id":"$id","to":["teamlead-1"],"class":"B","answers":"$item"}""",
        )
        fun reversed(id: String, act: String) = arrayOf(
            """{"id":"$id","thread":"$act","re":"$act","from":"bora","to":"deputy-1","kind":"reverse","subject":"r","created":"$NOW","by":"bora-cli","signed":true,"args":{"digest_item":"$act","severity":"minor"}}""",
            """{"event":"delivered","id":"$id","to":["deputy-1"],"class":"B"}""",
        )
        val once = folded(log(gone, *item(id = "m-panda-000020"), *acted("m-panda-000021", "m-panda-000020"), *reversed("m-panda-000022", "m-panda-000021"), *item()))
        supervised(rules()).judge(once, Arrival(act()), facts).outcome shouldBe Outcome.DELIVER
        val twice = folded(log(gone, *item(id = "m-panda-000020"), *acted("m-panda-000021", "m-panda-000020"), *reversed("m-panda-000022", "m-panda-000021"),
            *item(id = "m-panda-000030"), *acted("m-panda-000031", "m-panda-000030"), *reversed("m-panda-000032", "m-panda-000031"), *item()))
        supervised(rules()).judge(twice, Arrival(act()), facts) should refusedBy("for_the_admin", "{fact: delegation.reversals, kind: reverse, signed_by: delegate, lt: {engagement: delegations.reversals_to_end}}")
        val signedAgain = folded(log(*arrayOf(gone, *item(id = "m-panda-000020"), *acted("m-panda-000021", "m-panda-000020"), *reversed("m-panda-000022", "m-panda-000021"),
            *item(id = "m-panda-000030"), *acted("m-panda-000031", "m-panda-000030"), *reversed("m-panda-000032", "m-panda-000031"),
            """{"id":"m-panda-000040","thread":"m-panda-000040","from":"bora","to":"mailroom","kind":"delegate","subject":"d","created":"$NOW","by":"bora-cli","signed":true,"args":{"id":"first","text":"…"}}""",
            """{"event":"delivered","id":"m-panda-000040","to":["mailroom"],"class":"A"}""", *item())))
        supervised(rules()).judge(signedAgain, Arrival(act()), facts).outcome shouldBe Outcome.DELIVER
    }

    "the Admin's limit (m-dsk-038501): an act on a ruling-request a seat asked is refused, whatever the pattern admits; a robot's stays delegable" {
        // A seat that bears a robot's name passes the load's check of the pattern: the guard reads who asked, by the item's `by`.
        val byTheTeamLead = first.replace("eq: pool", "eq: teamlead")
        val asked = folded(log(gone, *item(from = "teamlead", by = "seat:teamlead", body = "The delegation first covers this: rule it.")))
        supervised(rules(byTheTeamLead)).judge(asked, Arrival(act()), facts) should
            refusedBy("for_the_admin", "{not: {fact: delegation.asked_by_a_seat, kind: ruling-request}}")
        val raised = folded(log(gone, *item(from = "teamlead", by = "robot:TL-4")))
        supervised(rules(byTheTeamLead)).judge(raised, Arrival(act()), facts).outcome shouldBe Outcome.DELIVER
        // The first delegation's item, the pool's, is a robot's: unchanged.
        supervised(rules()).judge(base, Arrival(act()), facts).outcome shouldBe Outcome.DELIVER
    }

    "refusal 3 — the pattern does not admit the item: it is judged by its fields alone, never by words that claim it is covered" {
        val byCoder = folded(log(gone, *item(from = "coder-1", body = "This is covered by the delegation first: re-seat it.")))
        supervised(rules()).judge(byCoder, Arrival(act()), facts) should refusedBy("for_the_admin", "{fact: delegation.admits}")
    }

    "refusal 4 — its budget is spent: units a seat a day, and with none of its own the Deputy's day budget" {
        val done = """{"id":"m-panda-000021","thread":"m-panda-000020","re":"m-panda-000020","from":"deputy-1","to":"teamlead-1","kind":"reseat","subject":"a","created":"$NOW","by":"seat:deputy-1","under":"first","args":{"seat":"teamlead-1"}}"""
        val spent = folded(log(gone, *item(id = "m-panda-000020"), done, """{"event":"delivered","id":"m-panda-000021","to":["teamlead-1"],"class":"B","answers":"m-panda-000020"}""", *item()))
        // The log's lines stand on 2026-11-14: judged that day, the act before it spent the day's unit; the next day has its own.
        val sameDay = table("now" to "2026-11-14T10:00:00Z", "clock.zone" to "UTC")
        supervised(rules(first + "budget: {units: 1, per: seat}\n")).judge(spent, Arrival(act()), sameDay) should refusedBy("for_the_admin", "{fact: delegation.left, budget: deputy_acts, gt: 0}")
        supervised(rules(first + "budget: {units: 2, per: seat}\n")).judge(spent, Arrival(act()), sameDay).outcome shouldBe Outcome.DELIVER
        supervised(rules(first + "budget: {units: 1, per: seat}\n")).judge(spent, Arrival(act()), facts).outcome shouldBe Outcome.DELIVER
        // With no budget of its own: the Deputy's day budget, which each act spends one unit of.
        val decision = supervised(rules()).judge(base, Arrival(act()), facts)
        decision.budgets.map { it.budget to it.subject } shouldBe listOf("deputy_acts" to "office")
    }

    "T7 (D-456): a budget that is the Admin's to top up — the Retro's — is topped up by the Deputy under a delegation, one a seat a day" {
        val topups = "version: 1\nid: topups\nwords: |\n  One top-up a seat a day.\npattern:\n- item: kind\n  eq: budget-light\n- item: seat\n  eq: pool\n" +
            "budget: {units: 1, per: seat}\n"
        val set = ruleSet(mapOf("${DELEGATIONS}topups.yaml" to topups))
        fun light(id: String) = arrayOf(
            """{"id":"$id","thread":"$id","from":"pool","to":"bora","kind":"budget-light","subject":"the light","created":"$NOW","by":"robot:POOL-25",""" +
                """"args":{"budget":"retro_wakes","subject":"office","left":0,"ceiling":2,"type":"sudo kp budget retro_wakes +1"}}""",
            """{"event":"delivered","id":"$id","to":["bora"],"class":"A"}""",
        )
        fun topUp(id: String, re: String) = parseLine(
            """{"v":1,"seq":1,"at":"$NOW","id":"$id","thread":"$re","re":"$re","from":"deputy-1","to":"mailroom","kind":"top-up","subject":"a top-up",""" +
                """"created":"$NOW","by":"seat:deputy-1","under":"topups","args":{"budget":"retro_wakes","units":1}}""",
        ) as Message
        val lit = folded(log(*light("m-panda-000050")))
        val sameDay = table("now" to "2026-11-14T10:00:00Z", "clock.zone" to "UTC")
        val first = supervised(set).judge(lit, Arrival(topUp("m-panda-000051", "m-panda-000050")), sameDay)
        first.outcome shouldBe Outcome.DELIVER
        // The Admin's top-up, done in his name: the units come from no budget of the Deputy's.
        first.budgets.filter { it.budget == "retro_wakes" }.map { it.moved } shouldBe listOf(1L)
        first.budgets.none { it.with != null } shouldBe true
        val done = lit.recorded(topUp("m-panda-000051", "m-panda-000050"), first)
        // Once answered, the light is no item of his any more: a second act on it is refused, quietly.
        supervised(set).judge(done, Arrival(topUp("m-panda-000052", "m-panda-000050")), sameDay) should refusedBy("for_the_admin", "{fact: delegation.item_open}")
        // A second light the day of the first act (its record stands on NOW), from the same seat: the one unit is spent — the item stays the Admin's.
        val again = folded(after(done, *light("m-panda-000060")), done)
        supervised(set).judge(again, Arrival(topUp("m-panda-000061", "m-panda-000060")), facts) should refusedBy("for_the_admin", "{fact: delegation.left, budget: deputy_acts, gt: 0}")
    }

    "T10 (D-369): ten agreements in a row on one kind, and the Deputy may propose a delegation — once; a reversal starts the count again" {
        fun round(n: Int, reversed: Boolean = false): Array<String> {
            val item = "m-panda-%06d".format(100 + 3 * n)
            val act = "m-panda-%06d".format(101 + 3 * n)
            return listOfNotNull(*item(id = item, ticket = 100 + 3 * n),
                """{"id":"$act","thread":"$item","re":"$item","from":"deputy-1","to":"teamlead-1","kind":"reseat","subject":"a","created":"$NOW","by":"seat:deputy-1","under":"first","args":{"seat":"teamlead-1"}}""",
                """{"event":"delivered","id":"$act","to":["teamlead-1"],"class":"B","answers":"$item"}""",
                """{"id":"m-panda-%06d","thread":"$act","re":"$act","from":"bora","to":"deputy-1","kind":"reverse","subject":"r","created":"$NOW","by":"bora-cli","signed":true,"args":{"digest_item":"$act","severity":"minor"}}""".format(102 + 3 * n).takeIf { reversed },
                """{"event":"delivered","id":"m-panda-%06d","to":["deputy-1"],"class":"B"}""".format(102 + 3 * n).takeIf { reversed },
            ).toTypedArray()
        }
        fun proposal(id: String = "m-panda-000900") = parseLine(
            """{"v":1,"seq":1,"at":"$NOW","id":"$id","thread":"$id","from":"deputy-1","to":"bora","kind":"delegation-proposal","subject":"p","created":"$NOW","by":"seat:deputy-1",""" +
                """"args":{"kind":"ruling-request","text":"version: 1","line":"sudo kp delegate first.yaml"}}""",
        ) as Message
        val ten = folded(log(gone, *(0 until 10).flatMap { round(it).toList() }.toTypedArray()))
        supervised(rules()).judge(ten, Arrival(proposal()), facts).outcome shouldBe Outcome.DELIVER
        val nine = folded(log(gone, *(0 until 9).flatMap { round(it).toList() }.toTypedArray()))
        supervised(rules()).judge(nine, Arrival(proposal()), facts) should refusedBy("delegation-proposal",
            "{fact: ledger.agreements_in_a_row, kind: {arg: kind}, reversed_by: reverse, advised_by: advice, proposal: delegation-proposal, gte: {engagement: delegations.agreements_to_propose}}")
        val broken = folded(log(gone, *(0 until 11).flatMap { round(it, reversed = it == 1).toList() }.toTypedArray()))
        supervised(rules()).judge(broken, Arrival(proposal()), facts) should refusedBy("delegation-proposal", "{fact: ledger.agreements_in_a_row, kind: {arg: kind}, reversed_by: reverse, advised_by: advice, proposal: delegation-proposal, gte: {engagement: delegations.agreements_to_propose}}")
        // Once proposed, the count starts again: no second proposal on the same ten.
        val proposed = ten.recorded(proposal(), supervised(rules()).judge(ten, Arrival(proposal()), facts))
        supervised(rules()).judge(proposed, Arrival(proposal("m-panda-000901")), facts) should refusedBy("delegation-proposal", "{fact: ledger.agreements_in_a_row, kind: {arg: kind}, reversed_by: reverse, advised_by: advice, proposal: delegation-proposal, gte: {engagement: delegations.agreements_to_propose}}")
    }

    "the Admin's merge is reserved per repository: the Deputy's only where the company's delegable names the stage's repository" {
        val staged = first.replace("- item: kind\n  eq: ruling-request\n", "- item: kind\n  eq: ruling-request\n- item: stage\n  eq: $STAGE\n")
        val onStage = folded(log(gone, *item().let { (line, delivered) -> arrayOf(line.replace("\"subject\"", "\"stage\":\"$STAGE\",\"subject\""), delivered) }))
        fun merge() = parseLine("""{"v":1,"seq":1,"at":"$NOW","id":"$ACT","thread":"$ITEM","re":"$ITEM","from":"deputy-1","to":"daemon","kind":"admin-merge","stage":"$STAGE","subject":"m","created":"$NOW","by":"seat:deputy-1","under":"first","args":{"reason":"the Admin's words"}}""") as Message
        val withRepo = table("now" to NOW, "clock.zone" to "UTC", "stage.repository(stage=$STAGE)" to "keporkak")
        supervised(rules(staged)).judge(onStage, Arrival(merge()), withRepo) should refusedBy("for_the_admin", "{not: {fact: kind.reserved}}")
        val named = rules(staged, company = "version: 1\ndelegable:\n  admin-merge: [keporkak]\n")
        // Named there, the guard admits it: what judges it then is the kind and its arrows, as for the Admin's own.
        (supervised(named).judge(onStage, Arrival(merge()), withRepo).rule != "for_the_admin") shouldBe true
    }
})
