package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith

/**
 * The spike's walk, replayed (KT-a S2.3 T3; the list's flag 12; `project/kt/design/spike-marks-and-native-261221-report.md`,
 * Q3's steps T5.1 to T5.11b and T6): one repository the spec builds, each step named as the report names it, each answer
 * asserted — answers, not digests: the texts are the spec's own. The marks are written by `ratify`, `reopen` and `grant`,
 * or, where the spike wrote a trailer in a commit of its own, by a commit of the spec. Where the contract's answer is not
 * the spike's line, a comment says which rule decides.
 */
class TheSpikeWalkSpec : FunSpec({
    val plan = Plans.PLAN
    val design = "kt/design/design.md"
    val detailed = "kt/design/detailed-design.md"

    test("T5.1 to T5.11b, then T6: every answer is the contract's") {
        withDesign { repo, folder ->
            fun head() = repo.git("rev-parse", "HEAD").trim().take(12)
            fun text(path: String) = disk.read(repo.folder / path) { readUtf8() }

            /** §5's answer for each target, as `marks` prints it, without the hash and without a ratification's date. */
            fun answers(vararg targets: String): List<String> = kp(folder, "marks", *targets).printed.filter { !it.startsWith(" ") }.map { line ->
                val answer = line.split(" ", limit = 3)[2]
                if (answer.startsWith("ratified ")) answer.split(" ").take(2).joinToString(" ") else answer
            }
            fun answer(target: String) = answers(target).single()
            fun gate(id: String) = kp(folder, "gate", "KT-a", id)

            // T5.1 Add both section ids: the plan holds {#plan} and {#status} from its first commit.
            answers("$plan#plan", "$plan#status") shouldBe listOf("not ratified", "not ratified")

            // T5.2 Ratify design.md.
            kp(folder, "ratify", design).written()
            val c2 = head()
            answer(design) shouldBe "ratified $c2"

            // T5.3 Edit only front matter (draft to checked). The spike: ratified, by a hash of the body alone. The contract:
            // §5 hashes "the file in the working folder" and §4 hashes the file's text, its front matter with it (S2.1's
            // spec "a changed front-matter field changes the file's hash"): the newest mark no longer holds — claimed since.
            val body = text(design)
            repo.write(design, "---\ntype: design\nstate: checked\n---\n" + body.substringAfter("---\ntype: design\n---\n"))
            repo.commit()
            answer(design) shouldBe "claimed since $c2"

            // T5.4 Edit one word in the body: claimed since; and ratify refuses the file with changes not committed.
            val checked = text(design)
            repo.write(design, checked.replace("design.", "designs."))
            answer(design) shouldBe "claimed since $c2"
            repo.unchangedBy { kp(folder, "ratify", design).exit shouldBe 1 }

            // T5.5 Check out only the body hunk: the front matter stays `checked`. The spike: ratified again. The contract:
            // claimed since, as at T5.3 — the text is not the text ratified; the text ratified, restored whole, is (below).
            repo.write(design, checked)
            answer(design) shouldBe "claimed since $c2"
            repo.write(design, body)
            answer(design) shouldBe "ratified $c2"
            repo.commit()

            // T5.6 Ratify #plan, then change and move a status row: #plan stays ratified; #status was never ratified.
            kp(folder, "ratify", "$plan#plan").written()
            val c6 = head()
            answers("$plan#plan", "$plan#status") shouldBe listOf("ratified $c6", "not ratified")
            repo.write(plan, Plans.plan(status = "| id | state |\n|---|---|\n| 2 | checked |\n| 1 | draft |\n"))
            repo.commit()
            answers("$plan#plan", "$plan#status") shouldBe listOf("ratified $c6", "not ratified")

            // T5.7 Change a cell of the plan: its section's mark is stale.
            val cell = Plans.block("crafts: [design], profiles: []}\n    why: decided" to "crafts: [design], profiles: [keporkak]}\n    why: decided")
            repo.write(plan, Plans.plan(cell, status = "| id | state |\n|---|---|\n| 2 | checked |\n| 1 | draft |\n"))
            repo.commit()
            answer("$plan#plan") shouldBe "claimed since $c6"

            // T5.8 Ratify, then git mv detailed-design.md to dd.md. The spike printed two columns; the contract's is "by
            // path" (§5: "A trailer for another path never counts for this one, whatever its hash"): dd.md is not ratified.
            kp(folder, "ratify", detailed).written()
            val c8 = head()
            answer(detailed) shouldBe "ratified $c8"
            repo.git("mv", detailed, "kt/design/dd.md")
            repo.commit()
            answer("kt/design/dd.md") shouldBe "not ratified"
            answer("kt/design/dd.md") shouldBe "not ratified"
            // Moved back, as the spike's T6 ratifies the old path: the path's mark holds its text again.
            repo.git("mv", "kt/design/dd.md", detailed)
            repo.commit()
            answer(detailed) shouldBe "ratified $c8"

            // T5.9 A changed design and a trailer by Claude: written by an author no role lists, it does not count, and
            // marks says so.
            val claude = Plans.artefact("design", "design by claude")
            repo.write(design, claude)
            val c9 = repo.commit("Ratified: $design ${hashOf(claude)}", email = Repos.OTHER).take(12)
            answer(design) shouldBe "claimed since $c2"
            kp(folder, "marks", design).printed shouldBe listOf(
                "$design ${hashOf(claude)} claimed since $c2",
                "  note: Ratified in $c9: written by ${Repos.OTHER}, not counted",
            )

            // T5.10 Ratify a new body on a branch and merge it into master.
            repo.git("checkout", "-q", "-b", "feature")
            val merged = Plans.artefact("design", "design as merged")
            repo.write(design, merged)
            repo.commit()
            kp(folder, "ratify", design).written()
            val c10 = head()
            answer(design) shouldBe "ratified $c10"
            repo.git("checkout", "-q", "master")
            answer(design) shouldBe "claimed since $c2"
            repo.git("merge", "-q", "--no-ff", "-m", "merge feature", "feature")
            answer(design) shouldBe "ratified $c10"

            // T5.11a Try to revert the exact trailer-only commit from T5.2: git has no change to reverse, and refuses.
            val revert = runProgram(Call("/usr/bin/env", Repos.ISOLATED + listOf("git", "revert", "--no-edit", c2), "${repo.folder}"))
            revert.exit shouldNotBe 0
            runProgram(Call("/usr/bin/env", Repos.ISOLATED + listOf("git", "revert", "--abort"), "${repo.folder}"))
            repo.git("status", "--porcelain") shouldBe ""
            answer(design) shouldBe "ratified $c10"

            // T5.11b Revert a same-kind trailer in a commit with a body edit.
            val edited = Plans.artefact("design", "design edited and marked")
            repo.write(design, edited)
            val c11 = repo.commit("Ratified: $design ${hashOf(edited)}").take(12)
            answer(design) shouldBe "ratified $c11"
            repo.git("revert", "--no-edit", "HEAD")
            text(design) shouldBe merged
            // The spike's "by path" said claimed since $c11, its "by hash" ratified $c10. The contract (§5, AF-15): "any
            // counted Ratified: for this path … holds h; the newest such is named" — $c10's mark is for this path and holds
            // the text restored: ratified by the earlier mark (architecture §7: "a body goes back to a text ratified earlier").
            answer(design) shouldBe "ratified $c10"

            // T6 The plan as YAML. Gate 4, with the plan's mark stale since T5.7: that one cause.
            gate("4") shouldBe Ran(listOf(
                "$plan#plan: gate: the plan is claimed since $c6: a plan nobody ratified says nothing of its gates — ratify $plan#plan",
            ), 1)
            kp(folder, "ratify", "$plan#plan").written()
            // The spike: design.md claimed since. The contract: design.md is ratified by $c10 (T5.11b), so it is no cause;
            // the causes are the grants the spike did not have (§7), each named.
            gate("4").printed.map { it.substringBefore(": gate: ") } shouldBe listOf("project-repo", "code-repo")
            kp(folder, "grant", "KT-a", "project-repo").written()
            kp(folder, "grant", "KT-a", "code-repo").written()
            kp(folder, "ratify", "$plan#plan", design, detailed, "kt/design/01-frame-and-forks.md", "kt/design/02-qb-grill.md").written()
            val t6 = head()
            repo.git("log", "-1", "--format=%(trailers:key=Ratified,valueonly)").lines().filter { it.isNotBlank() }.map { it.substringBeforeLast(' ') } shouldBe
                listOf("$plan#plan", design, detailed, "kt/design/01-frame-and-forks.md", "kt/design/02-qb-grill.md")
            gate("4") shouldBe Ran(listOf("- {path: $design, at: ${hashOf(merged)}}"), 0)
            gate("2") shouldBe Ran(listOf(
                "- {path: kt/design/01-frame-and-forks.md, at: ${hashOf(text("kt/design/01-frame-and-forks.md"))}}",
                "- {path: kt/design/02-qb-grill.md, at: ${hashOf(text("kt/design/02-qb-grill.md"))}}",
            ), 0)

            // One more word edited in design.md: the gate fails on it, claimed since T6's mark.
            repo.write(design, merged.replace("merged.", "merged, again."))
            gate("4") shouldBe Ran(listOf("$design: gate: entry 2 gates 4 and is claimed since $t6"), 1)
            repo.write(design, merged)

            // One step more (§7): a grant's line taken out by hand — the trailer stays, the grant does not hold.
            repo.write("kt/grants.yaml", text("kt/grants.yaml").without("  - {resource: code-repo"))
            repo.commit()
            gate("4").let {
                it.printed.single() shouldStartWith "code-repo: gate: KT-a holds no grant of code-repo"
                it.exit shouldBe 1
            }
        }
    }
})
