package kp.facts

import java.nio.file.Files
import java.nio.file.Path

/**
 * The office's own chores (KP/P4/S4.26; contracts.md §4.4, §7, §9, Amendment 104): three facts read through the office's own
 * install ([OwnInstall]) — the one reading the performers use too; and S4.34's two of a kept daemon (Amendment 121).
 */

/** `office.keeps_runs`: the office's `keep_runs` in the pool — false when it leaves the key out (Amendment 104). */
internal fun Reading.keepsRuns(): Observation =
    Observation.Value(where.keepsRuns, "pool/offices.yaml: the office ${where.office} " + if (where.keepsRuns) "says keep_runs: true" else "keeps no runs (keep_runs is not true)")

/**
 * `stage.builds_the_office(stage)`: the stage's repository — as its `worktree.create` record names it (Amendment 40) — is the
 * checkout the daemon reads its rules from and is installed from, and its effort is the one the pool names under `installs`
 * (S4.34, Amendment 121); where the pool names none, the repository alone decides. False for a stage of another effort, record
 * or none; otherwise unknown with no record, or no checkout of its own known.
 */
internal fun Reading.buildsTheOffice(): Observation {
    val stage = stage()
    where.installs?.takeIf { it != stage.effort }?.let { installs ->
        return Observation.Value(false, "pool/offices.yaml: the office ${where.office} installs $installs; ${stage.id} is of the effort ${stage.effort}, whose stages build nothing")
    }
    val made = made(stage)
    val own = where.own ?: throw Missing("the daemon names no checkout of its own")
    val checkout = where.repos[made.repository] ?: throw Missing("the office holds no repository '${made.repository}'")
    val same = same(checkout, own.checkout)
    return Observation.Value(same, "${made.record}; the office's ${made.repository} is $checkout, " +
        (if (same) "the checkout the daemon is installed from" else "not ${own.checkout}, the checkout the daemon is installed from"))
}

/**
 * `office.install_owed` (Amendment 104): true from a carried stage's `git.merge` that ended `ok` on the repository the daemon
 * is installed from — a stage of the effort the pool names under `installs`, where it names one (S4.34, Amendment 121): another
 * effort's merge into the same repository owes nothing — until the office runs that commit — the one `scripts/install.py` wrote, or one it descends from — or an
 * `office.build` or `office.swap` for that stage ended `failed` after the merge. The last such merge counts. Unknown when the
 * install names no commit: nothing is guessed. False when the daemon names no checkout of its own: no stage merged into it.
 */
internal fun Reading.installOwed(): Observation {
    val own = where.own ?: return Observation.Value(false, "the daemon names no checkout of its own: no carried stage merged into it")
    val merges = log.stages().keys.mapNotNull { stage ->
        if (where.installs != null && stage.substringBefore('/') != where.installs) return@mapNotNull null
        val made = log.worktree(stage) ?: return@mapNotNull null
        val checkout = where.repos[made.repository] ?: return@mapNotNull null
        if (!same(checkout, own.checkout)) return@mapNotNull null
        log.ended(stage, GIT_MERGE).lastOrNull { it.ok && it.result[SHA] != null }?.let { stage to it }
    }
    val (stage, merge) = merges.maxByOrNull { it.second.seq } ?: return Observation.Value(false, "no carried stage${where.installs?.let { " of $it, the effort the office installs," }.orEmpty()} merged into ${own.checkout}, the checkout the daemon is installed from")
    val sha = merge.result.getValue(SHA)
    val failed = (log.ended(stage, OFFICE_BUILD) + log.ended(stage, OFFICE_SWAP)).filter { !it.ok && it.seq > merge.seq }.maxByOrNull { it.seq }
    if (failed != null) return Observation.Value(false, "${merge.record}; ${failed.record}: the install is Bora's hand's or a mending stage's")
    val runs = own.runs() ?: throw Missing("${own.commit} names no commit the office runs: ${merge.record}")
    val held = held(own, runs, sha)
    return Observation.Value(held != Held.YES, "${merge.record}; the office runs $runs (${own.commit})" +
        when (held) { Held.YES -> ", which holds it"; Held.NO -> ", which does not hold it"; Held.UNFETCHED -> ", and ${own.checkout} does not hold the merge's commit yet" })
}

/**
 * `office.work_in_flight` (S4.34, Amendment 121): a stage of any effort is in an active state or `paused` — the set `office.swap`'s
 * performer is held by. The stage whose exit is being judged is `merged` or `exited`, and is none. False where the daemon names no
 * checkout or no commit of its own, the reason its evidence: never unknown, since under `not` an unknown reads as nothing in flight.
 */
