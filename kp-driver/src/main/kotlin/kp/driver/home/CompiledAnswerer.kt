package kp.driver.home

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kp.driver.Answer
import kp.driver.Answerer
import kp.driver.Explained
import kp.driver.PermissionRequest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * The answerer of S2.1's driver, read from the seat's `permissions.json` (contracts.md §4.3, §10): a deny rule denies,
 * naming its border. With no rule, a request that names no path is allowed — the deny rules alone judge it; a read
 * gets the read default; any other request gets the write default for inside or outside what the session may write,
 * by its paths. A request whose paths cannot be read is denied. What a path, a read and each default are, it reads from
 * `permissions.json`; it decides nothing else and reads no rule file.
 */
class CompiledAnswerer(private val seatsRoot: Path) : Answerer {
    override suspend fun answer(request: PermissionRequest): Answer = explained(request).answer

    override suspend fun explained(request: PermissionRequest): Explained {
        val file = seatsRoot.resolve(request.seat.value).resolve("permissions.json")
        val table = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull()
            ?: return Explained(Answer.DENY, "the seat's permissions.json cannot be read")
        val name = request.name ?: return Explained(Answer.DENY, "the request does not name its tool")
        return PermissionTable.of(table)?.decide(name, request.input) ?: Explained(Answer.DENY, "the seat's permissions.json is not in its form")
    }
}

/**
 * `permissions.json`, as the `deny` hook reads it too (hooks/deny): the same rules, matched the same way. A rule
 * denies a call when its `tool` expression matches the tool's whole name, its `command` expression is found in one of
 * the [lines] of the input's `command`, and one of the call's paths matches `path` and not `except`. A call's paths
 * are the fields of its input that `paths` names, resolved against the working directory, `.` and `..` removed — and,
 * beside each, where its links lead it (S4.22, D-249).
 */
