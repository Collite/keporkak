package kp.facts

import java.nio.file.Files
import java.nio.file.Path

/**
 * The office's own chores (KP/P4/S4.26; contracts.md §4.4, §7, §9, Amendment 104): three facts read through the office's own
 * install ([OwnInstall]) — the one reading the performers use too.
 */

/** `office.keeps_runs`: the office's `keep_runs` in the pool — false when it leaves the key out (Amendment 104). */
internal fun Reading.keepsRuns(): Observation =
    Observation.Value(where.keepsRuns, "pool/offices.yaml: the office ${where.office} " + if (where.keepsRuns) "says keep_runs: true" else "keeps no runs (keep_runs is not true)")

/**
 * `stage.builds_the_office(stage)`: the stage's repository — as its `worktree.create` record names it (Amendment 40) — is the
 * checkout the daemon reads its rules from and is installed from. Unknown with no record, or no checkout of its own known.
 */
internal fun Reading.buildsTheOffice(): Observation {
    val stage = stage()
    val made = made(stage)
    val own = where.own ?: throw Missing("the daemon names no checkout of its own")
    val checkout = where.repos[made.repository] ?: throw Missing("the office holds no repository '${made.repository}'")
    val same = same(checkout, own.checkout)
    return Observation.Value(same, "${made.record}; the office's ${made.repository} is $checkout, " +
        (if (same) "the checkout the daemon is installed from" else "not ${own.checkout}, the checkout the daemon is installed from"))
}

/**
 * `office.install_owed` (Amendment 104): true from a carried stage's `git.merge` that ended `ok` on the repository the daemon
 * is installed from, until the office runs that commit — the one `scripts/install.py` wrote, or one it descends from — or an
 * `office.build` or `office.swap` for that stage ended `failed` after the merge. The last such merge counts. Unknown when the
 * install names no commit: nothing is guessed. False when the daemon names no checkout of its own: no stage merged into it.
 */
internal fun Reading.installOwed(): Observation {
    val own = where.own ?: return Observation.Value(false, "the daemon names no checkout of its own: no carried stage merged into it")
    val merges = log.stages().keys.mapNotNull { stage ->
        val made = log.worktree(stage) ?: return@mapNotNull null
        val checkout = where.repos[made.repository] ?: return@mapNotNull null
        if (!same(checkout, own.checkout)) return@mapNotNull null
        log.ended(stage, GIT_MERGE).lastOrNull { it.ok && it.result[SHA] != null }?.let { stage to it }
    }
    val (stage, merge) = merges.maxByOrNull { it.second.seq } ?: return Observation.Value(false, "no carried stage merged into ${own.checkout}, the checkout the daemon is installed from")
    val sha = merge.result.getValue(SHA)
    val failed = (log.ended(stage, OFFICE_BUILD) + log.ended(stage, OFFICE_SWAP)).filter { !it.ok && it.seq > merge.seq }.maxByOrNull { it.seq }
    if (failed != null) return Observation.Value(false, "${merge.record}; ${failed.record}: the install is Bora's hand's or a mending stage's")
    val runs = own.runs() ?: throw Missing("${own.commit} names no commit the office runs: ${merge.record}")
    // A merge made on GitHub is not in the checkout until it is fetched: a commit it does not hold is one the office, installed
    // from it, cannot run or descend from — not held.
    val known = runs == sha || git.run(own.checkout, "cat-file", "-e", "$sha^{commit}", ok = setOf(0, 1, 128)).code == 0
    val held = runs == sha || known && git.run(own.checkout, "merge-base", "--is-ancestor", sha, runs, ok = setOf(0, 1)).code == 0
    return Observation.Value(!held, "${merge.record}; the office runs $runs (${own.commit})" +
        if (held) ", which holds it" else if (known) ", which does not hold it" else ", and ${own.checkout} does not hold the merge's commit yet")
}

/** Whether [a] and [b] are one folder, links followed; two paths that cannot be read are compared as written. */
private fun same(a: Path, b: Path): Boolean =
    runCatching { Files.isSameFile(a, b) }.getOrElse { a.toAbsolutePath().normalize() == b.toAbsolutePath().normalize() }

private const val GIT_MERGE = "git.merge"
private const val OFFICE_BUILD = "office.build"
private const val OFFICE_SWAP = "office.swap"
private const val SHA = "sha"
