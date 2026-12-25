package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import okio.Path.Companion.toPath

/**
 * The fixture artefacts (KT-a S1.3 T7): one of each type of S1.1's fixture cast, each passing. stage-list's
 * `check.command` is `scripts/list-check.py`, under the checkout that holds the cast — the fixtures folder — where a small
 * real script stands. The specs run on the JVM in the module's folder.
 */
class TheFixtureArtefactsSpec : FunSpec({
    val cast = "src/commonTest/fixtures/cast"
    val artefacts = listOf("plan", "stage-list", "findings").map { "src/commonTest/fixtures/artefacts/$it.md" }

    test("artefact-check over the three fixture artefacts exits 0 and prints no line; the stand-in is called once, as flag 1 says") {
        val stand = StandIn()
        entry(listOf("artefact-check", "--cast", cast, "--project", "src/commonTest/fixtures") + artefacts, disk, { null }, stand) shouldBe Ran(emptyList(), 0)
        val fixtures = disk.canonicalize("src/commonTest/fixtures".toPath())
        stand.calls shouldBe listOf(Call("$fixtures/scripts/list-check.py", listOf("--project", "$fixtures", "$fixtures/artefacts/stage-list.md"), "$fixtures"))
    }

    test("with -v, one ok line each") {
        entry(listOf("artefact-check", "--cast", cast, "--project", "src/commonTest/fixtures", "-v") + artefacts, disk, { null }, StandIn()).printed shouldHaveSize 3
    }

    test("the fixture's script, run for real: the stage list passes, and a plan given to it fails with its last line") {
        val project = listOf("--project", "src/commonTest/fixtures")
        entry(listOf("artefact-check", "--cast", cast) + project + artefacts, disk, { null }) shouldBe Ran(emptyList(), 0)
        withCast(mapOf("list.md" to "---\ntype: stage-list\n---\n## Tasks\n")) { folder ->
            entry(listOf("artefact-check", "--cast", cast) + project + "$folder/list.md", disk, { null }) shouldBe Ran(listOf(
                "$folder/list.md: field-missing: effort is missing; the type 'stage-list' requires it in check.front_matter",
                "$folder/list.md: field-missing: state is missing; the type 'stage-list' requires it in check.front_matter",
                "$folder/list.md: field-missing: made_from is missing; the type 'stage-list' requires it in check.front_matter",
                "$folder/list.md: field-missing: date is missing; the type 'stage-list' requires it in check.front_matter",
                "$folder/list.md: heading-missing: the heading '## Scope fence' is missing",
                "$folder/list.md: check-command: scripts/list-check.py exits 1: list-check (fixture): list.md fails — no ## Scope fence",
            ), 1)
        }
    }

    test("walk of the fixture's last type, and with its title") {
        entry(listOf("walk", "--cast", cast, "stage-list"), disk, { null }) shouldBe Ran(listOf("plan: crafts planning", "stage-list: crafts planning"), 0)
        entry(listOf("walk", "--cast", cast, "stage-list", "--title", "designer"), disk, { null }) shouldBe
            Ran(listOf("plan: crafts planning · designer: made", "stage-list: crafts planning · designer: made"), 0)
    }

    test("the repository's README is no artefact") {
        entry(listOf("artefact-check", "--cast", cast, "../README.md"), disk, { null }) shouldBe
            Ran(listOf("../README.md: no-artefact: no artefact: it has no front matter (kt/contracts.md §3)"), 0)
    }
})
