@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package kp.ops

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import kotlin.io.path.deleteRecursively

/**
 * What `office.conformance` tries (KP/P4/S4.5; contracts.md §7 "For S4.5", Amendment 118): the [stage]'s pull request at its
 * [head] — the head its `merge` was judged on, null when none was observed — fetched in [main], the main checkout of the
 * stage's repository, and added there as the detached [worktree]; the adapter of that worktree installed into [folder], a
 * folder of its own under the scratch root; and [own], the office's own checkout, whose `just conformance` tries it on the
 * office [office]. [tools] come first on a recipe's path; [limit] bounds the whole; [fence] is the office's, null when it
 * names none.
 */
data class Conformed(
    val stage: String, val main: Path, val worktree: Path, val head: String?, val folder: Path, val own: Path, val office: String,
    val tools: List<Path>, val limit: Duration = OfficeConformance.LIMIT, val fence: Fence? = null,
)

/**
 * `office.conformance` (Amendment 118), as the office user, with [git], through the one runner, [Recipe]: the main checkout
 * fetches `origin` — no file of it changes; a detached worktree is made at the head; the worktree's `office/adapter/`
 * `package.json` and `package-lock.json` are copied into `<folder>/office/adapter/`, and the office's own `just adapter` — its
 * justfile, with that folder as its working directory — installs the adapter there from its lock file and nothing else,
 * **behind the fence**: never the office's `office/adapter`, and nothing of the pull request is run. Then the office's own
 * checkout's `just conformance --adapter <folder>/office/adapter --roster <the worktree's pool/roster.yaml>`, which reads the
 * office's token as a seat is given it: **the pull request's code is never run with the token** — only the adapter under test,
 * which is what the test is for, in a folder that holds nothing else.
 *
 * `ok(report, probes)`: the conformance passed its handshake — `probes` `passed`, or `failed` when it exited 3 — and `report`
 * is the report it named on its last line. `failed`, its reason beginning `handshake:` when the handshake failed, else
 * `error:` with the last lines — a worktree, a fetch or an install that failed, a conformance that could not be tried, the
 * [Conformed.limit] passed. The worktree and the folder are removed whatever the result; what an interrupted run left at
 * either is removed before it.
 */
class OfficeConformance(private val git: GitCommand = GitCommand(), private val environment: Map<String, String> = System.getenv(), private val clock: () -> Long = System::nanoTime) {
    fun perform(tried: Conformed): Performed {
        val head = tried.head ?: return error("the merge of ${tried.stage} observed no pr.head: there is no head to try — nothing was run")
        val worktree = DetachedWorktree(git, tried.main, tried.worktree)
        worktree.removed()?.let { return error("the worktree an interrupted conformance left could not be removed: $it — nothing was run") }
        removed(tried.folder)?.let { return error("the folder an interrupted conformance left could not be removed: $it — nothing was run") }
        val began = clock()
        return try {
            tried(tried, worktree, head, began)
        } catch (thrown: Exception) {
            error("${thrown.javaClass.simpleName}${thrown.message?.let { ": $it" }.orEmpty()}")
        } finally {
            worktree.removed()
            removed(tried.folder)
        }
    }

    private fun tried(tried: Conformed, worktree: DetachedWorktree, head: String, began: Long): Performed {
        val fetched = git.run(tried.main, "fetch", "--quiet", ORIGIN)
        if (!fetched.ok) return error("fetching $ORIGIN in ${tried.main} failed: ${fetched.output}")
        worktree.add(head)?.let { return error("adding the worktree ${tried.worktree} at $head in ${tried.main} failed: $it") }
        val adapter = tried.folder.resolve(ADAPTER)
        Files.createDirectories(adapter)
        for (file in LOCK_FILES) {
            val from = tried.worktree.resolve(ADAPTER).resolve(file)
            if (!Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS)) return error("the pull request at $head has no $ADAPTER/$file — nothing was installed")
            Files.copy(from, adapter.resolve(file), StandardCopyOption.REPLACE_EXISTING)
        }
        val installed = Recipe(environment, tried.fence).run(tried.folder, listOf("--justfile", tried.own.resolve(JUSTFILE).toString(), "--working-directory", tried.folder.toString(), INSTALL),
            tried.tools, left(tried, began) ?: return late(tried), behind = Behind(checkout = tried.own))
        when {
            installed.refused != null -> return error("the adapter was not installed: ${installed.refused}")
            installed.exit == null -> return late(tried, installed.last)
            installed.exit != 0 -> return error("just $INSTALL exited ${installed.exit} in ${tried.folder} — ${installed.last}")
        }
        val roster = tried.worktree.resolve(ROSTER)
        // The office's own program reads the office's token itself, as a seat is given it: it is run where the token is seen —
        // not behind the recipe's fence, which hides the secrets folder — and it puts its own probe's seat behind the fence.
        val ran = Recipe(environment).run(tried.own, listOf(RECIPE, "--adapter", adapter.toString(), "--roster", roster.toString(), "--office", tried.office),
            tried.tools, left(tried, began) ?: return late(tried), remember = RESULT)
        val report = ran.remembered?.substringAfter(REPORT, "")?.trim()?.takeIf { it.isNotEmpty() }
        return when (ran.exit) {
            PASSED -> Performed.Ok(mapOf(REPORT_KEY to (report ?: "none named"), PROBES to PROBES_PASSED))
            PROBE_FAILED -> Performed.Ok(mapOf(REPORT_KEY to (report ?: "none named"), PROBES to PROBES_FAILED))
            HANDSHAKE_FAILED -> Performed.Failed("$HANDSHAKE the handshake failed on the adapter at $head — report: ${report ?: "none named"} — ${ran.last}")
            null -> late(tried, ran.last)
            else -> error("just $RECIPE exited ${ran.exit} — ${ran.last}")
        }
    }

    /** What is left of the limit since [began]; null when nothing is. */
    private fun left(tried: Conformed, began: Long): Duration? = tried.limit.minusNanos(clock() - began).takeIf { !it.isNegative && !it.isZero }

    private fun late(tried: Conformed, last: String? = null) = error("it did not end within ${tried.limit}: it and what it started were ended${last?.let { " — $it" }.orEmpty()}")

    private fun error(why: String) = Performed.Failed("$ERROR $why")

    /** [path] removed, whatever it is; null when it is gone, else why not. */
    private fun removed(path: Path): String? {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        return runCatching { if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) path.deleteRecursively() else Files.delete(path) }.exceptionOrNull()?.let { "$path: ${it.message}" }
    }

    companion object {
        /** How long a conformance may take, the adapter's install with it (Amendment 118). */
        val LIMIT: Duration = Duration.ofMinutes(20)
        const val REPORT_KEY = "report"
        const val PROBES = "probes"
        const val PROBES_PASSED = "passed"
        const val PROBES_FAILED = "failed"
        /** How a failure's reason begins: the handshake failed, or the office could not try it (`failed(handshake · error)`). */
        const val HANDSHAKE = "handshake:"
        const val ERROR = "error:"
        private const val ORIGIN = "origin"
        private const val ADAPTER = "office/adapter"
        private val LOCK_FILES = listOf("package.json", "package-lock.json")
        private const val JUSTFILE = "justfile"
        /** The office's own recipe that installs the adapter from its lock file and nothing else (`just adapter`). */
        private const val INSTALL = "adapter"
        private const val RECIPE = "conformance"
        private const val ROSTER = "pool/roster.yaml"
        private const val RESULT = "RESULT: "
        private const val REPORT = "report: "
        private const val PASSED = 0
        private const val HANDSHAKE_FAILED = 1
        private const val PROBE_FAILED = 3
    }
}
