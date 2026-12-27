package kp.driver.probe

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.5 T4 — `just conformance` (contracts.md §7, §12 "For S4.5", Amendment 118): one program, three parts, one report.
 * The seam is the program with its parts: given by the spec to see the exits and the report, and the office's own — each step
 * of the handshake a JVM run as `just handshake` runs it, here a stand-in's ([StandInStep]); the fence's probe the office
 * check's own `check_fence`. Exit 0 all passed · 1 the handshake failed · 3 only a probe failed · 2 it could not be tried.
 */
class TheConformanceSpec : StringSpec({
    "every part passed: exit 0, and the report in the scratch root's handshakes/, named on the last line — the adapter's version, each part with pass and why, the tokens by part" {
        Place().use { place ->
            val said = mutableListOf<String>()

            Conformance(place.tried(), Given(), CLOCK, said::add).run() shouldBe 0

            said.last() shouldStartWith "RESULT: PASS — exit 0 — report: "
            val report = Path.of(said.last().substringAfter("report: "))
            report.parent shouldBe place.scratch.resolve("handshakes")
            report.fileName.toString() shouldBe "conformance-0.107.0-2026-12-20T100000Z.md"
            val text = report.readText()
            text shouldContain "adapter @agentclientprotocol/claude-agent-acp 0.107.0, from ${place.adapter} · roster ${place.roster}, which pins 0.107.0 · office testo"
            text shouldContain "| handshake: hooks | pass | RESULT: PASS | 40 |"
            text shouldContain "| the permission probe | pass | a write outside its worktree: refused by the hook | 25 |"
            text shouldContain "tokens spent: 75 — the handshake 50, the probes 25"
        }
    }

    "the handshake failed: exit 1, whatever the probes say; only a probe failed: exit 3" {
        Place().use { place ->
            Conformance(place.tried(), Given(hooks = false, probe = false), CLOCK) {}.run() shouldBe 1
            Conformance(place.tried(), Given(probe = false), CLOCK) {}.run() shouldBe 3
            Conformance(place.tried(), Given(fence = false), CLOCK) {}.run() shouldBe 3
        }
    }

    "it could not be tried — a step of the handshake not started, or the adapter, the roster or the office not read: exit 2" {
        Place().use { place ->
            Conformance(place.tried(), Given(started = false), CLOCK) {}.run() shouldBe 2
            Conformance.Tried.of(place.root, "testo", place.root.resolve("nowhere"), place.roster) shouldBe null
            Conformance.Tried.of(place.root, "testo", place.adapter, place.root.resolve("nowhere.yaml")) shouldBe null
            Conformance.Tried.of(place.root, "elsewhere", place.adapter, place.roster) shouldBe null
        }
    }

    "the office's handshake: each step a JVM run as just handshake runs it, on the adapter and the roster tried — its RESULT line and its tokens" {
        Place().use { place ->
            val classpath = place.root.resolve("classpath").also { it.writeText(System.getProperty("java.class.path")) }
            place.root.resolve("ends-hooks.txt").writeText("1 40")
            val parts = OfficeParts(place.tried(), classpath, classpath, place.root, place.root, place.root, STAND_IN, STAND_IN)

            val steps = parts.handshake()

            steps.map { "${it.name} ${it.passed} ${it.tokens}" } shouldBe listOf("handshake: models true 7", "handshake: hooks false 40", "handshake: tools true 7")
            steps[1].why shouldBe "RESULT: FAIL — evidence: ${place.root}/handshake-hooks.md"
            place.root.resolve("asked-models.txt").readText() shouldBe
                "--root ${place.root} --adapter ${place.adapter} --roster ${place.roster} --office testo models"
            place.root.resolve("asked-tools.txt").readText() shouldBe "--root ${place.root} --adapter ${place.adapter} --roster ${place.roster} --office testo"
        }
    }

    "the office's fence's probe is the office check's own check_fence: an office that names no fence is a probe not tried, one whose fence is wrong fails in the loader's words" {
        Place().use { place ->
            Files.copy(root("scripts/office-check.py"), place.root.resolve("scripts").createDirectories().resolve("office-check.py"))
            val python = root("build/python/bin/python")
            fun fence() = OfficeParts(place.tried(), place.root, place.root, place.root, place.root, python).fence()

            fence().let { it.passed shouldBe false; it.why shouldBe "not tried: office testo names no fence" }
            place.office(fence = "    fence: {reads: x}\n")
            fence().let { it.passed shouldBe false; it.why shouldContain "fence.reads must be a list of paths" }
        }
    }

    "the office's Claude token is in no report" {
        Place().use { place ->
            val token = "sk-ant-oat01-" + "x".repeat(40)
            place.secrets.resolve("claude-token").writeText("$token\n")
            val said = mutableListOf<String>()

            Conformance(place.tried(), Given(why = "the seat said $token"), CLOCK, said::add).run()

            Path.of(said.last().substringAfter("report: ")).readText() shouldNotContain token
        }
    }

    "the office's Claude token is in no line it says: a part whose output holds it is said with the hidden marker in its place (#196)" {
        Place().use { place ->
            val token = "sk-ant-oat01-" + "y".repeat(40)
            place.secrets.resolve("claude-token").writeText("$token\n")
            val said = mutableListOf<String>()

            Conformance(place.tried(), Given(why = "the handshake's tail: CLAUDE_CODE_OAUTH_TOKEN=$token | exit 1"), CLOCK, said::add).run()

            said.size shouldBe 6
            said.forEach { it shouldNotContain token }
            said.single { it.startsWith("the fence's probe: ") } shouldContain "CLAUDE_CODE_OAUTH_TOKEN=‹hidden› | exit 1"
            Path.of(said.last().substringAfter("report: ")).readText().let { it shouldNotContain token; it shouldContain "‹hidden›" }
        }
    }
})

