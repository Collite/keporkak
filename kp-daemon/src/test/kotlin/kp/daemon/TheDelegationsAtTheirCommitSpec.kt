package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.ops.Performed
import kp.rules.DELEGATIONS
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P5/S5.10 T1, T3 (contracts.md §3, §4 "For S5.10", Amendment 137; D-367, D-430; architecture.md §10.1, §10.6): a delegation is a
 * file of the company's settings folder, `delegations/<id>.yaml`, read — as the settings are — at the commit of the last settings write,
 * never as the working file is. The Admin's `delegate` is that settings write: the file is put through the loader first — a field its
 * pattern may not read, or a reserved kind it could admit, and nothing is written — then written, committed and pushed; `undelegate`
 * takes it out the same way. The seam: [RuleFiles] and [SettingsWrite] on a throwaway keporkak checkout and project, real git.
 */
class TheDelegationsAtTheirCommitSpec : StringSpec({
    fun git(dir: Path, vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString(), "-c", "user.name=spec", "-c", "user.email=spec@example.invalid") + args)
            .redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $out" }
        return out.trim()
    }

    fun project(): Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "delegations-project-").also {
        git(it, "init", "--quiet", "--initial-branch=main")
        it.resolve("README.md").writeText("a project\n")
        git(it, "add", "--all"); git(it, "commit", "--quiet", "-m", "start")
    }

    fun keporkakFor(project: Path): Path {
        val root = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "delegations-root-")
        listOf("rules", "robots", "pool", "agents").forEach { folder -> checkout.resolve(folder).toFile().copyRecursively(root.resolve(folder).toFile()) }
        val offices = root.resolve("pool/offices.yaml")
        offices.writeText(offices.readText().replace("project: {checkout: ~/Dev/keporkak/project, efforts: {KP: \".\", TOY: toy, KT: kt, KB: kb}}",
            "project: {checkout: $project, efforts: {KP: \".\", TOY: toy, KT: kt, KB: kb}}").replace("company: ~/Dev/keporkak/project/company", "company: ${project.resolve("company")}"))
        check(project.toString() in offices.readText()) { "the offices' file names no throwaway places" }
        return root
    }

    fun writer(root: Path, inForce: Map<String, String> = emptyMap()): SettingsWrite {
        val files = RuleFiles(root, "dsk")
        return SettingsWrite({ InForceRules.of(files.read(inForce)).first }, files, { cause ->
            val project = files.settingsFile("project")!!.repository!!
            git(project, "add", "--all")
            runCatching { git(project, "commit", "--quiet", "-m", "project: $cause") }
            Performed.Ok(emptyMap())
        }, { repository -> git(repository, "rev-parse", "HEAD") }, { Instant.parse("2027-01-02T09:00:00Z") }, java.time.ZoneId.of("Europe/Prague"))
    }

    fun request(vararg with: Pair<String, Any?>) = OperationRequest("settings.write", "m-dsk-000042", Datum.Fields(with.associate { (key, value) -> key to Datum.of(value) }))
    fun commitOf(result: OperationResult): String {
        check(result is OperationResult.Ok) { "failed: ${(result as OperationResult.Failed).reason}" }
        return (result.result.fields["commit"] as Datum.Text).value
    }

    val first = "version: 1\nid: first\nwords: |\n  Re-seat the top of the line when it is gone.\npattern:\n- item: kind\n  eq: ruling-request\n- item: seat\n  eq: pool\n"

    "T3, T1: delegate writes the file, commits it, and the office reads it at that commit — an edit of the working file changes nothing" {
        val project = project()
        val root = keporkakFor(project)
        val commit = commitOf(writer(root).perform(request("delegation" to "first", "text" to first)))
        project.resolve("company/delegations/first.yaml").readText() shouldBe first
        git(project, "show", "$commit:company/delegations/first.yaml") shouldBe first.trimEnd()
        val files = RuleFiles(root, "dsk")
        files.read(mapOf("company" to commit))["${DELEGATIONS}first.yaml"] shouldBe first
        InForceRules.of(files.read(mapOf("company" to commit))).first!!.ruleSet.delegations.keys shouldBe setOf("first")
        // An edit by hand is no settings write: the commit in force is what is read.
        project.resolve("company/delegations/first.yaml").writeText(first.replace("eq: pool", "eq: coder"))
        project.resolve("company/delegations/second.yaml").writeText(first.replace("id: first", "id: second"))
        InForceRules.of(files.read(mapOf("company" to commit))).first!!.ruleSet.delegations.getValue("first").pattern.toString() shouldContain "pool"
        InForceRules.of(files.read(mapOf("company" to commit))).first!!.ruleSet.delegations.keys shouldBe setOf("first")
        // Before the first settings write none is read, whatever the folder holds.
        InForceRules.of(files.read(emptyMap())).first!!.ruleSet.delegations shouldBe emptyMap()
    }

    "T3, T2: a delegation the loader refuses is not written — a field not admitted, a reserved kind it could admit" {
        val project = project()
        val root = keporkakFor(project)
        val head = git(project, "rev-parse", "HEAD")
        val field = writer(root).perform(request("delegation" to "first", "text" to first.replace("- item: seat", "- item: body"))) as OperationResult.Failed
        field.reason shouldStartWith "the delegation first would not load, and nothing was written: ${DELEGATIONS}first.yaml: first: pattern: the item's 'body' is not a field"
        val reserved = writer(root).perform(request("delegation" to "first", "text" to first.replace("eq: ruling-request", "in: [ruling-request, gauge-move]"))) as OperationResult.Failed
        reserved.reason shouldContain "it could admit 'gauge-move', which is reserved to the Admin's own signature"
        project.resolve("company/delegations/first.yaml").exists() shouldBe false
        git(project, "rev-parse", "HEAD") shouldBe head
    }

    "T3: undelegate takes the file out at a new commit; one not in force is not taken out" {
        val project = project()
        val root = keporkakFor(project)
        val signed = commitOf(writer(root).perform(request("delegation" to "first", "text" to first)))
        val taken = commitOf(writer(root, mapOf("company" to signed)).perform(request("delegation" to "first", "taken_out" to true)))
        project.resolve("company/delegations/first.yaml").exists() shouldBe false
        InForceRules.of(RuleFiles(root, "dsk").read(mapOf("company" to taken))).first!!.ruleSet.delegations shouldBe emptyMap()
        (writer(root, mapOf("company" to taken)).perform(request("delegation" to "first", "taken_out" to true)) as OperationResult.Failed).reason shouldBe
            "delegation first: none is in force, and nothing was taken out"
    }
})
