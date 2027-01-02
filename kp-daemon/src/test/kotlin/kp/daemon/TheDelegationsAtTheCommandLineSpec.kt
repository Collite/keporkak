package kp.daemon

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.ops.Performed
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val ROOT = Peer("root")

/** KP S5.10 T12: the first delegation, as the coder wrote it in scratch for the Admin to read and sign — not signed. */
private const val FIRST = "version: 1\nid: first\nwords: |\n  For one month: keep the top of the line alive, whether I am here or away.\n  When the office asks me to re-seat the TeamLead, the Principal, the Retro or the Reaper because it is gone, re-seat it.\n  When a job that was cut is to be asked again, ask it again.\n  When a budget that is mine to top up runs out — the Retro's wakes, the Reaper's wakes — top it up by one, once a seat a day.\n  Nothing else. Never restart the office: that is mine. A coder, a reviewer, QA or a stage's work is not in this: advise me.\n  In doubt, do not act: tell me what you would have done.\npattern:\n- item: kind\n  in: [ruling-request, budget-light]\n- item: seat\n  eq: pool\nends: '2027-02-01'\nbudget: {units: 1, per: seat}\n"

/**
 * KP/P5/S5.10 T3, T8 (contracts.md §6 "For S5.10", Amendment 137; D-367, D-370): `kp delegate <file> --dry` says in plain words what a
 * delegation would admit and which items open now it would have covered, and sends nothing — or the loader's words where it would be
 * refused; `sudo kp delegate <file>` sends `delegate` signed, and its `settings.write` writes, commits and pushes the file;
 * `kp delegations` lists those in force with their words, end, budget left, acts and reversals, then the ledger; `sudo kp undelegate`
 * takes one back. The seam: `kp` on a test office whose company's folder is a throwaway git repository, the file written for real.
 */
