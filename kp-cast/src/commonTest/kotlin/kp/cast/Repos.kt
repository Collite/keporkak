package kp.cast

import okio.Path

/**
 * What the specs of `marks` share (KT-a S2.1): a project repository built in a temporary folder by real `git`, started
 * through [runProgram], and a cast beside it holding the markers file. No spec reads the seat's git configuration: every
 * `git` — the spec's and the program's — runs with the global and the system configuration shut off, and each commit
 * is given its author, its committer and its date.
 */
object Repos {
    const val OWNER = "owner@example.org"
    const val OTHER = "claude@example.org"

    /** Who counts: the owner ratifies and reopens; nobody audits (FC-4); grants by the resource. */
    const val MARKERS = "form: 1\nroles:\n  project-owner: {identities: [\"$OWNER\"]}\n" +
        "marks:\n  Ratified: [project-owner]\n  Reopened: [project-owner]\n  Granted: by-resource\n  Audited: []\n"

    /** The environment each `git` of a spec runs in, by `env`: no configuration but the repository's own. */
    val ISOLATED = listOf("GIT_CONFIG_GLOBAL=/dev/null", "GIT_CONFIG_NOSYSTEM=1", "HOME=/dev/null", "LC_ALL=C")

    /** A `git` call run as [ISOLATED] says; any other program as it is. The runner the specs hand to `marks`. */
    val runner = Runner { call ->
        if (call.program == "git") runProgram(Call("/usr/bin/env", ISOLATED + "git" + call.arguments, call.folder)) else runProgram(call)
    }
}

/** A repository at [folder]: its files are written as text, its commits made by [git]. */
class Repo(val folder: Path) {
    private var day = 0

    /** Runs `git` [arguments] in the repository, with [environment] added to [Repos.ISOLATED]; its output, or a failure that names it. */
    fun git(vararg arguments: String, environment: List<String> = emptyList()): String {
        val ran = runProgram(Call("/usr/bin/env", Repos.ISOLATED + environment + "git" + arguments.toList(), "$folder"))
        check(ran.exit == 0) { "git ${arguments.joinToString(" ")} exits ${ran.exit}: ${ran.err.decodeToString()}" }
        return ran.out.decodeToString()
    }

    /** Writes [text] at [path] in the working folder. */
    fun write(path: String, text: String) = folder.write(path, text)

    /**
     * A commit of everything in the working folder, or of nothing, authored and committed by [email] on [date] — else
     * the next day of December 2026 — with [trailers] as its last paragraph; its whole id.
     */
    fun commit(vararg trailers: String, email: String = Repos.OWNER, date: String? = null): String {
        val time = date ?: "2026-12-${(++day).toString().padStart(2, '0')}T10:00:00+00:00"
        val who = listOf("AUTHOR", "COMMITTER").flatMap { listOf("GIT_${it}_NAME=someone", "GIT_${it}_EMAIL=$email", "GIT_${it}_DATE=$time") }
        git("add", "-A")
        val message = listOf("-m", "a change") + (if (trailers.isEmpty()) emptyList() else listOf("-m", trailers.joinToString("\n")))
        git("commit", "-q", "--allow-empty", *message.toTypedArray(), environment = who)
        return git("rev-parse", "HEAD").trim()
    }
}

/**
 * A temporary folder holding `cast/markers.yaml` and `project/`, an empty repository on `master` when [init], given to
 * [use] with the folder, then removed.
 */
fun <T> withRepo(init: Boolean = true, markers: String = Repos.MARKERS, use: (Repo, Path) -> T): T =
    withCast(mapOf("cast/markers.yaml" to markers)) { temporary ->
        val folder = disk.canonicalize(temporary)
        disk.createDirectories(folder / "project")
        val repo = Repo(folder / "project")
        if (init) repo.git("init", "-q", "-b", "master")
        use(repo, folder)
    }
