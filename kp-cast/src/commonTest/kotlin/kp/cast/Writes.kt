package kp.cast

import io.kotest.matchers.shouldBe
import okio.Path

/**
 * What the specs of `ratify`, `reopen` and `grant` share (KT-a S2.2): a project repository built in a temporary folder by
 * real `git`, its identity in its own configuration, beside the cast of S1.3's specs with S2.1's markers file and a second
 * resource. Every `git` — the spec's and the program's — runs with no configuration but the repository's, or with the
 * spec's own `HOME` when one is given, and with no identity, configuration or repository the seat's environment carries.
 */
object Writes {
    /** The cast the writing commands read: S1.3's types and resource, S2.1's markers, and the resource `code-repo`. */
    val cast: Map<String, String> = Artefacts.cast + mapOf(
        "cast/markers.yaml" to Repos.MARKERS,
        "cast/resources/code-repo.md" to "---\nform: 1\nkind: resource\nid: code-repo\ngranted_by: project-owner\nborder: read-only\n---\n## What it is\n## How a worker reaches it\n",
    )

    /** What the seat's environment may carry that would reach git: an identity, a configuration, another repository. */
    private val UNSET = listOf(
        "GIT_AUTHOR_NAME", "GIT_AUTHOR_EMAIL", "GIT_AUTHOR_DATE", "GIT_COMMITTER_NAME", "GIT_COMMITTER_EMAIL", "GIT_COMMITTER_DATE",
        "EMAIL", "GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS", "GIT_CONFIG_GLOBAL", "GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE",
    ).flatMap { listOf("-u", it) }

    /** The environment of every `git`: [Repos.ISOLATED]; with [home], that folder's `.gitconfig` is the user's configuration. */
    fun environment(home: Path? = null): List<String> =
        UNSET + if (home == null) Repos.ISOLATED else listOf("HOME=$home", "GIT_CONFIG_NOSYSTEM=1", "LC_ALL=C")

    /** The runner the specs hand to the commands: a `git` call in [environment], any other program as it is. */
    fun runner(home: Path? = null): Runner = Runner { call ->
        if (call.program == "git") runProgram(Call("/usr/bin/env", environment(home) + "git" + call.arguments, call.folder)) else runProgram(call)
    }

    /** The day a spec's command is told it is: the grants' lines carry it. */
    const val TODAY = "2026-12-27"

    /** A design that keeps its type, with the section `frame`. */
    val design = "---\ntype: design\neffort: KT-a\nstate: draft\ndate: 2026-12-26\n---\n# Design\n\n## The frame {#frame}\nA frame.\n\n## The rest\nMore.\n"
}

/** Runs `kp-cast <command> --cast … --project … <arguments>` on the spec's folder, through [runner], on [Writes.TODAY]. */
fun command(folder: Path, command: String, vararg arguments: String, runner: Runner = Writes.runner()): Ran =
    entry(listOf(command, "--cast", "$folder/cast", "--project", "$folder/project") + arguments, disk, { null }, runner) { Writes.TODAY }

/** What a refusal must leave as it was: `HEAD`, the reflog, the index as `git diff --cached` shows it, the status and every working file. */
data class State(val head: String, val reflog: String, val index: String, val status: String, val files: Map<String, String>)

/** The repository's [State] now. */
fun Repo.state(): State = State(
    head = git("rev-parse", "--verify", "-q", "HEAD").trim(),
    reflog = git("reflog", "show", "--format=%H %gs"),
    index = git("diff", "--cached"),
    status = git("status", "--porcelain=v1"),
    files = disk.listRecursively(folder).filter { path -> ".git" !in path.relativeTo(folder).segments && disk.metadata(path).isRegularFile }
        .associate { path -> "${path.relativeTo(folder)}" to disk.read(path) { readByteString().hex() } },
)

/** The commit `HEAD` names: its parent, its message, the files it changes and its author's e-mail. */
data class Written(val parent: String, val message: String, val changed: List<String>, val email: String)

fun Repo.written(): Written = Written(
    parent = git("rev-parse", "HEAD^").trim(),
    message = git("log", "-1", "--format=%B").trimEnd(),
    changed = git("show", "--format=", "--name-only", "HEAD").lines().filter { it.isNotEmpty() },
    email = git("log", "-1", "--format=%ae").trim(),
)

/**
 * A temporary folder holding the cast of [Writes] and `project/`, a repository on `master` whose own configuration names
 * the owner as its user, given to [use] with the folder, then removed.
 */
fun <T> withProject(use: (Repo, Path) -> T): T = withCast(Writes.cast) { temporary ->
    val folder = disk.canonicalize(temporary)
    disk.createDirectories(folder / "project")
    val repo = Repo(folder / "project")
    repo.git("init", "-q", "-b", "master")
    repo.git("config", "user.name", "someone")
    repo.git("config", "user.email", Repos.OWNER)
    use(repo, folder)
}

/** Runs [act] and holds that the repository's [State] is what it was before, byte for byte; what [act] gave. */
fun <T> Repo.unchangedBy(act: () -> T): T {
    val before = state()
    val result = act()
    state() shouldBe before
    return result
}
