package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.5 T6 — `office.conformance` (contracts.md §7 "For S4.5", Amendment 118): the stage's pull request at its head in a
 * detached worktree of its repository's main checkout; its adapter's two lock files copied into a folder of its own and
 * installed there by the office's own `just adapter`, never the pull request's; then the office's own `just conformance
 * --adapter … --roster …`. `ok(report, probes)` · `failed(handshake)` · `failed(error)`, the worktree and the folder removed
 * whatever the result, bounded. The seam is `kp-ops`' performer on a remote and a main checkout the spec builds with the real
 * `git`, and a `just` of the spec's on the tools' path that plays both recipes. Which recipe runs behind the fence is held
 * with a fence whose program is a wrapper of the spec's (review-075 B2); the real `bwrap` is the recipe runner's, whose own
 * specs hold it.
 */
class OfficeConformanceSpec : FreeSpec({
    "the handshake passed: ok, with the report the conformance named and its probes; the adapter installed from the pull request's lock files by the office's own recipe, with no token; worktree and folder removed" {
        Tried().use { tried ->
            val head = tried.pullRequest()

            tried.perform(head) shouldBe Performed.Ok(mapOf("report" to "/scratch/handshakes/conformance-0.107.0.md", "probes" to "passed"))
            tried.seen("install-args") shouldBe "--justfile ${tried.own.resolve("justfile")} --working-directory ${tried.folder} adapter"
            tried.seen("install-where") shouldBe tried.folder.parent.toRealPath().resolve(tried.folder.fileName).toString()
            tried.seen("install-files") shouldBe "package-lock.json package.json"
            tried.seen("install-tokens") shouldBe "0"
            tried.seen("conformance-args") shouldBe "conformance --adapter ${tried.folder.resolve("office/adapter")} --roster ${tried.worktree.resolve("pool/roster.yaml")} --office testo"
            tried.seen("conformance-where") shouldBe tried.own.toRealPath().toString()
            tried.seen("conformance-saw") shouldBe "installed package-lock.json package.json · roster pins 0.107.0"
            tried.left().shouldBeEmpty()
        }
    }

    "on an office with a fence: just adapter runs behind it, in the folder of its own; just conformance does not — it reads the token, and fences its own probe (review-075 B2)" {
        Tried().use { tried ->
            val head = tried.pullRequest()

            tried.perform(head, tried.fence) shouldBe Performed.Ok(mapOf("report" to "/scratch/handshakes/conformance-0.107.0.md", "probes" to "passed"))
            tried.seen("install-fenced") shouldBe "1"
            tried.seen("conformance-fenced") shouldBe "0"
            tried.seen("install-where") shouldBe tried.folder.parent.toRealPath().resolve(tried.folder.fileName).toString()
            // What the fence ran: its own probe, `true`, then the install — never the conformance.
            tried.seen("fenced").lines().map { it.substringAfter("just ", it) } shouldBe
                listOf("true", "--justfile ${tried.own.resolve("justfile")} --working-directory ${tried.folder} adapter")
            tried.left().shouldBeEmpty()
        }
    }

    "a probe failed: ok, its probes failed; the handshake failed: failed(handshake), with the report; it could not be tried: failed(error), with the last lines" {
        Tried().use { tried ->
            val head = tried.pullRequest()
            tried.ends(3)
            tried.perform(head) shouldBe Performed.Ok(mapOf("report" to "/scratch/handshakes/conformance-0.107.0.md", "probes" to "failed"))
            tried.ends(1)
            (tried.perform(head) as Performed.Failed).reason shouldStartWith "handshake: the handshake failed on the adapter at $head — report: /scratch/handshakes/conformance-0.107.0.md"
            tried.ends(2)
            (tried.perform(head) as Performed.Failed).reason.let { it shouldStartWith "error: just conformance exited 2"; it shouldContain "it could not be tried" }
            tried.left().shouldBeEmpty()
        }
    }

    "an install that fails, a pull request without the adapter's lock file, no head observed: failed(error), and the conformance never run" {
        Tried().use { tried ->
            val head = tried.pullRequest()
            tried.seen.resolve("install-fails").writeText("")
            (tried.perform(head) as Performed.Failed).reason.let { it shouldStartWith "error: just adapter exited 1 in ${tried.folder}"; it shouldContain "npm ERR! 404 Not Found" }
            (OfficeConformance().perform(tried.conformed(null)) as Performed.Failed).reason shouldStartWith "error: the merge of KP/P4/S4.5 observed no pr.head"
            tried.seen.resolve("conformance-args").exists() shouldBe false
            tried.left().shouldBeEmpty()
        }
        Tried().use { tried ->
            val lockless = tried.pullRequest(lock = false)
            (tried.perform(lockless) as Performed.Failed).reason shouldBe "error: the pull request at $lockless has no office/adapter/package-lock.json — nothing was installed"
            tried.seen.resolve("install-args").exists() shouldBe false
            tried.left().shouldBeEmpty()
        }
    }

    "longer than its limit: failed(error), what it started ended, and the worktree and the folder removed" {
        Tried(limit = Duration.ofSeconds(3)).use { tried ->
            val head = tried.pullRequest()
            tried.seen.resolve("conformance-sleeps").writeText("")
            (tried.perform(head) as Performed.Failed).reason shouldStartWith "error: it did not end within PT3S: it and what it started were ended"
            tried.left().shouldBeEmpty()
        }
    }

    "what an interrupted conformance left — its worktree, its folder — is removed before the next, which runs" {
        Tried().use { tried ->
            val head = tried.pullRequest()
            git(tried.main, "fetch", "--quiet", "origin")
            git(tried.main, "worktree", "add", "--quiet", "--detach", tried.worktree.toString(), head)
            tried.folder.resolve("office/adapter/node_modules").createDirectories()

            (tried.perform(head) is Performed.Ok) shouldBe true
            tried.left().shouldBeEmpty()
        }
    }
})

/**
 * The stage's repository: its main checkout cloned from [remote]; the office's own checkout [own], whose justfile is never
 * read here; a tools' folder holding a `just` that plays the office's `adapter` — it keeps its arguments, where it ran, how
 * many names of its environment say token and the files it was given — and its `conformance`, which keeps its arguments and
 * what it was handed, says a report and ends as `seen/conformance-exit` says; the worktrees' root and the scratch's folder.
 */
private class Tried(private val limit: Duration = Duration.ofMinutes(1)) : AutoCloseable {
    val remote = Remote("keporkak.git", mapOf("README.md" to "# keporkak\n"))
    val main: Path = remote.clone("keporkak")
    val own: Path = remote.home.resolve("own").createDirectories().also { it.resolve("justfile").writeText("# the office's own\n") }
    val tools: Path = remote.home.resolve("tools").createDirectories()
    val seen: Path = remote.home.resolve("seen").createDirectories()
    val worktrees: Path = remote.home.resolve("worktrees").createDirectories()
    val worktree: Path = worktrees.resolve("keporkak-kp-p4-s4.5-conformance")
    val folder: Path = remote.home.resolve("scratch/conformance/kp-p4-s4.5")

    init {
        tools.resolve("just").apply {
            writeText("""
                |#!/bin/sh
                |if [ "${'$'}{5:-}" = adapter ]; then
                |  echo "$@" > '$seen/install-args'; pwd -P > '$seen/install-where'; echo "${'$'}{FAKE_FENCE:-0}" > '$seen/install-fenced'
                |  env | cut -d= -f1 | grep -ci token > '$seen/install-tokens'
                |  ls office/adapter | tr '\n' ' ' | sed 's/ ${'$'}//' > '$seen/install-files'
                |  [ -f '$seen/install-fails' ] && { echo 'npm ERR! 404 Not Found'; exit 1; }
                |  touch office/adapter/installed; exit 0
                |fi
                |if [ "${'$'}1" = conformance ]; then
                |  echo "$@" > '$seen/conformance-args'; pwd -P > '$seen/conformance-where'; echo "${'$'}{FAKE_FENCE:-0}" > '$seen/conformance-fenced'
                |  printf '%s · roster pins %s' "${'$'}(ls "${'$'}3" | tr '\n' ' ' | sed 's/ ${'$'}//')" "${'$'}(sed -n 's/.*adapter_version: "\(.*\)"/\1/p' "${'$'}5")" > '$seen/conformance-saw'
                |  [ -f '$seen/conformance-sleeps' ] && sleep 300
                |  code=${'$'}(cat '$seen/conformance-exit' 2>/dev/null || echo 0)
                |  [ "${'$'}code" = 2 ] && { echo 'conformance: it could not be tried — the build failed' >&2; exit 2; }
                |  echo "RESULT: the verdict — exit ${'$'}code — report: /scratch/handshakes/conformance-0.107.0.md"; exit ${'$'}code
                |fi
                |echo "no recipe $*"; exit 9
            """.trimMargin() + "\n")
            toFile().setExecutable(true)
        }
    }

    /** The pull request's head: a commit the remote holds with the adapter's files — its lock file unless [lock] is false — and a roster. */
    fun pullRequest(lock: Boolean = true): String {
        remote.moves(mapOf("office/adapter/package.json" to "{}\n", "pool/roster.yaml" to "vendors:\n  claude:\n    adapter_version: \"0.107.0\"\n") +
            (if (lock) mapOf("office/adapter/package-lock.json" to "{}\n") else emptyMap()), "the adapter moves")
        return remote.head()
    }

    fun ends(code: Int) = seen.resolve("conformance-exit").writeText("$code\n")

    /**
     * A fence of the spec's: its program a wrapper that notes each command it is given — what follows its `--` — in
     * `seen/fenced`, then runs it in the folder its `--chdir` names with `FAKE_FENCE=1`, which the fake `just` notes.
     */
    val fence: Fence = Fence(emptyList(), emptyList(), emptyList(), remote.home.resolve("fence-home").createDirectories(), null,
        program = remote.home.resolve("fence").apply {
            writeText("""
                |#!/bin/sh
                |chdir=
                |while [ ${'$'}# -gt 0 ]; do
                |  case "${'$'}1" in --chdir) chdir=${'$'}2; shift 2 ;; --) shift; break ;; *) shift ;; esac
                |done
                |echo "${'$'}*" >> '$seen/fenced'
                |[ -n "${'$'}chdir" ] && cd "${'$'}chdir"
                |FAKE_FENCE=1 exec "${'$'}@"
            """.trimMargin() + "\n")
            toFile().setExecutable(true)
        }.toString())

    fun conformed(head: String?, fence: Fence? = null) = Conformed("KP/P4/S4.5", main, worktree, head, folder, own, "testo", listOf(tools), limit, fence)

    fun perform(head: String, fence: Fence? = null): Performed =
        OfficeConformance(environment = System.getenv() + mapOf("GH_TOKEN" to "ghs_notarealtoken0123456789")).perform(conformed(head, fence))

    fun seen(name: String): String = seen.resolve(name).readText().trim()

    /** What is left: the worktrees' root's entries, the worktrees the main checkout lists besides itself, and the folder. */
    fun left(): List<String> = worktrees.toFile().list().orEmpty().toList() +
        git(main, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1) + listOfNotNull(folder.takeIf { it.exists() }?.toString())

    override fun close() = Unit
}
