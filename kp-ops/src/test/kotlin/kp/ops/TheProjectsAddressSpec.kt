package kp.ops

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.32 T5 — #177 (contracts.md §7 "For S4.32", Amendment 116): the project checkout's `remote.origin.url` is GitHub's
 * `<organization>/<name>` in the forms S4.31's T4 accepts for a code repository — `<name>` the repository the address names, the one
 * the token is minted for — or the daemon's git runs nothing there, and [ProjectPush] mints no token. A refusal names the key and the
 * file, never the address.
 */
class TheProjectsAddressSpec : StringSpec({
    "GitHub's address in the pool's organization, in each form a clone writes, passes; another host, organization, form or a folder is refused with one line and no value" {
        val remote = Remote("project.git", mapOf("plan.md" to "# plan\n"))
        val main = remote.clone("project")
        try {
            val git = GitCommand(organizations = { mapOf(main to "Collite") })
            for (address in GitCommand.github("Collite/keporkak-project") + GitCommand.github("Collite/another-project")) {
                git(main, "remote", "set-url", "origin", address)
                git.refused(main) shouldBe null
            }
            val refused = listOf(
                "https://gitlab.com/Collite/keporkak-project.git", "https://github.com/Other/keporkak-project.git",
                "https://github.com/Collite/keporkak-project/", "http://github.com/Collite/keporkak-project.git",
                "https://github.com.evil.example/Collite/keporkak-project.git", "git@github.com:Other/keporkak-project.git", remote.dir.toString(),
            )
            for (address in refused) {
                git(main, "remote", "set-url", "origin", address)
                val line = git.refused(main)
                line shouldBe "${GitCommand.REFUSAL} $main: ${main.resolve(".git/config")} holds the key remote.origin.url, and it is not the address the pool names for $main"
                (address in line!!) shouldBe false
            }
        } finally {
            main.parent.toFile().deleteRecursively()
            remote.home.toFile().deleteRecursively()
        }
    }

    "the project's push on an address not the pool's: its one line, and no token asked for — nothing fetched, committed or pushed" {
        val remote = Remote("project.git", mapOf("plan.md" to "# plan\n"))
        val main = remote.clone("project")
        try {
            git(main, "remote", "set-url", "origin", "https://github.com/Other/keporkak-project.git")
            main.resolve("plan.md").toFile().writeText("# plan, changed\n")
            val head = git(main, "rev-parse", "HEAD")
            val asked = mutableListOf<String>()
            val push = ProjectPush(main, { asked += it; Minted.Failed("no token in this case") }, GitCommand(organizations = { mapOf(main to "Collite") }))

            val pushed = push.commitPush("a cause")

            (pushed as Performed.Failed).reason shouldBe "${GitCommand.REFUSAL} $main: ${main.resolve(".git/config")} holds the key remote.origin.url, and it is not the address the pool names for $main"
            push.follow() shouldBe "the project checkout did not follow origin: ${pushed.reason}"
            (push.lacking(listOf("m-panda-000001")) as ProjectPush.Lacking.Failed).reason shouldBe pushed.reason
            asked.shouldBeEmpty()
            git(main, "rev-parse", "HEAD") shouldBe head
        } finally {
            main.parent.toFile().deleteRecursively()
            remote.home.toFile().deleteRecursively()
        }
    }
})
