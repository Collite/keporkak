package kp.ops

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Duration

/**
 * An exited stage's run as `run.keep` keeps it (KP/P4/S4.26; contracts.md §7, Amendment 104): the [stage]; the office's
 * [checkout] of its own repository, whose `just grab` runs — `scripts/kp-grab.py` — and the [project] checkout the run's
 * folder is written in, `rehearsals/<s n.m>-run/`; the [tools] a seat finds first on its path; and what the grab is [given]
 * — the project, the transcripts, the office, the daemon's socket — for at most [limit].
 */
data class StageRun(val stage: String, val checkout: Path, val project: Path, val tools: List<Path>, val given: Map<String, String>, val limit: Duration = RunKeep.LIMIT) {
    /** The run's folder the grab writes: `rehearsals/<s n.m>-run/` of the project. */
    val folder: Path get() = project.resolve("rehearsals").resolve("${stage.substringAfterLast('/').lowercase()}-run")
}

/**
 * `run.keep` (Amendment 104), as the office user: `just grab <stage> --keep` in the office's own checkout through the one
 * runner, [Recipe] (its session, an environment with no token, its limit); then the project committed and pushed as
 * `project.commit_push` does — [push] — **whatever the grab's end**: the push also carries the log's last lines, which the
 * exit's own push could not hold. `ok(sha)`: the grab ended 0, its folder is there and the push held. `failed` says which
 * did not — the grab, with its last lines, the push, with its reason, or both. The transcripts of seats being retired may
 * lack their last lines: that is accepted; a grab that fails is not.
 */
class RunKeep(private val environment: Map<String, String> = System.getenv()) {
    fun perform(run: StageRun, push: () -> Performed): Performed {
        val kept = runCatching { kept(run) }.getOrElse { "just grab could not be run in ${run.checkout}: ${it.javaClass.simpleName}${it.message?.let { m -> ": $m" }.orEmpty()}" }
        val pushed = runCatching(push).getOrElse { Performed.Failed("${it.javaClass.simpleName}${it.message?.let { m -> ": $m" }.orEmpty()}") }
        val failures = listOfNotNull(kept?.let { "the run's folder was not written: $it" }, (pushed as? Performed.Failed)?.let { "the push did not hold: ${it.reason}" })
        if (failures.isNotEmpty()) return Performed.Failed(failures.joinToString("; "))
        return Performed.Ok(mapOf(SHA to ((pushed as Performed.Ok).result[SHA]?.toString().orEmpty())))
    }

    /** The grab's run: null when it ended 0 and its folder is there, else why not. */
    private fun kept(run: StageRun): String? {
        val ran = Recipe(environment).run(run.checkout, listOf(RECIPE, run.stage, KEEP), run.tools, run.limit, run.given)
        return when {
            ran.exit == null -> "just grab did not end within ${run.limit} in ${run.checkout}: it and what it started were ended — ${ran.last}"
            ran.exit != 0 -> "just grab exited ${ran.exit} in ${run.checkout} — ${ran.last}"
            !Files.isDirectory(run.folder, LinkOption.NOFOLLOW_LINKS) -> "just grab ended 0 and wrote no ${run.folder} — ${ran.last}"
            else -> null
        }
    }

    companion object {
        private const val RECIPE = "grab"
        private const val KEEP = "--keep"
        private const val SHA = "sha"
        /** How long the grab may take: it reads the log and the transcripts and asks the daemon twice. */
        val LIMIT: Duration = Duration.ofMinutes(10)
    }
}
