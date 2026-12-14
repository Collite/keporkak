package kp.facts

import io.kotest.core.spec.style.StringSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * KP/P4/S4.26 T2 — the three facts of the office's own chores (contracts.md §4.4, §9, Amendment 104), read through the one
 * reading of the office's own install ([OwnInstall]): `office.keeps_runs` from the pool's key, `stage.builds_the_office` from
 * the stage's `worktree.create` record against the checkout the daemon is installed from, and `office.install_owed` from the
 * log's merges, builds and swaps against the commit `scripts/install.py` wrote. The seam: S3.1's office on a temp folder, its
 * `keporkak` checkout the office's own, and a log a spec sets.
 */
class TheOfficesOwnChoresFactsSpec : StringSpec({
    val stage = "KP/P4/S4.26"

    /** The office on [folder], its own install `keporkak` under a data home of the folder's, its log [log] with [ends]. */
    class Own(folder: java.io.File, keepsRuns: Boolean = false) {
        val ends = HashMap<Pair<String, String>, MutableList<Ended>>()
        val known = KnownLog()
        val log = object : WhatTheLogKnows by known {
            override fun ended(stage: String, operation: String): List<Ended> = ends[stage to operation].orEmpty()
        }
        val office = Office(folder, known)
        val install = OwnInstall(office.keporkak.dir, folder.toPath().resolve("data"))
        val facts = ProjectFacts(office.checkouts.copy(keepsRuns = keepsRuns, own = install), log, Git(System.getenv("PATH")))
        var seq = 0L

        /** [stage] merged, its worktree made in [repository]: the log knows it by its state and its record. */
        fun placed(stage: String, repository: String) {
            known.states[stage] = "merged"
            known.placed(stage, repository, "feat/$stage")
        }

        fun ended(stage: String, operation: String, ok: Boolean, vararg result: Pair<String, String>) {
            ends.getOrPut(stage to operation) { mutableListOf() } += Ended(ok, result.toMap(), ++seq, "the log's $operation of $stage, ${if (ok) "ok" else "failed"} (seq $seq)")
        }

        /** The office runs [commit], as `scripts/install.py` wrote it. */
        fun runs(commit: String) {
            install.daemon.createDirectories()
            install.commit.writeText("$commit\n")
        }

        fun observe(fact: String, vararg params: Pair<String, Any>) = facts.observe(fact, params.toMap())
    }

    "`office.keeps_runs` is the pool's keep_runs, false where the office leaves it out" {
        Own(tempdir(), keepsRuns = true).observe("office.keeps_runs").value shouldBe true
        Own(tempdir()).observe("office.keeps_runs").value shouldBe false
    }

    "`stage.builds_the_office`: true for a stage whose recorded repository is the checkout the daemon is installed from, through a link too; false for another; unknown with no record" {
        val own = Own(tempdir())
        own.placed(stage, "keporkak")
        own.placed("TOY/P0/S0.2", "kp-toy")
        own.observe("stage.builds_the_office", "stage" to stage).value shouldBe true
        own.observe("stage.builds_the_office", "stage" to "TOY/P0/S0.2").value shouldBe false
        own.observe("stage.builds_the_office", "stage" to "KP/P4/S4.27").missing!! shouldContain "has no worktree.create that ended ok"
        // The office's entry names its checkout through a link: one folder all the same.
        val linked = Files.createSymbolicLink(own.office.keporkak.dir.resolveSibling("keporkak-link"), own.office.keporkak.dir)
        val through = ProjectFacts(own.office.checkouts.copy(repos = mapOf("keporkak" to linked), own = own.install), own.log, Git(System.getenv("PATH")))
        through.observe("stage.builds_the_office", mapOf("stage" to stage)).value shouldBe true
    }

    "`office.install_owed`: false before any merge of the office's repository; true from it until the office runs that commit or one after it" {
        val own = Own(tempdir())
        val before = own.office.keporkak.git("rev-parse", "HEAD").trim()
        own.runs(before)
        own.observe("office.install_owed").value shouldBe false

        own.placed(stage, "keporkak")
        val merged = own.office.keporkak.write("NEW.md", "new\n").commit("2026-12-14T12:00:00+00:00")
        own.ended(stage, "git.merge", ok = true, "sha" to merged)
        own.observe("office.install_owed").value shouldBe true

        own.runs(merged)
        own.observe("office.install_owed").value shouldBe false
        // Bora's install by hand of a later commit holds the merge too.
        val later = own.office.keporkak.write("LATER.md", "later\n").commit("2026-12-14T13:00:00+00:00")
        own.runs(later)
        own.observe("office.install_owed").value shouldBe false
    }

    "`office.install_owed` ends when the build or the swap for the merge ended failed, and not for one that failed before it" {
        listOf("office.build", "office.swap").forEach { operation ->
            val own = Own(tempdir())
            own.runs(own.office.keporkak.git("rev-parse", "HEAD").trim())
            own.placed(stage, "keporkak")
            own.ended(stage, operation, ok = false)
            val merged = own.office.keporkak.write("NEW.md", "new\n").commit("2026-12-14T12:00:00+00:00")
            own.ended(stage, "git.merge", ok = true, "sha" to merged)
            own.observe("office.install_owed").value shouldBe true
            own.ended(stage, operation, ok = false)
            val owed = own.observe("office.install_owed")
            owed.value shouldBe false
            owed.evidence shouldContain "$operation of $stage, failed"
        }
    }

    "`office.install_owed` counts only a merge of the office's repository, and is unknown when the install names no commit" {
        val own = Own(tempdir())
        own.placed("TOY/P0/S0.2", "kp-toy")
        own.ended("TOY/P0/S0.2", "git.merge", ok = true, "sha" to own.office.toy.git("rev-parse", "HEAD").trim())
        own.observe("office.install_owed").value shouldBe false

        own.placed(stage, "keporkak")
        own.ended(stage, "git.merge", ok = true, "sha" to own.office.keporkak.git("rev-parse", "HEAD").trim())
        own.observe("office.install_owed").missing!! shouldContain "names no commit the office runs"
    }

    "`office.install_owed` is true for a merge whose commit the office's checkout has not fetched yet: a merge made on GitHub" {
        val own = Own(tempdir())
        own.runs(own.office.keporkak.git("rev-parse", "HEAD").trim())
        own.placed(stage, "keporkak")
        own.ended(stage, "git.merge", ok = true, "sha" to "f".repeat(40))
        val owed = own.observe("office.install_owed")
        owed.value shouldBe true
        owed.evidence shouldContain "does not hold the merge's commit yet"
    }

    "`office.install_owed` is false for a daemon that names no checkout of its own: no stage merged into it" {
        val own = Own(tempdir())
        own.placed(stage, "keporkak")
        own.ended(stage, "git.merge", ok = true, "sha" to own.office.keporkak.git("rev-parse", "HEAD").trim())
        val none = ProjectFacts(own.office.checkouts.copy(own = null), own.log, Git(System.getenv("PATH"))).observe("office.install_owed", emptyMap())
        none.value shouldBe false
        none.evidence shouldContain "names no checkout of its own"
    }
})
