package kp.ops

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.time.Duration
import kotlin.io.path.writeText

/**
 * KP/P4/S4.25 T6 (#141; contracts.md §7, Amendment 101) — the one runner keeps a recipe's last lines as it reads them, never
 * its whole output: a recipe that prints a hundred thousand lines ends with its twelve last that are not blank, and the last
 * line that begins with what its caller asked to remember — a release's `tag: ` — however far back it was. The seam is
 * [Recipe] on a `just` of the spec's first on the tools' path. The mutant: the whole output read, as before.
 */
class RecipeSpec : StringSpec({
    "a recipe's output of a hundred thousand lines: its last twelve that are not blank are kept, and the last that begins with the line asked for (#141)" {
        val tools = folder("tools-")
        tools.resolve("just").apply {
            writeText("#!/bin/sh\necho 'tag: v0.0.1'\necho 'tag: v0.2.0'\nseq 1 100000\necho\necho '   '\necho 'the end'\n")
            toFile().setExecutable(true)
        }
        val ran = Recipe().run(folder("work-"), listOf("release"), listOf(tools), Duration.ofMinutes(1), remember = "tag: ")

        ran.exit shouldBe 0
        ran.lines shouldBe (99990..100000).map(Int::toString) + "the end"
        ran.remembered shouldBe "tag: v0.2.0"
        ran.last shouldBe ((99990..100000).map(Int::toString) + "the end").joinToString(" | ")
    }

    "a recipe that prints nothing to remember: none is remembered, and every line it printed is kept when there are fewer than twelve" {
        val tools = folder("tools-")
        tools.resolve("just").apply { writeText("#!/bin/sh\necho one\necho\necho two\nexit 3\n"); toFile().setExecutable(true) }
        val ran: RecipeRan = Recipe().run(folder("work-"), listOf("pin"), listOf(tools), Duration.ofMinutes(1), remember = "tag: ")

        listOf<Any?>(ran.exit, ran.lines, ran.remembered) shouldBe listOf(3, listOf("one", "two"), null)
    }
})

