package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * KP/P4/S4.14 T1, T3–T5 — the push of the project mends itself, the performer's half (contracts.md §7, Amendment 73). The
 * seam: [ProjectPush] on a project checkout cloned from a bare remote on disk, a second clone pushing to that remote, with
 * the real `git` — a spec that compared strings would prove nothing about a merge or a fast-forward.
 */
class ThePushMendsItselfSpec : FreeSpec({
    "a conflict in a file of the office's own is settled" - {
        "STATUS.md changed on both sides: ok; where both changed the same lines the office's stand, origin's other lines are in the file" {
            val project = Mending()
            project.remote.moves(mapOf("STATUS.md" to "---\nupdated: 2026-12-05 by origin\n---\n# KP — status\n- origin's line\n"))
            write(project.checkout, "STATUS.md", "---\nupdated: 2026-12-06 by the office\n---\n# KP — status\n")
            val origins = project.remote.head()

            val pushed = project.push.commitPush("m-dsk-000100 (stage-exit of KP/P4/S4.14)")

            pushed shouldBe Performed.Ok(mapOf("sha" to project.remote.head(), "settled" to "STATUS.md", "origin_commit" to origins))
            project.remote.show("STATUS.md") shouldBe "---\nupdated: 2026-12-06 by the office\n---\n# KP — status\n- origin's line"
            git(project.remote.dir, "log", "-1", "--format=%B", "master") shouldBe "project: merges origin/master — m-dsk-000100 (stage-exit of KP/P4/S4.14)\n\n" +
                "settled — where both changed the same lines the office's stand: STATUS.md\norigin's commit: $origins"
            git(project.remote.dir, "rev-list", "--parents", "-n", "1", "master").split(" ").drop(1).last() shouldBe origins
            project.checkout.resolve(".git/MERGE_HEAD").exists() shouldBe false
            git(project.checkout, "status", "--porcelain") shouldBe ""
        }
        "a list deleted by origin and changed by the office keeps the office's; a review record deleted by the office stays deleted" {
            val project = Mending()
            project.remote.moves(mapOf("review-001.md" to "# review-001, origin's\n"))
            git(project.checkout, "pull", "--quiet", "--no-rebase", "origin", "master")
            project.remote.removes("tasks-p4-s4.14-the-push-mends-itself.md")
            project.remote.moves(mapOf("review-001.md" to "# review-001, origin's again\n"))
            append(project.checkout, "tasks-p4-s4.14-the-push-mends-itself.md", "- [x] T1 done abc1234\n")
            java.nio.file.Files.delete(project.checkout.resolve("review-001.md"))

            val pushed = project.push.commitPush("m-dsk-000101 (stage-exit of KP/P4/S4.14)")

            (pushed as Performed.Ok).result["settled"] shouldBe "review-001.md, tasks-p4-s4.14-the-push-mends-itself.md"
            project.remote.show("tasks-p4-s4.14-the-push-mends-itself.md") shouldBe "# KP-keporkak-P4 · S4.14\n- [x] T1 done abc1234"
            git(project.remote.dir, "ls-tree", "--name-only", "master").lines() shouldBe listOf(".gitignore", "STATUS.md", "contracts.md", "mail", "plan.md", "tasks-p4-s4.14-the-push-mends-itself.md")
        }
        "STATUS.md binary on both sides, which git merge-file refuses: failed, the merge given up naming it, no merge in progress, nothing pushed (S4.16 T8, #101)" {
            val project = Mending()
            project.remote.moves(mapOf("STATUS.md" to "# KP — status\u0000origin's\n"))
            write(project.checkout, "STATUS.md", "# KP — status\u0000the office's\n")
            val remoteBefore = project.remote.head()

            val pushed = project.push.commitPush("m-dsk-000103 (stage-exit of KP/P4/S4.14)")

            pushed shouldBe Performed.Failed("the merge of origin/master was given up: STATUS.md could not be settled")
            project.checkout.resolve(".git/MERGE_HEAD").exists() shouldBe false
            project.remote.head() shouldBe remoteBefore
        }
        "a file outside the office's own is not settled: failed naming it, no merge in progress, the office's file as it was" {
            val project = Mending()
            project.remote.moves(mapOf("contracts.md" to "# contracts, changed elsewhere\n", "STATUS.md" to "# KP — status, origin's\n"))
            write(project.checkout, "contracts.md", "# contracts, changed here\n")
            write(project.checkout, "STATUS.md", "# KP — status, the office's\n")
            val remoteBefore = project.remote.head()

            val pushed = project.push.commitPush("m-dsk-000102 (stage-exit of KP/P4/S4.14)")

            pushed shouldBe Performed.Failed("conflict: contracts.md")
            project.checkout.resolve(".git/MERGE_HEAD").exists() shouldBe false
            git(project.checkout, "status", "--porcelain") shouldBe ""
            project.checkout.resolve("contracts.md").readText() shouldBe "# contracts, changed here\n"
            project.checkout.resolve("STATUS.md").readText() shouldBe "# KP — status, the office's\n"
            project.remote.head() shouldBe remoteBefore
        }
    }

    "a named side takes the file whole" - {
        "office: [contracts.md] — the office's whole file; origin's change in another file merged" {
            val project = Mending()
            project.remote.moves(mapOf("contracts.md" to "# contracts\nchanged elsewhere\n", "plan.md" to "# plan, origin's\n"))
            write(project.checkout, "contracts.md", "# contracts\nchanged here\n")

            val pushed = project.push.commitPush("m-dsk-000103 (stage-exit of KP/P4/S4.14)", office = listOf("contracts.md"))

            (pushed as Performed.Ok).result.keys shouldBe setOf("sha", "origin_commit")
            project.remote.show("contracts.md") shouldBe "# contracts\nchanged here"
            project.remote.show("plan.md") shouldBe "# plan, origin's"
            git(project.remote.dir, "log", "-1", "--format=%b", "master") shouldStartWith "taken whole from the office: contracts.md"
        }
        "origin: [contracts.md] — origin's whole file" {
            val project = Mending()
            project.remote.moves(mapOf("contracts.md" to "# contracts\nchanged elsewhere\n"))
            write(project.checkout, "contracts.md", "# contracts\nchanged here\n")

            project.push.commitPush("m-dsk-000104 (stage-exit of KP/P4/S4.14)", origin = listOf("contracts.md")).shouldBeOk()

            project.remote.show("contracts.md") shouldBe "# contracts\nchanged elsewhere"
            project.checkout.resolve("contracts.md").readText() shouldBe "# contracts\nchanged elsewhere\n"
        }
        "a conflicted file named in neither list still fails, and names only it" {
            val project = Mending()
            project.remote.moves(mapOf("contracts.md" to "# contracts, elsewhere\n", "plan.md" to "# plan, elsewhere\n"))
            write(project.checkout, "contracts.md", "# contracts, here\n")
            write(project.checkout, "plan.md", "# plan, here\n")

            project.push.commitPush("m-dsk-000105 (stage-exit of KP/P4/S4.14)", office = listOf("contracts.md")) shouldBe Performed.Failed("conflict: plan.md")
            project.checkout.resolve(".git/MERGE_HEAD").exists() shouldBe false
            project.checkout.resolve("contracts.md").readText() shouldBe "# contracts, here\n"
        }
    }

    "a named side is a file, never the log's and never a pattern (review-049 B1)" - {
        "origin: [a file of mail/] — failed, no merge in progress, the log's file byte for byte as the office has it" {
            val project = Mending()
            project.remote.moves(mapOf("plan.md" to "# plan, origin's\n"))
            append(project.checkout, "mail/KP/p4-s4.14.jsonl", "{\"seq\":2}\n")
            val remoteBefore = project.remote.head()

            val pushed = project.push.commitPush("m-dsk-000106 (stage-exit of KP/P4/S4.14)", origin = listOf("mail/KP/p4-s4.14.jsonl"))

            pushed shouldBe Performed.Failed("the merge of origin/master was given up: mail/KP/p4-s4.14.jsonl is a file of the log, of which no side is taken")
            project.checkout.resolve(".git/MERGE_HEAD").exists() shouldBe false
            project.checkout.resolve("mail/KP/p4-s4.14.jsonl").readText() shouldBe "{\"seq\":1}\n{\"seq\":2}\n"
            project.remote.head() shouldBe remoteBefore
        }
        for ((side, name) in listOf("origin" to "./mail/KP/p4-s4.14.jsonl", "office" to "tasks/../mail/KP/p4-s4.14.jsonl")) {
            "$side: [$name] — a file of mail/ as git resolves the name: failed, no merge in progress, the log's file byte for byte" {
                val project = Mending()
                project.remote.moves(mapOf("plan.md" to "# plan, origin's\n"))
                append(project.checkout, "mail/KP/p4-s4.14.jsonl", "{\"seq\":2}\n")
                val remoteBefore = project.remote.head()

                val pushed = if (side == "origin") project.push.commitPush("m-dsk-000108 (stage-exit of KP/P4/S4.14)", origin = listOf(name))
                    else project.push.commitPush("m-dsk-000108 (stage-exit of KP/P4/S4.14)", office = listOf(name))

                pushed shouldBe Performed.Failed("the merge of origin/master was given up: mail/KP/p4-s4.14.jsonl is a file of the log, of which no side is taken")
                project.checkout.resolve(".git/MERGE_HEAD").exists() shouldBe false
                project.checkout.resolve("mail/KP/p4-s4.14.jsonl").readText() shouldBe "{\"seq\":1}\n{\"seq\":2}\n"
                project.remote.head() shouldBe remoteBefore
            }
        }
        "a name that leaves the checkout, or names the whole of it — ../x, ., /etc/hosts — failed naming it, no merge in progress" {
            for (name in listOf("../keporkak-project.git/HEAD", ".", "/etc/hosts")) {
                val project = Mending()
                project.remote.moves(mapOf("plan.md" to "# plan, origin's\n"))
                append(project.checkout, "STATUS.md", "- the office's line\n")

                project.push.commitPush("m-dsk-000109 (stage-exit of KP/P4/S4.14)", office = listOf(name)) shouldBe
                    Performed.Failed("the merge of origin/master was given up: $name names no file of the checkout")
                project.checkout.resolve(".git/MERGE_HEAD").exists() shouldBe false
                project.checkout.resolve("STATUS.md").readText() shouldBe "# KP — status\n- the office's line\n"
            }
        }
        "office: [\"*\"] — only a file literally so named is taken: no other tracked file is removed" {
            val project = Mending()
            project.remote.moves(mapOf("plan.md" to "# plan, origin's\n"))
            append(project.checkout, "STATUS.md", "- the office's line\n")

            project.push.commitPush("m-dsk-000107 (stage-exit of KP/P4/S4.14)", office = listOf("*")).shouldBeOk()

            git(project.remote.dir, "ls-tree", "-r", "--name-only", "master").lines() shouldBe
                listOf(".gitignore", "STATUS.md", "contracts.md", "mail/KP/p4-s4.14.jsonl", "plan.md", "tasks-p4-s4.14-the-push-mends-itself.md")
            project.remote.show("plan.md") shouldBe "# plan, origin's"
            project.checkout.resolve("mail/KP/p4-s4.14.jsonl").readText() shouldBe "{\"seq\":1}\n"
        }
    }

    "the follow of origin" - {
        "origin moved and the checkout is strictly behind: it is at origin, with no commit made" {
            val project = Mending()
            project.remote.moves(mapOf("tasks-p4-s4.15-next.md" to "# KP-keporkak-P4 · S4.15\n"))
            append(project.checkout, "mail/KP/p4-s4.14.jsonl", "{\"seq\":2}\n")

            val said = project.push.follow()

            git(project.checkout, "rev-parse", "HEAD") shouldBe project.remote.head()
            said shouldBe "the project checkout followed origin/master to ${project.remote.head()}: tasks-p4-s4.15-next.md"
            git(project.checkout, "status", "--porcelain") shouldBe "M mail/KP/p4-s4.14.jsonl"
            git(project.remote.dir, "log", "--format=%s", "master").lines() shouldBe listOf("moved elsewhere", "the first commit")
        }
        "origin has not moved: nothing is said, nothing is touched" {
            val project = Mending()
            val before = git(project.checkout, "rev-parse", "HEAD")

            project.push.follow() shouldBe null
            git(project.checkout, "rev-parse", "HEAD") shouldBe before
        }
        "a file the office changed that origin changed too: git refuses, nothing is touched, and the line says so" {
            val project = Mending()
            project.remote.moves(mapOf("STATUS.md" to "# KP — status, origin's\n"))
            write(project.checkout, "STATUS.md", "# KP — status, being written\n")
            val before = git(project.checkout, "rev-parse", "HEAD")

            project.push.follow()!! shouldStartWith "the project checkout did not follow origin: git refused the fast-forward to origin/master ${project.remote.head()}, and nothing was touched"
            git(project.checkout, "rev-parse", "HEAD") shouldBe before
            project.checkout.resolve("STATUS.md").readText() shouldBe "# KP — status, being written\n"
        }
        "origin moved in mail/: not followed" {
            val project = Mending()
            project.remote.moves(mapOf("mail/KP/p4-s4.14.jsonl" to "{\"seq\":1}\n{\"seq\":2, \"from\": \"elsewhere\"}\n"))
            val before = git(project.checkout, "rev-parse", "HEAD")

            project.push.follow() shouldBe "the project checkout did not follow origin: origin/master moved in mail/KP/p4-s4.14.jsonl — a file of the log, which no fast-forward rewrites"
            git(project.checkout, "rev-parse", "HEAD") shouldBe before
            project.checkout.resolve("mail/KP/p4-s4.14.jsonl").readText() shouldBe "{\"seq\":1}\n"
        }
        "the checkout holds a commit origin lacks: not followed, never merged" {
            val project = Mending()
            project.remote.moves(mapOf("plan.md" to "# plan, origin's\n"))
            write(project.checkout, "plan.md", "# plan, the office's\n")
            git(project.checkout, "commit", "--quiet", "-am", "the office's own")
            val before = git(project.checkout, "rev-parse", "HEAD")

            project.push.follow()!! shouldStartWith "the project checkout did not follow origin: the checkout holds commits origin/master does not"
            git(project.checkout, "rev-parse", "HEAD") shouldBe before
        }
        "a fetch that fails says so, and touches nothing" {
            val project = Mending()
            git(project.checkout, "remote", "set-url", "origin", project.checkout.resolveSibling("nowhere.git").toString())

            project.push.follow()!! shouldStartWith "the project checkout did not follow origin: fetching origin failed"
            project.journal.shouldBeEmpty()
        }
    }
})

