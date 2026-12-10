@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package kp.daemon

import kp.daemon.seats.ClaudeAgent
import kp.daemon.seats.SeatEnvironment
import kp.daemon.seats.Seats
import kp.driver.Outcome
import kp.driver.home.ConfigHomes
import kp.driver.home.PermissionDefaults
import kp.driver.home.Places
import kp.model.SeatId
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * `just as-seat <role> [--in <folder>] -- <command…>` (contracts.md §12, Amendment 54): a command run in the environment a
 * seat of [role] on [office] is started with — [SeatEnvironment.forRole] over a Claude seat's agent, as `Seats` starts
 * one: the role's App as its git identity, the office's `seat_path`, node's folder and the system's — but in a home of
 * its own, built for the role in a throwaway folder and removed when the command has ended. It runs in [folder], else the
 * checkout [root] it is run from; it prints the `PATH` it runs with, and exits as the command did. It asks the daemon for
 * nothing and no token is in it: a command that needs GitHub fails there as it would for a seat with the service stopped.
 * It is how a stage's Pre-flight is run from a seat's side: `just as-seat coder --in <the repository's checkout> -- just check`.
 */
object AsSeat {
    /** Runs [command] as a seat of [role] would; [print] hears what is said. The command's exit code, or [REFUSED] when it was not run. */
    fun run(root: Path, office: String, role: String, folder: Path?, command: List<String>, print: (String) -> Unit): Int {
        if (command.isEmpty()) return REFUSED.also { print("as-seat: no command: just as-seat <role> [--in <folder>] -- <command…>") }
        val (rules, loaded) = InForceRules.of(RuleFiles(root).read())
        val inForce = rules ?: return REFUSED.also { print("as-seat: the rules are not valid: " + loaded.problems.joinToString("; ")) }
        val pool = inForce.ruleSet.pool
        val entry = pool.offices[office] ?: return REFUSED.also { print("as-seat: pool/offices.yaml names no office '$office'") }
        if (!root.resolve("agents/$role/AGENT.md").isRegularFile()) return REFUSED.also { print("as-seat: no persona declares the role '$role' (agents/$role/AGENT.md)") }
        val working = (folder ?: root).toAbsolutePath().normalize()
        if (!working.isDirectory()) return REFUSED.also { print("as-seat: $working is no folder") }
        val defaults = when (val read = PermissionDefaults.of(inForce.ruleSet.engagement.permissions)) {
            is Outcome.Ok -> read.value
            is Outcome.Failed -> return REFUSED.also { print("as-seat: ${read.reason}") }
        }
        val throwaway = Files.createTempDirectory("kp-as-seat-")
        try {
            val seat = "$role-$office"
            // No stage, so no list: the one project file a persona's `…-beyond-own-…` word leaves writable is one of the
            // throwaway folder's — the home's permissions only, which nothing here asks.
            val places = Places(working, Files.createDirectories(throwaway.resolve("scratch")), Seats.home(entry.project.checkout), throwaway.resolve(NO_LIST),
                entry.repos.values.map(Seats::home), entry.listen[MCP])
            val home = when (val built = ConfigHomes(root, throwaway.resolve("seats")).build(SeatId(seat), role, profile(root), places, defaults)) {
                is Outcome.Ok -> built.value
                is Outcome.Failed -> return REFUSED.also { print("as-seat: the home of a seat of $role cannot be built: ${built.reason}") }
            }
            val environment = SeatEnvironment.forRole(ClaudeAgent(root.resolve("office/adapter")).environment(seat), home.path, role, pool, office, root)
            print("as a seat of $role (${pool.github?.seats?.get(role)?.app ?: role}) in $working — PATH ${environment[PATH]}")
            // The command is found as a seat's shell finds it — on the seat's PATH, not on this process's.
            val program = found(command.first(), environment[PATH].orEmpty())
                ?: return NOT_FOUND.also { print("as-seat: ${command.first()}: not found on the seat's PATH") }
            val process = ProcessBuilder(listOf(program) + command.drop(1)).directory(working.toFile()).inheritIO().apply {
                environment().clear()
                environment().putAll(environment)
            }.start()
            return process.waitFor()
        } finally {
            throwaway.deleteRecursively()
        }
    }

    /** The profile a seat of no stage's home is built with: the first of `docs/profiles` by name — the home's settings only, not its environment. */
    private fun profile(root: Path): String =
        root.resolve("docs/profiles").listDirectoryEntries("*.md").map { it.name.removeSuffix(".md") }.minOrNull() ?: error("docs/profiles holds no profile")

    /** [name] as a shell finds it on [path]: itself when it names a folder, else the first executable file of that name; null for none. */
    private fun found(name: String, path: String): String? =
        if ('/' in name) name else path.split(':').filter { it.isNotEmpty() }.map { Path.of(it, name) }.firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }?.toString()

    /** What `as-seat` exits with when it ran no command: its words, or the office, were wrong. */
    const val REFUSED = 2
    /** What it exits with when the seat's PATH holds no such command, as a shell does. */
    const val NOT_FOUND = 127
    private const val MCP = "mcp"
    private const val NO_LIST = "no-list.md"
    private const val PATH = "PATH"
}