internal class PermissionTable private constructor(
    private val workingDirectory: String,
    private val pathFields: List<String>,
    private val read: Regex,
    private val writable: Regex,
    private val defaults: Map<String, Answer>,
    private val rules: List<Rule>,
) {
    private class Rule(val border: String, val tool: Regex, val command: Regex?, val path: Regex?, val except: Regex?)

    fun decide(tool: String, input: JsonElement?): Explained {
        val fields = input as? JsonObject ?: return Explained(Answer.DENY, "its paths cannot be read: the input is not an object")
        val given = pathFields.mapNotNull { fields[it] }
        if (given.any { (it as? JsonPrimitive)?.isString != true || it.content.isEmpty() }) return Explained(Answer.DENY, "its paths cannot be read")
        val written = given.map { (it as JsonPrimitive).content }
        // A path is judged as it is written and where its links lead it (S4.22, D-249), as hooks/deny judges it: either form
        // a rule covers denies, and a write is inside only when both forms are.
        if (written.any { '\n' in it }) return Explained(Answer.DENY, "one of its paths holds a line break")
        val leads = written.map {
            when (val led = leads(it)) {
                is Led.At -> led.path
                Led.Loop -> return Explained(Answer.DENY, LOOP)
                Led.Unread -> return Explained(Answer.DENY, "where one of its paths leads cannot be read")
            }
        }
        val paths = written.map(::normalize) + leads
        val lines = (fields["command"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::lines)
        rules.firstOrNull { rule ->
            rule.tool.matches(tool) &&
                (rule.command == null || (lines != null && lines.any { rule.command.containsMatchIn(it) })) &&
                (rule.path == null || paths.any { rule.path.containsMatchIn(it) && rule.except?.containsMatchIn(it) != true })
        }?.let { return Explained(Answer.DENY, "border ${it.border}") }
        return when {
            paths.isEmpty() -> Explained(Answer.ALLOW, "no path, and no deny rule covers it")
            read.matches(tool) -> Explained(defaults.getValue(READ), "a read no deny rule covers")
            paths.all { writable.matches(it) } -> Explained(defaults.getValue(WRITE_INSIDE), "a write inside what the session may write")
            else -> Explained(defaults.getValue(WRITE_OUTSIDE), "a write outside what the session may write")
        }
    }

    /** Where a path leads ([leads]): a place, through a loop of links, or not read. */
    private sealed interface Led {
        class At(val path: String) : Led
        object Loop : Led
        object Unread : Led
    }

    /**
     * Where [path] leads, as hooks/deny reads it with `realpath -m`: made absolute against the working directory, then each
     * name in turn — `..` taken from the place reached so far, a name that is not there kept, and a link that is there
     * followed: where it resolves, as the system resolves it; where it does not — its end missing — by its target's names.
     * A loop (#136) when more than [FOLLOWS] links are followed on one path — the system's own bound, `ELOOP`: a loop of links
     * that keeps the names, and one that grows the path with each turn (`grow -> grow/x`), are both met, and the walk ends at
     * once. A dangling link met twice with other names after it — `d/l/../l/x` — is followed twice, as `realpath -m` follows it.
     */
    private fun leads(path: String): Led = runCatching {
        val names = ArrayDeque((if (path.startsWith("/")) path else "$workingDirectory/$path").split('/'))
        var at = Path.of("/")
        var followed = 0
        while (names.isNotEmpty()) {
            val name = names.removeFirst()
            when (name) {
                "", "." -> {}
                ".." -> at = at.parent ?: at
                else -> {
                    val next = at.resolve(name)
                    at = when {
                        !Files.isSymbolicLink(next) -> next
                        Files.exists(next) -> next.toRealPath()
                        ++followed > FOLLOWS -> return Led.Loop
                        else -> {
                            val target = Files.readSymbolicLink(next).toString()
                            target.split('/').asReversed().forEach(names::addFirst)
                            if (target.startsWith("/")) Path.of("/") else at
                        }
                    }
                }
            }
        }
        Led.At(at.toString())
    }.getOrElse { Led.Unread }

    /** [path] made absolute against the working directory, with `.`, `..` and empty names removed — as hooks/deny does. */
    private fun normalize(path: String): String {
        val names = ArrayDeque<String>()
        for (name in (if (path.startsWith("/")) path else "$workingDirectory/$path").split('/')) {
            when (name) {
                "", "." -> {}
                ".." -> names.removeLastOrNull()
                else -> names.addLast(name)
            }
        }
        return "/" + names.joinToString("/")
    }

    companion object {
        /** The keys of `permissions.json`'s defaults, as the builder writes them from `engagement.yaml:permissions`. */
        private val READ = PermissionDefaults.READ
        private val WRITE_INSIDE = PermissionDefaults.WRITE_INSIDE
        private val WRITE_OUTSIDE = PermissionDefaults.WRITE_OUTSIDE

        /** How many links one path may follow before it is a loop: Linux's own bound, `MAXSYMLINKS`, past which it answers `ELOOP` (#136). */
        const val FOLLOWS = 40

        /** What a path through a loop of links is denied with — hooks/deny's words (#136). */
        const val LOOP = "one of its paths leads through links that cannot be followed"

        /** Java's flag for Unicode's character classes, `UNICODE_CHARACTER_CLASS`, written in the pattern: jq's classes are Unicode's. */
        private const val UNICODE = "(?U)"

        /** A backslash that is not itself escaped, at a line's end: the shell joins the line to the next. */
        private val CONTINUED = Regex("""(?<!\\)((?:\\\\)*)\\\n""")

        /**
         * A command's lines, each judged on its own, so a command on any line is seen and no pattern runs across a
         * newline (review-011, B1): split at each newline, after the shell's continued lines are joined — as hooks/deny.
         */
        fun lines(command: String): List<String> = CONTINUED.replace(command, "$1").split('\n')

        fun of(table: JsonObject): PermissionTable? = runCatching {
            val defaults = table.getValue("defaults").jsonObject
            fun answer(key: String) = when ((defaults.getValue(key) as JsonPrimitive).content) {
                "allow" -> Answer.ALLOW
                "deny" -> Answer.DENY
                else -> error("$key is neither allow nor deny")
            }
            fun text(key: String) = (table.getValue(key) as JsonPrimitive).also { check(it.isString) }.content
            val rules = table.getValue("rules").jsonArray.map { item ->
                val rule = item.jsonObject
                fun text(key: String) = (rule[key] as? JsonPrimitive)?.contentOrNull
                // A rule is matched with Unicode's classes, as hooks/deny's jq matches each of its fields (S4.32 T2): a command's `\s` is
                // every blank of Unicode's — a no-break space after a word is a blank to both (TheLiveTargetWordsSpec).
                fun regex(key: String) = text(key)?.let { Regex(UNICODE + it) }
                Rule((rule.getValue("border") as JsonPrimitive).content, regex("tool")!!, regex("command"), regex("path"), regex("except"))
            }
            val directory = text("working_directory").trimEnd('/').ifEmpty { "/" }
            val paths = table.getValue("paths").jsonArray.map { (it as JsonPrimitive).also { field -> check(field.isString) }.content }
            PermissionTable(directory, paths, Regex(text("read")), Regex(text("writable")),
                listOf(READ, WRITE_INSIDE, WRITE_OUTSIDE).associateWith(::answer), rules)
        }.getOrNull()
    }
}
