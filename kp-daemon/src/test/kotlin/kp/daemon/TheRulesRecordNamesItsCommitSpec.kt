package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kp.model.Rules
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.copyToRecursively
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** `git <arguments…>` in [folder], as the spec's own hand: its output, trimmed; it fails the spec when git does. */
private fun gitIn(folder: Path, vararg arguments: String): String {
    val process = ProcessBuilder(listOf("git", "-c", "user.name=spec", "-c", "user.email=spec@example.invalid", "-c", "commit.gpgsign=false") + arguments)
        .directory(folder.toFile()).redirectErrorStream(true).start()
    val out = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0) { "git ${arguments.joinToString(" ")}: $out" }
    return out.trim()
}

/** A copy of the checkout's rule files that is a git checkout of its own, its files committed once: a product checkout. */
private fun committedRules(): Path = TestOffice.copyOfTheRules().also { rules ->
    gitIn(rules, "init", "-q")
    gitIn(rules, "add", "-A")
    gitIn(rules, "commit", "-q", "-m", "master's rules")
}

/** [from] made [to] in [file] of [rules], once. */
private fun change(rules: Path, file: String, from: String, to: String) {
    val path = rules.resolve(file)
    val text = path.readText()
    check(text.split(from).size == 2) { "'$from' is not once in $file" }
    path.writeText(text.replace(from, to))
}

private fun TestOffice.rulesRecords(): List<Rules> = office.lines().map { it.entry }.filterIsInstance<Rules>()

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
private fun copyOf(mail: Path): Path = Files.createTempDirectory(checkout.resolve("build"), "copy-").resolve("mail").also { mail.copyToRecursively(it, followLinks = false, overwrite = false) }

/** Every `"commit":"…"` taken out of the log's lines under [mail]: the log as a daemon before S5.2 wrote it. */
private fun withoutCommits(mail: Path) = mail.toFile().walk().filter { it.isFile && it.name.endsWith(".jsonl") }.forEach { file ->
    file.writeText(file.readText().replace(Regex(""","commit":"[0-9a-f]+""""), ""))
}

/**
 * KP/P5/S5.2 T7 — the `rules` record names the commit (Amendment 122 §2.2, §6): the product checkout's HEAD the files were read
 * at, and `dirty: true` when a rule file differed from it; `kp check` judges each message under the set of the `rules` record
 * before it, read from git at that commit.
 */
class TheRulesRecordNamesItsCommitSpec : FreeSpec({
    "the rules record names the checkout's HEAD, dirty once a rule file differs from it; read from a folder git does not hold, neither" {
        val rules = committedRules()
        TestOffice(root = rules).use { office ->
            val head = gitIn(rules, "rev-parse", "HEAD")
            office.rulesRecords().last().let { listOf(it.commit, it.dirty, "dirty" in it.json) } shouldBe listOf(head, false, false)

            change(rules, "rules/engagement.yaml", "  stage_tasks_min: 6", "  stage_tasks_min: 5")
            office.office.reloadIfChanged()

            office.rulesRecords().last().let { listOf(it.commit, it.dirty) } shouldBe listOf(head, true)
        }
        TestOffice(root = TestOffice.copyOfTheRules()).use { office ->
            office.rulesRecords().last().let { listOf(it.commit, "commit" in it.json, "dirty" in it.json) } shouldBe listOf(null, false, false)
        }
    }

    "a log across a rule edit is judged under the set each message was judged under: green, where the rules in force make it red" {
        val rules = committedRules()
        TestOffice(root = rules).use { office ->
            office.send("teamlead", proposal())
            // The edit: a list of 8 tasks is now too short to propose — the proposal above would be refused under it.
            change(rules, "rules/engagement.yaml", "  stage_tasks_min: 6", "  stage_tasks_min: 9")
            gitIn(rules, "commit", "-q", "-am", "a longer list")
            office.office.reloadIfChanged()
            office.rulesRecords().map { it.commit }.distinct().size shouldBe 2
            val mail = office.office.project.resolve("mail")

            val check = office.kp("check", mail.toString())

            check.code shouldBe 0
            check.text.lines() shouldContain "1 message re-judged: every recorded outcome is reproduced"

            val before = copyOf(mail).also(::withoutCommits)
            val today = office.kp("check", before.toString())

            today.code shouldBe 1
            today.text.lines() shouldContain "1 message re-judged: 1 differs"
            today.text.lines() shouldContain "messages judged under the rules in force, the log's rules records naming no commit: 1"
        }
    }

    "a commit git does not hold is named, and the messages under it are counted not judged: no difference, exit 0" {
        val rules = committedRules()
        TestOffice(root = rules).use { office ->
            office.send("teamlead", proposal())
            val record = office.rulesRecords().single()
            val copy = copyOf(office.office.project.resolve("mail"))
            edit(copy, """"event":"rules"""", """"commit":"${record.commit}"""", """"commit":"${"0".repeat(40)}"""")

            val check = office.kp("check", copy.toString())

            check.code shouldBe 0
            check.text.lines() shouldContain "not judged: rules ${record.hash.take(12)} at 000000000000: $rules holds no such commit, or not its files — messages: 1"
            check.text.lines() shouldContain "0 messages re-judged: every recorded outcome is reproduced"
        }
    }
})
