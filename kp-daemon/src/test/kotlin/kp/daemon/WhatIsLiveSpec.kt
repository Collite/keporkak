package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kp.log.LogWriter
import kp.model.OfficeId
import kp.model.StageId
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories

/**
 * KP/P4/S4.17 T1 — `kp status` shows what is live (contracts.md §2.2 "For S4.17", §6; Amendment 81). The seam: `kp status` as
 * Bora runs it, through `KpCommands`, on an office whose log holds stages and seats moved at known times. The office's clock
 * reads 09:00. A stage has ended when it stands in a terminal state (`exited`); a seat, when it is no longer in use
 * (`retired`) — `gone` is in use, its re-seat comes back into the same slot.
 */
class WhatIsLiveSpec : StringSpec({
    "plain kp status: the stages that have not ended and the seats in use, then one line that counts what it left out" {
        live().use { office ->
            office.positions("status") shouldBe listOf(
                "stage KP/P2/S2.1: building",
                "seat coder-1: ready",
                "seat coder-2: gone",
                "left out as ended: stages 2 · seats 2 — kp status --full shows them, kp status --since <duration> those ended within it",
            )
        }
    }

    "with nothing ended, no line counts what is left out" {
        live(ended = false).use { office ->
            office.positions("status") shouldBe listOf("stage KP/P2/S2.1: building", "seat coder-1: ready", "seat coder-2: gone")
        }
    }

    "--since 1h adds what ended at 08:00, one hour ago, and not what ended at 07:59; --since 61m adds both" {
        live().use { office ->
            office.positions("status", "--since", "1h") shouldBe listOf(
                "stage KP/P2/S2.1: building",
                "stage KP/P2/S2.2: exited",
                "seat coder-1: ready",
                "seat coder-2: gone",
                "seat coder-3: retired",
                "left out as ended: stages 1 · seats 1 — kp status --full shows them, kp status --since <duration> those ended within it",
            )
            office.positions("status", "--since", "61m") shouldBe office.positions("status", "--full")
        }
    }

    "--full prints every stage and seat on the log, as kp status did before" {
        live().use { office ->
            office.positions("status", "--full") shouldBe listOf(
                "stage KP/P2/S2.1: building",
                "stage KP/P2/S2.2: exited",
                "stage KP/P2/S2.3: exited",
                "seat coder-1: ready",
                "seat coder-2: gone",
                "seat coder-3: retired",
                "seat coder-4: retired",
            )
        }
    }

    "both flags, a duration in another form, or a flag with no duration: the usage line, and nothing else" {
        live().use { office ->
            val usage = Ran(ControlSocket.USAGE, "kp: kp status [effort | stage | seat] [--full | --since <duration>] — a duration is a whole number and m, h or d\n")
            office.kp("status", "--full", "--since", "1h") shouldBe usage
            office.kp("status", "--since", "2x") shouldBe usage
            office.kp("status", "--since", "1.5h") shouldBe usage
            office.kp("status", "--since") shouldBe usage
            office.kp("status", "KP", "KP/P2/S2.1") shouldBe usage
        }
    }

    "an effort's word follows the flags; a stage and a seat named exactly are printed though each has ended" {
        live().use { office ->
            office.positions("status", "KP") shouldBe listOf(
                "stage KP/P2/S2.1: building",
                "left out as ended: stages 2 — kp status --full shows them, kp status --since <duration> those ended within it",
            )
            office.positions("status", "KP", "--since", "1h") shouldBe listOf(
                "stage KP/P2/S2.1: building",
                "stage KP/P2/S2.2: exited",
                "left out as ended: stages 1 — kp status --full shows them, kp status --since <duration> those ended within it",
            )
            office.positions("status", "KP", "--full") shouldBe listOf("stage KP/P2/S2.1: building", "stage KP/P2/S2.2: exited", "stage KP/P2/S2.3: exited")
            office.positions("status", "KP/P2/S2.3") shouldBe listOf("stage KP/P2/S2.3: exited")
            office.positions("status", "coder-4") shouldBe listOf("seat coder-4: retired")
        }
    }

    "the head line, Bora's presence, held, waiting, operations in flight, open tickets and budgets are as they were" {
        live().use { office ->
            val plain = office.kp("status").text.lines()
            val full = office.kp("status", "--full").text.lines()

            plain.filterNot { it.startsWith("stage ") || it.startsWith("seat ") || it.startsWith("left out as ended: ") } shouldBe
                full.filterNot { it.startsWith("stage ") || it.startsWith("seat ") }
            plain.first().substringBefore(" · rules ") shouldBe "office panda"
            plain[1] shouldBe "Bora: present"
        }
    }

    // KP/P5/S5.3 T10 [one line per open job, oldest first · with a seat named, that seat's alone · nothing when none] (B3, review-083)
    "an open job is one line each, oldest first — a closed one none; kp status coder-1 prints coder-1's alone; with no job open, no job line" {
        val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "live-")
        seedMoves(project, listOf(Move("seat", "coder-1", "provisioned", "ready", "07:00:00"), Move("seat", "coder-2", "ready", "gone", "07:05:00")))
        seedJobs(project, listOf(
            "07:10:00" to """"job":"j-panda-000010","phase":"asked","seat":"coder-1","cause":"m-panda-000009","deadline":"2026-11-17T09:10:00Z"""",
            "07:20:00" to """"job":"j-panda-000020","phase":"asked","seat":"coder-2","cause":"m-panda-000019"""",
            "07:25:00" to """"job":"j-panda-000030","phase":"asked","seat":"coder-1","cause":"m-panda-000029"""",
            "07:50:00" to """"job":"j-panda-000030","phase":"closed","seat":"coder-1","cause":"m-panda-000049"""",
            "08:30:00" to """"job":"j-panda-000020","phase":"asked_again","seat":"coder-2","cause":"start","deadline":"2026-11-17T10:30:00Z"""",
        ))
        TestOffice(project = project).also { it.now = java.time.Instant.parse("2026-11-17T09:00:00Z") }.use { office ->
            office.jobLines("status") shouldBe listOf(
                "job j-panda-000010 of coder-1: asked 2026-11-17T07:10:00Z, promised by 2026-11-17T09:10:00Z, asked again 0 times",
                "job j-panda-000020 of coder-2: asked 2026-11-17T07:20:00Z, promised by 2026-11-17T10:30:00Z, asked again 1 times",
            )
            office.jobLines("status", "coder-1") shouldBe listOf(
                "job j-panda-000010 of coder-1: asked 2026-11-17T07:10:00Z, promised by 2026-11-17T09:10:00Z, asked again 0 times",
            )
        }
        live().use { office -> office.jobLines("status") shouldBe emptyList() }
    }
})

