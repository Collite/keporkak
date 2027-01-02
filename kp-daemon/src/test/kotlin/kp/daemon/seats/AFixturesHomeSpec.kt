package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.daemon.checkout
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * KP/P4/S4.22 T2 — what the role `qa` may write in the project (contracts.md §2.2 "For S4.22", Amendment 93). Bora reads
 * these. The seam: [Seats.ownGlobs], the globs `Seats.open` hands a seat's config home besides its own file, for a project
 * checkout and the folders of the efforts its office names — dsk's, `.` and `toy`. The QA seat's own file is none
 * (`TheQaSeatSpec` reads the home `Seats` builds for `qa-1`); kp-driver's `AFixturesHomeSpec` asks both judges of it.
 */
class AFixturesHomeSpec : StringSpec({
    val project = Path.of("/office/project")
    val dsk = listOf(".", "toy")

    "the role qa may write fixtures/** of each effort's folder, each normalized — <project>/fixtures/** for the folder ., <project>/toy/fixtures/** for toy" {
        Seats.ownGlobs("qa", project, dsk) shouldBe listOf("/office/project/fixtures/**", "/office/project/toy/fixtures/**")
        Seats.ownGlobs("qa", project, dsk).filter { "/./" in it }.shouldBeEmpty()
        Seats.ownGlobs("qa", project, listOf("./toy", "toy")) shouldBe listOf("/office/project/toy/fixtures/**")
    }

    "a seat of any other role has the globs it had: the TeamLead's as before and its status logs (S5.17), the Principal's as before, the Retro's and the Reaper's report (S4.6), every other role none" {
        Seats.ownGlobs("teamlead", project, dsk) shouldBe listOf(
            "/office/project/STATUS.md", "/office/project/STATUS-log-*.md", "/office/project/tasks-overview.md", "/office/project/tasks-p*-s*-*.md",
            "/office/project/toy/STATUS.md", "/office/project/toy/STATUS-log-*.md", "/office/project/toy/tasks-overview.md", "/office/project/toy/tasks-p*-s*-*.md",
        )
        Seats.ownGlobs("principal", project, dsk) shouldBe listOf(
            "/office/project/tasks-p*-s*-*.md", "/office/project/_closed/**", "/office/project/toy/tasks-p*-s*-*.md", "/office/project/toy/_closed/**",
        )
        // S4.6 (Bora's ruling A, m-dsk-016128): a scheduled seat's report, of each effort's folder.
        Seats.ownGlobs("retro", project, dsk) shouldBe listOf("/office/project/retro-*.md", "/office/project/toy/retro-*.md")
        Seats.ownGlobs("reaper", project, dsk) shouldBe listOf("/office/project/reaper-*.md", "/office/project/toy/reaper-*.md")
        val others = checkout.resolve("agents").listDirectoryEntries().filter { it.resolve("AGENT.md").isRegularFile() }.map { it.name }
            .filterNot { it in listOf("qa", "teamlead", "principal", "retro", "reaper") }
        others.containsAll(listOf("coder", "reviewer", "pool", "deputy")) shouldBe true
        others.filter { Seats.ownGlobs(it, project, dsk).isNotEmpty() }.shouldBeEmpty()
    }

    "a QA seat on an office whose pool names no effort has none" {
        Seats.ownGlobs("qa", project, emptyList()).shouldBeEmpty()
    }

    "the office's own files at a push gain fixtures/** of each effort's folder, relative to the checkout" {
        Seats.officeFiles(dsk).filter { "fixtures" in it } shouldBe listOf("fixtures/**", "toy/fixtures/**")
    }

    "KP S5.9 T7: the Principal also writes the plan's rows of an effort with a phase handed over — of no other, P5's effort among them" {
        val none = kp.engine.State()
        Seats.plansHandedOver(none, project, mapOf("KP" to ".", "TOY" to "toy")) shouldBe emptyList()
        val handedOver = kp.engine.fold(listOf(
            kp.model.parseLine("""{"v":1,"seq":1,"at":"2027-01-02T09:00:00Z","id":"m-dsk-000001","thread":"m-dsk-000001","from":"bora","to":"principal","kind":"hand-over","subject":"P7","created":"2027-01-02T09:00:00Z","by":"bora-cli","signed":true,"args":{"file":"toy/phase-p7.md","phase":"TOY/P7","positions":{},"budget":{}}}"""),
            kp.model.parseLine("""{"v":1,"seq":2,"at":"2027-01-02T09:00:00Z","event":"delivered","id":"m-dsk-000001","to":["principal"],"class":"A"}"""),
            kp.model.parseLine("""{"v":1,"seq":3,"at":"2027-01-02T09:00:00Z","event":"transition","machine":"phase","subject":"TOY/P7","from":"open","to":"handed_over","rule":"PHASE-06","cause":"m-dsk-000001"}"""),
            kp.model.parseLine("""{"v":1,"seq":4,"at":"2027-01-02T09:00:00Z","event":"judged","first":1}"""),
        ))
        Seats.plansHandedOver(handedOver, project, mapOf("KP" to ".", "TOY" to "toy")) shouldBe listOf("/office/project/toy/plan.md")
    }
})