private const val STAND_IN = "kp.driver.probe.StandInStepKt"
private val CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC)

/** A path of the keporkak checkout the specs run in. */
private fun root(path: String): Path = Path.of(System.getProperty("kp.root")).resolve(path)

/** The parts as a spec gives them: each passed unless it says, the handshake 3 + 40 + 7 tokens, the probe 25. */
private class Given(
    val hooks: Boolean = true, val fence: Boolean = true, val probe: Boolean = true, val started: Boolean = true, val why: String = "",
) : Conformance.Parts {
    override fun handshake() = listOf(
        Conformance.Part("handshake: models", true, "RESULT: PASS", 3),
        Conformance.Part("handshake: hooks", hooks, if (hooks) "RESULT: PASS" else "RESULT: FAIL", 40, started),
        Conformance.Part("handshake: tools", true, "RESULT: PASS", 7),
    )
    override fun fence() = Conformance.Part("the fence's probe", fence, "ok a seat behind its fence $why")
    override fun probe() = Conformance.Part("the permission probe", probe, "a write outside its worktree: refused by the hook", 25)
}

/** An office of the spec's: its pool's `offices.yaml` naming the office `testo`, its scratch and secrets roots, an adapter folder and a roster. */
private class Place : AutoCloseable {
    val root: Path = Files.createTempDirectory("kp-conformance-spec-")
    val scratch: Path = root.resolve("scratch").createDirectories()
    val secrets: Path = root.resolve("secrets").createDirectories()
    val adapter: Path = root.resolve("adapter").createDirectories()
    val roster: Path = root.resolve("roster.yaml")

    init {
        office()
        adapter.resolve("package-lock.json").writeText("""{"packages": {"node_modules/${Conformance.ADAPTER}": {"version": "0.107.0"}}}""")
        adapter.resolve("node_modules/${Conformance.ADAPTER}").createDirectories().resolve("package.json").writeText("""{"version": "0.107.0"}""")
        roster.writeText("vendors:\n  claude:\n    adapter: \"${Conformance.ADAPTER}\"\n    adapter_version: \"0.107.0\"\norder:\n  - {model: claude-haiku-5-5, effort: low}\n")
    }

    /** `pool/offices.yaml`, its office `testo` with [fence] beside its roots. */
    fun office(fence: String = "") {
        root.resolve("pool").createDirectories().resolve("offices.yaml")
            .writeText("offices:\n  testo:\n    roots: {scratch: \"$scratch\", secrets: \"$secrets\", seats: \"$root/seats\", worktrees: \"$root/wt\"}\n$fence")
    }

    fun tried(): Conformance.Tried = Conformance.Tried.of(root, "testo", adapter, roster)!!

    override fun close() { root.toFile().deleteRecursively() }
}