private fun Performed.shouldBeOk() = (this as? Performed.Ok) ?: error("not ok: $this")

/** The remote's file at [path] removed, by someone else: one commit. */
private fun Remote.removes(path: String) {
    val elsewhere = home.resolve("elsewhere")
    git(elsewhere, "pull", "--quiet", "--no-rebase", "origin", "master")
    git(elsewhere, "rm", "--quiet", path)
    git(elsewhere, "commit", "--quiet", "-m", "removed elsewhere")
    git(elsewhere, "push", "--quiet", "origin", "master")
}

/**
 * A project checkout cloned from its remote, as dsk's is, and its performer, whose office's own files are the border's for an
 * office of one effort at the checkout's root, as `Seats.officeFiles` gives them.
 */
private class Mending {
    val remote = Remote("keporkak-project.git", mapOf(
        ".gitignore" to "mail/.writer.lock\n",
        "STATUS.md" to "# KP — status\n",
        "contracts.md" to "# contracts\n",
        "plan.md" to "# plan\n",
        "tasks-p4-s4.14-the-push-mends-itself.md" to "# KP-keporkak-P4 · S4.14\n",
        "mail/KP/p4-s4.14.jsonl" to "{\"seq\":1}\n",
    ))
    val checkout = remote.clone("project")
    val journal = ArrayList<String>()
    private val globs = listOf("STATUS.md", "tasks-overview.md", "tasks-p*-s*-*.md", "_closed/**", "review-*.md", "REGISTER.md")
        .map { java.nio.file.FileSystems.getDefault().getPathMatcher("glob:$it") }
    val push = ProjectPush(checkout, { Minted.Ok(Token("ghs_theSpecsOwnToken", "2026-12-06T10:00:00Z")) }, own = { file -> globs.any { it.matches(java.nio.file.Path.of(file)) } }) { journal += it }
}