/** [jobs] — each a time of 2026-11-17 and a `job` record's fields — on [project]'s log after what is there, one judgement each. */
private fun seedJobs(project: Path, jobs: List<Pair<String, String>>) {
    LogWriter.open(project, OfficeId("panda")).use { log ->
        jobs.forEach { (time, fields) ->
            val at = "2026-11-17T${time}Z"
            val judgement = log.judgement()
            judgement.add(Json.parseToJsonElement("""{"v":1,"at":"$at","event":"job",$fields}""").jsonObject, null)
            judgement.close(at)
        }
    }
}

/**
 * What `kp status [args]` prints after its seats and before `held:` — the scheduled list — less its scheduled seats' lines and the
 * line that counts what it left out: the open jobs' lines, and nothing else.
 */
private fun TestOffice.jobLines(vararg args: String): List<String> {
    val lines = kp(*args).text.lines()
    val from = lines.indexOfLast { it.startsWith("stage ") || it.startsWith("seat ") || it.startsWith("   ") } + 1
    // S5.6 T8: the band of holds stands where the line "held:" stood.
    return lines.subList(from, lines.indexOfFirst { it == "holds: none" || it == "holds:" })
        .filterNot { it.startsWith("scheduled seat ") || it.startsWith("left out as ended: ") }
}

/**
 * An office whose log holds, moved from `planned` or `provisioned`: KP/P2/S2.1 `building` at 07:00; with [ended], KP/P2/S2.2
 * `exited` at 08:00 and KP/P2/S2.3 at 07:59; coder-1 `ready`, coder-2 `gone`; with [ended], coder-3 `retired` at 08:00 and
 * coder-4 at 07:59. Its clock reads 09:00.
 */
private fun live(ended: Boolean = true): TestOffice {
    val project = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "live-")
    val moves = listOf(
        Move("stage", "KP/P2/S2.1", "planned", "building", "07:00:00"),
        Move("seat", "coder-1", "provisioned", "ready", "07:00:00"),
        Move("seat", "coder-2", "ready", "gone", "07:30:00"),
    ) + if (!ended) emptyList() else listOf(
        Move("stage", "KP/P2/S2.2", "pushing", "exited", "08:00:00"),
        Move("stage", "KP/P2/S2.3", "pushing", "exited", "07:59:00"),
        Move("seat", "coder-3", "idle", "retired", "08:00:00"),
        Move("seat", "coder-4", "idle", "retired", "07:59:00"),
    )
    seedMoves(project, moves)
    return TestOffice(project = project).also { it.now = java.time.Instant.parse("2026-11-17T09:00:00Z") }
}

private data class Move(val machine: String, val subject: String, val from: String, val to: String, val at: String)

/** Each move as a transition on [project]'s log, one judgement each, at its own time of 2026-11-17. */
private fun seedMoves(project: Path, moves: List<Move>) {
    LogWriter.open(project, OfficeId("panda")).use { log ->
        moves.sortedBy { it.at }.forEach { move ->
            val at = "2026-11-17T${move.at}Z"
            val judgement = log.judgement()
            val line = """{"v":1,"at":"$at","event":"transition","machine":"${move.machine}","subject":"${move.subject}","from":"${move.from}","to":"${move.to}","cause":"fixture"}"""
            judgement.add(Json.parseToJsonElement(line).jsonObject, if (move.machine == "stage") StageId(move.subject) else null)
            judgement.close(at)
        }
    }
}

/** The lines of `kp status [args]` that name a stage or a seat, and the line that counts what it left out. */
private fun TestOffice.positions(vararg args: String): List<String> =
    kp(*args).text.lines().filter { it.startsWith("stage ") || it.startsWith("seat ") || it.startsWith("left out as ended: ") }
