package kp.driver.home

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kp.driver.Answer
import kp.driver.McpServer
import kp.driver.Outcome
import kp.model.SeatId
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * The values of one session that fill the packaging data's placeholders (contracts.md §10): its working directory —
 * the stage's worktree, or the project checkout for a seat with no stage — its scratch, the project checkout, the
 * project file a `…-beyond-own-…` word leaves writable (none for a seat with no such word) and, as globs, the others it
 * leaves writable ([ownGlobs], Amendments 61 and 62: the TeamLead's, the Principal's), the office's code checkouts, and the
 * messaging server's address. The caller gives all six; the builder reads no office file, and reports a placeholder the
 * data uses that the caller left empty. [writesItsWorkingDirectory]: whether the working directory is in what the session
 * may write — not for a seat with no stage, whose working directory is the project checkout (Amendment 63).
 */
data class Places(
    val worktree: Path,
    val scratch: Path,
    val project: Path,
    val ownFile: Path?,
    val codeRepos: List<Path>,
    val mcpListen: String?,
    val ownGlobs: List<String> = emptyList(),
    val writesItsWorkingDirectory: Boolean = true,
) {
    /** What `{own_file}` stands for: the own file and the own globs, each one pattern; none when the seat has neither. */
    val owned: List<String> get() = listOfNotNull(ownFile?.toString()) + ownGlobs
}

/**
 * The defaults of `engagement.yaml:permissions` as the caller read them (contracts.md §4.3, §10): what a write gets
 * inside and outside what the session may write, and what a read gets.
 */
data class PermissionDefaults(val writeInside: Answer, val writeOutside: Answer, val read: Answer) {
    companion object {
        /** The block's keys, as `engagement.yaml:permissions` names them; `lifetime` is the driver's (one-time answers). */
        const val WRITE_INSIDE = "write_inside"
        const val WRITE_OUTSIDE = "write_outside"
        const val READ = "read"

        /** The defaults from the block's text values, each `allow` or `deny`; a missing or other value is reported. */
        fun of(block: Map<String, String>): Outcome<PermissionDefaults> {
            val problems = mutableListOf<String>()
            fun answer(key: String) = when (block[key]) {
                "allow" -> Answer.ALLOW
                "deny" -> Answer.DENY
                null -> Answer.DENY.also { problems += "engagement.yaml:permissions has no $key" }
                else -> Answer.DENY.also { problems += "engagement.yaml:permissions.$key is neither allow nor deny" }
            }
            val defaults = PermissionDefaults(answer(WRITE_INSIDE), answer(WRITE_OUTSIDE), answer(READ))
            return if (problems.isEmpty()) Outcome.Ok(defaults) else Outcome.Failed(problems.joinToString("; "))
        }
    }
}

/** A built config home, and the MCP servers its persona names, by address, for the caller to inject per session. */
data class Home(val path: Path, val servers: List<McpServer>) {
    /** The folder of the home's two programs (contracts.md §4.4, Amendment 35): first on the seat's path. */
    val programs: Path get() = path.resolve(ConfigHomes.PROGRAMS)
}

/**
 * Builds a seat's config home, `<seatsRoot>/<seat>/`, at every start (contracts.md §10, T3), from the keporkak
 * checkout: `renders/<role>.md`, the skills the persona lists, `agents/packaging/claude.yaml`, the profile's
 * frontmatter, the hooks in `hooks/` and the seat's two programs in `seat/`.
 *
 * The home holds `CLAUDE.md` (the render, byte for byte), `skills/<name>/` for each skill the persona lists,
 * `settings.json` (the three hooks by absolute path, and no permission rule, no MCP server, no token),
 * `permissions.json` (the same rules compiled, each with its border's name, and the defaults the caller gives), and
 * `bin/` with the two programs a seat's `git` and `gh` ask the daemon for a GitHub token with (§4.4, Amendment 35):
 * `git-credential-keporkak` and `gh`, copied from `seat/`, and nothing else. Those five are replaced at every build;
 * what Claude Code keeps in the home itself — its sessions — stays. The home is the office user's only: the folder and
 * its folders 0700, its files 0600, its programs 0700. A persona the packaging data cannot package is reported with
 * every problem, and nothing is built or changed — so is a hook script or a program that is missing or cannot be run
 * (§11: the `deny` hook fails closed only when it runs).
 */
