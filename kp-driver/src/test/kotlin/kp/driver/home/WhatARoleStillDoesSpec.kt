package kp.driver.home

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * KP/P4/S4.32 T3 — what a role still does once `live-target` is by word (contracts.md §7 "For S4.32", Amendment 115). For each
 * role that carries the word, the shell texts its `agents/` page and its skills ask of it — read from those files — and those
 * the lists of S4.29 to S4.31 ask, typed below (the lists live in the project checkout, not in this repository), pass the deny
 * hook and the answerer of a home built for it. The role `qa` carries no `live-target`: its `kp-qa`, `kp-cred` and `just as`
 * pass. A refusal says, in one line, the word's border, the names it refuses and the way round: the text in a file.
 */
class WhatARoleStillDoesSpec : StringSpec({
    "every role but qa carries live-target, and the shell texts its page, its skills and the lists of S4.29 to S4.31 ask of it pass both matchers" {
        Sources().use { sources ->
            val carrying = sources.roles().filter { "live-target" in RoleFiles.deny(sources.root, it) }
            carrying shouldContainExactlyInAnyOrder sources.roles() - "qa"

            val refused = mutableListOf<String>()
            var tried = 0
            for (role in carrying) {
                val home = sources.home("$role-1", role)
                val texts = RoleFiles.texts(sources.root, role) + LISTS + RUNS
                for (text in texts.distinct()) {
                    tried++
                    val hook = Hooks.deny(home, bash(text))
                    val answerer = sources.answer("$role-1", bash(text))
                    if (hook == "deny live-target" || answerer == "deny live-target") refused += "$role: $text — hook $hook, answerer $answerer"
                }
            }
            println("WhatARoleStillDoesSpec: tried $tried texts of ${carrying.size} roles; ${refused.size} refused by live-target")
            tried shouldBeGreaterThan carrying.size * (LISTS.size + RUNS.size)
            refused.shouldBeEmpty()
        }
    }

    "the role qa carries no live-target: its kp-qa, kp-cred and just as — read from its skill — pass both matchers" {
        Sources().use { sources ->
            ("live-target" in RoleFiles.deny(sources.root, "qa")) shouldBe false
            val home = sources.home("qa-1", "qa")
            val texts = RoleFiles.texts(sources.root, "qa", QA_PROGRAMS)
            texts.filter { it.startsWith("kp-qa ") }.size shouldBeGreaterThan 0
            texts.filter { it.startsWith("kp-cred ") }.size shouldBeGreaterThan 0
            texts.filter { it.startsWith("just as ") }.size shouldBeGreaterThan 0

            for (text in texts) {
                Hooks.deny(home, bash(text)) shouldBe "allow"
                sources.answer("qa-1", bash(text)) shouldBe "allow"
            }
        }
    }

    "a refusal is one line that names the border, the names it refuses and the way round: the text in a file" {
        Sources().use { sources ->
            val home = sources.home("coder-1", "coder")
            for (text in listOf("kubectl version", "git commit -m 'kp-cred is QA's'", "just as qa-sales smoke")) {
                val out = Hooks.run("deny", listOf(home.resolve("permissions.json").toString()), buildJsonObject {
                    put("hook_event_name", "PreToolUse")
                    put("tool_name", "Bash")
                    put("tool_input", buildJsonObject { put("command", text) })
                }.toString()).trim()
                val reason = (Json.parseToJsonElement(out).jsonObject.getValue("hookSpecificOutput").jsonObject.getValue("permissionDecisionReason") as JsonPrimitive).content

                reason shouldNotContain "\n"
                reason shouldBe "Keporkak denied this call: border live-target — the profile's cluster tools, kp-qa, kp-cred and just as — as a word " +
                    "anywhere in a shell text, so write a text that names one (a commit message, a heredoc) to a file and pass the file."
                reason shouldContain "to a file and pass the file"
            }
        }
    }
})

/** What a role's files say: its `deny:` words, and the shell texts its page and its skills ask of it. */
object RoleFiles {
    /** The `deny:` words of [role]'s persona. */
    fun deny(root: Path, role: String): List<String> =
        LIST.find(front(root, role, "deny"))?.groupValues?.get(1)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /**
     * The shell texts of [role]'s `AGENT.md` and of every file of the skills it lists: each code span, and each line of a fenced
     * block, that begins with one of [programs].
     */
    fun texts(root: Path, role: String, programs: List<String> = PROGRAMS): List<String> {
        val skills = LIST.find(front(root, role, "skills"))?.groupValues?.get(1)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val files = listOf(root.resolve("agents/$role/AGENT.md")) + skills.flatMap { skill ->
            listOf(root.resolve("skills/$skill"), root.resolve("skills/_imported/$skill")).filter { it.exists() }.flatMap { folder ->
                java.nio.file.Files.walk(folder).use { paths -> paths.filter { it.toString().endsWith(".md") }.toList() }
            }
        }
        return files.flatMap { file ->
            val text = file.readText()
            val fenced = FENCE.findAll(text).flatMap { it.groupValues[1].lines() }.map { it.trim() }
            val spans = SPAN.findAll(text).map { it.groupValues[1].trim() }
            (fenced + spans).filter { line -> programs.any { line.startsWith(it) } }.toList()
        }.distinct()
    }

    private fun front(root: Path, role: String, key: String): String =
        root.resolve("agents/$role/AGENT.md").readText().lineSequence().firstOrNull { it.startsWith("$key:") }.orEmpty()

    private val LIST = Regex("""\[([^\]]*)]""")
    private val SPAN = Regex("`([^`\\n]+)`")
    private val FENCE = Regex("^```[a-z]*\\n(.*?)^```", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL))
}

/** The programs a role's shell texts begin with, as its page and its skills write them. */
private val PROGRAMS = listOf("git ", "gh ", "just ", "./gradlew ", "gradle ", "python3 ", "build/python", "jq ", "curl ", "sh ", "bash ", "cd ")

/** The programs of qa's helpers. */
private val QA_PROGRAMS = listOf("kp-qa ", "kp-cred ", "just as ")

/** The shell texts the lists of S4.29 to S4.31 ask of a coder (project/tasks-p4-s4.29…, s4.30…, s4.31…), as they write them. */
private val LISTS = listOf(
    "gh run list --branch master --limit 1",
    "git diff master -- rules robots pool agents hooks docs/wow skills renders",
    "just check",
    "just list-check",
    "just mutant",
    "just office-check",
    "just rules",
    "just try-edit ~/Dev/keporkak/project/_closed/rule-edits-s4.29-261215",
    "just try-edit ~/Dev/keporkak/project/_closed/rule-edits-s4.30-261215",
    "gh run rerun 50475393595 --failed",
    "git config --list",
    "git config --local --list --name-only",
    "git help config",
)

/** The git, `gh`, `just` and Gradle lines a role's work runs: a stage's branch, its commits, its pull request and its checks. */
private val RUNS = listOf(
    "git status --short",
    "git fetch origin master",
    "git rebase origin/master",
    "git add kp-driver/src && git commit -q -F build/commit-msg.txt",
    "git push origin HEAD",
    "git log --oneline -5",
    "gh pr create --fill --base master",
    "gh pr view 186 --json headRefOid",
    "gh pr checks --watch",
    "./gradlew --console=plain -q :kp-driver:test",
    "just spec kp-driver:TheLiveTargetWordsSpec",
    "just mutant build/mutants/a.diff kp-driver:TheLiveTargetWordsSpec",
    "just many kp-driver:TheLiveTargetWordsSpec 3",
    "just test",
    "just owed",
)
