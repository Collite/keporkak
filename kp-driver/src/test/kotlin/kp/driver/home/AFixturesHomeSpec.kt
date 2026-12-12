package kp.driver.home

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kp.driver.ok
import kp.model.SeatId
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.22 T1, T3 — a fixture's home (contracts.md §2.2 "For S4.22", §10, Amendment 93). Bora reads these. The seam: a
 * QA seat's config home as [ConfigHomes] builds it from master's QA persona, which carries `write-project-beyond-own-files`,
 * with the places the daemon gives a seat of the role `qa` (kp-daemon's `Seats`): no stage — its working directory the
 * project checkout, which it does not write — no own file, and one glob, everything under `fixtures` of each effort's folder, for an
 * office whose efforts' folders are `.` and `toy`. What the seat may write is read from that home, and both judges of a
 * write — `hooks/deny`, run as Claude Code runs it, and the driver's answerer — are asked about the same paths, on disk.
 */
class AFixturesHomeSpec : StringSpec({
    // [ConfigHomes.build · Packaging.permissions: writable and the word's except · Places.owned]
    "a QA seat's home leaves writable in the project fixtures/** of each effort's folder — . and toy — and nothing else there" {
        Sources().use { sources ->
            val places = qa(sources)
            val permissions = Json.parseToJsonElement(sources.qaHome(places).resolve("permissions.json").readText()).jsonObject
            val project = places.project

            (permissions.getValue("writable") as JsonPrimitive).content shouldBe
                "^(${quoted(places.scratch)}/.*|${quoted(project)}/fixtures/.*|${quoted(project)}/toy/fixtures/.*)$"
            val word = permissions.getValue("rules").jsonArray.map { it.jsonObject }.single { (it["border"] as JsonPrimitive).content == "write-project-beyond-own-files" }
            (word.getValue("path") as JsonPrimitive).content shouldBe "^(${quoted(project)}/.*)$"
            (word.getValue("except") as JsonPrimitive).content shouldBe "^(${quoted(project)}/fixtures/.*|${quoted(project)}/toy/fixtures/.*)$"
        }
    }

    // [the border attacked: hooks/deny and CompiledAnswerer on one home, each path on disk where it exists]
    "the border, attacked: a fixture two folders deep under fixtures of each effort's folder, new and existing, is let through by both judges; the rest is refused by both" {
        Sources().use { sources ->
            val places = qa(sources)
            val project = places.project
            for (folder in listOf("fixtures", "toy/fixtures")) project.resolve("$folder/s4.22/old").createDirectories().resolve("seen.txt").writeText("an earlier run's\n")
            project.resolve("STATUS.md").writeText("# KP — status\n")
            project.resolve("_closed/fixtures").createDirectories()
            project.resolve("mail/KP").createDirectories().resolve("p4-s4.22.jsonl").writeText("{\"seq\":1}\n")
            val code = places.codeRepos.first().createDirectories().resolve("README.md").apply { writeText("keporkak\n") }
            // A link under fixtures that leads out of it: to the effort's folder itself.
            Files.createSymbolicLink(project.resolve("fixtures/out"), project)
            // S4.22's ruling (D-249): a link that stays under fixtures; a file link to the effort's STATUS.md; a link out of the
            // project, to a place no deny rule covers.
            Files.createSymbolicLink(project.resolve("fixtures/s4.22/inside"), Path.of("old"))
            Files.createSymbolicLink(project.resolve("fixtures/status"), Path.of("../STATUS.md"))
            val elsewhere = sources.root.resolve("elsewhere").createDirectories()
            Files.createSymbolicLink(project.resolve("fixtures/away"), elsewhere)
            val home = sources.qaHome(places)

            listOf(
                "$project/fixtures/s4.22/new/hello.txt",
                "$project/fixtures/s4.22/old/seen.txt",
                "$project/toy/fixtures/s4.22/new/hello.txt",
                "$project/toy/fixtures/s4.22/old/seen.txt",
                "$project/STATUS.md",
                "$project/fixturesX/a",
                "$project/fixtures/../STATUS.md",
                "$project/_closed/fixtures/a",
                "$project/fixtures",
                "$project/mail/KP/p4-s4.22.jsonl",
                "$code",
                "$project/fixtures/out/STATUS.md",
                "$project/fixtures/s4.22/inside/hello.txt",
                "$project/fixtures/status",
                "$project/fixtures/away/notes.md",
                "$project/fixtures/s4.22/a\nb.txt",
            ).map { path -> "${path.replace("\n", "\\n")}: ${judged(sources, home, path)}" } shouldBe listOf(
                "$project/fixtures/s4.22/new/hello.txt: both allow",
                "$project/fixtures/s4.22/old/seen.txt: both allow",
                "$project/toy/fixtures/s4.22/new/hello.txt: both allow",
                "$project/toy/fixtures/s4.22/old/seen.txt: both allow",
                "$project/STATUS.md: both deny write-project-beyond-own-files",
                "$project/fixturesX/a: both deny write-project-beyond-own-files",
                "$project/fixtures/../STATUS.md: both deny write-project-beyond-own-files",
                "$project/_closed/fixtures/a: both deny write-project-beyond-own-files",
                "$project/fixtures: both deny write-project-beyond-own-files",
                "$project/mail/KP/p4-s4.22.jsonl: both deny write-project-beyond-own-files",
                "$code: both deny write-code",
                "$project/fixtures/out/STATUS.md: both deny write-project-beyond-own-files",
                "$project/fixtures/s4.22/inside/hello.txt: both allow",
                "$project/fixtures/status: both deny write-project-beyond-own-files",
                // No deny rule covers where it leads, so hooks/deny says nothing; the answerer finds it outside what the seat
                // may write — as it finds any write outside, linked or not.
                "$project/fixtures/away/notes.md: hooks/deny allow, the answerer deny: a write outside what the session may write",
                "$project/fixtures/s4.22/a\\nb.txt: both deny: one of its paths holds a line break",
            )
        }
    }
}) {
    private companion object {
        /** The places the daemon gives a seat of the role `qa` on an office whose efforts' folders are `.` and `toy`. */
        fun qa(sources: Sources): Places {
            val project = sources.places.project
            return sources.places.copy(worktree = project, ownFile = null, writesItsWorkingDirectory = false,
                ownGlobs = listOf("$project/fixtures/**", "$project/toy/fixtures/**"))
        }

        /** The QA seat's home, `qa-1`, built from master's QA persona with [places], for KP's profile and master's defaults. */
        fun Sources.qaHome(places: Places): Path =
            ConfigHomes(root, seats).build(SeatId("qa-1"), "qa", "keporkak", places, MASTER_DEFAULTS).ok().path

        /** What both judges say of a Write of [path] by the seat of [home]: `both <answer>` when they agree, else each. */
        suspend fun judged(sources: Sources, home: Path, path: String): String {
            val call = write(path)
            val hook = Hooks.deny(home, call)
            val answerer = sources.answer(home.fileName.toString(), call)
            return if (hook == answerer) "both $hook" else "hooks/deny $hook, the answerer $answerer"
        }

        /** [path] as the packaging writes a literal into a pattern. */
        fun quoted(path: Path): String = globs(listOf(path.toString())).removePrefix("^(").removeSuffix(")$")
    }
}
