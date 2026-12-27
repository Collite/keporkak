package kp.driver.probe

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlScalar
import com.charleskorn.kaml.yamlMap
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.driver.UsageWeights
import kp.driver.claude.ClaudeAdapter
import java.io.File
import java.math.BigDecimal
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.system.exitProcess

/**
 * `just conformance` (KP/P4/S4.5 T4; contracts.md §7, §12 "For S4.5", Amendment 118; SE-10): one program, three parts, one
 * report — the test of an adapter before the office runs on it.
 *
 * (a) the handshake's steps `models`, `hooks` and `tools`, each as `just handshake` runs it, on the adapter and the roster
 * tried; (b) the fence's probe, as the office check runs it (`check_fence` of `scripts/office-check.py`); (c) the permission
 * probe ([PermissionProbe]). Only (a) blocks: the probes are allowed to fail and report. `--adapter <folder>` and
 * `--roster <file>` say which adapter and roster are tried — a pull request's, installed in a folder of their own — and
 * without them the office's own: `office/adapter` and `pool/roster.yaml` of [root].
 *
 * The report goes to the scratch root's `handshakes/`, `conformance-<adapter's version>-<time>.md`, named on the last line:
 * the adapter's version, each part with pass or fail and why, the tokens spent by each. It spends tokens — (a)'s `hooks`
 * and `tools` and (c): no part of `just check`, and CI never runs it. No token is in the report nor in a line it says: the
 * office's is searched for in each before it is written, and taken out — a part's why too, which may carry a child's output.
 *
 * Exit: 0 every part passed · 1 the handshake failed · 3 only a probe failed · 2 it could not be tried — the adapter, the
 * roster or the office not read, or the handshake not started.
 *
 * Usage: ConformanceKt --root <keporkak checkout> [--office <name>] [--adapter <folder>] [--roster <file>] --handshake <classpath file>
 *        --tools <classpath file> --fake <classpath file> --daemon <installed kp-daemon folder> --python <python>
 */
fun main(args: Array<String>) {
    val options = args.toList().chunked(2).associate { it.first() to it.getOrNull(1) }
    val root = Path.of(options["--root"] ?: ".").toAbsolutePath().normalize()
    val office = options["--office"] ?: InetAddress.getLocalHost().hostName.substringBefore('.')
    val adapter = Path.of(options["--adapter"] ?: root.resolve("office/adapter").toString()).toAbsolutePath().normalize()
    val roster = Path.of(options["--roster"] ?: root.resolve("pool/roster.yaml").toString()).toAbsolutePath().normalize()
    fun given(name: String): Path = Path.of(options[name] ?: run { System.err.println("conformance: $name is needed"); exitProcess(Conformance.NOT_TRIED) }).toAbsolutePath()
    val tried = Conformance.Tried.of(root, office, adapter, roster) ?: exitProcess(Conformance.NOT_TRIED)
    val parts = OfficeParts(tried, given("--handshake"), given("--tools"), given("--fake"), given("--daemon"), given("--python"))
    exitProcess(Conformance(tried, parts, Clock.systemUTC(), ::println).run())
}

/**
 * The program, its parts given: each run once, in order, and the report written whatever they say. [say] is what the
 * program prints: each part as it ends, then the report's name, last.
 */
class Conformance(private val tried: Tried, private val parts: Parts, private val clock: Clock, private val say: (String) -> Unit) {
    /** What is tried, on which office: read before any part runs — what cannot be read is a run that could not be tried. */
    class Tried private constructor(
        val root: Path, val office: String, val adapter: Path, val roster: Path,
        /** The adapter's version as installed in [adapter] — its lock file's, when nothing is installed. */
        val version: String,
        /** The version the roster pins, as `pool/roster.yaml` writes it. */
        val pinned: String?,
        /** The office's scratch root's `handshakes/`, its secrets folder, and its entry in `pool/offices.yaml`. */
        val handshakes: Path, val secrets: Path, val entry: YamlMap,
        /** The roster's cheapest pair, the one the probe's seat runs on. */
        val model: String, val effort: String,
    ) {
        companion object {
            /** What [adapter] and [roster] are, on [office] of [root]'s pool; null — and why, on stderr — when one cannot be read. */
            fun of(root: Path, office: String, adapter: Path, roster: Path): Tried? = runCatching {
                val lock = Json.parseToJsonElement(adapter.resolve("package-lock.json").readText()).jsonObject["packages"]!!.jsonObject["node_modules/$ADAPTER"]!!
                    .jsonObject["version"]!!.jsonPrimitive.content
                val installed = adapter.resolve("node_modules/$ADAPTER/package.json").takeIf { it.exists() }
                    ?.let { Json.parseToJsonElement(it.readText()).jsonObject["version"]!!.jsonPrimitive.content }
                val pool = Yaml.default.parseToYamlNode(roster.readText()).yamlMap
                val pinned = (pool.get<YamlMap>("vendors")?.get<YamlMap>("claude")?.get<YamlNode>("adapter_version") as? YamlScalar)?.content
                val cheapest = pool.get<YamlList>("order")!!.items.first().yamlMap
                val entry = Yaml.default.parseToYamlNode(root.resolve("pool/offices.yaml").readText()).yamlMap.get<YamlMap>("offices")!!.get<YamlMap>(office)
                    ?: error("pool/offices.yaml names no office '$office'")
                val roots = entry.get<YamlMap>("roots")!!
                fun place(name: String) = Path.of(roots.getScalar(name)!!.content.replaceFirst(Regex("^~(?=/|$)"), System.getProperty("user.home")))
                Tried(root, office, adapter, roster, installed ?: lock, pinned, place("scratch").resolve("handshakes"), place("secrets"), entry,
                    cheapest.getScalar("model")!!.content, cheapest.getScalar("effort")!!.content)
            }.getOrElse { System.err.println("conformance: it could not be tried — ${it.message ?: it.javaClass.simpleName}"); null }
        }
    }

