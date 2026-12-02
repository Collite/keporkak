package kp.daemon

import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P3/S3.12 — `pool/offices.yaml` as text, for the specs that read the real pool: where a line stands is read from the
 * file, never written out, and a block is found by its key, not by where it stands or how many offices come before it.
 */

/** The number, from 1, of the one line of [text] that begins with [start]: the line a problem about it names. */
fun lineOf(text: String, start: String): Int {
    val lines = text.lines().withIndex().filter { it.value.startsWith(start) }
    check(lines.size == 1) { "${lines.size} lines begin with '$start', not one" }
    return lines.single().index + 1
}

/** [lineOf] in the file at [file]. */
fun lineOf(file: Path, start: String): Int = lineOf(file.readText(), start)

/** The top-level block [key] of a YAML text: its key's line and every line under it, up to the next top-level line. */
private fun blockOf(text: String, key: String): IntRange {
    val lines = text.lines()
    val first = lines.indexOf("$key:").also { check(it >= 0) { "no top-level '$key:'" } }
    val end = (first + 1 until lines.size).firstOrNull { lines[it].isNotEmpty() && !lines[it].startsWith(" ") } ?: lines.size
    return first until end
}

/** [offices] without its block `github:`, wherever the block stands. */
fun withoutTheGitHubBlock(offices: String): String {
    val lines = offices.lines()
    val block = blockOf(offices, "github")
    return (lines.take(block.first) + lines.drop(block.last + 1)).joinToString("\n")
}

/** [offices] with its block `github:` moved to stand before its block `offices:`. */
fun withTheGitHubBlockFirst(offices: String): String {
    val lines = withoutTheGitHubBlock(offices).lines()
    val github = offices.lines().slice(blockOf(offices, "github"))
    val at = lines.indexOf("offices:")
    return (lines.take(at) + github + lines.drop(at)).joinToString("\n")
}

/** The entry of the office [name] under `offices:`, as the file has it: its key's line and every line under it. */
private fun entryOf(offices: String, name: String): List<String> {
    val lines = offices.lines()
    val first = lines.indexOf("  $name:").also { check(it >= 0) { "no office '$name'" } }
    val end = (first + 1 until lines.size).firstOrNull { lines[it].isNotBlank() && !lines[it].startsWith("    ") } ?: lines.size
    return lines.subList(first, end)
}

/** [offices] with an office [name] added last under `offices:`, its values the first office's. */
fun withOfficeAdded(offices: String, name: String): String {
    val lines = offices.lines()
    val map = blockOf(offices, "offices")
    val first = lines[map.first + 1].trim().removeSuffix(":")
    val added = listOf("  $name:") + entryOf(offices, first).drop(1)
    return (lines.take(map.last + 1) + added + lines.drop(map.last + 1)).joinToString("\n")
}

/** [offices] whose `offices:` holds exactly [names], each with the values of the office [like] as the file has them. */
fun withOffices(offices: String, names: List<String>, like: String = Rehearsed.OFFICE): String {
    val lines = offices.lines()
    val map = blockOf(offices, "offices")
    val template = entryOf(offices, like).drop(1)
    val entries = names.flatMap { listOf("  $it:") + template }
    return (lines.take(map.first + 1) + entries + lines.drop(map.last + 1)).joinToString("\n")
}

/** [offices] whose map `github.seats` is [seats]: the line `  seats:` stays, every line under it is replaced. */
fun withSeats(offices: String, seats: String): String {
    val lines = offices.lines()
    val first = lines.indexOf("  seats:").also { check(it >= 0) { "no '  seats:' in the block github:" } }
    val end = (first + 1 until lines.size).firstOrNull { lines[it].isNotBlank() && !lines[it].startsWith("    ") } ?: lines.size
    return (lines.take(first + 1) + seats.lines() + lines.drop(end)).joinToString("\n")
}

/** [budgets] whose slot limits are [slots], written as the file writes them: `slots: {…}` on one line. */
fun withSlots(budgets: String, slots: String): String {
    val line = Regex("(?m)^slots: \\{.*}$")
    check(line.containsMatchIn(budgets)) { "pool/budgets.yaml has no one-line 'slots: {…}'" }
    return budgets.replace(line, Regex.escapeReplacement("slots: $slots"))
}

