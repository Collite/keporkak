package kp.daemon.seats

import kp.driver.home.Places
import kp.ops.Behind
import kp.ops.Fence
import kp.ops.GitPointers
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * What a seat's session names behind the office's fence (contracts.md §7 "For S4.29", Amendment 109; D-290), as a [Behind]
 * for the fence's one function, `Fence.arguments` — a seat is one more of its callers, so that a seat and a recipe are fenced
 * by the same lines. Read: the project checkout, Keporkak's checkout, the code repositories' checkouts and, for the role
 * `qa`, the kubeconfig the pool names, handed by path. Written: the seat's home, its scratch, its working directory when it
 * writes it, the `.git` folder of the repository whose worktree that is, and of the project the folders of what [Places] lets
 * the seat write — of its own file (T7, Bora's ruling A) and of its own globs; within them the hook holds Edit and Write to
 * the seat's own files. Where such a folder holds the project's log or its git folder — KP's folder is the project itself —
 * they are shown read again over it: the log is written by the daemon alone.
 */
object SeatFence {
    /**
     * The [Behind] of a seat whose places are [places], whose home is [home], on an office whose Keporkak checkout is
     * [keporkak]; [handed] the files it is handed by path. A checkout or a handed file that is not there is not named: `bwrap`
     * refuses a bind whose source is missing, and a seat that does not need it starts without it. [repository]: the main
     * checkout the stage's `worktree.create` record names — whose `.git` a stage's seat writes ([gitFolder]) — or null.
     * [settings]: KP S5.8 T3 (D-421, D-461) — the company's settings folder and the project's `settings.yaml`, which only the
     * office's `settings.write` writes: each read, and shown read again over a folder the seat writes that holds it. One that is
     * not there is not named (`bwrap` binds only what is there); a seat that made it would make a stray change, which the office
     * reports and never reads (T2).
     */
    fun behind(places: Places, home: Path, keporkak: Path?, handed: List<Path> = emptyList(), repository: Path? = null, settings: List<Path> = emptyList()): Behind {
        // S4.29 T7 (Bora's ruling A, m-dsk-011643): the own file through the folder that holds it, as a glob's folder — a file
        // bound alone cannot be saved by rename (a temporary file beside it, then a rename onto it), and a file replaced on disk
        // from outside is not seen through it; within the folder the hook holds the tools to the seat's own files.
        val folders = places.ownGlobs.map(::folderOf) + listOfNotNull(places.ownFile?.parent)
        // S4.31 T6: every path bound as the file system names it — a link followed, a `/.` gone — so that what is kept and what
        // is written are compared as the same kind of path, and `bwrap`, which binds onto no link, binds each: a project reached
        // through a link, or named with a trailing `/.`, still has its log and git folder shown read over a written top folder.
        val named = (listOf(home, places.scratch) +
            listOfNotNull(places.worktree.takeIf { places.writesItsWorkingDirectory }?.let { gitFolder(it, repository) }) +
            folders).map(::canonical).distinct()
        // Nothing bound alone inside a folder already written: a glob that names one file of its effort's folder, say.
        val written = named.filterNot { path -> named.any { folder -> path.startsWith(folder) && folder != path } }
        val git = ofGit(places, repository)
        val shown = settings.filter { it.exists() }.map(::canonical).distinct()
        val kept = (listOf(places.project.resolve(MAIL), places.project.resolve(".git")).map(::canonical) + shown)
            .filter { it.exists() && written.any { folder -> it.startsWith(folder) && folder != it } } + git?.kept.orEmpty().filter { it.exists() }.map(::canonical)
        // The worktree's own folder written again over the `worktrees` folder kept, and its pointers kept over it: a seat's git
        // writes its index, HEAD and the like there, and makes no worktree of its own beside it.
        val over = git?.let { listOf(canonical(it.own) to true) + it.pointers.filter { pointer -> pointer.exists() }.map { pointer -> canonical(pointer) to false } }.orEmpty()
        return Behind(
            reads = (listOfNotNull(places.project, keporkak) + places.codeRepos).map(::canonical).distinct().filter { it.exists() }.let { reads ->
                // A settings folder outside what the seat reads is read too; one inside is read through it already.
                reads + shown.filter { it.isDirectory() && reads.none { read -> it.startsWith(read) } }
            },
            handed = handed.filter { it.exists() },
            written = written,
            kept = kept,
            over = over,
            writesItsFolder = places.writesItsWorkingDirectory,
        )
    }

    /**
     * What the daemon makes before the start (Amendment 109), each only when it is not there: the seat's scratch, its own file,
     * and the folder of each of its own globs — or, for a glob that names one file, that file. `bwrap` binds only what is there.
     */
    fun made(places: Places, repository: Path? = null) {
        places.scratch.createDirectories()
        places.ownFile?.let(::file)
        places.ownGlobs.forEach { glob -> folderOf(glob).let { if (wildcard(glob)) it.createDirectories() else file(it) } }
        ofGit(places, repository)?.made?.forEach { (path, folder) -> if (!path.exists()) { if (folder) path.createDirectories() else file(path) } }
    }

    /**
     * What a stage's seat lacks behind the fence, said at its start, or null: its repository's `.git` is not written when the log
     * holds no `worktree.create` record for its stage, or when its worktree's pointers do not lead to the `.git` that record names.
     */
    fun lacks(places: Places, repository: Path?): String? = when {
        !places.writesItsWorkingDirectory -> null
        repository == null -> "no worktree.create record names its stage's repository: no .git is written, and its commits fail"
        gitFolder(places.worktree, repository) == null ->
            "the pointers of ${places.worktree} do not lead to ${repository.resolve(".git")}, the record's: no .git is written, and its commits fail"
        else -> null
    }

    /**
     * The first lock (contracts.md §7 "For S4.31", Amendment 113): what configures the daemon's git, of the `.git` a stage's seat
     * writes, each shown read over it — the common folder's `config` and its folders `info`, `hooks` and `worktrees`, the
     * worktree's own folder written again over the last; the worktree's `.git` file; of the worktree's own folder `commondir`,
     * `gitdir` and `config.worktree` — with whether it is a folder. All named from
     * the record's repository and the worktree the daemon placed, through [GitPointers], which holds the worktree's own folder to
     * one of that `.git`'s `worktrees/` whose `gitdir` leads back; none when no `.git` is written.
     */
    private fun ofGit(places: Places, repository: Path?): OfGit? {
        if (!places.writesItsWorkingDirectory || repository == null) return null
        val worktree = places.worktree.toAbsolutePath().normalize()
        val led = GitPointers.led(worktree, repository) as? GitPointers.Led.To ?: return null
        val own = led.own?.toAbsolutePath()?.normalize() ?: return null
        val common = gitFolder(worktree, repository) ?: return null
        return OfGit(
            kept = listOf(common.resolve("config"), common.resolve("info"), common.resolve("hooks"), common.resolve(WORKTREES), worktree.resolve(".git")),
            own = own,
            pointers = listOf(own.resolve("commondir"), own.resolve("gitdir"), own.resolve("config.worktree")),
            folders = setOf(common.resolve("info"), common.resolve("hooks")),
        )
    }

    /** [ofGit]'s: what is [kept] over the written `.git`, the worktree's [own] folder written again, and its [pointers] kept over it. */
    private class OfGit(val kept: List<Path>, val own: Path, val pointers: List<Path>, private val folders: Set<Path>) {
        /** Each path to make when it is missing, and whether it is a folder. */
        val made: List<Pair<Path, Boolean>> get() = (kept + pointers).map { it to (it in folders) }
    }

    /**
     * The folder an own glob names: the path up to the first segment that holds a wildcard — `<project>/fixtures/` and two stars its
     * `fixtures`, `<project>/tasks-p*-s*-*.md` the effort's folder; a glob without one is the one file it names.
     */
    fun folderOf(glob: String): Path {
        if (!wildcard(glob)) return Path.of(glob)
        return Path.of(glob.split('/').takeWhile { !wildcard(it) }.joinToString("/").ifEmpty { "/" })
    }

    /**
     * The `.git` folder of the repository whose worktree is [worktree] — which holds the worktree's own folder, the objects and the
     * refs a commit writes: [repository]'s, the main checkout the stage's `worktree.create` record names (Amendment 40), never
     * a folder the seat names. The worktree's `.git` file and the `commondir` it leads to are the seat's to write, so they may
     * only confirm it (review-067 B1, its re-review): when they lead elsewhere — another repository of the office's, the
     * secrets folder — or when the log holds no record, no `.git` is given; the seat starts, and its commits fail. Null too when
     * [worktree] is no linked worktree: a `.git` folder of its own is written with it. The pointers are read by [GitPointers], the
     * lines the daemon's own git reads them by (contracts.md §7 "For S4.31").
     */
    fun gitFolder(worktree: Path, repository: Path?): Path? = repository?.let { GitPointers.common(worktree, it) }?.takeIf { it.isDirectory() }

    /** [path] as the file system names it when it is there — a link followed — else absolute and normalized. */
    private fun canonical(path: Path): Path = runCatching { path.toRealPath() }.getOrElse { path.toAbsolutePath().normalize() }

    private fun wildcard(text: String) = text.any { it in WILDCARDS }

    private fun file(path: Path) {
        if (path.exists()) return
        path.parent?.createDirectories()
        Files.createFile(path)
    }

    /**
     * The arguments `bwrap` is given before a seat's agent, as the daemon's seat start gives them: what it makes ([made]), then
     * [Fence.arguments] of the seat's [behind] in its working directory — the one source of a seat's fence (S4.32 T6, #169).
     */
    fun arguments(fence: Fence, places: Places, home: Path, keporkak: Path?, handed: List<Path> = emptyList(), repository: Path? = null): List<String> {
        made(places, repository)
        return fence.arguments(places.worktree, behind(places, home, keporkak, handed, repository))
    }

    /**
     * The office check's seat (S4.32 T6, #169; contracts.md §12, Amendment 109): a stage's seat in a throwaway [folder] — its home,
     * scratch and worktree there, the worktree a linked one of a repository there, whose pointers [GitPointers] follows as for a
     * stage's seat, so that what configures that repository's git is kept as S4.31 keeps it — reading the [project], [keporkak]
     * and the [codeRepos], with no own file and no own glob: the check writes nothing of the project. Its [arguments] behind [fence].
     * A checkout that holds the office user's home — a fixture's office, made inside a checkout — is not bound: read through `/`
     * already, bound again it would show the hidden home, as the check's own builder said before S4.32.
     */
    fun ofTheCheck(fence: Fence, folder: Path, project: Path, keporkak: Path, codeRepos: List<Path>): List<String> {
        val repository = folder.resolve(CHECKED).createDirectories()
        val worktree = folder.resolve(WORKTREE).createDirectories()
        val own = repository.resolve(".git").resolve(WORKTREES).resolve(WORKTREE).createDirectories()
        Files.writeString(worktree.resolve(".git"), "gitdir: $own\n")
        Files.writeString(own.resolve("commondir"), "../..\n")
        Files.writeString(own.resolve("gitdir"), "${worktree.resolve(".git")}\n")
        val user = canonical(fence.home)
        fun shown(checkout: Path): Path? = checkout.takeUnless { user.startsWith(canonical(it)) }
        val places = Places(worktree, folder.resolve("scratch"), project, null, codeRepos.mapNotNull(::shown), null)
        return arguments(fence, places, folder.resolve("home").createDirectories(), shown(keporkak), repository = repository)
    }

    /** The project's log (contracts.md §3): `mail/`. */
    private const val MAIL = "mail"
    private const val WORKTREES = "worktrees"
    private const val WILDCARDS = "*?[{"
    /** The office check's seat: its repository's folder and its worktree's, in the check's folder. */
    private const val CHECKED = "repository"
    private const val WORKTREE = "worktree"
}

/**
 * `java -cp <kp-daemon's classpath> kp.daemon.seats.SeatFenceKt …` (S4.32 T6, #169): what `scripts/office-check.py`'s line "a seat
 * behind its fence" asks of the daemon — the arguments of `bwrap` before the agent, NUL-separated on stdout, for [SeatFence.ofTheCheck]
 * in `--folder`. The office's values as the pool writes them: `--reads`, `--writes`, `--seat-path` each once a path, `~` the office
 * user's `--home`; `--project`, `--keporkak`, and `--repo` once a code repository's checkout. The runtime folder as the daemon finds it.
 */
fun main(args: Array<String>) {
    val given = args.toList().chunked(2).groupBy({ it.first().removePrefix("--") }, { it.last() })
    fun one(name: String): String = given[name]?.singleOrNull() ?: throw IllegalArgumentException("--$name is needed, once")
    val home = Path.of(one("home"))
    fun named(path: String): Path = if (path == "~" || path.startsWith("~/")) Path.of(home.toString() + path.removePrefix("~")) else Path.of(path)
    val fence = Fence.of(given["reads"].orEmpty(), given["writes"].orEmpty(), given["seat-path"].orEmpty(), home, System.getenv())
    val arguments = SeatFence.ofTheCheck(fence, Path.of(one("folder")), named(one("project")), named(one("keporkak")), given["repo"].orEmpty().map(::named))
    print(arguments.joinToString("\u0000"))
}
