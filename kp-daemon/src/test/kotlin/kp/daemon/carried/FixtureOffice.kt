@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package kp.daemon.carried

import com.sun.net.httpserver.HttpExchange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kp.daemon.THE_APPS
import kp.daemon.checkout
import kp.daemon.rewrite
import kp.ops.FakeApps
import kp.ops.Remote
import kp.ops.git
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The office of S3.5's fixture: the name `pool/offices.yaml` gives it in the copy of the rules the fixture reads. */
const val FIXTURE_OFFICE = "panda"
/** The standing seats dsk names (contracts.md §9, Amendment 56; D-140), each with its role, in the pool's order. */
val STANDING: List<Pair<String, String>> = listOf("pool-1" to "pool", "teamlead-1" to "teamlead", "principal-1" to "principal")
/** dsk's standing seats since S4.1 (D-207): [STANDING] and the office's QA seat, in the pool's order. */
val STANDING_WITH_QA: List<Pair<String, String>> = STANDING + ("qa-1" to "qa")
/** S4.6: dsk's scheduled seats, as the pool's hunk names them (Amendment 119). */
val SCHEDULED: List<Pair<String, String>> = listOf("retro-1" to "retro", "reaper-1" to "reaper", "deputy-1" to "deputy")
/** S5.3: each scheduled seat's `job` as the worked rule edit gives dsk's (D-434, D-435): what closes it, its promise, its notes. */
val SCHEDULED_JOBS: Map<String, String> = mapOf(
    "retro-1" to "{closes: [retro-report], promised: 60m, notes: notes/retro-1.md}",
    "reaper-1" to "{closes: [attack-plan], promised: 30m, notes: notes/reaper-1.md}",
    "deputy-1" to "{closes: [shadow-ruling, digest], promised: 30m, notes: notes/deputy-1.md}",
)
/** The toy's fixture a QA seat's `qa-report` points at (S4.1): a file of the project checkout. */
const val QA_FIXTURE = "toy/fixtures/s0.2-hello.txt"
/** The stage the walk carries, and its list's branch, as the toy's list names it. */
const val CARRIED = "TOY/P0/S0.2"
const val CARRIED_BRANCH = "feat/toy-kp-toy-p0-s0.2-smoke"

/**
 * S3.5's fixture office (T1's seam): an office on disk as dsk is, with nothing of it on GitHub and no network but a local
 * server. Three bare remotes the spec builds with the real `git` — the project's, keporkak's and the toy's — and the
 * office's checkouts cloned from them: the project checkout, holding the toy's effort folder as the project holds it
 * (`src/test/resources/carried/toy/`, copies of `project/toy/`: the plan, the overview, S0.2's list as recut, STATUS), and
 * the two main checkouts. The office's four roots, of its own; its secrets the Apps' keys and a Claude token file that
 * holds none. The rules are the checkout's but `pool/offices.yaml`, which names all of these, a free port for the seat API,
 * and the watch at [watch].
 *
 * GitHub is one local server ([github]): the Apps' endpoints ([FakeApps]) and `Collite/kp-toy` as [ToyGitHub] keeps it —
 * its pull requests, reviews and merges made on the toy's bare remote, its check runs green on every commit that remote
 * holds, its default branch held by two rulesets.
 *
 * S3.17: with [seatPath] — the YAML value as `pool/offices.yaml` writes it — the office names the folders of its build
 * tools (`seat_path`, contracts.md §9, Amendment 54); without it, it names none, as master's `panda` does.
 *
 * S4.14: with [originEvery], the office follows its project's origin that often (`watch.origin_every`, Amendment 73);
 * without it, it does not — the other specs' project origin never moves.
 *
 * S4.0: with [standing], the office names the standing seats dsk names (`standing`, contracts.md §9, Amendment 56) —
 * [STANDING] — and holds as many slots as dsk does; without it, none, as master's `panda` does. S4.10: [standingSeats] names
 * others than [STANDING] — an office whose pool names no standing seat of a role.
 *
 * S4.1: with [qa], the office is one a QA seat works on, on a faked cluster: the faked cluster tool of `tests/fakes/` is
 * in [cluster], which `seat_path` names; `qa.kubeconfig` names [kubeconfig], a made-up file under the fixture's folder;
 * the toy's list says `live: bp-dsk` and holds a `[QA]` DONE item, D5; and the project holds [QA_FIXTURE].
 *
 * S4.24: with [rolls], the toy's list rolls that (`rolls: <name>`, its header's first value, as `stage.rolls` reads it), and
 * the office's `seat_path` names [release], a folder holding the toy's faked recipe: a `just` whose `release` builds as
 * [RELEASE_OUTCOMES] say, one line per build — `fail`, `hold`, or the tag it prints — and keeps each build in [RELEASE_BUILDS].
 * A build that holds writes its process's id in [RELEASE_HOLDING] and sleeps ten minutes: a build a stop cuts. The toy
 * holds no `justfile`: the faked `just` is the recipe, found first on the path a seat's tools make.
 *
 * S4.2: with [gitops] (and [rolls]), the office's live target `bp-dsk` has a faked GitOps repository — the bare remote
 * [gitopsRemote], `olymp.git`, whose branch `deploy` pins `toy-image` at `v0.1.0`, and its main checkout [olymp] — named in
 * `repos` and in `gitops: {bp-dsk: {repo: olymp, branch: deploy}}`; the toy's list says `live: bp-dsk`, with no `[QA]` item;
 * `qa.kubeconfig` names [kubeconfig]. The faked `just` also answers the GitOps repository's recipes and the toy's smoke:
 * `pin` writes `clusters/<target>/<what>.yaml` unless the n-th line of [PIN_OUTCOMES] says `fail`; `verify-deploy` is the
 * faked cluster — exit 1 while [ROLLOUT] says `pending`, else 0 when the worktree's commit pins the pin; `smoke` passes
 * unless the n-th line of [SMOKE_OUTCOMES] says `fail`, or `move` — it fails, and someone else moves `deploy` first, in the
 * same file. Each run is kept in [PINS], [VERIFIES] and [SMOKES] — a smoke's with the commit it ran at (S4.25).
 *
 * S4.26: with [keepsRuns], the office says `keep_runs: true` (contracts.md §9, Amendment 104), as dsk does.
 */
