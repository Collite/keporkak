package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import kp.driver.home.Places
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * KP/P5/S5.8 T3 (D-421, D-461): a seat's fence shows the company's settings folder and the project's `settings.yaml` read-only —
 * read where the seat reads nothing over them, and read again over a folder the seat writes that holds them (a teamlead's glob
 * writes the project's top folder). The seam: [SeatFence.behind], the one source of a seat's fence; a file not there is not named.
 */
class ASeatsFenceShowsTheSettingsSpec : StringSpec({
    fun folder(): Path = Files.createTempDirectory("s5.8-fence-").toRealPath()

    "a seat that writes the project's top folder: the project's settings.yaml and the company's folder in it are kept read over it" {
        val top = folder()
        val project = top.resolve("project").createDirectories()
        val company = project.resolve("company").createDirectories().also { it.resolve("settings.yaml").writeText("version: 1\n") }
        val own = project.resolve("settings.yaml").also { it.writeText("version: 1\n") }
        val places = Places(top.resolve("w").createDirectories(), top.resolve("scratch"), project, null, emptyList(), null, listOf("$project/tasks-p*-s*-*.md"))
        val behind = SeatFence.behind(places, top.resolve("home").createDirectories(), null, settings = listOf(company, own))
        behind.written shouldContain project
        behind.kept shouldContain company
        behind.kept shouldContain own
    }

    "a company folder outside what the seat reads is read; a settings file not there is not named" {
        val top = folder()
        val project = top.resolve("project").createDirectories()
        val company = top.resolve("company").createDirectories()
        val missing = project.resolve("settings.yaml")
        val places = Places(top.resolve("w").createDirectories(), top.resolve("scratch"), project, null, emptyList(), null)
        val behind = SeatFence.behind(places, top.resolve("home").createDirectories(), null, settings = listOf(company, missing))
        behind.reads shouldContain company
        behind.reads shouldNotContain missing
        behind.kept shouldNotContain missing
    }

    "without the settings named, neither is kept — the red of this stage's line" {
        val top = folder()
        val project = top.resolve("project").createDirectories()
        val own = project.resolve("settings.yaml").also { it.writeText("version: 1\n") }
        val places = Places(top.resolve("w").createDirectories(), top.resolve("scratch"), project, null, emptyList(), null, listOf("$project/tasks-p*-s*-*.md"))
        SeatFence.behind(places, top.resolve("home").createDirectories(), null).kept shouldNotContain own
    }
})
