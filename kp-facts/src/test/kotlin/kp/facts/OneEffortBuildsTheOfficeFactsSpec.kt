package kp.facts

import io.kotest.core.spec.style.StringSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * KP/P4/S4.34 T2 and T3 — one effort builds the office (contracts.md §4.4, §9 "For S4.34", Amendment 121). T2: the office's
 * `installs` names the effort whose stages build it; `stage.builds_the_office` and `office.install_owed` ask it — a KT stage in
 * the office's own repository builds nothing and its merge owes no install; a KP stage as before; an office that names none as
 * before. T3: `office.work_in_flight` and `office.swap_owed`, each term, and never unknown. The seam: S3.1's office on a temp
 * folder, its `keporkak` checkout the office's own, and a log a spec sets.
 */
class OneEffortBuildsTheOfficeFactsSpec : StringSpec({
    val kp = "KP/P4/S4.34"
    val kt = "KT/P0/S0.1"

    /** The office on [folder], its own install `keporkak` under a data home of the folder's, the pool's `installs` [installs]. */
    class Own(folder: java.io.File, installs: String? = "KP", own: Boolean = true) {
        val ends = HashMap<Pair<String, String>, MutableList<Ended>>()
        val known = KnownLog()
        val log = object : WhatTheLogKnows by known {
            override fun ended(stage: String, operation: String): List<Ended> = ends[stage to operation].orEmpty()
        }
        val office = Office(folder, known)
        val install = OwnInstall(office.keporkak.dir, folder.toPath().resolve("data"))
        val facts = ProjectFacts(office.checkouts.copy(own = install.takeIf { own }, installs = installs), log, Git(System.getenv("PATH")))
        var seq = 0L

        /** [stage] is [state], its worktree made in [repository]. */
        fun placed(stage: String, repository: String, state: String = "merged") {
            known.states[stage] = state
            known.placed(stage, repository, "feat/$stage")
        }

        fun ended(stage: String, operation: String, ok: Boolean, vararg result: Pair<String, String>) {
            ends.getOrPut(stage to operation) { mutableListOf() } += Ended(ok, result.toMap(), ++seq, "the log's $operation of $stage, ${if (ok) "ok" else "failed"} (seq $seq)")
        }

        fun runs(commit: String) {
            install.daemon.createDirectories()
            install.commit.writeText("$commit\n")
        }

        fun head(): String = office.keporkak.git("rev-parse", "HEAD").trim()

        fun commit(name: String): String = office.keporkak.write(name, "$name\n").commit("2026-12-21T12:00:00+00:00")

        fun observe(fact: String, vararg params: Pair<String, Any>) = facts.observe(fact, params.toMap())
    }

    "T2: a KT stage in the office's own repository builds nothing, and its merge owes no install" {
        val own = Own(tempdir())
        own.runs(own.head())
        own.placed(kt, "keporkak")
        val builds = own.observe("stage.builds_the_office", "stage" to kt)
        builds.value shouldBe false
        builds.evidence shouldContain "installs KP"
        // With no record too: another effort's stage is never the office's builder.
        own.observe("stage.builds_the_office", "stage" to "KT/P0/S0.2").value shouldBe false
        own.ended(kt, "git.merge", ok = true, "sha" to own.commit("KT.md"))
        val owed = own.observe("office.install_owed")
        owed.value shouldBe false
        owed.evidence shouldContain "of KP, the effort the office installs"
    }

    "T2: a KP stage as before — it builds the office, and its merge owes the install until the office runs it" {
        val own = Own(tempdir())
        own.runs(own.head())
        own.placed(kp, "keporkak")
        own.observe("stage.builds_the_office", "stage" to kp).value shouldBe true
        own.observe("stage.builds_the_office", "stage" to "KP/P4/S4.35").missing!! shouldContain "has no worktree.create that ended ok"
        val merged = own.commit("KP.md")
        own.ended(kp, "git.merge", ok = true, "sha" to merged)
        // A KT merge after it changes nothing: the KP merge's install is still owed.
        own.placed(kt, "keporkak")
        own.ended(kt, "git.merge", ok = true, "sha" to own.commit("KT.md"))
        own.observe("office.install_owed").value shouldBe true
        own.runs(merged)
        own.observe("office.install_owed").value shouldBe false
    }

    "T2: an office that names none (panda) as before — the repository alone decides, whatever the effort" {
        val own = Own(tempdir(), installs = null)
        own.runs(own.head())
        own.placed(kt, "keporkak")
        own.observe("stage.builds_the_office", "stage" to kt).value shouldBe true
        own.ended(kt, "git.merge", ok = true, "sha" to own.commit("KT.md"))
        own.observe("office.install_owed").value shouldBe true
    }

    "T3: `office.work_in_flight` — a stage of any effort active or paused; merged and exited stages are none" {
        val own = Own(tempdir())
        own.runs(own.head())
        own.placed(kp, "keporkak", state = "exited")
        own.placed("KP/P4/S4.33", "keporkak", state = "merged")
        val none = own.observe("office.work_in_flight")
        none.value shouldBe false
        none.evidence shouldContain "no stage of any effort is in an active state or paused"
        own.placed(kt, "keporkak", state = "building")
        own.observe("office.work_in_flight").run { value shouldBe true; evidence shouldContain "$kt is building" }
        own.known.states[kt] = "paused"
        own.observe("office.work_in_flight").run { value shouldBe true; evidence shouldContain "$kt is paused" }
    }

    "T3: `office.swap_owed` — the last build that ended ok, of a commit the office does not run, no swap to it ended, nothing in flight" {
        val own = Own(tempdir())
        val before = own.head()
        own.runs(before)
        own.placed(kp, "keporkak", state = "exited")
        // No build ended ok: none is kept.
        own.observe("office.swap_owed").run { value shouldBe false; evidence shouldContain "no office.build ended ok" }
        own.ended(kp, "office.build", ok = false)
        own.observe("office.swap_owed").value shouldBe false

        val built = own.commit("KP.md")
        own.ended(kp, "office.build", ok = true, "sha" to built)
        own.observe("office.swap_owed").run { value shouldBe true; evidence shouldContain "a daemon of $built is kept" }

        // A stage in flight holds it.
        own.placed(kt, "keporkak", state = "building")
        own.observe("office.swap_owed").run { value shouldBe false; evidence shouldContain "$kt is building" }
        own.known.states[kt] = "exited"
        own.observe("office.swap_owed").value shouldBe true

        // The office runs the built commit, or one after it: nothing is owed.
        own.runs(built)
        own.observe("office.swap_owed").run { value shouldBe false; evidence shouldContain "which holds $built" }
        own.runs(own.commit("LATER.md"))
        own.observe("office.swap_owed").value shouldBe false
    }

    "T3: `office.swap_owed` ends on a swap to the kept commit that ended ok, or one that failed after the build — whichever stage asked it" {
        listOf(true, false).forEach { ok ->
            val own = Own(tempdir())
            own.runs(own.head())
            own.placed(kp, "keporkak", state = "exited")
            own.placed(kt, "keporkak", state = "exited")
            // A swap that failed before the build does not end it.
            own.ended(kp, "office.swap", ok = false)
            val built = own.commit("KP.md")
            own.ended(kp, "office.build", ok = true, "sha" to built)
            own.observe("office.swap_owed").value shouldBe true
            // A swap to another commit that ended ok does not end it.
            own.ended(kp, "office.swap", ok = true, "sha" to "a".repeat(40))
            own.observe("office.swap_owed").value shouldBe true
            // KT's exit asked the swap: recorded under KT, and it ends the kept daemon's owed swap.
            if (ok) own.ended(kt, "office.swap", ok = true, "sha" to built) else own.ended(kt, "office.swap", ok = false)
            own.observe("office.swap_owed").run { value shouldBe false; evidence shouldContain "office.swap of $kt" }
        }
    }

    "T3: two kept builds — the newer one is owed" {
        val own = Own(tempdir())
        own.runs(own.head())
        own.placed(kp, "keporkak", state = "exited")
        own.placed("KP/P4/S4.35", "keporkak", state = "exited")
        val first = own.commit("ONE.md")
        own.ended(kp, "office.build", ok = true, "sha" to first)
        val second = own.commit("TWO.md")
        own.ended("KP/P4/S4.35", "office.build", ok = true, "sha" to second)
        own.observe("office.swap_owed").run { value shouldBe true; evidence shouldContain "a daemon of $second is kept" }
    }

    "T3: neither fact is ever unknown — no checkout or no commit of its own: both false, the reason their evidence" {
        val none = Own(tempdir(), own = false)
        none.placed(kt, "keporkak", state = "building")
        listOf("office.work_in_flight", "office.swap_owed").forEach { fact ->
            none.observe(fact).run { value shouldBe false; evidence shouldContain "names no checkout of its own" }
        }
        val noCommit = Own(tempdir())
        noCommit.placed(kt, "keporkak", state = "building")
        noCommit.placed(kp, "keporkak", state = "exited")
        noCommit.ended(kp, "office.build", ok = true, "sha" to noCommit.commit("KP.md"))
        listOf("office.work_in_flight", "office.swap_owed").forEach { fact ->
            noCommit.observe(fact).run { value shouldBe false; evidence shouldContain "names no commit the office runs" }
        }
    }
})