class FixtureOffice(
    watch: String = "30s", seatPath: String? = null, standing: Boolean = false, private val standingSeats: List<Pair<String, String>> = STANDING,
    originEvery: String? = null, private val qa: Boolean = false, private val rolls: String? = null, private val gitops: Boolean = false,
    private val keepsRuns: Boolean = false,
    /** S4.6: with a linger, the office names dsk's three scheduled seats ([SCHEDULED]) under `scheduled` with it (Amendment 119). */
    private val scheduled: String? = null,
    /** S4.6: with a time of day, the office's `schedule` gives `reaper-scan` that time (Amendment 119). */
    private val schedule: String? = null,
) : AutoCloseable {
    val folder: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "carried-")
    /** The folder of the faked cluster tool, its world (`state.json`) and its record (`calls.jsonl`), with [qa]. */
    val cluster: Path = folder.resolve("cluster").createDirectories().also { cluster ->
        if (qa) Files.copy(checkout.resolve("tests/fakes/kubectl"), cluster.resolve("kubectl")).toFile().setExecutable(true)
    }
    /** A made-up kubeconfig: no test reads or copies the office's own (S4.1, Amendment 85). */
    /** With [rolls], the folder of the toy's faked recipe, which `seat_path` names. */
    /** S4.2: with [gitops], the GitOps repository's bare remote, its main checkout, and a clone of `deploy` that moves it. */
    val gitopsRemote: Remote? = if (gitops) Remote("olymp.git", mapOf("README.md" to "# olymp\n")) else null
    val olymp: Path? = gitopsRemote?.let { remote ->
        remote.clone("olymp-seed").let { seed ->
            git(seed, "checkout", "--quiet", "-b", "deploy")
            kp.ops.write(seed, "clusters/bp-dsk/toy-image.yaml", "image: toy-image:v0.1.0\n")
            git(seed, "add", "-A")
            git(seed, "commit", "--quiet", "-m", "toy-image at v0.1.0")
            git(seed, "push", "--quiet", "origin", "deploy")
        }
        remote.clone("olymp")
    }
    private val gitopsElsewhere: Path? = gitopsRemote?.clone("olymp-elsewhere")?.also { git(it, "checkout", "--quiet", "deploy") }
    val release: Path = folder.resolve("release").createDirectories().also { release ->
        if (rolls != null) release.resolve("just").apply { writeText(fakeJust(release, gitopsElsewhere)); toFile().setExecutable(true) }
    }
    val kubeconfig: Path = folder.resolve("kubeconfig.yaml").apply { writeText("# made up for the fixture\ncontexts:\n- name: bp-dsk\n") }
    val secrets: Path = folder.resolve("secrets").createDirectories().also { Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rwx------")) }
    // S4.24: each request on a thread of its own, so that a held tag keeps no other request waiting.
    private val server = FakeApps.local().apply { executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it, "fixture-github").apply { isDaemon = true } } }
    // S4.2: with [gitops], kp-merger's installation reaches the GitOps repository too, as it must on an office to push a roll.
    val apps = FakeApps(server, secrets.resolve("apps")).also { apps ->
        THE_APPS.forEach { app -> apps.add(if (gitops && app.identity == "kp-merger") app.copy(reaches = app.reaches + "olymp") else app) }
    }
    val toyRemote = Remote("kp-toy.git", mapOf(
        "README.md" to "# kp-toy\n\nThe toy library of Keporkak's fixture office.\n",
        "settings.gradle.kts" to "rootProject.name = \"kp-toy\"\ninclude(\"lib\")\n",
        "lib/src/main/kotlin/LibraryInfo.kt" to "object LibraryInfo\n",
    ))
    val toy: Path = toyRemote.clone("kp-toy")
    val keporkakRemote = Remote("keporkak.git", mapOf("README.md" to "keporkak\n"))
    val keporkak: Path = keporkakRemote.clone("keporkak")
    val projectRemote = Remote("project.git", projectFiles())
    val project: Path = projectRemote.clone("project")
    val github = ToyGitHub(server, "Collite/kp-toy", toyRemote.dir, apps).also { server.start() }
    val worktrees: Path = folder.resolve("worktrees").createDirectories()
    val scratch: Path = folder.resolve("scratch").createDirectories()
    val seats: Path = folder.resolve("seats").createDirectories()
    /**
     * The ports of the office's two listeners, the seat API's and the board's (S4.9 T5): both sockets held open while their
     * ports are read, so the system cannot hand the second the port the first just freed.
     */
    val ports: List<Int> = freePorts(2)
    val listen = "127.0.0.1:${ports[0]}"
    val root: Path = rules(watch, seatPath, standing, originEvery)
    /** A Unix socket's path has at most 107 bytes: the daemon's is under the system's temporary folder. */
    val socket: Path = Files.createTempDirectory("kp-carried-").resolve("kp.sock")
    /** A `tmux` that does nothing: the panes are not this fixture's to show. */
    val tmux: Path = folder.resolve("tmux").apply { writeText("#!/bin/sh\nexit 0\n"); toFile().setExecutable(true) }

    init {
        Files.writeString(secrets.resolve("claude-token"), "no-token-the-fake-agent-needs-none\n")
    }

    /** The project checkout's list of the carried stage. */
    val list: Path get() = project.resolve("toy/tasks-p0-s0.2-smoke.md")

    /**
     * A copy of the checkout as the office's keporkak — every folder the daemon reads, linked — but `pool/`, copied, its
     * `offices.yaml` naming this fixture's checkouts, roots, secrets, listener and watch for [FIXTURE_OFFICE] — and its
     * `seat_path`, when [seatPath] gives one; with [standing], its standing seats, and `pool/budgets.yaml` giving it dsk's slots.
     */
    private fun rules(watch: String, seatPath: String?, standing: Boolean, originEvery: String?): Path {
        val root = folder.resolve("keporkak-root").createDirectories()
        listOf("agents", "renders", "skills", "hooks", "docs", "scripts", "seat", "office", "rules", "robots", "schemas", "tools").forEach { name ->
            root.resolve(name).createSymbolicLinkPointingTo(checkout.resolve(name))
        }
        val pool = root.resolve("pool").createDirectories()
        checkout.resolve("pool").listDirectoryEntries("*.yaml").forEach { Files.copy(it, pool.resolve(it.name)) }
        val offices = pool.resolve("offices.yaml")
        val entry = Regex("(?ms)^  $FIXTURE_OFFICE:\n.*?(?=^  [a-z]+:\n|^[a-z]|\\z)")
        val text = offices.readText()
        val panda = entry.find(text)?.value ?: error("pool/offices.yaml has no entry $FIXTURE_OFFICE")
        val folders = listOfNotNull(cluster.takeIf { qa }, release.takeIf { rolls != null }).map { "\"$it\"" }
        val tools = if (folders.isNotEmpty()) folders.joinToString(", ", "[", "]") else seatPath
        val fixture = panda
            .replace(Regex("(?m)^    qa: \\{vendor: claude\\}$"), (if (qa || gitops) "    qa: {vendor: claude, kubeconfig: \"$kubeconfig\"}" else "    qa: {vendor: claude}") +
                (if (gitops) "\n    gitops: {bp-dsk: {repo: olymp, branch: deploy}}" else ""))
            .replace(Regex("(?m)^    computer_use: .*$")) { it.value + if (keepsRuns) "\n    keep_runs: true" else "" }
            .replace(Regex("(?m)^      worktrees: .*$"), "      worktrees: \"$worktrees\"")
            .replace(Regex("(?m)^      scratch: .*$"), "      scratch: \"$scratch\"")
            .replace(Regex("(?m)^      seats: .*$"), "      seats: \"$seats\"")
            .replace(Regex("(?m)^      secrets: .*$"), "      secrets: \"$secrets\"")
            .replace(Regex("(?m)^    project: .*$"), "    project: {checkout: \"$project\", efforts: {KP: \".\", TOY: toy}}")
            .replace(Regex("(?m)^    repos: .*$"), "    repos: {keporkak: \"$keporkak\", kp-toy: \"$toy\"" + (olymp?.let { ", olymp: \"$it\"" } ?: "") + "}")
            .replace(Regex("(?m)^    listen: .*$"), "    listen: {mcp: \"$listen\", board: \"127.0.0.1:${ports[1]}\"}")
            .replace(Regex("(?m)^    watch: .*$"), "    watch: {every: $watch${originEvery?.let { ", origin_every: $it" }.orEmpty()}}" + (tools?.let { "\n    seat_path: $it" } ?: "") +
                (if (standing) "\n    standing:\n" + standingSeats.joinToString("\n") { (seat, role) -> "      - {seat: $seat, role: $role}" } else "") +
                (scheduled?.let { linger -> "\n    scheduled:\n      linger: $linger\n      seats:\n" + SCHEDULED.joinToString("\n") { (seat, role) -> "        - {seat: $seat, role: $role, job: ${SCHEDULED_JOBS.getValue(seat)}}" } } ?: "") +
                (schedule?.let { time -> "\n    schedule:\n      reaper-scan: \"$time\"" } ?: ""))
        offices.writeText(text.replace(panda, fixture))
        if (standing) pool.resolve("budgets.yaml").let { budgets ->
            val text = budgets.readText()
            val dsk = Regex("dsk: ([0-9]+)").find(text)?.groupValues?.get(1) ?: error("pool/budgets.yaml gives dsk no slots")
            budgets.writeText(text.replace(Regex("$FIXTURE_OFFICE: [0-9]+"), "$FIXTURE_OFFICE: $dsk"))
        }
        return root
    }

    /** The project checkout as the project holds it for the toy: the toy's effort folder, and KP's files at its root. */
    private fun projectFiles(): Map<String, String> {
        val toy = Path.of(checkNotNull(javaClass.getResource("/carried/toy/plan.md")).toURI()).parent
        val files = toy.listDirectoryEntries("*.md").associate { "toy/${it.name}" to it.readText() }.mapValues { (name, text) ->
            if (rolls == null || name != "toy/tasks-p0-s0.2-smoke.md") text
            else text.replace("rolls: none  ·", "rolls: $rolls  ·").also { check(it != text) { "the toy's list says no 'rolls: none' to make it roll" } }
        }.mapValues { (name, text) ->
            if (!gitops || name != "toy/tasks-p0-s0.2-smoke.md") text
            else text.replace("  ·  live: none  ·", "  ·  live: bp-dsk  ·").also { check(it != text) { "the toy's list says no 'live: none' to make it live" } }
        }.mapValues { (name, text) ->
            if (!qa || name != "toy/tasks-p0-s0.2-smoke.md") text
            else text.replace("rolls: none  ·  live: none  ·", "rolls: none  ·  live: bp-dsk  ·").replace(
                "- `README.md` names `gradle.properties` as the one place\n",
                "- `README.md` names `gradle.properties` as the one place\n- [QA] a hello pod of the candidate comes up in its qa namespace and is dropped with it\n",
            ).also { check(it != text && "live: bp-dsk" in it && "[QA]" in it) { "the toy's list is not as S4.1's fixture edits it" } }
        } + (if (qa) mapOf(QA_FIXTURE to "hello: 1 pod ready, 0 restarts\n") else emptyMap())
        return files + mapOf(
            ".gitignore" to "mail/.writer.lock\n*.log\n",
            "plan.md" to "## 2 · Stages\n\n| stage | after | goal |\n|---|---|---|\n| **S3.5 The first carried stage** | — | the toy's S0.2 carried |\n",
            "tasks-overview.md" to "- [ ] **P3 · Eyes and hands**\n  - [ ] **S3.5** The first carried stage\n",
            "STATUS.md" to "---\neffort: KP — Keporkak\nrepo_home: project\ncode_home: [keporkak]\nstate: \"in flight\"\nphase: \"P3\"\nnext: \"nobody\"\n" +
                "blocked_on: []\ngates: []\nupdated: 2026-11-27\nstream: dev\nlane: coding\n---\n\n- **2026-11-27 — S3.4 merged.** #76\n",
        )
    }

    /** The project checkout's `git status`, as `--porcelain` gives it. */
    fun status(checkout: Path): String = git(checkout, "status", "--porcelain=v1", "--untracked-files=all")

    override fun close() {
        server.stop(0)
    }
}