class TheDelegationsAtTheCommandLineSpec : FreeSpec({
    fun git(dir: Path, vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString(), "-c", "user.name=spec", "-c", "user.email=spec@example.invalid") + args)
            .redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $out" }
        return out.trim()
    }

    class DelegationsOffice : AutoCloseable {
        val repository: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "delegations-repo-")
        private val root: Path = TestOffice.copyOfTheRules().also { root ->
            val offices = root.resolve("pool/offices.yaml")
            offices.writeText(offices.readText().replace("project: {checkout: ~/Dev/keporkak/project, efforts: {KP: \".\", TOY: toy}}",
                "project: {checkout: $repository, efforts: {KP: \".\", TOY: toy}}\n    company: ${repository.resolve("company")}"))
        }
        private var held: TestOffice? = null
        private val files = RuleFiles(root, "panda")
        private val writer = SettingsWrite({ held?.office?.rules }, files, { cause ->
            git(repository, "add", "--all"); runCatching { git(repository, "commit", "--quiet", "-m", "project: $cause") }
            Performed.Ok(emptyMap())
        }, { git(it, "rev-parse", "HEAD") })
        val test = TestOffice(root, operations = Operations { request, done ->
            done(if (request.operation == "settings.write") writer.perform(request) else OperationResult.Ok())
        }).also { held = it }

        init {
            git(repository, "init", "--quiet", "--initial-branch=main")
            repository.resolve("README.md").writeText("a project\n")
            git(repository, "add", "--all"); git(repository, "commit", "--quiet", "-m", "start")
        }

        /** The Admin's file, in a folder of his own: not the company's. */
        fun file(text: String): String = Files.createTempDirectory(checkout.resolve("build"), "the-admins-").resolve("first.yaml").also { it.writeText(text) }.toString()

        fun kp(vararg args: String, peer: Peer = Peer("bora")) = test.kp(*args, peer = peer)
        override fun close() = test.close()
    }

    val first = "version: 1\nid: first\nwords: |\n  Re-seat the TeamLead, the Principal, the Retro or the Reaper when it is gone.\npattern:\n" +
        "- item: kind\n  eq: ruling-request\n- item: seat\n  eq: pool\nends: '2027-02-01'\nbudget: {units: 1, per: seat}\n"

    "kp delegations with none signed: the Deputy acts on nothing, and every item is the Admin's" {
        DelegationsOffice().use { office ->
            office.kp("delegations").text.lines().first() shouldBe "no delegation is in force: the Deputy acts on nothing — every item is yours"
        }
    }

    "kp delegate --dry: what it admits in plain words, its end, its budget, what it never touches — and nothing is sent" {
        DelegationsOffice().use { office ->
            val before = office.test.messages().size
            val dry = office.kp("delegate", office.file(first), "--dry").text.trimEnd().lines()
            dry.first() shouldBe "delegation first — a new one"
            dry shouldContain "it admits: items of the kind ruling-request, and asked by pool"
            dry shouldContain "it ends: at 2027-02-01"
            dry shouldContain "its budget: acts a day: 1, for each seat — the one it acts on, else the one that asks"
            dry.single { it.startsWith("never: ") } shouldContain "gauge-move"
            dry shouldContain "items open now: 0; it would have covered none"
            dry.last() shouldBe "nothing was sent: a dry delegation"
            office.test.messages().size shouldBe before
        }
    }

    "kp delegate --dry of a delegation the loader refuses: its words, and nothing sent" {
        DelegationsOffice().use { office ->
            val refused = office.kp("delegate", office.file(first.replace("eq: ruling-request", "in: [ruling-request, gauge-move]")), "--dry").text
            refused shouldStartWith "the delegation first would be refused, and nothing written:"
            refused shouldContain "it could admit 'gauge-move', which is reserved to the Admin's own signature"
        }
    }

    "the Admin's limit (m-dsk-038501): signed, a delegation that could admit a ruling-request a seat asked is refused at the load — nothing written" {
        DelegationsOffice().use { office ->
            val wide = first.replace("- item: seat\n  eq: pool\n", "- item: seat\n  in: [pool, principal-1]\n")
            check(wide != first)
            office.kp("delegate", office.file(wide), "--dry").text shouldContain "it could admit a 'ruling-request' a seat asked, which only the Admin answers"
            val signed = office.kp("delegate", office.file(wide), peer = ROOT).text
            signed shouldContain "it could admit a 'ruling-request' a seat asked"
            office.repository.resolve("company/delegations/first.yaml").exists() shouldBe false
        }
    }

    "sudo kp delegate: signed, written, committed — kp delegations lists it in force; sudo kp undelegate takes it back" {
        DelegationsOffice().use { office ->
            val signed = office.kp("delegate", office.file(first), peer = ROOT).text
            signed shouldStartWith "delivered "
            signed shouldContain "settings.write: the company's settings at"
            office.repository.resolve("company/delegations/first.yaml").readText() shouldBe first
            val listed = office.kp("delegations").text.lines()
            listed.first() shouldStartWith "first · "
            listed.first() shouldContain "acts: 0 · reversals: 0"
            listed shouldContain "   Re-seat the TeamLead, the Principal, the Retro or the Reaper when it is gone."
            listed shouldContain "the ledger: no act and no advice yet"
            office.kp("undelegate", "first", peer = ROOT).text shouldContain "settings.write: the company's settings at"
            office.kp("delegations").text.lines().first() shouldBe "no delegation is in force: the Deputy acts on nothing — every item is yours"
        }
    }

    "T8, T9: the Deputy's act is in the ledger and in the day's acts of kp inbox with the line that reverses it; reversed, it is counted and kp says what stays" {
        DelegationsOffice().use { office ->
            val any = "version: 1\nid: asks\nwords: |\n  Answer the rulings the pool asks, as I would.\npattern:\n- item: kind\n  eq: ruling-request\n- item: seat\n  eq: pool\n"
            office.kp("delegate", office.file(any), peer = ROOT).text shouldContain "settings.write: the company's settings at"
            // The pool's robot, played by a rehearsal: a ruling-request a seat asked is never the Deputy's (m-dsk-038501).
            val asked = (office.test.office.submit(kp.mailroom.Sender.Script("pool", "the-ledger"), kotlinx.serialization.json.Json.parseToJsonElement(
                """{"kind": "ruling-request", "to": "bora", "subject": "a re-seat", "args": {"happened": "The TeamLead is gone.", "work": "Nothing moves.",
                "type": ["sudo kp rule <n> reseat seat=teamlead-1"], "default": "reseat", "citation": "T-81", "seat": "teamlead-1"}}""",
            ) as kotlinx.serialization.json.JsonObject) as kp.mailroom.Offer.Answered).answer
            withClue("$asked") { asked.status shouldBe kp.mailroom.Status.DELIVERED }
            val act = office.test.send("deputy-1", """{"kind": "ruling", "re": "${asked.id}", "under": "asks", "subject": "re-seat", "args": {"outcome": "reseat", "seat": "teamlead-1"}}""")
            withClue("$act") { act.status shouldBe kp.mailroom.Status.DELIVERED }

            val ledger = office.kp("delegations").text.lines()
            ledger.first() shouldContain "acts: 1 · reversals: 0"
            withClue(ledger.joinToString("\n")) { ledger.single { it.startsWith("   ") && act.id in it } } shouldContain "under asks · acted: ruling · item ${asked.id} (ruling-request from pool) · you: let it stand · agreed"
            val inbox = office.kp("inbox").text.lines()
            withClue(inbox.joinToString("\n")) { inbox.single { "act ${act.id}" in it } } shouldContain "the Deputy, for you, under asks: ruling re ${asked.id}"
            inbox shouldContain "   sudo kp reverse ${act.id} minor"

            val reversed = office.kp("reverse", act.id, "minor", peer = ROOT).text
            reversed shouldStartWith "delivered "
            reversed shouldContain "the Deputy's act ${act.id} under asks, reversed and counted against it: what it did has no undo, and stays"
            office.kp("delegations").text.lines().first() shouldContain "acts: 1 · reversals: 1"
        }
    }

    "T12, the rehearsal: the first delegation in force — a seat gone at night is re-seated, the act is listed, a second top-up the same day reaches the Admin" {
        DelegationsOffice().use { office ->
            office.kp("delegate", office.file(FIRST), peer = ROOT).text shouldContain "settings.write: the company's settings at"
            office.kp("away", peer = ROOT).text shouldStartWith "delivered "
            fun pool(input: String) = office.test.office.submit(kp.mailroom.Sender.Script("pool", "the-first-delegation"), kotlinx.serialization.json.Json.parseToJsonElement(input) as kotlinx.serialization.json.JsonObject)
                .let { (it as kp.mailroom.Offer.Answered).answer }
            fun deputy(input: String) = office.test.send("deputy-1", input)

            // Night: the TeamLead is gone and the office asks the Admin. The delegation admits the item — it is not held for his return;
            // the Deputy's robot wakes its seat for it (DEP-17).
            val gone = pool("""{"kind": "ruling-request", "to": "bora", "subject": "the TeamLead is gone", "args": {"happened": "teamlead-1 is gone.",
                "work": "Nothing of the stages moves.", "type": ["sudo kp rule <n> reseat seat=teamlead-1"], "default": "reseat", "citation": "T-81", "seat": "teamlead-1"}}""")
            withClue("$gone") { gone.status shouldBe kp.mailroom.Status.DELIVERED }
            val woken = office.test.office.counted().filterIsInstance<kp.model.Op>().filter { it.op == "seat.wake" && it.phase == "requested" }
            woken.any { (it.with?.get("role") as? kotlinx.serialization.json.JsonPrimitive)?.content == "deputy" } shouldBe true
            val reseated = deputy("""{"kind": "ruling", "re": "${gone.id}", "under": "first", "subject": "re-seat", "args": {"outcome": "reseat", "seat": "teamlead-1"}}""")
            withClue("$reseated") { reseated.status shouldBe kp.mailroom.Status.DELIVERED }

            // A budget of the Admin's to top up runs out: one top-up, under the delegation, in his name.
            fun light() = pool("""{"kind": "budget-light", "to": "bora", "subject": "the Retro's wakes", "args": {"budget": "retro_wakes", "subject": "office",
                "left": 0, "ceiling": 2, "type": "sudo kp budget retro_wakes +1"}}""")
            val first = light()
            val topped = deputy("""{"kind": "top-up", "to": "mailroom", "re": "${first.id}", "under": "first", "subject": "top-up", "args": {"budget": "retro_wakes", "units": 1}}""")
            withClue("$topped") { topped.status shouldBe kp.mailroom.Status.DELIVERED }
            // A second the same day: the delegation's unit for that seat is spent — refused, nothing held: the item is the Admin's.
            val second = light()
            val again = deputy("""{"kind": "top-up", "to": "mailroom", "re": "${second.id}", "under": "first", "subject": "top-up", "args": {"budget": "retro_wakes", "units": 1}}""")
            again should refusedBy("for_the_admin", """{"fact":"delegation.left","budget":"deputy_acts","gt":0}""")

            // In the morning: both acts listed, each with the line that reverses it; the second light waits for the Admin.
            val inbox = office.kp("inbox").text
            inbox shouldContain "act ${reseated.id} · the Deputy, for you, under first: ruling re ${gone.id}"
            inbox shouldContain "act ${topped.id} · the Deputy, for you, under first: top-up re ${first.id}"
            inbox shouldContain second.id
            office.kp("delegations").text.lines().first() shouldContain "acts: 2 · reversals: 0"
        }
    }

    "unsigned, a delegation is refused: only the Admin's own signature gives one" {
        DelegationsOffice().use { office ->
            office.kp("delegate", office.file(first)).text shouldContain "refused"
        }
    }
})
