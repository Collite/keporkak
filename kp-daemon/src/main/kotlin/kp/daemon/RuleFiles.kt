package kp.daemon

import kp.mailroom.RuleTexts
import kp.rules.COMPANY_SETTINGS
import kp.rules.DELEGATIONS
import kp.rules.Loaded
import kp.rules.PROJECT_SETTINGS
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
 *
 * KP S5.8 T1, T2, T3 (architecture.md §10.1; D-421, D-449, D-461): and the two roots beside them — the company's settings, the
 * `settings.yaml` of the folder the office's `company` names, and the project's, the `settings.yaml` at the project checkout's root
 * — each read as the commit of its last settings write holds it, which the log names: never the working file. The office whose
 * entry names those places is [office]; none, no settings are read.
 */
class RuleFiles(private val root: Path, private val office: String? = null) : RuleTexts {
    @Volatile var lastRead: Map<String, String> = emptyMap()
        private set

    override fun read(): Map<String, String> = read(emptyMap())

    override fun read(settings: Map<String, String>): Map<String, String> {
        val texts = product()
        return ReadTexts(texts + settingsAt(settings, texts), root, commitOf(root), dirty(root, texts.keys), settings.filterKeys { it in SCOPES }).also { lastRead = it }
    }

    /** KP S5.8 T7: the settings file of [scope] — `company` or `project` — where the office's pool puts it; null where it names none. */
    fun settingsFile(scope: String): SettingsFile? = places(product())?.file(scope)

    /**
     * KP S5.8 T6: the settings' texts alone, each under the name the rule set takes it by, as the commits [settings] names hold them —
     * what the check of a log reads a stretch's settings at; a scope whose place the office's pool does not name gives none.
     */
    fun settingsAt(settings: Map<String, String>): Map<String, String> = settingsAt(settings, product())

    /**
     * The settings' texts at [settings]' commits, the pool of [texts] naming where; KP S5.10 T1: and each delegation the company's
     * commit holds in its folder's `delegations/`, under `settings/delegations/<id>.yaml` — read at that commit, never the working file.
     */
    private fun settingsAt(settings: Map<String, String>, texts: Map<String, String>): Map<String, String> {
        val places = places(texts) ?: return emptyMap()
        val files = settings.mapNotNull { (scope, commit) -> SCOPES[scope]?.let { name -> places.file(scope)?.let { name to it.at(commit) } } }.toMap()
        val delegations = settings[COMPANY]?.let { commit -> places.file(COMPANY)?.delegationsAt(commit) }.orEmpty()
            .mapKeys { (id, _) -> "$DELEGATIONS$id.yaml" }
        return files + delegations
    }

    /**
     * KP S5.8 T2: each settings file whose working text differs from the text the commit in force holds — changed, made, or taken
     * away by hand — and the line that undoes it; none where they agree. [settings] scope → the commit in force, as the log names it.
     */
    fun strays(settings: Map<String, String>): List<Stray> {
        val places = places(product()) ?: return emptyList()
        return SCOPES.keys.mapNotNull { scope ->
            val file = places.file(scope) ?: return@mapNotNull null
            val working = file.path.takeIf { it.isRegularFile() }?.readText()
            val commit = settings[scope]
            val inForce = commit?.let { file.atOrNull(it) }
            if (working == inForce) return@mapNotNull null
            val undo = when {
                inForce != null -> "git -C ${file.repository} restore --source=$commit -- ${file.inRepository}"
                else -> "rm ${file.path}"
            }
            Stray(scope, file.path, commit, undo)
        }
    }

    /** The product's rule files: the four rules files, every robot, the three pool files and every persona. */
    private fun product(): Map<String, String> {
        val rules = RULES.map { root.resolve("rules/$it.yaml") }
        val robots = root.resolve("robots").children { it.name.endsWith(".yaml") }
        val pool = POOL.map { root.resolve("pool/$it.yaml") }
        val personas = root.resolve("agents").children { it.isDirectory() }.map { it.resolve("AGENT.md") }.filter { it.isRegularFile() }
        return (rules + robots + pool + personas).associate { root.relativize(it).toString() to it.readText() }
    }

    /**
     * Where the settings are: the office's company folder and project checkout, as the pool of [texts] names them; null when the
     * office is none, or the product's files do not load — the set is refused then whatever the settings say.
     */
    private fun places(texts: Map<String, String>): Places? {
        val name = office ?: return null
        val entry = (Rules.load(texts) as? Loaded.Valid)?.ruleSet?.pool?.offices?.get(name) ?: return null
        return Places(entry.company?.let(::home), home(entry.project.checkout))
    }

    private fun Path.children(keep: (Path) -> Boolean): List<Path> = if (!isDirectory()) emptyList() else listDirectoryEntries().filter(keep).sortedBy { it.name }

    /** KP S5.8 T3: the company's folder — its `settings.yaml` — and the project checkout, whose `settings.yaml` is the project's. */
    private class Places(val company: Path?, val project: Path) {
        fun file(scope: String): SettingsFile? = when (scope) {
            COMPANY -> company?.let { SettingsFile(it.resolve(FILE)) }
            PROJECT -> SettingsFile(project.resolve(FILE))
            else -> null
        }
    }