/** The file of [FixtureOffice.release] whose n-th line says how the n-th build ends: `fail`, else the tag it prints. */
const val RELEASE_OUTCOMES = "outcomes"
/** The file of [FixtureOffice.release] where a build that holds writes its process's id, once it holds. */
const val RELEASE_HOLDING = "holding"
/** The file of [FixtureOffice.release] where each build is kept: `<n> <commit> <branch or -> <folder> <variables holding a token>`. */
const val RELEASE_BUILDS = "builds"

/** S4.2: the file of [FixtureOffice.release] whose n-th line says how the n-th `just pin` ends: `fail`, else it pins. */
const val PIN_OUTCOMES = "pin-outcomes"
/** S4.2: the file of [FixtureOffice.release] whose n-th line says how the n-th smoke ends: `fail`, `move`, else it passes. */
const val SMOKE_OUTCOMES = "smoke-outcomes"
/** S4.2: the faked cluster's rollout — `pending` while the controller has not brought the pin. */
const val ROLLOUT = "rollout"
/** S4.2: where each run of `pin`, `verify-deploy` and `smoke` is kept, one line each. */
const val PINS = "pins"
const val VERIFIES = "verifies"
const val SMOKES = "smokes"

/**
 * The toy's faked recipes (S4.24): `just release` as a repository's would end, by [RELEASE_OUTCOMES]; past its lines, `tag:
 * v0.2.0`. S4.2: the GitOps repository's `pin` and `verify-deploy`, and the toy's `smoke` — [elsewhere] the clone of `deploy`
 * a `move` pushes from.
 */
