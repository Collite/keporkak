package kp.daemon.seats

import kp.driver.home.Places
import kp.ops.Behind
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
     */
    fun behind(places: Places, home: Path, keporkak: Path, handed: List<Path> = emptyList(), repository: Path? = null): Behind {
        // S4.29 T7 (Bora's ruling A, m-dsk-011643): the own file through the folder that holds it, as a glob's folder — a file
        // bound alone cannot be saved by rename (a temporary file beside it, then a rename onto it), and a file replaced on disk
        // from outside is not seen through it; within the folder the hook holds the tools to the seat's own files.
        val folders = places.ownGlobs.map(::folderOf) + listOfNotNull(places.ownFile?.parent)
        val named = (listOf(home, places.scratch) +
            listOfNotNull(places.worktree.takeIf { places.writesItsWorkingDirectory }?.let { gitFolder(it, repository) }) +
            folders).map { it.toAbsolutePath().normalize() }.distinct()
        // Nothing bound alone inside a folder already written: a glob that names one file of its effort's folder, say.
        val written = named.filterNot { path -> named.any { folder -> path.startsWith(folder) && folder != path } }
        // S4.29 T7's follow-up (S4.31 T6): what is kept is compared with what is written as the same kind of path — each as the
        // file system names it, a link followed and a `/.` gone — and shown under the written folder that holds it, as that
        // folder is bound: a project reached through a link, or named with a trailing `/.`, still has its log and git folder
        // shown read over a written top folder.
        val kept = listOf(places.project.resolve(MAIL), places.project.resolve(".git")).filter { it.exists() }.mapNotNull { path ->
            val real = canonical(path)
            written.firstOrNull { folder -> canonical(folder).let { real.startsWith(it) && real != it } }?.let { folder -> folder.resolve(canonical(folder).relativize(real)) }
        } + ofGit(places, repository).map { it.first }.filter { it.exists() }
        return Behind(
            reads = (listOf(places.project, keporkak) + places.codeRepos).map { it.toAbsolutePath().normalize() }.distinct().filter { it.exists() },
            handed = handed.filter { it.exists() },
            written = written,
            kept = kept,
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
        ofGit(places, repository).forEach { (path, folder) -> if (!path.exists()) { if (folder) path.createDirectories() else file(path) } }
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
     * writes, each shown read over it — the common folder's `config` and its folders `info` and `hooks`; of the worktree's own git
     * folder `commondir`, `gitdir` and `config.worktree`; the worktree's `.git` file — with whether it is a folder. All named from
     * the record's repository and the worktree the daemon placed, through [GitPointers], which holds the worktree's own folder to
     * one of that `.git`'s `worktrees/` whose `gitdir` leads back; none when no `.git` is written.
     */
    private fun ofGit(places: Places, repository: Path?): List<Pair<Path, Boolean>> {
        if (!places.writesItsWorkingDirectory || repository == null) return emptyList()
        val worktree = places.worktree.toAbsolutePath().normalize()
        val led = GitPointers.led(worktree, repository) as? GitPointers.Led.To ?: return emptyList()
        val own = led.own?.toAbsolutePath()?.normalize() ?: return emptyList()
        val common = gitFolder(worktree, repository) ?: return emptyList()
        return listOf(
            common.resolve("config") to false, common.resolve("info") to true, common.resolve("hooks") to true,
            own.resolve("commondir") to false, own.resolve("gitdir") to false, own.resolve("config.worktree") to false,
            worktree.resolve(".git") to false,
        )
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

    /** The project's log (contracts.md §3): `mail/`. */
    private const val MAIL = "mail"
    private const val WILDCARDS = "*?[{"
}