    private companion object {
        val RULES = listOf("stage-lifecycle", "message-kinds", "engagement", "vocabulary")
        val POOL = listOf("roster", "offices", "budgets")
        /** KP S5.8 T1: each scope, by the name the log gives it, and the name the rule set takes its text under. */
        val SCOPES = mapOf(COMPANY to COMPANY_SETTINGS, PROJECT to PROJECT_SETTINGS)
    }
}

/** KP S5.8 T1, T2: the scopes of the settings, as the log and `kp settings` name them, and the one file of each. */
const val COMPANY = "company"
const val PROJECT = "project"
const val FILE = "settings.yaml"

/** `~/…` as the office user's home: the daemon runs as that user. */
private fun home(path: String): Path = if (path == "~" || path.startsWith("~/")) Path.of(System.getProperty("user.home") + path.removePrefix("~")) else Path.of(path)

/**
 * KP S5.8 T2: a settings file — [path] — in the git repository that holds it, [repository], as [inRepository] names it there. What a
 * commit holds of it is what the office reads; the working file is never read as the settings.
 */
class SettingsFile(val path: Path) {
    /** The nearest folder of [path] that is there: a company's folder is made at its first write. */
    private val standing: Path? get() = generateSequence(path.toAbsolutePath().parent) { it.parent }.firstOrNull { it.isDirectory() }
    val repository: Path? by lazy { git(standing ?: return@lazy null, "rev-parse", "--show-toplevel")?.let(Path::of) }
    val inRepository: String? get() = repository?.let { top ->
        val there = standing ?: return@let null
        runCatching { top.toRealPath().relativize(there.toRealPath().resolve(there.relativize(path.toAbsolutePath()))).toString() }.getOrNull()
    }

    /** The text [commit] holds of the file; null when git does not hold the commit, or the file in it. */
    fun atOrNull(commit: String): String? {
        val top = repository ?: return null
        val name = inRepository ?: return null
        return git(top, "show", "$commit:$name", trim = false)
    }

    /**
     * The text [commit] holds of the file, or — where it holds none — a text that is no settings file, which the loader refuses: an
     * office whose log names a commit its checkout does not hold does not go on with other settings in force (T2).
     */
    fun at(commit: String): String = atOrNull(commit) ?: "# the commit $commit holds no $path\n"

    /**
     * KP S5.10 T1, T3: the folder of the company's delegations, `delegations/` beside the file, and each one [commit] holds there —
     * its id (the file's name without `.yaml`) to its text. None where the commit holds no such folder.
     */
    val delegations: Path get() = path.resolveSibling(DELEGATIONS_FOLDER)

    fun delegationsAt(commit: String): Map<String, String> {
        val top = repository ?: return emptyMap()
        val folder = inRepository?.let { Path.of(it).resolveSibling(DELEGATIONS_FOLDER).toString() } ?: return emptyMap()
        val names = git(top, "ls-tree", "--name-only", commit, "--", "$folder/")?.lines()?.filter { it.endsWith(".yaml") }.orEmpty()
        return names.mapNotNull { name -> git(top, "show", "$commit:$name", trim = false)?.let { Path.of(name).fileName.toString().removeSuffix(".yaml") to it } }.toMap()
    }
}

/** KP S5.10 T1: the company's folder of delegations, beside its `settings.yaml`. */
const val DELEGATIONS_FOLDER = "delegations"

/** KP S5.8 T2: a stray change — the working [path] of a [scope]'s settings differs from [commit]'s, the one in force — and the line that [undo]es it. */
data class Stray(val scope: String, val path: Path, val commit: String?, val undo: String) {
    /** As `kp status` and the Admin's notice say it. */
    val line: String get() = "the $scope's settings ${path} differ from ${commit?.let { "the commit in force, ${it.take(12)}" } ?: "none in force"} — a stray change, which changes nothing; undo it: $undo"
}

/**
 * The texts [RuleFiles.read] gives, and where they were read (KP S5.2 T7): [root]; [commit], its HEAD when [root] is a git
 * checkout's own top folder — null in a folder git does not hold, or one inside another checkout (a spec's under `build/`);
 * [dirty] when a rule file read differs from that commit — changed, or not in it. KP S5.8 T1: [settings], scope → the commit
 * its settings were read at.
 */
class ReadTexts(private val texts: Map<String, String>, val root: Path, override val commit: String?, override val dirty: Boolean,
    override val settings: Map<String, String> = emptyMap()) : Map<String, String> by texts, kp.mailroom.ReadAt {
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
    /** KP S5.8 T1: scope → the commit the settings in force were read at. */
    val settings: Map<String, String> get() = (texts as? ReadTexts)?.settings.orEmpty()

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
 * SHA-256 of the lines `<path> <file hash>`, sorted by path, each ended by a line feed. KP S5.8 T1: the settings' texts are
 * files of the set, under their names: the hash covers all three roots.
 */
fun rulesHash(texts: Map<String, String>): String =
    sha256(texts.mapValues { (_, text) -> sha256(text.toByteArray(Charsets.UTF_8)) }.toSortedMap().entries.joinToString("") { (path, file) -> "$path $file\n" }.toByteArray(Charsets.UTF_8))

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