class ConfigHomes(private val keporkak: Path, private val seatsRoot: Path) {
    /**
     * A pin stage's coder (S4.5; contracts.md §10, Amendment 118): with [pinStage], the persona's `pin-files` is left out of
     * what is compiled — the seat may write the profile's pin files; every other word stands. Who is one is the caller's to
     * say, from the stage's list: never the persona's, never the role's alone.
     */
    fun build(seat: SeatId, role: String, profile: String, places: Places, defaults: PermissionDefaults, pinStage: Boolean = false): Outcome<Home> {
        val problems = mutableListOf<String>()
        fun <T> Outcome<T>.or(prefix: String = ""): T? = when (this) {
            is Outcome.Ok -> value
            is Outcome.Failed -> null.also { problems += prefix + reason }
        }
        fun <T> read(path: String, missing: String, parse: (String) -> Outcome<T>): T? =
            text(path)?.let { parse(it).or() } ?: null.also { if (text(path) == null) problems += missing }
        val render = keporkak.resolve("renders/$role.md").takeIf { it.isRegularFile() } ?: null.also { problems += "persona $role: renders/$role.md does not exist" }
        val persona = read("agents/$role/AGENT.md", "persona $role: agents/$role/AGENT.md does not exist") { Persona.read(role, it) }
        val packaging = read(PACKAGING, "packaging: $PACKAGING does not exist") { text -> Packaging.read(text).let { if (it is Outcome.Failed) Outcome.Failed("packaging: ${it.reason}") else it } }
        val values = read("docs/profiles/$profile.md", "profile $profile: docs/profiles/$profile.md does not exist") { Profile.read(profile, it) }
        // A hook that cannot be run would not fail closed (contracts.md §11): its script missing, or not executable, builds no home.
        val hooks = Packaging.HOOKS.associateWith { keporkak.resolve("hooks/$it").toAbsolutePath().normalize() }
        hooks.forEach { (name, script) ->
            if (!script.isRegularFile()) problems += "hook $name: hooks/$name does not exist"
            else if (!Files.isExecutable(script)) problems += "hook $name: hooks/$name is not executable"
        }
        // The seat's two programs (Amendment 35): one that is missing, or cannot be run, builds no home.
        val programs = SEAT_PROGRAMS.associateWith { keporkak.resolve("$PROGRAM_SOURCES/$it") }
        programs.forEach { (name, program) ->
            if (!program.isRegularFile()) problems += "program $name: $PROGRAM_SOURCES/$name does not exist"
            else if (!Files.isExecutable(program)) problems += "program $name: $PROGRAM_SOURCES/$name is not executable"
        }
        if (persona == null || packaging == null || values == null || render == null || problems.isNotEmpty()) return Outcome.Failed(problems.joinToString("; "))

        val skills = persona.skills.associateWith { name ->
            listOf("skills/$name", "skills/_imported/$name").map(keporkak::resolve).firstOrNull { it.resolve("SKILL.md").isRegularFile() }
                ?: null.also { problems += "persona $role: skill '$name' is in neither skills/ nor skills/_imported/" }
        }
        persona.deny.filterNot(packaging::maps).forEach { problems += "persona $role: deny word '$it' is not mapped by the packaging data" }
        persona.mcp.filterNot(packaging::serves).forEach { problems += "persona $role: MCP server '$it' is not mapped by the packaging data" }
        if (problems.isNotEmpty()) return Outcome.Failed(problems.joinToString("; "))
        // Every seat is fenced in the project (contracts.md §2.2, Amendments 61 and 63): a persona that names no word for it is
        // given `write-project` — the word is the persona's, never the role's.
        val words = persona.deny.filterNot { pinStage && it == PIN_FILES } + listOfNotNull(projectWord(persona.deny))
        // The own file is what a `…-beyond-own-…` word leaves writable (contracts.md §10, issue #24): a persona with none has no own file.
        val owned = if (words.any { OWN_FILE_WORD in it }) places else places.copy(ownFile = null, ownGlobs = emptyList())
        val permissions = packaging.permissions(words, values, owned, defaults).or("persona $role: ")
        val servers = packaging.servers(persona.mcp, places).or("persona $role: ")
        if (permissions == null || servers == null) return Outcome.Failed(problems.distinct().joinToString("; "))

        val home = seatsRoot.resolve(seat.value)
        return try {
            Files.createDirectories(seatsRoot)
            if (!home.exists()) Files.createDirectory(home, FOLDER)
            Files.setPosixFilePermissions(home, FOLDER.value())
            replace(home.resolve("CLAUDE.md"), Files.readAllBytes(render))
            replace(home.resolve("settings.json"), settings(packaging, hooks, home).toString().toByteArray())
            replace(home.resolve("permissions.json"), permissions.toString().toByteArray())
            replaceSkills(home, skills.mapValues { it.value!! })
            replacePrograms(home, programs)
            Outcome.Ok(Home(home, servers))
        } catch (e: IOException) {
            Outcome.Failed("the config home $home cannot be built: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun text(path: String): String? = keporkak.resolve(path).takeIf { it.isRegularFile() }?.readText()

    /**
     * The word added to a persona's [deny] to fence its writes in the project (contracts.md §2.2, Amendment 63; every other
     * write in the project is refused by the border): `write-project` when the persona names no word about the project; null
     * when it names one — the persona's own word stands. No word is given by role. A `…-beyond-own-…` word for a seat that
     * keeps no file in the project builds no home: its placeholder `{own_file}` is filled by nothing.
     */
    private fun projectWord(deny: List<String>): String? = if (deny.none { it == WRITE_PROJECT || it.startsWith("$WRITE_PROJECT-") }) WRITE_PROJECT else null

    /**
     * `settings.json`: each hook on the event the packaging data names, by absolute path — `deny` with this home's
     * `permissions.json`, `stop-gate` with its limit — and no permission rule: the deny rules' one source is
     * `permissions.json` (contracts.md §10, Amendment 15).
     */
    private fun settings(packaging: Packaging, hooks: Map<String, Path>, home: Path): JsonObject {
        val arguments = mapOf(
            "inbox-first" to emptyList(),
            "deny" to listOf(home.resolve("permissions.json").toString()),
            "stop-gate" to listOf(packaging.hooks.getValue("stop-gate").limit?.toString() ?: ""),
        )
        val byEvent = Packaging.HOOKS.groupBy { packaging.hooks.getValue(it).event }
        return buildJsonObject {
            put("hooks", JsonObject(byEvent.mapValues { (_, names) ->
                JsonArray(names.map { name ->
                    val hook = packaging.hooks.getValue(name)
                    buildJsonObject {
                        hook.matcher?.let { put("matcher", it) }
                        put("hooks", JsonArray(listOf(buildJsonObject {
                            put("type", "command")
                            put("command", (listOf("/bin/sh", hooks.getValue(name).toString()) + arguments.getValue(name).filter { it.isNotEmpty() }).joinToString(" ", transform = ::quote))
                            put("timeout", hook.timeout)
                        })))
                    }
                })
            }))
        }
    }

    /** [file] replaced by [bytes] at once: written beside it as 0600, then moved over it. */
    private fun replace(file: Path, bytes: ByteArray) {
        val next = file.resolveSibling(".${file.fileName}.kp-build")
        Files.deleteIfExists(next)
        Files.createFile(next, FILE)
        Files.write(next, bytes)
        Files.move(next, file, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    /** `skills/` replaced by exactly the listed skills: built beside it, then swapped in; the old one removed. */
    private fun replaceSkills(home: Path, skills: Map<String, Path>) {
        val next = home.resolve(".skills.kp-build")
        delete(next)
        Files.createDirectory(next, FOLDER)
        for ((name, source) in skills) {
            Files.walk(source).use { paths ->
                paths.forEach { path ->
                    val target = next.resolve(name).resolve(source.relativize(path).toString())
                    if (path.isDirectory()) Files.createDirectory(target, FOLDER) else Files.createFile(target, FILE).also { Files.write(it, Files.readAllBytes(path)) }
                }
            }
        }
        val old = home.resolve(".skills.kp-old")
        delete(old)
        if (home.resolve("skills").exists()) Files.move(home.resolve("skills"), old, ATOMIC_MOVE)
        Files.move(next, home.resolve("skills"), ATOMIC_MOVE)
        delete(old)
    }

    /** `bin/` replaced by exactly the seat's programs, each 0700: built beside it, then swapped in; the old one removed. */
    private fun replacePrograms(home: Path, programs: Map<String, Path>) {
        val next = home.resolve(".$PROGRAMS.kp-build")
        delete(next)
        Files.createDirectory(next, FOLDER)
        programs.forEach { (name, source) -> Files.write(Files.createFile(next.resolve(name), PROGRAM), Files.readAllBytes(source)) }
        val old = home.resolve(".$PROGRAMS.kp-old")
        delete(old)
        if (home.resolve(PROGRAMS).exists()) Files.move(home.resolve(PROGRAMS), old, ATOMIC_MOVE)
        Files.move(next, home.resolve(PROGRAMS), ATOMIC_MOVE)
        delete(old)
    }

    private fun delete(path: Path) {
        if (path.exists()) path.toFile().deleteRecursively().also { if (!it) throw IOException("$path cannot be removed") }
    }

    private fun quote(word: String) = "'" + word.replace("'", "'\\''") + "'"

    companion object {
        const val PACKAGING = "agents/packaging/claude.yaml"
        /** The home's folder of programs, and the credential helper's name in it (contracts.md §4.4, Amendment 35). */
        const val PROGRAMS = "bin"
        const val HELPER = "git-credential-keporkak"
        /** The seat's two programs, and the checkout's folder they are copied from. */
        val SEAT_PROGRAMS = listOf(HELPER, "gh")
        private const val PROGRAM_SOURCES = "seat"
        /** What every `deny:` word that leaves one project file writable has in its name (contracts.md §10). */
        private const val OWN_FILE_WORD = "-beyond-own-"
        /** The word, and the first part of each word, that fences a seat's writes in the project (contracts.md §10). */
        private const val WRITE_PROJECT = "write-project"
        /** The border a pin stage's coder is built without (S4.5). */
        const val PIN_FILES = "pin-files"
        private val FOLDER = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        private val FILE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        private val PROGRAM = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    }
}
