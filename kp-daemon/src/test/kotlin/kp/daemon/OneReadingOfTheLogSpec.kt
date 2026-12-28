package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kp.engine.FactRef
import kp.facts.Observation
import kp.facts.OwnInstall
import kp.log.LogReader
import kp.log.counted
import kp.log.LogWriter
import kp.mailroom.Clock
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.OfficeId
import kp.model.StageId
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P5/S5.16 T1 (project issue #234; contracts.md §13 "For S5.16", Amendment 127): a view reads the log from the disk once for a
 * `seq`. On master `office.install_owed` asks `log.ended` for each stage, and each asking read the whole log again
 * (`Office.lines`, `Office.counted`): `kp status` took 35 s on dsk while a built daemon was kept. The readings are counted at the
 * reader, not in seconds.
 */
class OneReadingOfTheLogSpec : StringSpec({
    "an office whose log holds forty stages and a kept build: one kp status reads the log from the disk at most once" {
        KeptOffice().use { k ->
            k.readings.set(0)
            val status = k.kp("status", "--full")
            k.readings.get() shouldBeLessThanOrEqual 1
            status.lines().first() shouldContain "kept daemon ${k.merged.take(12)}, built at the exit of ${KeptOffice.stage(STAGES)}"
        }
    }

    "a second kp status at the same seq reads nothing from the disk; a line written moves the log and it is read once again" {
        KeptOffice().use { k ->
            k.kp("status")
            k.readings.set(0)
            k.kp("status")
            k.kp("inbox")
            k.readings.get() shouldBe 0
            k.office.recorded(FactRef("seat.turn_ended", emptyMap()), kp.engine.Datum.Bool(true))
            k.kp("status")
            k.readings.get() shouldBe 1
        }
    }

    "no fact changes its value: office.install_owed and kp status's text are the same with the keeping as read afresh" {
        KeptOffice().use { k ->
            val kept = k.kp("status", "--full")
            val owed = k.world.observation(FactRef(INSTALL_OWED, emptyMap()), null)!!.second
            owed shouldBe Observation.Value(true, (owed as Observation.Value).evidence)
            // Afresh: a view and a world over a reader that keeps nothing, on the same log.
            val afresh = k.afresh()
            afresh.first shouldBe kept
            afresh.second shouldBe owed
        }
    }

    "on a log of 27,000 lines with a kept build, kp status answers in its seconds — printed for the hand-off — and reads the log once" {
        KeptOffice(copies = 27_000 - 2 - 5 * STAGES).use { k ->
            k.readings.set(0)
            val began = System.nanoTime()
            val status = k.kp("status")
            val seconds = (System.nanoTime() - began) / 1e9
            println("S5.16 T1: kp status on a log of 27,000 lines with a kept build: %.2f s, %d reading(s) of the log".format(java.util.Locale.ROOT, seconds, k.readings.get()))
            status.lines().first() shouldContain "kept daemon ${k.merged.take(12)}"
            k.readings.get() shouldBe 1
            // A reading around the counted reader — a fact that reads the disk itself — the count cannot see: the seconds do. On
            // master it was 35 s on dsk; the exit asks a second there; five here, for a machine under load.
            seconds shouldBeLessThan 5.0
            k.office.lines().size shouldBeGreaterThanOrEqual 27_000 // the fixture's 27,000, and what the start wrote after them
        }
    }
})

private const val STAGES = 40
private const val INSTALL_OWED = "office.install_owed"

/**
 * An office on a project whose log holds [STAGES] stages of KP, each with its worktree made in keporkak and merged there, and a
 * daemon built at the last one's exit and kept: the office runs keporkak's first commit, every merge names the second.
 * Its world is the service's, its own install named ([OwnInstall]); [readings] counts each reading of the log from the disk.
 */
private class KeptOffice(
    /** Lines more on the log, each a copy of one fact record, before the kept build: a log as long as dsk's. */
    private val copies: Int = 0,
) : AutoCloseable {
    val folder: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "kept-")
    val keporkak: Path = repository(folder.resolve("keporkak")).also { main ->
        write(main, "README.md", "one\n"); git(main, "add", "-A"); git(main, "commit", "--quiet", "-m", "one")
    }
    val runs: String = head(keporkak)
    val merged: String = keporkak.let { main ->
        write(main, "README.md", "two\n"); git(main, "commit", "--quiet", "-am", "two"); head(main)
    }
    val project: Path = repository(folder.resolve("project")).also { project ->
        write(project, "plan.md", "# plan\n"); git(project, "add", "-A"); git(project, "commit", "--quiet", "-m", "plan")
        log(project)
    }
    private val dataHome: Path = folder.resolve("data").also { data ->
        data.resolve("keporkak/daemon").createDirectories().resolve("commit").writeText("$runs\n")
    }
    private val root: Path = TestOffice.copyOfTheRules().also { root ->
        val offices = root.resolve("pool/offices.yaml")
        offices.writeText(offices.readText()
            .replace(Regex("(?m)^    project: \\{checkout: [^,]+,"), "    project: {checkout: \"$project\",")
            .replace(Regex("(?m)^    repos: .*$"), "    repos: {keporkak: \"$keporkak\", kp-toy: \"${folder.resolve("kp-toy")}\"}"))
    }
    val rules: InForceRules = InForceRules.of(RuleFiles(root).read()).first!!
    private val own = OwnInstall(keporkak, dataHome)
    val world = ProjectWorld.of(rules, "panda", project, own = own) { }
    val readings = AtomicInteger()
    val office: Office = Office.start("panda", project, root, world, Operations { _, done -> done(OperationResult.Ok()) }, NoSeats,
        Clock { Instant.parse("2026-12-28T09:00:00Z") }, folded = world::reading,
        reader = { at, office -> readings.incrementAndGet(); LogReader(at, office).read().lines })
    private val commands = KpCommands(office, world.view)

    fun kp(vararg args: String): String {
        val lines = ArrayList<String>()
        commands.run(Request(args.first(), args.drop(1), tty = false), Peer("bora")) { lines += it }
        return lines.joinToString("") { "$it\n" }
    }

    /** The log as it counts, read from the disk now. */
    private fun fresh(): List<kp.model.Envelope> = LogReader(project, OfficeId("panda")).read().lines.counted().map { it.entry }

    /** `kp status --full` and `office.install_owed` from a second office on the same log, whose reader keeps nothing it read. */
    fun afresh(): Pair<String, Observation> {
        val world = ProjectWorld.of(rules, "panda", project, own = own) { }
        val log = OfficeLog().also { it.office = office }
        val fresh = object : kp.facts.WhatTheLogKnows by log {
            override fun ended(stage: String, operation: String) = endsOf(fresh(), stage, operation)
            override fun worktree(stage: String) = worktreeOf(fresh(), stage)
        }
        world.reading(fresh)
        val views = Views(office, world.view, null) { LogReader(project, OfficeId("panda")).read().lines }
        return views.status(null, Views.Reach.Full).joinToString("") { "$it\n" } to world.observation(FactRef(INSTALL_OWED, emptyMap()), null)!!.second
    }

    override fun close() {
        office.close()
    }

    companion object {
        fun stage(n: Int) = "KP/P9/S9.$n"

        /** The log as the stages left it: one judgement of [STAGES] stages' worktrees and merges, then the kept build. */
        private fun KeptOffice.log(project: Path) {
            LogWriter.open(project, OfficeId("panda")).use { log ->
                val judgement = log.judgement()
                fun line(text: String, stage: String) = judgement.add(Json.parseToJsonElement(text).jsonObject, StageId(stage))
                var at = Instant.parse("2026-12-20T08:00:00Z")
                for (n in 1..STAGES) {
                    val stage = stage(n)
                    fun now() = at.toString().also { at = at.plusSeconds(60) }
                    line("""{"v":1,"at":"${now()}","event":"transition","machine":"stage","subject":"$stage","from":"planned","to":"exited","cause":"fixture"}""", stage)
                    line("""{"v":1,"at":"${now()}","event":"op","op":"worktree.create","phase":"requested","cause":"w-$n","with":{"stage":"$stage"}}""", stage)
                    line("""{"v":1,"at":"${now()}","event":"op","op":"worktree.create","phase":"ok","cause":"w-$n","result":{"repository":"keporkak","branch":"feat/s9-$n","worktree":"s9-$n"}}""", stage)
                    line("""{"v":1,"at":"${now()}","event":"op","op":"git.merge","phase":"requested","cause":"g-$n","with":{"stage":"$stage"}}""", stage)
                    line("""{"v":1,"at":"${now()}","event":"op","op":"git.merge","phase":"ok","cause":"g-$n","result":{"sha":"$merged"}}""", stage)
                }
                repeat(copies) { n ->
                    line("""{"v":1,"at":"$at","event":"fact","fact":"seat.turn_ended","subject":"filler-${n % 12}","value":true}""", stage(1 + n % STAGES))
                }
                val last = stage(STAGES)
                line("""{"v":1,"at":"$at","event":"op","op":"office.build","phase":"requested","cause":"b-1","with":{"stage":"$last"}}""", last)
                line("""{"v":1,"at":"$at","event":"op","op":"office.build","phase":"ok","cause":"b-1","result":{"sha":"$merged"}}""", last)
                judgement.close(at.toString())
            }
        }

        private fun head(dir: Path): String {
            val process = ProcessBuilder("git", "-C", dir.toString(), "rev-parse", "HEAD").redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText().trim()
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { out }
            return out
        }
    }
}