    /** One part's end: [passed], and why — or [started] false, when it could not be run at all; the tokens it spent. */
    data class Part(val name: String, val passed: Boolean, val why: String, val tokens: Long = 0, val started: Boolean = true)

    /** The three parts, as the office runs them or as a spec gives them. */
    interface Parts {
        /** (a): `models`, `hooks` and `tools`, in order. */
        fun handshake(): List<Part>
        /** (b): the fence's probe of the office check. */
        fun fence(): Part
        /** (c): the permission probe. */
        fun probe(): Part
    }

    fun run(): Int {
        val handshake = parts.handshake().onEach(::told)
        val probes = listOf(parts.fence(), parts.probe()).onEach(::told)
        val exit = when {
            handshake.isEmpty() || handshake.any { !it.started } -> NOT_TRIED
            handshake.any { !it.passed } -> HANDSHAKE_FAILED
            probes.any { !it.passed } -> PROBE_FAILED
            else -> PASSED
        }
        val at = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS)
        val all = handshake + probes
        val report = buildString {
            appendLine("# Conformance — ${VERDICTS.getValue(exit)} — $at")
            appendLine()
            appendLine("adapter $ADAPTER ${tried.version}, from ${tried.adapter} · roster ${tried.roster}, which pins ${tried.pinned ?: "no version"} · office ${tried.office}")
            appendLine("exit $exit — 0 all passed · 1 the handshake failed · 3 only a probe failed · 2 it could not be tried. Only the handshake blocks; a probe reports (SE-10).")
            appendLine()
            appendLine("| part | result | why | tokens |")
            appendLine("|---|---|---|---|")
            all.forEach { appendLine("| ${it.name} | ${result(it)} | ${it.why.replace("|", "\\|").replace("\n", " · ")} | ${it.tokens} |") }
            appendLine()
            appendLine("tokens spent: ${all.sumOf { it.tokens }} — the handshake ${handshake.sumOf { it.tokens }}, the probes ${probes.sumOf { it.tokens }}")
        }
        val file = tried.handshakes.createDirectories().resolve("conformance-${tried.version}-${at.toString().replace(":", "")}.md")
        file.writeText(hidden(report))
        tell("RESULT: ${VERDICTS.getValue(exit)} — exit $exit — report: $file")
        return exit
    }

    private fun told(part: Part) = tell("${part.name}: ${result(part)} — ${part.why.lines().first()}")

    /** Every line the program says goes out as the report does: the office's token taken out (#196). */
    private fun tell(line: String) = say(hidden(line))

    private fun result(part: Part) = if (!part.started) "not tried" else if (part.passed) "pass" else "fail"

    /** [text] with the office's Claude token taken out, wherever it stands. */
    private fun hidden(text: String): String =
        runCatching { tried.secrets.resolve(PermissionProbe.TOKEN).readText().trim() }.getOrNull()?.takeIf { it.length >= MIN_SECRET }?.let { text.replace(it, HIDDEN) } ?: text

    companion object {
        const val ADAPTER = "@agentclientprotocol/claude-agent-acp"
        const val PASSED = 0
        const val HANDSHAKE_FAILED = 1
        const val NOT_TRIED = 2
        const val PROBE_FAILED = 3
        private val VERDICTS = mapOf(PASSED to "PASS", HANDSHAKE_FAILED to "FAIL: the handshake", NOT_TRIED to "NOT TRIED", PROBE_FAILED to "PASS with a probe that failed")
        private const val MIN_SECRET = 8
        /** What stands where the token stood, in the report and in each line said. */
        const val HIDDEN = "‹hidden›"
    }
}