private fun fakeJust(release: Path, elsewhere: Path?): String = """
    #!/bin/sh
    nth() { n=§(( §(wc -l < "§1" 2>/dev/null || echo 0) + 1 )); }
    case "§1" in
    pin)
      nth '{pins}'
      echo "§n §(git rev-parse HEAD) §(pwd -P) §2 §3 §4 §(env | cut -d= -f1 | grep -ci token)" >> '{pins}'
      [ "§(sed -n "§{n}p" '{pin-outcomes}' 2>/dev/null)" = fail ] && { echo "the pin of §3 could not be written"; exit 1; }
      mkdir -p "clusters/§2" && echo "image: §3:§4" > "clusters/§2/§3.yaml" && echo "pinned §3 to §4 on §2"; exit 0 ;;
    verify-deploy)
      echo "§(git rev-parse HEAD) §2 §3 §KP_LIVE_TARGET" >> '{verifies}'
      [ "§(cat '{rollout}' 2>/dev/null)" = pending ] && { echo "the rollout of §3 is pending on §2"; exit 1; }
      grep -qs "image: .*:§3§" clusters/§2/*.yaml && { echo "§2 serves §3"; exit 0; }
      echo "§2 does not serve §3"; exit 1 ;;
    smoke)
      nth '{smokes}'
      echo "§n §(git rev-parse HEAD) §(pwd -P) §KP_LIVE_TARGET §*" >> '{smokes}'
      outcome=§(sed -n "§{n}p" '{smoke-outcomes}' 2>/dev/null)
      if [ "§outcome" = move ]; then
        git -C '{elsewhere}' pull --quiet --no-rebase origin deploy && echo "image: toy-image:changed-by-hand" > '{elsewhere}/clusters/bp-dsk/toy-image.yaml' &&
          git -C '{elsewhere}' -c user.name=Someone -c user.email=someone@example.invalid commit --quiet -am "changed by hand" && git -C '{elsewhere}' push --quiet origin deploy
      fi
      [ -n "§outcome" ] && { echo "hello: 0 pods ready, CrashLoopBackOff"; exit 1; }
      echo "hello: 1 pod ready, 0 restarts"; exit 0 ;;
    release) ;;
    *) echo "the toy has no recipe §1"; exit 9 ;;
    esac
    n=§(( §(wc -l < '{builds}' 2>/dev/null || echo 0) + 1 ))
    tokens=§(env | cut -d= -f1 | grep -ci token)
    echo "§n §(git rev-parse HEAD) §(git branch --show-current || true)- §(pwd -P) §tokens" >> '{builds}'
    outcome=§(sed -n "§{n}p" '{outcomes}' 2>/dev/null)
    echo "building the toy at §(git rev-parse --short HEAD)"
    if [ "§outcome" = fail ]; then echo "the toy's image did not build"; exit 1; fi
    if [ "§outcome" = hold ]; then echo §§ > '{holding}'; exec sleep 600; fi
    echo "tag: §{outcome:-v0.2.0}"
""".trimIndent().replace('§', '$').replace("{builds}", release.resolve(RELEASE_BUILDS).toString())
    .replace("{pins}", release.resolve(PINS).toString()).replace("{pin-outcomes}", release.resolve(PIN_OUTCOMES).toString())
    .replace("{verifies}", release.resolve(VERIFIES).toString()).replace("{rollout}", release.resolve(ROLLOUT).toString())
    .replace("{smokes}", release.resolve(SMOKES).toString()).replace("{smoke-outcomes}", release.resolve(SMOKE_OUTCOMES).toString())
    .replace("{elsewhere}", elsewhere?.toString() ?: "/nonexistent")
    .replace("{outcomes}", release.resolve(RELEASE_OUTCOMES).toString()).replace("{holding}", release.resolve(RELEASE_HOLDING).toString()) + "\n"

