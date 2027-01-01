package kp.daemon

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.ops.Performed
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val ROOT = Peer("root")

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
            dry shouldContain "its budget: 1 act for each asking seat a day"
            dry.single { it.startsWith("never: ") } shouldContain "gauge-move"
            dry shouldContain "of the 0 items open now it would have covered none"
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
            val any = "version: 1\nid: asks\nwords: |\n  Answer the rulings the pool asks, as I would.\npattern:\n- item: kind\n  eq: ruling-request\n"
            office.kp("delegate", office.file(any), peer = ROOT).text shouldContain "settings.write: the company's settings at"
            val asked = office.test.send("pool-1", """{"kind": "ruling-request", "to": "bora", "subject": "a re-seat", "args": {"happened": "The TeamLead is gone.",
                "work": "Nothing moves.", "type": ["sudo kp rule <n> reseat seat=teamlead-1"], "default": "reseat", "citation": "T-81", "seat": "teamlead-1"}}""")
            withClue("$asked") { asked.status shouldBe kp.mailroom.Status.DELIVERED }
            val act = office.test.send("deputy-1", """{"kind": "ruling", "re": "${asked.id}", "under": "asks", "subject": "re-seat", "args": {"outcome": "reseat", "seat": "teamlead-1"}}""")
            withClue("$act") { act.status shouldBe kp.mailroom.Status.DELIVERED }

            val ledger = office.kp("delegations").text.lines()
            ledger.first() shouldContain "acts: 1 · reversals: 0"
            withClue(ledger.joinToString("\n")) { ledger.single { it.startsWith("   ") && act.id in it } } shouldContain "under asks · acted: ruling · item ${asked.id} (ruling-request from pool-1) · you: let it stand · agreed"
            val inbox = office.kp("inbox").text.lines()
            withClue(inbox.joinToString("\n")) { inbox.single { "act ${act.id}" in it } } shouldContain "the Deputy, for you, under asks: ruling re ${asked.id}"
            inbox shouldContain "   sudo kp reverse ${act.id} minor"

            val reversed = office.kp("reverse", act.id, "minor", peer = ROOT).text
            reversed shouldStartWith "delivered "
            reversed shouldContain "the Deputy's act ${act.id} under asks, reversed and counted against it: what it did has no undo, and stays"
            office.kp("delegations").text.lines().first() shouldContain "acts: 1 · reversals: 1"
        }
    }

    "unsigned, a delegation is refused: only the Admin's own signature gives one" {
        DelegationsOffice().use { office ->
            office.kp("delegate", office.file(first)).text shouldContain "refused"
        }
    }
})