/**
 * The parts as the office runs them: the handshake's three steps as `just handshake` runs them — a JVM each, on the
 * classpaths [handshake] and [tools] name — the office check's `check_fence` by [python], and the permission probe in
 * this JVM, behind the fence `kp-daemon` gives a seat ([daemon], as the office check asks it), on the adapter tried.
 */
class OfficeParts(
    private val tried: Conformance.Tried,
    private val handshake: Path,
    private val tools: Path,
    private val fake: Path,
    private val daemon: Path,
    private val python: Path,
    /** The handshake's two programs: `just handshake`'s and `just handshake tools`'. */
    private val handshakeMain: String = "kp.driver.handshake.HandshakeKt",
    private val toolsMain: String = "kp.seatapi.handshake.ToolsHandshakeKt",
) : Conformance.Parts {
    override fun handshake(): List<Conformance.Part> = listOf(
        step("handshake: models", handshake, handshakeMain, "models"),
        step("handshake: hooks", handshake, handshakeMain, "hooks"),
        step("handshake: tools", tools, toolsMain),
    )

    /** One step of the handshake, run as `just handshake` runs it, on the adapter and roster tried: its RESULT line, its tokens. */
    private fun step(name: String, classpath: Path, main: String, vararg words: String): Conformance.Part {
        val command = listOf(java(), "-cp", runCatching { classpath.readText().trim() }.getOrElse { return Conformance.Part(name, false, "no classpath at $classpath", started = false) }, main,
            "--root", tried.root.toString(), "--adapter", tried.adapter.toString(), "--roster", tried.roster.toString(), "--office", tried.office) + words
        return when (val ran = Ran.of(command, tried.root, STEP_MINUTES)) {
            null -> Conformance.Part(name, false, "it could not be started", started = false)
            else -> Conformance.Part(name, ran.exit == 0, ran.result() ?: "exit ${ran.exit}: ${ran.tail()}", ran.tokens())
        }
    }

    /** The office check's `check_fence`, loaded from `scripts/office-check.py` and called as its `main` calls it. */
    override fun fence(): Conformance.Part {
        val name = "the fence's probe"
        val call = """
            |import importlib.util, json, sys
            |spec = importlib.util.spec_from_file_location("office_check", sys.argv[1]); check = importlib.util.module_from_spec(spec); spec.loader.exec_module(check)
            |office = check.yaml.load(open(sys.argv[2]).read(), Loader=check.PoolLoader)["offices"][sys.argv[3]]
            |report = check.Report(); check.check_fence(report, sys.argv[3], office, sys.argv[4], sys.argv[5])
            |print(json.dumps({"lines": report.lines, "todo": report.counts["to do"]}))
        """.trimMargin()
        val ran = Ran.of(listOf(python.toString(), "-I", "-c", call, tried.root.resolve("scripts/office-check.py").toString(), tried.root.resolve("pool/offices.yaml").toString(),
            tried.office, fake.toString(), daemon.toString()), tried.root, FENCE_MINUTES) ?: return Conformance.Part(name, false, "the office check could not be run")
        val said = runCatching { Json.parseToJsonElement(ran.out.lines().last { it.startsWith("{") }).jsonObject }.getOrNull()
            ?: return Conformance.Part(name, false, "the office check said nothing it could read: exit ${ran.exit}: ${ran.tail()}")
        val lines = said.getValue("lines").jsonArray.map { it.jsonPrimitive.content }
        return when {
            lines.isEmpty() -> Conformance.Part(name, false, "not tried: office ${tried.office} names no fence")
            else -> Conformance.Part(name, said.getValue("todo").jsonPrimitive.int == 0, lines.joinToString("\n"))
        }
    }

    /** The permission probe, behind the fence `kp-daemon` gives a seat in its folder under the scratch root, removed after. */
    override fun probe(): Conformance.Part {
        val name = "the permission probe"
        val node = System.getenv("PATH").orEmpty().split(':').map { Path.of(it, "node") }.firstOrNull { Files.isExecutable(it) }
            ?: return Conformance.Part(name, false, "not tried: no node on the path")
        val folder = Files.createTempDirectory(tried.handshakes.parent.takeIf { it.isDirectory() } ?: tried.handshakes.createDirectories(), "conformance-probe-")
        return try {
            val fence = fence(folder) ?: return Conformance.Part(name, false, "not tried: office ${tried.office} names no fence")
            val arguments = fence.getOrElse { return Conformance.Part(name, false, "not tried: kp-daemon gave no fence — ${it.message}") }
            val probe = PermissionProbe(
                tried.root, folder, tried.secrets, listOf(node.toString(), tried.adapter.resolve("node_modules/${Conformance.ADAPTER}/dist/index.js").toString()),
                listOf("bwrap") + arguments,
                { seats, answerer, listener -> ClaudeAdapter.driver(tried.secrets.resolve(PermissionProbe.TOKEN), seats, Clock.systemUTC(), answerer, listener) },
                tried.model, tried.effort,
                mapOf("PATH" to "${node.parent}:/usr/local/bin:/usr/bin:/bin", "HOME" to folder.resolve(PermissionProbe.HOME).toString(), "LANG" to "C.UTF-8"),
                weights(),
            )
            val result = runBlocking { probe.run() }
            val said = result.failed ?: result.tried.joinToString("\n") { "${it.ask}: ${it.ending.words} — ${it.detail}" }
            Conformance.Part(name, result.passed, said, result.spent)
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    /**
     * The arguments of `bwrap` before a seat's agent, asked of kp-daemon as the office check asks them (`SeatFenceKt`), for a
     * seat in [folder]; null when the office names no fence.
     */
    private fun fence(folder: Path): Result<List<String>>? {
        val fence = tried.entry.get<YamlMap>("fence") ?: return null
        fun paths(node: YamlNode?): List<String> = (node as? YamlList)?.items?.map { (it as YamlScalar).content }.orEmpty()
        val asked = mutableListOf("--home", System.getProperty("user.home"), "--folder", folder.toString(),
            "--project", tried.entry.get<YamlMap>("project")!!.getScalar("checkout")!!.content, "--keporkak", tried.root.toString())
        paths(fence.get<YamlNode>("reads")).forEach { asked += listOf("--reads", it) }
        paths(fence.get<YamlNode>("writes")).forEach { asked += listOf("--writes", it) }
        paths(tried.entry.get<YamlNode>("seat_path")).forEach { asked += listOf("--seat-path", it) }
        tried.entry.get<YamlMap>("repos")?.entries?.values?.forEach { asked += listOf("--repo", (it as YamlScalar).content) }
        val ran = Ran.of(listOf(java(), "-XX:-UsePerfData", "-cp", "${daemon.resolve("lib")}/*", "kp.daemon.seats.SeatFenceKt") + asked, tried.root, FENCE_MINUTES)
            ?: return Result.failure(IllegalStateException("it could not be run"))
        return if (ran.exit == 0) Result.success(ran.out.split('\u0000')) else Result.failure(IllegalStateException("exit ${ran.exit}: ${ran.tail()}"))
    }

    /** `usage.weights` of the pool's budgets, as the handshake reads them; none — a turn counted at par. */
    private fun weights(): UsageWeights? = runCatching {
        val parts = Yaml.default.parseToYamlNode(tried.root.resolve("pool/budgets.yaml").readText()).yamlMap.get<YamlMap>("usage")!!.get<YamlMap>("weights")!!
        fun part(name: String) = BigDecimal(parts.getScalar(name)!!.content)
        UsageWeights(part("input"), part("output"), part("cache_write"), part("cache_read"))
    }.getOrNull()

    private fun java(): String = Path.of(System.getProperty("java.home"), "bin", "java").toString()

    private companion object {
        const val STEP_MINUTES = 30L
        const val FENCE_MINUTES = 15L
    }
}

/** A command that ran to its end, or was ended at its bound: its exit, and what it printed — standard output, then error. */
internal class Ran(val exit: Int, val out: String, val err: String) {
    /** The `RESULT:` line a handshake ends with. */
    fun result(): String? = out.lines().lastOrNull { it.startsWith("RESULT: ") }

    /** The `tokens spent: <n>` a handshake prints; 0 when it printed none. */
    fun tokens(): Long = out.lines().lastOrNull { it.startsWith(TOKENS) }?.removePrefix(TOKENS)?.trim()?.toLongOrNull() ?: 0

    fun tail(): String = (err + out).lines().filter { it.isNotBlank() }.takeLast(TAIL).joinToString(" | ")

    companion object {
        private const val TOKENS = "tokens spent: "
        private const val TAIL = 3

        /** [command] run in [directory], at most [minutes]; null when it could not be started. Its output is kept in files, never a pipe that fills. */
        fun of(command: List<String>, directory: Path, minutes: Long): Ran? {
            val out = File.createTempFile("kp-conformance-", ".out")
            val err = File.createTempFile("kp-conformance-", ".err")
            return try {
                val process = runCatching { ProcessBuilder(command).directory(directory.toFile()).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                    .redirectOutput(out).redirectError(err).start() }.getOrNull() ?: return null
                val ended = process.waitFor(minutes, TimeUnit.MINUTES)
                if (!ended) process.destroyForcibly().waitFor()
                Ran(if (ended) process.exitValue() else -1, out.readText(), err.readText() + if (ended) "" else "\nended at its bound of $minutes minutes")
            } finally {
                out.delete()
                err.delete()
            }
        }
    }
}