/**
 * `Collite/kp-toy` on the fixture's local GitHub (S3.5 T1): what the walk's way asks of GitHub, kept as GitHub keeps it,
 * on the toy's bare remote [remote]. A pull request is opened from a branch the remote holds — its author the App whose
 * token opened it — and its head is that branch's commit as the remote holds it now; a review is the App's that sent it,
 * on the commit it names; a merge, on the head it names and by `kp-merger` alone, is a merge commit on the remote's
 * `master` made as `kp-merger[bot]`. Every commit the remote holds has one check run, completed, success: the fixture's CI.
 * The default branch is held by two rulesets — the coder's App to `update`, `kp-merger` to green checks — neither of
 * which an App may bypass. Every request is kept ([requests]).
 *
 * S4.24: a tag is a ref of the remote, `refs/tags/<tag>`, read as GitHub's `git/ref/tags/<tag>` gives it and made by
 * `git/refs` — by `kp-merger` alone, as its rulesets would have it. The first [tagsToFail] it makes are made, and answered
 * 502: the write done, its answer lost. While [tagHold] is set, a request to make a tag waits until it is counted down —
 * [tagAsked] counted down once one waits — and then makes it.
 */
class ToyGitHub(server: com.sun.net.httpserver.HttpServer, private val repository: String, private val remote: Path, private val apps: FakeApps) {
    private class Pull(val number: Int, val author: String, val head: String, val base: String, val title: String, val body: String, val created: Instant) {
        @Volatile var state = "open"
        @Volatile var mergedAt: Instant? = null
        @Volatile var mergeCommit: String? = null
        @Volatile var mergedBy: String? = null
    }

    private class Review(val pull: Int, val login: String, val commit: String, val state: String, val at: Instant)

    /** A comment on a pull request's conversation (S4.0: a coder's answer to a blocker), by the App whose token wrote it. */
    private class Comment(val issue: Int, val login: String, val body: String, val at: Instant)

    data class Seen(val method: String, val target: String, val app: String?)

    /** How many merges, the first ones, the fixture's GitHub refuses as not mergeable (S4.0: a merge that fails once). */
    @Volatile var mergesToRefuse = 0
    /** How many tags, the first ones, the fixture's GitHub makes and then answers 502 (S4.24: a tag that fails after a good build). */
    @Volatile var tagsToFail = 0
    /** S4.24: what a request to make a tag waits for, while set; [tagAsked] once one waits. */
    @Volatile var tagHold: java.util.concurrent.CountDownLatch? = null
    val tagAsked = java.util.concurrent.CountDownLatch(1)
    private val pulls = CopyOnWriteArrayList<Pull>()
    private val reviews = CopyOnWriteArrayList<Review>()
    private val comments = CopyOnWriteArrayList<Comment>()
    val requests = CopyOnWriteArrayList<Seen>()
    private val work: Path = Files.createTempDirectory(remote.parent, "github-")

    init {
        server.createContext("/repos/$repository") { exchange -> exchange.use { answer(it) } }
    }

    /** The merge commit of pull request [number] and the App that merged it, once merged. */
    fun merged(number: Int = 1): Pair<String, String>? = pulls.firstOrNull { it.number == number }?.let { pull -> pull.mergeCommit?.let { it to pull.mergedBy!! } }

    /** The pull requests opened, each `#<number> by <login>, <state>`. */
    fun pulls(): List<String> = pulls.map { "#${it.number} by ${it.author}, ${if (it.mergedAt != null) "merged" else it.state}" }

    /** The reviews submitted, each `<login> <state> on <commit>`. */
    fun reviews(): List<String> = reviews.map { "${it.login} ${it.state} on ${it.commit}" }