internal fun Reading.workInFlight(): Observation {
    noInstall()?.let { return Observation.Value(false, it) }
    return inFlight()?.let { Observation.Value(true, it) } ?: Observation.Value(false, "no stage of any effort is in an active state or $PAUSED")
}

/**
 * `office.swap_owed` (S4.34, Amendment 121): the last `office.build` that ended `ok`, of any stage, names a commit the office does
 * not run — nor one it descends from — no `office.swap` to that commit ended `ok`, none ended `failed` after that build, and no
 * stage is in an active state or `paused`. False where the daemon names no checkout or no commit of its own, the reason its
 * evidence: never unknown.
 */
internal fun Reading.swapOwed(): Observation {
    noInstall()?.let { return Observation.Value(false, it) }
    val own = where.own!!
    val runs = own.runs()!!
    val built = keptBuild() ?: return Observation.Value(false, "no office.build ended ok: no built daemon is kept")
    val (build, to) = built
    if (held(own, runs, to) == Held.YES) return Observation.Value(false, "${build.record}; the office runs $runs (${own.commit}), which holds $to")
    val swaps = log.stages().keys.flatMap { log.ended(it, OFFICE_SWAP) }
    swaps.filter { it.ok && it.result[SHA] == to || !it.ok && it.seq > build.seq }.maxByOrNull { it.seq }?.let { swap ->
        return Observation.Value(false, "${build.record}; ${swap.record}: the kept daemon's swap has ended")
    }
    inFlight()?.let { return Observation.Value(false, "${build.record}, kept; $it: the swap waits for the exit that leaves none") }
    return Observation.Value(true, "${build.record}: a daemon of $to is kept, the office runs $runs (${own.commit}), no swap to it has ended, and no stage is in an active state or $PAUSED")
}

/** The last `office.build` that ended `ok` with a commit, of any stage, and that commit; null when none did. */
internal fun Reading.keptBuild(): Pair<Ended, String>? =
    log.stages().keys.flatMap { log.ended(it, OFFICE_BUILD) }.filter { it.ok && it.result[SHA] != null }.maxByOrNull { it.seq }?.let { it to it.result.getValue(SHA) }

/** Why the two facts of a kept daemon are false without reading the log: the daemon names no checkout or no commit of its own; null — it names both. */
private fun Reading.noInstall(): String? {
    val own = where.own ?: return "the daemon names no checkout of its own: nothing it runs is kept or swapped"
    if (own.runs() == null) return "${own.commit} names no commit the office runs: nothing kept is judged against it"
    return null
}

/** The stages in an active state or `paused`, with their states, as evidence; null — none. */
private fun Reading.inFlight(): String? {
    val holding = log.activeStates() + PAUSED
    val stages = log.stages().filterValues { it.state in holding }.toSortedMap()
    return stages.takeIf { it.isNotEmpty() }?.entries?.joinToString(", ") { "${it.key} is ${it.value.state} since ${it.value.since}" }
}

/** Whether the office, running [runs], holds [sha] — runs it or a commit after it — not, or cannot tell yet: its checkout has not fetched [sha]. */
private fun Reading.held(own: OwnInstall, runs: String, sha: String): Held {
    if (runs == sha) return Held.YES
    // A merge made on GitHub is not in the checkout until it is fetched: a commit it does not hold is one the office, installed
    // from it, cannot run or descend from — not held.
    if (git.run(own.checkout, "cat-file", "-e", "$sha^{commit}", ok = setOf(0, 1, 128)).code != 0) return Held.UNFETCHED
    return if (git.run(own.checkout, "merge-base", "--is-ancestor", sha, runs, ok = setOf(0, 1)).code == 0) Held.YES else Held.NO
}

private enum class Held { YES, NO, UNFETCHED }

/** Whether [a] and [b] are one folder, links followed; two paths that cannot be read are compared as written. */
private fun same(a: Path, b: Path): Boolean =
    runCatching { Files.isSameFile(a, b) }.getOrElse { a.toAbsolutePath().normalize() == b.toAbsolutePath().normalize() }

private const val GIT_MERGE = "git.merge"
private const val OFFICE_BUILD = "office.build"
private const val OFFICE_SWAP = "office.swap"
private const val SHA = "sha"
private const val PAUSED = "paused"
