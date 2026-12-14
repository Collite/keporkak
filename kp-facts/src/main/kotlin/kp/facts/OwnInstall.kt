package kp.facts

import java.nio.file.Files
import java.nio.file.Path

/**
 * The office's own install (KP/P4/S4.26; contracts.md §7, Amendment 104): the one reading through which the three facts —
 * `office.keeps_runs`, `stage.builds_the_office`, `office.install_owed` — and the three performers — `run.keep`,
 * `office.build`, `office.swap` — find the office's own repository, the commit it runs and its data home. The next stage's
 * fence, between a build and the office's secrets, changes this one place.
 *
 * [checkout] is the office's checkout of its own repository: the one the daemon reads its rules from and is installed from
 * (`scripts/install.py` runs there). [dataHome] is `$XDG_DATA_HOME`, else `~/.local/share`, as `scripts/install.py` reads it;
 * under it, [keporkak] holds the installed daemon ([daemon]) and the commit it was installed from ([commit]), the daemon
 * installed before it ([previous]), the launchers built for the next install ([next]), and what a swap leaves ([swap]).
 */
data class OwnInstall(val checkout: Path, val dataHome: Path) {
    val keporkak: Path get() = dataHome.resolve("keporkak")
    val daemon: Path get() = keporkak.resolve("daemon")
    val previous: Path get() = keporkak.resolve("previous")
    val next: Path get() = keporkak.resolve("next")
    val swap: Path get() = keporkak.resolve("swap")
    /** Where `scripts/install.py` writes the commit of [checkout] it installed the daemon from. */
    val commit: Path get() = daemon.resolve("commit")

    /** The commit the office runs, as [commit] names it; null when it names none — an install before S4.26, or none. */
    fun runs(): String? = runCatching { Files.readString(commit).trim() }.getOrNull()?.takeIf { SHA.matches(it) }

    companion object {
        private val SHA = Regex("^[0-9a-f]{40}$")

        /** The install of the daemon whose rules are read from [checkout], with the data home [environment] names. */
        fun of(checkout: Path, environment: Map<String, String> = System.getenv()): OwnInstall =
            OwnInstall(checkout, environment["XDG_DATA_HOME"]?.takeIf { it.isNotEmpty() }?.let(Path::of) ?: Path.of(System.getProperty("user.home"), ".local/share"))
    }
}
