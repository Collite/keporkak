package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText

/**
 * KP/P4/S4.32 T5 — #177: the project's push sends its token only to GitHub's `<github.organization>/<name>` (contracts.md §7
 * "For S4.32", Amendment 116), on every office, with a fence or without. The office's own git — the performers' default — judges
 * the project checkout's `remote.origin.url` as S4.31's second lock judges a code repository's; a refusal is its one line, the key
 * and the file and no value: nothing runs, no token is minted, nothing is pushed.
 */
class TheProjectsAddressSpec : StringSpec({
    "on an office without a fence, the project's remote moved to another host or another organization: project.commit_push fails with the second lock's one line — no push, no token minted" {
        for (moved in listOf("https://gitlab.com/%s/keporkak-project.git", "https://github.com/not-%s/keporkak-project.git")) {
            OfficeOnDisk(mapOf(OFFICE_STAGE to "merged")).use { office ->
                val address = moved.format(office.rules.ruleSet.pool.github!!.organization)
                office.rules.ruleSet.pool.offices.getValue("panda").fence shouldBe null
                kp.ops.git(office.project, "remote", "set-url", "origin", address)
                office.project.resolve("plan.md").writeText("# plan, changed on the office\n")
                val head = kp.ops.git(office.project, "rev-parse", "HEAD")
                val remoteHead = kp.ops.git(office.projectRemote.dir, "rev-parse", "master")
                val own = OfficeOperations(office.root, "panda", office.project, api = office.apps.api).also { it.reading(office.office) }

                val answered = CompletableFuture<OperationResult>()
                own.perform(OperationRequest("project.commit_push", "m-panda-000001", Datum.Fields(emptyMap()))) { answered.complete(it) }
                val reason = (answered.get(60, TimeUnit.SECONDS) as OperationResult.Failed).reason

                reason shouldBe "the daemon's git does not run in ${office.project}: ${office.project.resolve(".git/config")} holds the key remote.origin.url, and it is not the address the pool names for ${office.project}"
                (address in reason) shouldBe false
                office.apps.issued.shouldBeEmpty()
                kp.ops.git(office.project, "rev-parse", "HEAD") shouldBe head
                kp.ops.git(office.projectRemote.dir, "rev-parse", "master") shouldBe remoteHead
            }
        }
    }
})