    private fun answer(exchange: HttpExchange) {
        val method = exchange.requestMethod
        val path = exchange.requestURI.path.removePrefix("/repos/$repository")
        val query = exchange.requestURI.rawQuery.orEmpty().split('&').filter { it.contains('=') }
            .associate { java.net.URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
        val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        val app = appOf(exchange.requestHeaders.getFirst("Authorization"))
        requests += Seen(method, exchange.requestURI.toString(), app?.identity)
        val (status, json) = when {
            app == null -> 401 to message("Bad credentials")
            method == "GET" && path.isEmpty() -> 200 to buildJsonObject { put("full_name", repository); put("default_branch", MASTER) }
            method == "GET" && path == "/pulls" -> 200 to JsonArray(pulls.filter { pull ->
                (query["head"]?.let { it.substringAfter(':') == pull.head } ?: true) && (query["state"].let { it == null || it == "all" || it == pull.stateNow() })
            }.map(::json))
            method == "POST" && path == "/pulls" -> open(app, body)
            method == "GET" && PULL.matches(path) -> pull(path)?.let { 200 to json(it) } ?: (404 to message("Not Found"))
            method == "GET" && path.matches(Regex("/pulls/[0-9]+/reviews")) -> 200 to JsonArray(reviews.filter { it.pull == number(path) }.mapIndexed { at, review ->
                buildJsonObject {
                    put("id", at + 1); put("user", buildJsonObject { put("login", review.login) }); put("commit_id", review.commit)
                    put("state", review.state); put("submitted_at", review.at.toString())
                }
            })
            method == "GET" && path.matches(Regex("/pulls/[0-9]+/files")) -> pull(path)?.let { 200 to files(it) } ?: (404 to message("Not Found"))
            method == "POST" && path.matches(Regex("/pulls/[0-9]+/reviews")) -> review(app, number(path), body)
            method == "PUT" && path.matches(Regex("/pulls/[0-9]+/merge")) -> merge(app, number(path), body)
            method == "GET" && path.matches(Regex("/commits/[0-9a-f]{40}/check-runs")) -> {
                val sha = path.split('/')[2]
                val runs = if (holds(sha)) listOf(buildJsonObject { put("name", "check"); put("status", "completed"); put("conclusion", "success") }) else emptyList()
                200 to buildJsonObject { put("total_count", runs.size); put("check_runs", JsonArray(runs)) }
            }
            method == "GET" && path.matches(Regex("/issues/[0-9]+/comments")) -> 200 to JsonArray(comments.filter { it.issue == number(path) }.mapIndexed { at, comment ->
                buildJsonObject { put("id", at + 1); put("user", buildJsonObject { put("login", comment.login) }); put("body", comment.body); put("created_at", comment.at.toString()) }
            })
            method == "POST" && path.matches(Regex("/issues/[0-9]+/comments")) -> comment(app, number(path), body)
            method == "GET" && path.matches(Regex("/compare/[0-9a-f]{40}\\.\\.\\.[0-9a-f]{40}")) -> compare(path.substringAfter("/compare/"))
            method == "GET" && path.startsWith("/git/ref/tags/") -> tagged(path.removePrefix("/git/ref/tags/"))
            method == "POST" && path == "/git/refs" -> tag(app, body)
            method == "GET" && path == "/rules/branches/$MASTER" -> 200 to buildJsonArray {
                add(buildJsonObject { put("type", "update"); put("ruleset_id", 1) })
                add(buildJsonObject { put("type", "required_status_checks"); put("ruleset_id", 2) })
            }
            method == "GET" && path.matches(Regex("/rulesets/[12]")) -> 200 to buildJsonObject {
                put("id", path.substringAfterLast('/').toInt()); put("name", if (path.endsWith("1")) "master" else "master: green checks"); put("current_user_can_bypass", "never")
            }
            else -> 404 to message("Not Found")
        }
        val bytes = json.toString().toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun appOf(authorization: String?): kp.ops.FakeApp? {
        val token = authorization?.substringAfter(' ')?.trim() ?: return null
        return apps.issued.lastOrNull { it.token == token }?.app
    }

    private fun Pull.stateNow(): String = if (mergedAt != null) "closed" else state

    private fun pull(path: String): Pull? = pulls.firstOrNull { it.number == number(path) }

    private fun number(path: String): Int = path.split('/')[2].toInt()

    private fun json(pull: Pull): JsonObject = buildJsonObject {
        put("number", pull.number)
        put("html_url", "https://github.com/$repository/pull/${pull.number}")
        put("state", pull.stateNow())
        put("draft", false)
        put("title", pull.title)
        put("body", pull.body)
        put("user", buildJsonObject { put("login", pull.author) })
        put("created_at", pull.created.toString())
        put("merged_at", pull.mergedAt?.toString()?.let(::JsonPrimitive) ?: JsonNull)
        put("merged", pull.mergedAt != null)
        put("merge_commit_sha", pull.mergeCommit?.let(::JsonPrimitive) ?: JsonNull)
        put("head", buildJsonObject { put("ref", pull.head); put("sha", head(pull)) })
        put("base", buildJsonObject { put("ref", pull.base) })
    }

    /** The head of [pull]: its branch's commit as the remote holds it now — or, merged, as it was merged. */
    private fun head(pull: Pull): String = runCatching { git(remote, "rev-parse", "refs/heads/${pull.head}") }.getOrDefault("0".repeat(40))

    /**
     * `pulls/<n>/files` (S4.5): the files [pull] changes, as GitHub lists them — its head against where it left its base, one
     * page; a rename with the name it had before. It is read before the merge, which is all a judgement asks of it.
     */
    private fun files(pull: Pull): JsonArray {
        val head = head(pull)
        val base = runCatching { git(remote, "merge-base", "refs/heads/${pull.base}", head) }.getOrNull()?.trim() ?: return JsonArray(emptyList())
        return JsonArray(git(remote, "diff", "--name-status", "-M", base, head).lines().filter { it.isNotBlank() }.map { line ->
            val parts = line.split('\t')
            buildJsonObject {
                put("filename", parts.last())
                if (parts[0].startsWith("R")) put("previous_filename", parts[1])
                put("status", when (parts[0].first()) { 'A' -> "added"; 'D' -> "removed"; 'R' -> "renamed"; else -> "modified" })
            }
        })
    }

    private fun holds(sha: String): Boolean = runCatching { git(remote, "cat-file", "-e", "$sha^{commit}") }.isSuccess

    @Synchronized private fun open(app: kp.ops.FakeApp, body: String): Pair<Int, JsonElement> {
        val asked = Json.parseToJsonElement(body) as JsonObject
        val head = asked.text("head")?.substringAfter(':') ?: return 422 to message("head is missing")
        if (runCatching { git(remote, "rev-parse", "--verify", "refs/heads/$head") }.isFailure) return 422 to message("Validation Failed: head $head does not exist")
        if (pulls.any { it.head == head && it.stateNow() == "open" }) return 422 to message("A pull request already exists for Collite:$head.")
        val pull = Pull(pulls.size + 1, "${app.slug}[bot]", head, asked.text("base") ?: MASTER, asked.text("title") ?: head, asked.text("body").orEmpty(), Instant.now())
        pulls += pull
        return 201 to json(pull)
    }

    @Synchronized private fun review(app: kp.ops.FakeApp, number: Int, body: String): Pair<Int, JsonElement> {
        val pull = pulls.firstOrNull { it.number == number } ?: return 404 to message("Not Found")
        val asked = Json.parseToJsonElement(body) as JsonObject
        val state = when (asked.text("event")) {
            "APPROVE" -> "APPROVED"
            "REQUEST_CHANGES" -> "CHANGES_REQUESTED"
            else -> "COMMENTED"
        }
        if ("${app.slug}[bot]" == pull.author && state == "APPROVED") return 422 to message("Can not approve your own pull request")
        reviews += Review(number, "${app.slug}[bot]", asked.text("commit_id") ?: head(pull), state, Instant.now())
        return 200 to buildJsonObject { put("id", reviews.size); put("state", state) }
    }

    @Synchronized private fun merge(app: kp.ops.FakeApp, number: Int, body: String): Pair<Int, JsonElement> {
        val pull = pulls.firstOrNull { it.number == number } ?: return 404 to message("Not Found")
        if (pull.stateNow() != "open") return 405 to message("Pull Request is not mergeable")
        if (mergesToRefuse > 0) return (405 to message("Pull Request is not mergeable")).also { mergesToRefuse-- }
        if (app.identity != "kp-merger") return 405 to message("Repository rule violations found\n\nChanges must be made through a pull request.")
        val asked = Json.parseToJsonElement(body) as JsonObject
        val head = head(pull)
        if (asked.text("sha") != head) return 409 to message("Head branch was modified. Review and try the merge again.")
        val clone = Files.createTempDirectory(work, "merge-")
        git(clone, "clone", "--quiet", remote.toString(), "toy")
        val toy = clone.resolve("toy")
        val bot = "${app.slug}[bot]"
        // GitHub makes the merge commit as the App that merged: its author and committer here, as on GitHub.
        asBot(toy, bot, "${app.id}+$bot@users.noreply.github.com", "merge", "--no-ff", "--quiet", "-m", "Merge pull request #$number from Collite/${pull.head}\n\n${pull.title}", "origin/${pull.head}")
        git(toy, "push", "--quiet", "origin", "$MASTER:$MASTER")
        val sha = git(toy, "rev-parse", "HEAD")
        pull.mergedAt = Instant.now()
        pull.mergeCommit = sha
        pull.mergedBy = bot
        return 200 to buildJsonObject { put("sha", sha); put("merged", true); put("message", "Pull Request successfully merged") }
    }

    /** The tags the remote holds, each `<tag> <commit>`. */
    fun tags(): List<String> = git(remote, "for-each-ref", "--format=%(refname:strip=2) %(objectname)", "refs/tags").lines().filter { it.isNotBlank() }

    /** `git/ref/tags/<tag>`: the commit the tag is at, or 404. */
    private fun tagged(tag: String): Pair<Int, JsonElement> {
        val sha = runCatching { git(remote, "rev-parse", "--verify", "--quiet", "refs/tags/$tag") }.getOrNull()?.takeIf { it.isNotBlank() } ?: return 404 to message("Not Found")
        return 200 to buildJsonObject { put("ref", "refs/tags/$tag"); put("object", buildJsonObject { put("sha", sha); put("type", "commit") }) }
    }

    /** `git/refs`: a tag made at a commit the remote holds, by `kp-merger` alone. */
    @Synchronized private fun tag(app: kp.ops.FakeApp, body: String): Pair<Int, JsonElement> {
        if (app.identity != "kp-merger") return 403 to message("Resource not accessible by integration")
        tagHold?.let { hold ->
            tagAsked.countDown()
            hold.await(5, java.util.concurrent.TimeUnit.MINUTES)
            tagHold = null
        }
        val asked = Json.parseToJsonElement(body) as JsonObject
        val ref = asked.text("ref")?.takeIf { it.startsWith("refs/tags/") } ?: return 422 to message("Reference name is not valid")
        val sha = asked.text("sha")?.takeIf(::holds) ?: return 422 to message("Object does not exist")
        if (runCatching { git(remote, "rev-parse", "--verify", "--quiet", ref) }.isSuccess) return 422 to message("Reference already exists")
        git(remote, "update-ref", ref, sha)
        if (tagsToFail > 0) return (502 to message("Server Error")).also { tagsToFail-- }
        return 201 to buildJsonObject { put("ref", ref); put("object", buildJsonObject { put("sha", sha); put("type", "commit") }) }
    }

    /** A comment on issue — or pull request — [number], by [app]. */
    @Synchronized private fun comment(app: kp.ops.FakeApp, number: Int, body: String): Pair<Int, JsonElement> {
        if (pulls.none { it.number == number }) return 404 to message("Not Found")
        val text = (Json.parseToJsonElement(body) as JsonObject).text("body") ?: return 422 to message("body is missing")
        comments += Comment(number, "${app.slug}[bot]", text, Instant.now())
        return 201 to buildJsonObject { put("id", comments.size); put("body", text) }
    }

    /** `compare/<base>...<head>`: how many commits [range]'s head holds that its base does not, as the remote holds them. */
    private fun compare(range: String): Pair<Int, JsonElement> {
        val (base, head) = range.split("...")
        if (!holds(base) || !holds(head)) return 404 to message("Not Found")
        val ahead = git(remote, "rev-list", "--count", "$base..$head").trim().toInt()
        val behind = git(remote, "rev-list", "--count", "$head..$base").trim().toInt()
        return 200 to buildJsonObject { put("ahead_by", ahead); put("behind_by", behind); put("status", if (behind == 0) "ahead" else "diverged") }
    }

    private fun message(text: String) = buildJsonObject { put("message", text) }

    /** `git` in [dir] as [name] <[email]>, author and committer, reading no user or system configuration. */
    private fun asBot(dir: Path, name: String, email: String, vararg args: String) {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args).redirectErrorStream(true).apply {
            environment().keys.removeAll { it.startsWith("GIT_") }
            environment().putAll(mapOf("GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_AUTHOR_NAME" to name, "GIT_AUTHOR_EMAIL" to email,
                "GIT_COMMITTER_NAME" to name, "GIT_COMMITTER_EMAIL" to email))
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.joinToString(" ")} in $dir failed:\n$output" }
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val MASTER = "master"
        val PULL = Regex("/pulls/[0-9]+")
    }
}

/**
 * The office's `rules/` and `robots/` — copies, where the fixture links the checkout's — edited by [edit] (S4.8): a rule a
 * case plays around, or the rules a log was written under before an edit of them.
 */
fun FixtureOffice.rulesEdited(edit: (Path) -> Unit) {
    listOf("rules", "robots").forEach { folder ->
        val copy = root.resolve(folder)
        Files.delete(copy)
        copy.createDirectories()
        checkout.resolve(folder).listDirectoryEntries("*.yaml").forEach { file -> copy.resolve(file.name).writeText(file.readText()) }
    }
    edit(root)
}

/**
 * The rules of [root] as master had them before S4.8 for what a log as dsk's holds (D-151): every death of a seat counted,
 * one that ended with the daemon too — the requirements and the count's `if` that read `seat.ended_with_daemon` taken out
 * of `T-59`, `T-80`, `T-81`, `T-82` and POOL-1, POOL-11, POOL-12, POOL-13 — and a `retire` that answers no request.
 */
fun beforeS4_8(root: Path) {
    fun edit(file: Path, vararg edits: Pair<Regex, String>, counts: List<Int>) = file.rewrite { text ->
        edits.zip(counts).fold(text) { all, (edit, count) ->
            val (regex, by) = edit
            check(regex.findAll(all).count() == count) { "${file.fileName}: ${regex.pattern} found ${regex.findAll(all).count()} times, not $count" }
            all.replace(regex, by)
        }
    }
    val seat = "(?:arg|trigger): seat"
    val any = Regex("  - any:\n    - counter: seat_gone_events\n      lt:\n        cap: seat_gone_events_per_stage\n    - fact: seat.ended_with_daemon\n      seat:\n        $seat\n")
    val counted = "  - counter: seat_gone_events\n    lt:\n      cap: seat_gone_events_per_stage\n"
    val not = Regex("  - not:\n      fact: seat.ended_with_daemon\n      seat:\n        $seat\n")
    val ifNot = Regex("  - count: seat_gone_events\n    if:\n      not:\n        fact: seat.ended_with_daemon\n        seat:\n          $seat\n")
    edit(root.resolve("rules/stage-lifecycle.yaml"), any to counted, not to "", ifNot to "  - count: seat_gone_events\n", counts = listOf(2, 2, 2))
    edit(root.resolve("robots/pool.yaml"), any to counted, not to "", counts = listOf(2, 2))
    edit(root.resolve("rules/message-kinds.yaml"), Regex("    - session-report\n    - retire\n") to "    - session-report\n", counts = listOf(1))
}

/**
 * The office's personas — `agents/`, a copy where the fixture links the checkout's — edited by [edit] (S4.10): a persona's
 * `deny:` as a case plays around it. The packaging data and the skills' folders come along, copied.
 */
fun FixtureOffice.personasEdited(edit: (Path) -> Unit) {
    val copy = root.resolve("agents")
    Files.delete(copy)
    val agents = checkout.resolve("agents")
    Files.walk(agents).use { paths ->
        paths.forEach { path -> copy.resolve(agents.relativize(path).toString()).let { to -> if (Files.isDirectory(path)) to.createDirectories() else Files.copy(path, to) } }
    }
    edit(root)
}

/** The office's `rules/` and `robots/` the checkout's again, linked as [FixtureOffice] links them. */
fun FixtureOffice.rulesAsTheyAre() = listOf("rules", "robots").forEach { folder ->
    val copy = root.resolve(folder)
    copy.toFile().deleteRecursively()
    copy.createSymbolicLinkPointingTo(checkout.resolve(folder))
}

/** The checkout's rules but every copy of [kinds] wakes its seat, as before S4.8 (Amendment 61): a case that plays a copy's wake. */
fun FixtureOffice.withCopiesWaking(vararg kinds: String) = rulesEdited { root -> kp.daemon.loud(root.resolve("rules"), *kinds) }

/**
 * S5.17 (D-480): each of [stages] on the office's log as approved — moved from `planned` to `assigned` by a fixture judgement,
 * before the office starts — so that the TeamLead may ask for its seats: a seat is asked for a stage only once Bora approved it.
 */
fun FixtureOffice.assigned(vararg stages: String = arrayOf(CARRIED)) =
    kp.daemon.seats.FixtureLog(stages = stages.associateWith { "assigned" }).writeTo(project)
