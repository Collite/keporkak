package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Op
import kp.model.Refused
import kp.model.Rules
import kp.ops.Performed
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val ROOT = Peer("root")
private const val REPORT = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "in review", "after_approval": "the exit"}}"""

/**
 * KP/P5/S5.8 T7, T9, T10, T13 and the DONE's rehearsal (contracts.md §6 "For S5.8", Amendment 132): `kp settings` prints each gauge's
 * position by scope and its preset; `kp gauge … --dry` prints what would change and sends nothing; `sudo kp gauge` sends `gauge`
 * signed, and its `settings.write` writes, commits and pushes the file — the next judgement reads the new position, and the log holds
 * the commit it names; `sudo kp budget set` the same of an allotment; `kp status` names a gauge not at Bora's and a stray change. The
 * seam: `kp` on a test office whose company's folder and project are a throwaway git repository, the settings written for real.
 */
class TheSettingsAtTheCommandLineSpec : FreeSpec({
    fun git(dir: Path, vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString(), "-c", "user.name=spec", "-c", "user.email=spec@example.invalid") + args)
            .redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $out" }
        return out.trim()
    }

    /**
     * A test office whose pool puts panda's project and company's folder in a throwaway repository, and whose settings.write is real;
     * [committed]: its rule files a git checkout of their own, committed once — a product checkout, whose `rules` records name a commit.
     */
    class SettingsOffice(committed: Boolean = false) : AutoCloseable {
        val repository: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "settings-repo-")
        private val root: Path = TestOffice.copyOfTheRules().also { root ->
            val offices = root.resolve("pool/offices.yaml")
            offices.writeText(offices.readText().replace("project: {checkout: ~/Dev/keporkak/project, efforts: {KP: \".\", TOY: toy}}",
                "project: {checkout: $repository, efforts: {KP: \".\", TOY: toy}}\n    company: ${repository.resolve("company")}"))
            if (committed) { git(root, "init", "--quiet"); git(root, "add", "--all"); git(root, "commit", "--quiet", "-m", "the rules") }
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

        fun kp(vararg args: String, peer: Peer = Peer("bora")) = test.kp(*args, peer = peer)
        override fun close() = test.close()
    }

    "kp settings: each gauge at Bora's preset with no setting, the zone the machine's; kp status says every gauge is at Bora's" {
        SettingsOffice().use { office ->
            val settings = office.kp("settings").text.lines()
            settings.first() shouldBe "settings · company at no commit — none written · project at no commit — none written"
            settings shouldContain "stops · bora — Bora's (preset) · company: — · project: —"
            office.kp("status").text.lines() shouldContain "settings: every gauge at bora's"
        }
    }

    "kp gauge --dry: the two columns side by side and the phases whose own position differs — nothing is sent" {
        SettingsOffice().use { office ->
            val before = office.test.messages().size
            val dry = office.kp("gauge", "approves", "careful", "--dry").text.trimEnd().lines()
            dry.first() shouldStartWith "approves · what the Admin approves — a kind's class where its own cases say none · bora (preset) → careful (company)"
            dry shouldContain "   merge: C → B   ← changes"
            dry shouldContain "   phase-exit-request: B → B"
            dry shouldContain "phases whose own position differs: none"
            dry.last() shouldBe "nothing was sent: a dry move"
            office.kp("gauge", "approves", "autonomous", "--dry").text shouldContain "the position 'autonomous' is not built: the loader refuses it, and nothing would change"
            office.test.messages().size shouldBe before
        }
    }

    "the rehearsal: a gauge moved with --now changes at which count a message is refused, and the log holds the commit the judgement names" {
        SettingsOffice().use { office ->
            // Bora's column: the budget decides — the Admin's two units let the teamlead send eight reports of a day.
            office.kp("budget", "status_reports", "+2", "teamlead", peer = ROOT).code shouldBe 0
            repeat(7) { office.test.send("teamlead", REPORT).status shouldBe kp.mailroom.Status.DELIVERED }
            val dry = office.kp("gauge", "status_reports", "careful", "--dry").text
            val moved = office.kp("gauge", "status_reports", "careful", "--now", peer = ROOT).text
            // The careful column: the cap decides, six a day whatever was added — the eighth is refused.
            val eighth = office.test.send("teamlead", REPORT)
            val settings = office.kp("settings").text
            val status = office.kp("status").text

            moved shouldStartWith "delivered "
            moved shouldContain "settings.write: the company's settings at "
            eighth.status shouldBe kp.mailroom.Status.REFUSED
            val lines = office.test.office.lines().map { it.entry }
            val commit = (lines.filterIsInstance<Op>().last { it.op == "settings.write" }.result!!["commit"] as kotlinx.serialization.json.JsonPrimitive).content
            lines.filterIsInstance<Rules>().last().settings shouldBe mapOf("company" to commit)
            lines.filterIsInstance<Refused>().single { it.id == eighth.id }.requirement shouldContain "max_fires: {gauge: status_reports} = 6, careful (company)"
            git(office.repository, "show", "$commit:company/settings.yaml") shouldContain "status_reports: {position: 'careful', by: 'bora'"
            settings shouldContain "status_reports · careful — the careful preset's (company) · company: careful (bora, "
            status shouldContain "settings: not bora's — status_reports at careful (company)"
            val folder = checkout.resolve("build/rehearsals").also { Files.createDirectories(it) }
            Files.writeString(folder.resolve("s5.8-settings.txt"),
                "$ kp gauge status_reports careful --dry\n$dry\n$ sudo kp gauge status_reports careful --now\n$moved\n$ kp settings\n$settings\n$ kp status\n$status")
        }
    }

    "a position not built: the move is delivered, settings.write fails with the loader's words, and the set in force stays" {
        SettingsOffice().use { office ->
            val hash = office.test.office.rules.hash
            val moved = office.kp("gauge", "approves", "autonomous", "--now", peer = ROOT)
            moved.code shouldBe 1
            moved.text shouldContain "settings.write: failed — the company's settings would not load, and nothing was written: settings/company.yaml: gauges.approves: the position 'autonomous' is not built"
            office.test.office.rules.hash shouldBe hash
        }
    }

    "a working file edited by hand changes no judgement and is a stray change, in kp status and to the Admin" {
        SettingsOffice().use { office ->
            office.kp("gauge", "stops", "careful", "--now", peer = ROOT).code shouldBe 0
            val hash = office.test.office.rules.hash
            office.repository.resolve("company/settings.yaml").writeText("version: 1\ngauges:\n  stops: {position: bora}\n")
            office.test.office.reloadIfChanged() shouldBe null
            office.test.office.rules.hash shouldBe hash
            office.kp("status").text shouldContain "stray: the company's settings"
            office.kp("status").text shouldContain "restore --source="
            office.test.office.lines().map { it.entry }.filterIsInstance<Op>().last { it.op == "notify.bora" && it.phase == "requested" }.with!!.toString() shouldContain "a stray change"
        }
    }

    "Where it breaks, T6: kp check replays each judgement under the position of its own time — the careful column's refusal, though the gauge is back at Bora's" {
        SettingsOffice(committed = true).use { office ->
            office.kp("budget", "status_reports", "+2", "teamlead", peer = ROOT).code shouldBe 0
            repeat(7) { office.test.send("teamlead", REPORT).status shouldBe kp.mailroom.Status.DELIVERED }
            office.kp("gauge", "status_reports", "careful", "--now", peer = ROOT).code shouldBe 0
            office.test.send("teamlead", REPORT).status shouldBe kp.mailroom.Status.REFUSED
            office.kp("gauge", "status_reports", "bora", "--now", peer = ROOT).code shouldBe 0
            office.test.office.lines().map { it.entry }.filterIsInstance<kp.model.Rules>().map { it.settings }.distinct().size shouldBe 3

            val check = office.kp("check", office.test.office.project.resolve("mail").toString())

            check.text.lines() shouldContain "12 messages re-judged: every recorded outcome is reproduced"
            check.code shouldBe 0
        }
    }

    "KP S5.9 T4 (D-455): a company's move without --now — refused until S5.9 (m-dsk-036048) — is written with now false, and its answer says it waits for the next hand-over" {
        SettingsOffice().use { office ->
            val moved = office.kp("gauge", "stops", "careful", peer = ROOT)
            moved.code shouldBe 0
            moved.text shouldContain "settings.write: the company's settings at "
            moved.text shouldContain "said without --now: it waits for the next hand-over — a running phase reads what it read"
            office.repository.resolve("company/settings.yaml").readText() shouldContain "stops: {position: 'careful', by: 'bora'"
            office.repository.resolve("company/settings.yaml").readText().contains("now: true") shouldBe false
            // A phase never handed over reads what it read: Bora's preset.
            office.kp("settings").text shouldContain "stops · bora — Bora's (preset)"
        }
    }

    "sudo kp budget set: the company's allotment, written and committed; unsigned, refused and nothing written" {
        SettingsOffice().use { office ->
            office.kp("budget", "set", "stuck", "4").code shouldBe 1
            office.test.office.lines().map { it.entry }.filterIsInstance<Op>().none { it.op == "settings.write" } shouldBe true
            office.kp("budget", "set", "stuck", "4", peer = ROOT).text shouldContain "settings.write: the company's settings at "
            office.kp("settings").text shouldContain "allotment stuck · 4 from its next window · bora "
            office.kp("budget", "set", "stuck").code shouldBe ControlSocket.USAGE
        }
    }
})
