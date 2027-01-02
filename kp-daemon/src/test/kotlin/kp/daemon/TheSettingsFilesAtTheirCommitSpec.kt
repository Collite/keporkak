package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.ops.Performed
import kp.rules.COMPANY_SETTINGS
import kp.rules.PROJECT_SETTINGS
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P5/S5.8 T1, T2, T3, T7, T10 (architecture.md §10.1, §10.4; D-421, D-422, D-449, D-461): the daemon reads the company's settings —
 * the `settings.yaml` of the folder the office's `company` names — and the project's, at the project checkout's root, as the commits
 * the log names hold them, never as the working files are; a working file that differs is a stray change, named with the line that
 * undoes it. `settings.write` puts the file through the loader first — a position not built is refused, and nothing is written —
 * then writes, commits and pushes it; its `ok` names the commit. The seam: [RuleFiles] and [SettingsWrite] on a throwaway keporkak
 * checkout and a throwaway project repository, real git.
 */
class TheSettingsFilesAtTheirCommitSpec : StringSpec({
    /** A keporkak checkout's rule files whose office `dsk` has its project and its company's folder in [project]. */
    fun keporkakFor(project: Path): Path {
        val root = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "settings-root-")
        listOf("rules", "robots", "pool", "agents").forEach { folder ->
            checkout.resolve(folder).toFile().copyRecursively(root.resolve(folder).toFile())
        }
        val offices = root.resolve("pool/offices.yaml")
        offices.writeText(offices.readText().replace("project: {checkout: ~/Dev/keporkak/project, efforts: {KP: \".\", TOY: toy, KT: kt, KB: kb}}",
            "project: {checkout: $project, efforts: {KP: \".\", TOY: toy, KT: kt, KB: kb}}").replace("company: ~/Dev/keporkak/project/company", "company: ${project.resolve("company")}"))
        check(project.toString() in offices.readText()) { "the offices' file names no throwaway places" }
        return root
    }

    fun git(dir: Path, vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString(), "-c", "user.name=spec", "-c", "user.email=spec@example.invalid") + args)
            .redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $out" }
        return out.trim()
    }

    fun project(): Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "settings-project-").also {
        git(it, "init", "--quiet", "--initial-branch=main")
        it.resolve("README.md").writeText("a project\n")
        git(it, "add", "--all"); git(it, "commit", "--quiet", "-m", "start")
    }

    fun commit(project: Path, file: String, text: String): String {
        project.resolve(file).also { it.parent.createDirectories() }.writeText(text)
        git(project, "add", "--all"); git(project, "commit", "--quiet", "-m", "settings")
        return git(project, "rev-parse", "HEAD")
    }

    val careful = "version: 1\ngauges:\n  stops: {position: careful, by: bora, at: '2027-01-02T08:00:00Z', now: true}\n"

    "T1: with no commit named no settings are read; with one, the file as it holds it — and the hash covers it" {
        val project = project()
        val files = RuleFiles(keporkakFor(project), "dsk")
        val sha = commit(project, "company/settings.yaml", careful)

        val none = files.read(emptyMap())
        none.keys.filter { it.startsWith("settings/") } shouldBe emptyList()
        val read = files.read(mapOf("company" to sha))
        read[COMPANY_SETTINGS] shouldBe careful
        (read as ReadTexts).settings shouldBe mapOf("company" to sha)
        rulesHash(read) shouldNotBe rulesHash(none)
        InForceRules.of(read).first!!.ruleSet.settings.company!!.gauges.getValue("stops").position shouldBe "careful"
    }

    "T2: a working file edited by hand changes nothing — the commit's text is read — and it is a stray change with its undo line" {
        val project = project()
        val files = RuleFiles(keporkakFor(project), "dsk")
        val sha = commit(project, "company/settings.yaml", careful)
        project.resolve("company/settings.yaml").writeText(careful.replace("careful", "bora"))

        files.read(mapOf("company" to sha))[COMPANY_SETTINGS] shouldBe careful
        val stray = files.strays(mapOf("company" to sha)).single()
        stray.scope shouldBe "company"
        stray.undo shouldBe "git -C ${project.toRealPath()} restore --source=$sha -- company/settings.yaml"
        stray.line shouldContain "a stray change, which changes nothing"
        git(project, "restore", "--source=$sha", "--", "company/settings.yaml")
        files.strays(mapOf("company" to sha)) shouldBe emptyList()
        // A file made by hand where no commit is in force is a stray change too, and the project's file is read as the company's is.
        project.resolve("settings.yaml").writeText("version: 1\n")
        files.strays(mapOf("company" to sha)).single().undo shouldBe "rm ${project.resolve("settings.yaml")}"
    }

    "T2: a commit the repository does not hold gives a text the loader refuses — no other settings are put in force" {
        val project = project()
        val files = RuleFiles(keporkakFor(project), "dsk")
        val (set, loaded) = InForceRules.of(files.read(mapOf("project" to "0123456789abcdef0123456789abcdef01234567")))
        set shouldBe null
        loaded.problems.map { it.file } shouldContain PROJECT_SETTINGS
    }

    /** [inForce]: the commits the log names for the settings in force — none, or the last write's. */
    fun writer(root: Path, pushRefused: Boolean = false, clock: Instant = Instant.parse("2027-01-02T09:00:00Z"), inForce: Map<String, String> = emptyMap()): SettingsWrite {
        val files = RuleFiles(root, "dsk")
        return SettingsWrite({ InForceRules.of(files.read(inForce)).first }, files, { cause ->
            val project = files.settingsFile("project")!!.repository!!
            git(project, "add", "--all")
            runCatching { git(project, "commit", "--quiet", "-m", "project: $cause") }
            if (pushRefused) Performed.Failed("the push to origin was refused: another office pushed first") else Performed.Ok(emptyMap())
        }, { repository -> git(repository, "rev-parse", "HEAD") }, { clock }, java.time.ZoneId.of("Europe/Prague"))
    }

    fun request(vararg with: Pair<String, Any?>) = OperationRequest("settings.write", "m-dsk-000042", Datum.Fields(with.associate { (key, value) -> key to Datum.of(value) }))

    "T7: a move is written, committed and pushed: its ok names the scope and the commit, which holds the file the loader takes" {
        val project = project()
        val root = keporkakFor(project)
        val result = writer(root).perform(request("gauge" to "stops", "position" to "careful", "scope" to "company")) as OperationResult.Ok
        val fields = result.result.fields
        fields["scope"] shouldBe Datum.Text("company")
        fields["pushed"] shouldBe Datum.Bool(true)
        val commit = (fields["commit"] as Datum.Text).value
        val text = git(project, "show", "$commit:company/settings.yaml")
        text shouldContain "stops: {position: 'careful', by: 'bora', at: '2027-01-02T09:00:00Z'}"
        // The first write names the company's zone, the machine's — a setting from then on (T12).
        text shouldContain "zone: 'Europe/Prague'"
        InForceRules.of(RuleFiles(root, "dsk").read(mapOf("company" to commit))).first!!.ruleSet.settings.company!!.zone shouldBe "Europe/Prague"
    }

    "T8, T10: a phase's move said --now goes into the project's file; an allotment into the company's" {
        val project = project()
        val root = keporkakFor(project)
        (writer(root).perform(request("gauge" to "stops", "position" to "careful", "scope" to "phase", "phase" to "KP/P5", "now" to true)) as OperationResult.Ok)
            .result.fields["scope"] shouldBe Datum.Text("project")
        project.resolve("settings.yaml").readText() shouldContain "phases:\n  KP/P5:\n    stops: {position: 'careful', by: 'bora', at: '2027-01-02T09:00:00Z', now: true}"
        (writer(root).perform(request("budget" to "stuck", "units" to 4)) as OperationResult.Ok).result.fields["scope"] shouldBe Datum.Text("company")
        project.resolve("company/settings.yaml").readText() shouldContain "allotments:\n  stuck: {units: 4, by: 'bora', at: '2027-01-02T09:00:00Z'}"
    }

    "review-095 B1 (D-455, T8): a phase's move said without --now waits for the hand-over — the phase's position said --now stays in force; a later --now move takes the waiting one's place" {
        val project = project()
        val root = keporkakFor(project)
        fun commitOf(result: OperationResult) = ((result as OperationResult.Ok).result.fields["commit"] as Datum.Text).value
        fun seen(commit: String) = kp.engine.positionOf(InForceRules.of(RuleFiles(root, "dsk").read(mapOf("project" to commit))).first!!.ruleSet, "stops", "KP/P5").toString()
        val first = commitOf(writer(root).perform(request("gauge" to "stops", "position" to "careful", "scope" to "phase", "phase" to "KP/P5", "now" to true)))
        seen(first) shouldBe "careful (phase KP/P5)"

        val second = commitOf(writer(root, inForce = mapOf("project" to first)).perform(request("gauge" to "stops", "position" to "bora", "scope" to "phase", "phase" to "KP/P5")))

        seen(second) shouldBe "careful (phase KP/P5)"
        val settings = InForceRules.of(RuleFiles(root, "dsk").read(mapOf("project" to second))).first!!.ruleSet.settings.project!!
        settings.waiting["KP/P5"]!!["stops"]!!.position shouldBe "bora"
        git(project, "show", "$second:settings.yaml") shouldContain "waiting:\n  KP/P5:\n    stops: {position: 'bora', by: 'bora', at: '2027-01-02T09:00:00Z'}"

        val third = commitOf(writer(root, inForce = mapOf("project" to second)).perform(request("gauge" to "stops", "position" to "bora", "scope" to "phase", "phase" to "KP/P5", "now" to true)))
        seen(third) shouldBe "bora (phase KP/P5)"
        InForceRules.of(RuleFiles(root, "dsk").read(mapOf("project" to third))).first!!.ruleSet.settings.project!!.waiting shouldBe emptyMap()
    }

    "T4, T7: a position not built is refused by the loader — nothing is written, nothing committed; a budget only counted too" {
        val project = project()
        val root = keporkakFor(project)
        val head = git(project, "rev-parse", "HEAD")
        val refused = writer(root).perform(request("gauge" to "approves", "position" to "autonomous", "scope" to "company")) as OperationResult.Failed
        refused.reason shouldStartWith "the company's settings would not load, and nothing was written: $COMPANY_SETTINGS: gauges.approves: the position 'autonomous' is not built"
        project.resolve("company/settings.yaml").exists() shouldBe false
        git(project, "rev-parse", "HEAD") shouldBe head
        (writer(root).perform(request("budget" to "turns", "units" to 3)) as OperationResult.Failed).reason shouldContain "the budget is only counted"
    }

    "T7: a push that is refused leaves the commit in force here — pushed false, with the reason" {
        val project = project()
        val result = writer(keporkakFor(project), pushRefused = true).perform(request("gauge" to "stops", "position" to "careful", "scope" to "project")) as OperationResult.Ok
        result.result.fields["pushed"] shouldBe Datum.Bool(false)
        (result.result.fields["reason"] as Datum.Text).value shouldContain "another office pushed first"
        git(project, "show", "${(result.result.fields["commit"] as Datum.Text).value}:settings.yaml") shouldContain "stops: {position: 'careful'"
    }
})
