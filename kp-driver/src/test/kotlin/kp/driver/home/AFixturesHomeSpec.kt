package kp.driver.home

import io.kotest.assertions.withClue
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

    // S4.25 T3 (#136; contracts.md §11, Amendment 101): a loop of links under fixtures — two links to each other under the test's
    // own temporary folder. One `realpath` fails on it (uutils, dsk's), another keeps the names it could not follow (GNU's, CI's):
    // the machine's own is one, and a fake first on the hook's path is the other. Both deny; the answerer denies in words that
    // name the links. A dangling link — once, and twice on one path with other names after it — and a link that resolves are
    // judged as before by the hook, under either, and alike by the answerer.
    "a write through a loop of links is denied by the hook with a realpath that fails on it and with one that keeps the names, and by the answerer in words that name the links" {
        Sources().use { sources ->
            val places = qa(sources)
            val project = places.project
            val fixtures = project.resolve("fixtures/s4.25").createDirectories()
            Files.createSymbolicLink(fixtures.resolve("loop-a"), Path.of("loop-b"))
            Files.createSymbolicLink(fixtures.resolve("loop-b"), Path.of("loop-a"))
            Files.createSymbolicLink(project.resolve("fixtures/into-the-loop"), Path.of("s4.25/loop-a"))
            Files.createSymbolicLink(fixtures.resolve("dangling"), Path.of("not-there"))
            fixtures.resolve("old").createDirectories()
            Files.createSymbolicLink(fixtures.resolve("resolves"), Path.of("old"))
            val home = sources.qaHome(places)
            val realpaths = Realpaths(sources.root.resolve("realpaths"), fixtures.resolve("loop-a/probe"))
            val loop = "deny: ${PermissionTable.LOOP}"
            val unread = "deny: where one of its paths leads cannot be read"

            val paths = listOf(
                "$fixtures/loop-a/hello.txt", "$project/fixtures/into-the-loop/hello.txt", "$fixtures/loop-b", "fixtures/s4.25/loop-a/hello.txt",
                "$fixtures/dangling/hello.txt", "$fixtures/dangling/../dangling/hello.txt", "$fixtures/resolves/hello.txt",
            )
            for ((which, path) in listOf("fails" to realpaths.failing, "keeps" to realpaths.keeping)) {
                withClue("the realpath that $which on a loop") {
                    paths.map { written -> "$written: hook ${Hooks.deny(home, write(written), path)}, answerer ${promptly { sources.answer(home.fileName.toString(), write(written)) }}" } shouldBe listOf(
                        "$fixtures/loop-a/hello.txt: hook ${if (which == "fails") unread else loop}, answerer $loop",
                        "$project/fixtures/into-the-loop/hello.txt: hook ${if (which == "fails") unread else loop}, answerer $loop",
                        "$fixtures/loop-b: hook ${if (which == "fails") unread else loop}, answerer $loop",
                        "fixtures/s4.25/loop-a/hello.txt: hook ${if (which == "fails") unread else loop}, answerer $loop",
                        "$fixtures/dangling/hello.txt: hook allow, answerer allow",
                        "$fixtures/dangling/../dangling/hello.txt: hook allow, answerer allow",
                        "$fixtures/resolves/hello.txt: hook allow, answerer allow",
                    )
                }
            }

            // review-063 B1: a loop that grows the path with each turn — one link into itself, and two links — is denied by the
            // answerer in the loop's words, at once: its walk is bounded as the system's is (ELOOP), and ends long before the
            // heap would. The hook is not asked here: its `realpath -m` has no bound of its own (review-063's follow-up).
            Files.createSymbolicLink(fixtures.resolve("grow"), Path.of("grow/x"))
            Files.createSymbolicLink(fixtures.resolve("g1"), Path.of("g2/x"))
            Files.createSymbolicLink(fixtures.resolve("g2"), Path.of("g1"))
            listOf("$fixtures/grow/hello.txt", "$fixtures/g1/hello.txt", "$fixtures/g2").map { written ->
                "$written: answerer ${promptly { sources.answer(home.fileName.toString(), write(written)) }}"
            } shouldBe listOf("$fixtures/grow/hello.txt: answerer $loop", "$fixtures/g1/hello.txt: answerer $loop", "$fixtures/g2: answerer $loop")
        }
    }

    // S4.26 T7 (#147; contracts.md §11, Amendment 104): the hook's bound. On a link that grows its own path one `realpath -m`
    // never ends — dsk's ran to 15 GB — and the hook hung instead of failing closed. `realpath` now runs under `timeout 5` and a
    // gigabyte of address space: the hook denies within its bound, with the machine's own `realpath` and with one that never
    // ends on a path, a fake first on its path. With no `timeout` on its path it denies every write, saying why.
    "the hook denies a write through a link that grows its path within its bound, with the machine's realpath and with one that never ends; with no timeout on its path it denies every write and says why" {
        Sources().use { sources ->
            val places = qa(sources)
            val project = places.project
            val fixtures = project.resolve("fixtures/s4.26").createDirectories()
            Files.createSymbolicLink(fixtures.resolve("grow"), Path.of("grow/x"))
            val home = sources.qaHome(places)
            val loop = "deny: ${PermissionTable.LOOP}"
            val unread = "deny: where one of its paths leads cannot be read"
            Hooks.deny(home, write("$fixtures/hello.txt"), SYSTEM_PATH) shouldBe "allow"

            // The machine's realpath: it fails on the link, keeps its names, or is ended at the bound — denied, every way.
            val (machine, tookMachine) = timed { Hooks.deny(home, write("$fixtures/grow/hello.txt"), SYSTEM_PATH) }
            withClue("the machine's realpath on a link that grows its path: $machine in $tookMachine ms") {
                (machine in listOf(unread, loop) && tookMachine < BOUND_MILLIS) shouldBe true
            }
            // A realpath that answers `realpath -m /` as any does and never ends on a path.
            val never = sources.root.resolve("never").createDirectories()
            never.resolve("realpath").apply {
                writeText("#!/bin/sh\n# a realpath that never ends on a path, for a spec (S4.26 T7, #147)\n[ \"$2\" = / ] && { echo /; exit 0; }\nexec sleep 600\n")
                toFile().setExecutable(true)
            }
            val (endless, tookEndless) = timed { Hooks.deny(home, write("$fixtures/hello.txt"), "$never:$SYSTEM_PATH") }
            withClue("a realpath that never ends: $endless in $tookEndless ms") { (endless == unread && tookEndless in 4_000 until BOUND_MILLIS) shouldBe true }

            // Every tool of the system's folders but `timeout`: each write is denied, in one sentence.
            val without = sources.root.resolve("no-timeout").createDirectories()
            SYSTEM_PATH.split(":").map(Path::of).filter(Files::isDirectory).flatMap { folder -> Files.list(folder).use { it.toList() } }
                .filter { it.fileName.toString() != "timeout" }.distinctBy { it.fileName.toString() }
                .forEach { Files.createSymbolicLink(without.resolve(it.fileName.toString()), it) }
            listOf("$fixtures/hello.txt", "$fixtures/grow/hello.txt").map { Hooks.deny(home, write(it), without.toString()) } shouldBe
                List(2) { "deny: timeout is missing, so reading where a path leads has no bound" }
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

        /**
         * The two `realpath`s a seat's machine may have (#136), as PATH folders for the hook: [failing], whose `realpath -m` fails on
         * a loop of links — uutils', dsk's — and [keeping], whose `realpath -m` keeps the names it could not follow — GNU's, CI's.
         * The machine's own is the one it is, asked of [probe], a path through a loop; the other is a fake, first on the path:
         * Python's `os.path.realpath`, which keeps the names, and — for the one that fails — the same, failing when a name it
         * kept is still a link. Never the machine's own renamed.
         */
        class Realpaths(folder: Path, probe: Path) {
            private val machineFails: Boolean = ProcessBuilder("realpath", "-m", "--", probe.toString()).apply {
                environment()["PATH"] = SYSTEM_PATH
            }.redirectErrorStream(true).start().let { it.inputStream.readAllBytes(); it.waitFor() != 0 }
            val failing: String = if (machineFails) SYSTEM_PATH else fake(folder.resolve("fails"), fails = true)
            val keeping: String = if (!machineFails) SYSTEM_PATH else fake(folder.resolve("keeps"), fails = false)

            private fun fake(dir: Path, fails: Boolean): String {
                dir.createDirectories().resolve("realpath").apply {
                    writeText("#!/usr/bin/env python3\n# a fake realpath -m for a spec (S4.25 T3): Python's, which keeps the names of a loop\n" +
                        "import os, sys\nled = os.path.realpath([a for a in sys.argv[1:] if a not in ('-m', '--')][-1])\n" +
                        "on = led\nwhile ${if (fails) "on not in ('/', '')" else "False"}:\n" +
                        "    if os.path.islink(on):\n        sys.exit('realpath: ' + led + ': Too many levels of symbolic links')\n    on = os.path.dirname(on)\n" +
                        "print(led)\n")
                    toFile().setExecutable(true)
                }
                return "$dir:$SYSTEM_PATH"
            }
        }

        /** The PATH the hooks run with ([Hooks.run]). */
        const val SYSTEM_PATH = "/usr/local/bin:/usr/bin:/bin"

        /** S4.26 (#147): how long a call the hook bounds may take at most — its `timeout 5`, and the hook's own start around it. */
        const val BOUND_MILLIS = 15_000L

        /** What [act] gives, and how long it took in milliseconds. */
        fun <T> timed(act: () -> T): Pair<T, Long> {
            val start = System.nanoTime()
            val value = act()
            return value to (System.nanoTime() - start) / 1_000_000
        }

        /**
         * What [answer] says, asked on a thread of its own and waited for ten seconds at most (review-063 B1): a walk of a path
         * that never ends is a failure of the case, not a run that hangs — the thread, a daemon's, is left to the JVM's end.
         */
        fun promptly(answer: suspend () -> String): String {
            val answered = java.util.concurrent.CompletableFuture<String>()
            Thread({ answered.complete(runCatching { kotlinx.coroutines.runBlocking { answer() } }.getOrElse { "threw $it" }) }, "the answerer, promptly").apply { isDaemon = true }.start()
            return try {
                answered.get(10, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                "no answer in ten seconds"
            }
        }

        /** [path] as the packaging writes a literal into a pattern. */
        fun quoted(path: Path): String = globs(listOf(path.toString())).removePrefix("^(").removeSuffix(")$")
    }
}
