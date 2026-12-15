package kp.daemon.seats

import kp.driver.home.Places
import kp.ops.Behind
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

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
        val kept = listOf(places.project.resolve(MAIL), places.project.resolve(".git"))
            .filter { it.exists() && written.any { folder -> it.startsWith(folder) && folder != it } }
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
    fun made(places: Places) {
        places.scratch.createDirectories()
        places.ownFile?.let(::file)
        places.ownGlobs.forEach { glob -> folderOf(glob).let { if (wildcard(glob)) it.createDirectories() else file(it) } }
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
     * [worktree] is no linked worktree: a `.git` folder of its own is written with it.
     */
    fun gitFolder(worktree: Path, repository: Path?): Path? {
        val named = linkedGitFolder(worktree) ?: return null
        return repository?.resolve(".git")?.toAbsolutePath()?.normalize()?.takeIf { it.isDirectory() && Files.isSameFile(it, named) }
    }

    /** The common `.git` folder [worktree]'s own `.git` file and its `commondir` lead to, as they are written. */
    private fun linkedGitFolder(worktree: Path): Path? {
        val link = worktree.resolve(".git").takeIf { it.isRegularFile() } ?: return null
        val gitdir = Files.readAllLines(link).firstOrNull { it.startsWith(GITDIR) }?.removePrefix(GITDIR)?.trim() ?: return null
        val own = worktree.resolve(gitdir).normalize()
        val common = own.resolve("commondir").takeIf { it.isRegularFile() }?.let { own.resolve(Files.readString(it).trim()).normalize() } ?: own
        return common.takeIf { it.isDirectory() }
    }

    private fun wildcard(text: String) = text.any { it in WILDCARDS }

    private fun file(path: Path) {
        if (path.exists()) return
        path.parent?.createDirectories()
        Files.createFile(path)
    }

    /** The project's log (contracts.md §3): `mail/`. */
    private const val MAIL = "mail"
    private const val GITDIR = "gitdir:"
    private const val WILDCARDS = "*?[{"
}
