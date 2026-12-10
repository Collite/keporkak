package kp.driver.home

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kp.driver.ok
import kp.model.SeatId
import java.nio.file.Path
import kotlin.io.path.createDirectories

/**
 * KP/P4/S4.19 T1, T2 — a border's refusal reaches a seat in the border's words (S4.17's run, finding 1; D-228). A reviewer's
 * write outside what it may write met no rule, so `hooks/deny` said nothing, the answerer gave the write default, and the
 * adapter worded that as a person's refusal: the seat asked for leave and waited. With the word `outside-worktree` the hook
 * answers first, and the word's `denies` is filled per session as a rule's paths are: the scratch folder by its path. The
 * seam: `Hooks.run("deny", …)` and [CompiledAnswerer] on the `permissions.json` the builder compiles for the role.
 */
class ABordersWordsSpec : StringSpec({
    "a reviewer's write outside what it may write is denied by the hook in the border's words, the scratch folder named by its path; under its scratch, in its worktree and to its own report the hook says nothing" {
        Bordered("reviewer").use { b ->
            for (tool in WRITES) {
                b.reason(tool, "/tmp/body.md") shouldBe b.words()
                b.reason(tool, "${b.places.scratch}/body.md") shouldBe null
                b.reason(tool, "${b.places.worktree}/notes.md") shouldBe null
                b.reason(tool, b.places.ownFile.toString()) shouldBe null
            }
            b.words() shouldNotContain "{"
            b.answer(write("/tmp/body.md")) shouldBe "deny outside-worktree"
            b.answer(write("${b.places.scratch}/body.md")) shouldBe "allow"
            b.answer(write(b.places.ownFile.toString())) shouldBe "allow"
        }
    }

    "a coder's answers are as they were but for the words: outside denied by the border, inside said nothing to and allowed" {
        Bordered("coder").use { b ->
            for (tool in WRITES) {
                b.reason(tool, "/tmp/body.md") shouldBe b.words()
                b.reason(tool, "${b.places.scratch}/body.md") shouldBe null
                b.reason(tool, "${b.places.worktree}/src/A.kt") shouldBe null
            }
            b.answer(write("/tmp/body.md")) shouldBe "deny outside-worktree"
            b.answer(write("${b.places.worktree}/src/A.kt")) shouldBe "allow"
        }
    }
})

/** The four tools a write is made with, as `outside-worktree` names them. */
private val WRITES = listOf("Write", "Edit", "MultiEdit", "NotebookEdit")

/** A home the builder makes for one seat of [role] on master's personas and packaging data, with places of the stage S4.19. */
private class Bordered(role: String) : AutoCloseable {
    private val sources = Sources()
    val places = Places(
        worktree = sources.root.resolve("office/_wt/kp-p4-s4.19").createDirectories(),
        scratch = sources.root.resolve("office/_scratch/keporkak/S4.19").createDirectories(),
        project = sources.root.resolve("office/project").createDirectories(),
        ownFile = sources.root.resolve("office/project/" + (if (role == "reviewer") "review-054.md" else "tasks-p4-s4.19-the-checks-the-stalls.md")),
        codeRepos = listOf(sources.root.resolve("office/keporkak")),
        mcpListen = "127.0.0.1:7711",
    )
    private val seat = "$role-1"
    private val home: Path = ConfigHomes(sources.root, sources.seats).build(SeatId(seat), role, "keporkak", places, MASTER_DEFAULTS).ok().path

    /** The reason `hooks/deny` gives a call of [tool] on [path], as the seat reads it; null when the hook says nothing. */
    fun reason(tool: String, path: String): String? {
        val input = buildJsonObject {
            put(if (tool == "NotebookEdit") "notebook_path" else "file_path", path)
            put("content", "x")
        }
        val out = Hooks.run("deny", listOf(home.resolve("permissions.json").toString()), buildJsonObject {
            put("hook_event_name", "PreToolUse")
            put("tool_name", tool)
            put("tool_input", input)
        }.toString()).trim()
        if (out.isEmpty()) return null
        return (Json.parseToJsonElement(out).jsonObject.getValue("hookSpecificOutput").jsonObject.getValue("permissionDecisionReason") as JsonPrimitive).content
    }

    /** The line the hook gives a write outside, as the seat reads it: the border, and its words with this session's scratch folder. */
    fun words(): String = "Keporkak denied this call: border outside-worktree — writes outside what the session may write — its working directory, " +
        "its scratch (${places.scratch}), its own file; this is a border, no person refused it: write the file under the scratch folder and go on."

    /** What the driver's answerer says to [call], asked by the seat. */
    suspend fun answer(call: Call): String = sources.answer(seat, call)

    override fun close() = sources.close()
}