/** Rewrites the file at [file] through [change]. */
fun Path.rewrite(change: (String) -> String): Path = also { it.writeText(change(it.readText())) }

/** `check-rules.py --pool` on the pool of [rules] — a copy of the checkout's rules, robots, pool and personas: its `FAIL` lines. */
fun checkRules(rules: Path): List<String> {
    val process = ProcessBuilder(checkout.resolve("build/python/bin/python").toString(), "scripts/check-rules.py", "--pool", rules.resolve("pool").toString())
        .directory(checkout.toFile()).redirectErrorStream(true).start()
    val lines = process.inputStream.bufferedReader().readLines()
    process.waitFor()
    return lines.filter { it.startsWith("FAIL ") }.map { it.removePrefix("FAIL ") }
}

/** The daemon's load of [rules]: the problems that keep its rules out of force. */
fun daemonLoad(rules: Path): List<String> = InForceRules.of(RuleFiles(rules).read()).second.problems.map { it.toString() }

/**
 * `check-rules.py` run on [rules] whole — a copy of the checkout's rules, robots, pool and personas: the walker of the copy,
 * which reads the files beside its own `scripts/` (S3.4). Its `FAIL` lines.
 */
fun walkerOn(rules: Path): List<String> {
    val script = rules.resolve("scripts/check-rules.py")
    if (!script.exists()) checkout.resolve("scripts/check-rules.py").copyTo(script.createParentDirectories())
    val process = ProcessBuilder(checkout.resolve("build/python/bin/python").toString(), script.toString())
        .directory(rules.toFile()).redirectErrorStream(true).start()
    val lines = process.inputStream.bufferedReader().readLines()
    process.waitFor()
    return lines.filter { it.startsWith("FAIL ") }.map { it.removePrefix("FAIL ") }
}

/**
 * Every copy of each of [kinds] wakes its seat, as before S4.8: their `quiet:` taken out of the `message-kinds.yaml` of the
 * rules folder [rules] (contracts.md §2.2, Amendment 61) — for a spec that plays how a copy wakes a seat, with a kind whose
 * copy is quiet now.
 */
fun loud(rules: Path, vararg kinds: String) = rules.resolve("message-kinds.yaml").rewrite { text ->
    kinds.fold(text) { all, kind ->
        val at = all.indexOf("\n  $kind:\n").also { check(it >= 0) { "message-kinds.yaml has no kind $kind" } }
        val end = Regex("\n  [a-z-]+:\n").find(all, at + 1)?.range?.first ?: all.length
        val quiet = Regex("    quiet:\n(    - .*\n)+").find(all.substring(at, end)) ?: error("$kind has no quiet copy")
        all.substring(0, at) + all.substring(at, end).removeRange(quiet.range) + all.substring(end)
    }
}

/**
 * A root of the checkout's — each of its folders linked — but `rules/`, a copy, its copies of [kinds] waking their seats
 * ([loud]): the rules a spec plays a copy's wake on.
 */
fun rootWithLoud(vararg kinds: String): Path {
    val root = java.nio.file.Files.createTempDirectory(checkout.resolve("build").toFile().also { it.mkdirs() }.toPath(), "loud-")
    java.nio.file.Files.list(checkout).use { entries ->
        entries.filter { java.nio.file.Files.isDirectory(it) && it.fileName.toString() !in setOf("rules", "build", ".git", ".gradle") }
            .forEach { java.nio.file.Files.createSymbolicLink(root.resolve(it.fileName.toString()), it) }
    }
    val rules = root.resolve("rules").also { java.nio.file.Files.createDirectories(it) }
    java.nio.file.Files.list(checkout.resolve("rules")).use { files -> files.filter { it.toString().endsWith(".yaml") }.forEach { java.nio.file.Files.copy(it, rules.resolve(it.fileName.toString())) } }
    java.nio.file.Files.createSymbolicLink(rules.resolve("walks"), checkout.resolve("rules/walks"))
    loud(rules, *kinds)
    return root
}
