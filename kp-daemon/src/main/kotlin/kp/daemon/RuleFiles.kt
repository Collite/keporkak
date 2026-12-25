package kp.daemon

import kp.mailroom.RuleTexts
import kp.rules.Loaded
import kp.rules.RuleSet
import kp.rules.Rules
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * The rule set's files in a keporkak checkout, by their path in it (architecture.md §2: reading files is the daemon's):
 * the four rules files, every robot, the three pool files and every persona. [lastRead] is what the last [read] gave —
 * what the mailroom put in force when its start or a reload accepted them.
 */
class RuleFiles(private val root: Path) : RuleTexts {
    @Volatile var lastRead: Map<String, String> = emptyMap()
        private set

    override fun read(): Map<String, String> {
        val rules = RULES.map { root.resolve("rules/$it.yaml") }
        val robots = root.resolve("robots").children { it.name.endsWith(".yaml") }
        val pool = POOL.map { root.resolve("pool/$it.yaml") }
        val personas = root.resolve("agents").children { it.isDirectory() }.map { it.resolve("AGENT.md") }.filter { it.isRegularFile() }
        val texts = (rules + robots + pool + personas).associate { root.relativize(it).toString() to it.readText() }
        return ReadTexts(texts, root, commitOf(root), dirty(root, texts.keys)).also { lastRead = it }
    }

    private fun Path.children(keep: (Path) -> Boolean): List<Path> = if (!isDirectory()) emptyList() else listDirectoryEntries().filter(keep).sortedBy { it.name }

    private companion object {
        val RULES = listOf("stage-lifecycle", "message-kinds", "engagement", "vocabulary")
        val POOL = listOf("roster", "offices", "budgets")
    }
}

/**
 * The texts [RuleFiles.read] gives, and where they were read (KP S5.2 T7): [root]; [commit], its HEAD when [root] is a git
 * checkout's own top folder — null in a folder git does not hold, or one inside another checkout (a spec's under `build/`);
 * [dirty] when a rule file read differs from that commit — changed, or not in it.
 */
class ReadTexts(private val texts: Map<String, String>, val root: Path, override val commit: String?, override val dirty: Boolean) :
    Map<String, String> by texts, kp.mailroom.ReadAt {
    // A map is equal to a map of the same entries, whatever else it carries.
    override fun equals(other: Any?): Boolean = texts == other
    override fun hashCode(): Int = texts.hashCode()
    override fun toString(): String = texts.toString()
}

/** [root]'s HEAD when [root] is the top folder of a git checkout; null otherwise. */
internal fun commitOf(root: Path): String? {
    val top = git(root, "rev-parse", "--show-toplevel")?.let { Path.of(it).toRealPath() } ?: return null
    if (top != root.toRealPath()) return null
    return git(root, "rev-parse", "HEAD")
}

/** Whether any of [files] (paths in [root]) differs from [root]'s HEAD: changed, staged, or not in it. */
private fun dirty(root: Path, files: Collection<String>): Boolean {
    if (commitOf(root) == null || files.isEmpty()) return false
    return git(root, "status", "--porcelain", "--", *files.toTypedArray())?.isNotEmpty() ?: true
}

/**
 * The texts of [files] as the commit [commit] of [root] holds them (`git show <commit>:<path>`), or null when git does not
 * hold the commit, or one of the files in it: what `kp check` judges a stretch of the log under (KP S5.2 T7).
 */
internal fun textsAt(root: Path, commit: String, files: Collection<String>): Map<String, String>? {
    if (git(root, "cat-file", "-e", "$commit^{commit}") == null) return null
    return files.associateWith { file -> git(root, "show", "$commit:$file", trim = false) ?: return null }
}

/** The output of `git -C <root> <arguments…>`, trimmed; null when git fails or is not there. Its error output is not read. */
private fun git(root: Path, vararg arguments: String, trim: Boolean = true): String? = runCatching {
    val process = ProcessBuilder(listOf("git", "-C", root.toString()) + arguments).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
    if (process.waitFor() == 0) (if (trim) out.trim() else out) else null
}.getOrNull()

/**
 * A rule set in force, with its texts and its hash — and [root], the checkout they were read from when [RuleFiles] read them:
 * where `kp check` reads an earlier set from git (KP S5.2 T7).
 */
class InForceRules private constructor(val texts: Map<String, String>, val ruleSet: RuleSet, val hash: String) {
    val root: Path? get() = (texts as? ReadTexts)?.root

    companion object {
        /** The texts through `kp-rules`: the set, or null with its problems. */
        fun of(texts: Map<String, String>): Pair<InForceRules?, Loaded> = when (val loaded = Rules.load(texts)) {
            is Loaded.Valid -> InForceRules(texts, loaded.ruleSet, rulesHash(texts)) to loaded
            is Loaded.Invalid -> null to loaded
        }
    }
}

/**
 * The hash of a rule set (contracts.md §2.2, `rules`): each file's is the SHA-256 of its bytes, in hex; the set's is the
 * SHA-256 of the lines `<path> <file hash>`, sorted by path, each ended by a line feed.
 */
fun rulesHash(texts: Map<String, String>): String =
    sha256(texts.mapValues { (_, text) -> sha256(text.toByteArray(Charsets.UTF_8)) }.toSortedMap().entries.joinToString("") { (path, file) -> "$path $file\n" }.toByteArray(Charsets.UTF_8))

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
