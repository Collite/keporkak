package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.engine.Datum
import kp.engine.FactRef
import kp.facts.LiveTarget
import kp.facts.NamespaceAnswer

/**
 * KP/P4/S4.1 T5 — the live target's facts as the service answers them (contracts.md §4.4, §2.2 "For S4.1", Amendment 85).
 * The seam: [LiveWorld] on the pool of the checkout — dsk names `qa.kubeconfig` and one live target — with a reader of the
 * spec's own in place of the cluster tool, which `LiveFactsSpec` reads on the faked tool and `TheQaSeatSpec` through the
 * service. What counts: a target that cannot be asked is unknown, never absent.
 */
class LiveWorldSpec : StringSpec({
    val pool = InForceRules.of(RuleFiles(checkout).read()).first!!.ruleSet.pool
    val asked = mutableListOf<String>()
    val said = mutableListOf<String>()
    fun world(answer: (String) -> NamespaceAnswer, with: kp.rules.Pool = pool) = LiveWorld.of("dsk", path = "", say = { said += it }) { tool, kubeconfig, context ->
        asked += "$context $kubeconfig"
        LiveTarget { name -> answer(name) }
    }.also { it.reading { with } }

    /**
     * S4.2 T5: `live.rollout_complete(bp-dsk, v0.2.0)` asked about KP/P4/S4.2 on dsk with [r]'s GitOps repository as its `gitops`.
     * S4.28: dsk names a fence in the pool in force; the reading's own cases take its entry without one — an office without a
     * fence runs a recipe as before — and the fence's case gives it [fence] and a `bwrap` first on the runner's path, [bwrap].
     */
    fun Rollouts.observe(log: List<kp.model.Envelope>, gitops: Map<String, kp.rules.GitOps> = mapOf("bp-dsk" to kp.rules.GitOps("olymp", "deploy")),
                         limit: java.time.Duration = java.time.Duration.ofSeconds(30), fence: kp.rules.OfficeFence? = null, bwrap: java.nio.file.Path? = null): Datum? {
        val dsk = pool.offices.getValue("dsk")
        val entry = dsk.copy(repos = dsk.repos + ("olymp" to main.toString()), gitops = gitops, seatPath = listOf(this.toolsPath()),
            roots = dsk.roots + ("worktrees" to worktrees.toString()), fence = fence)
        val path = listOfNotNull(bwrap?.toString(), System.getenv("PATH")).joinToString(":")
        val live = LiveWorld.of("dsk", path = "", say = { said += it }, environment = System.getenv() + mapOf("GH_TOKEN" to "ghs_notarealtoken0123456789", "PATH" to path), limit = limit) { _, _, _ ->
            LiveTarget { error("no namespace is asked for a rollout") }
        }
        live.reading({ pool.copy(offices = pool.offices + ("dsk" to entry)) }, { log })
        return live.observe(FactRef("live.rollout_complete", mapOf("target" to Datum.Text("bp-dsk"), "pin" to Datum.Text("v0.2.0"))), "KP/P4/S4.2")
    }
    val absent = FactRef("live.namespace_absent", emptyMap())

    beforeTest { asked.clear(); said.clear() }

    "asked about a message's stage, the stage's namespace on the office's one target, with the pool's kubeconfig as its path" {
        val names = mutableListOf<String>()
        world({ names += it; NamespaceAnswer.Absent("none") }).observe(absent, "KP/P4/S4.1") shouldBe Datum.Bool(true)
        names shouldBe listOf("qa-kp-p4-s4-1")
        asked shouldBe listOf("bp-dsk ${System.getProperty("user.home")}/.config/keporkak/secrets/kube/live.yaml")
        world({ NamespaceAnswer.Present("stands") }).observe(FactRef("live.namespace_absent", mapOf("name" to Datum.Text("qa-x"))), null) shouldBe Datum.Bool(false)
    }

    "a target that cannot be asked is unknown — null, and the journal says why — never absent" {
        world({ NamespaceAnswer.Failed("Unable to connect to the server") }).observe(absent, "KP/P4/S4.1") shouldBe null
        said.single() shouldContain "Unable to connect to the server"
        world({ NamespaceAnswer.Failed("x") }).view.observe(absent, "KP/P4/S4.1") shouldBe null
    }

    "an office with no qa.kubeconfig, or with two live targets, is unknown and no target is asked" {
        val dsk = pool.offices.getValue("dsk")
        world({ NamespaceAnswer.Absent("none") }, pool.copy(offices = pool.offices + ("dsk" to dsk.copy(qaKubeconfig = null)))).observe(absent, "KP/P4/S4.1") shouldBe null
        world({ NamespaceAnswer.Absent("none") }, pool.copy(offices = pool.offices + ("dsk" to dsk.copy(liveTargets = listOf("a", "b"))))).observe(absent, "KP/P4/S4.1") shouldBe null
        asked.shouldBeEmpty()
        said.map { it.substringAfter(" — ") } shouldBe listOf("pool/offices.yaml gives office 'dsk' no qa.kubeconfig", "office 'dsk' names 2 live targets: which one is asked would be a guess")
    }

    "a fact not the live target's is not answered here" {
        world({ NamespaceAnswer.Absent("none") }).observation(FactRef("stage.live", emptyMap()), "KP/P4/S4.1") shouldBe null
    }

    // KP/P4/S4.2 T5 (contracts.md §7 "For S4.2", Amendment 99): the last gitops.roll of the pin that ended ok on the target's
    // GitOps repository, from the log; none — false, nothing run; else `just verify-deploy` through the runner in a detached
    // worktree at that roll's commit, with the way to the target a live fact has, within its limit — and no worktree left.
    "live.rollout_complete: no roll of the pin ended ok — false, and nothing is run" {
        Rollouts().use { r ->
            r.observe(log = listOf(r.op("gitops.roll", "failed"), r.op("gitops.roll", "ok", pin = "v0.1.0", sha = r.rolled))) shouldBe Datum.Bool(false)
            r.observe(log = listOf(r.op("gitops.roll", "ok", target = "bp-other", sha = r.rolled))) shouldBe Datum.Bool(false)
            r.seen().shouldBeEmpty()
            r.left().shouldBeEmpty()
        }
    }

    "live.rollout_complete: the recipe runs at the last such roll's commit, with the target and the kubeconfig — exit 0 true, 1 false, any other or too long unknown; no worktree is left" {
        Rollouts().use { r ->
            val log = listOf(r.op("gitops.roll", "ok", sha = r.first), r.op("gitops.roll", "ok", sha = r.rolled))
            r.observe(log = log) shouldBe Datum.Bool(true)
            r.seen() shouldBe listOf("verify-deploy bp-dsk v0.2.0 at ${r.rolled} in ${r.worktrees.toRealPath().resolve("olymp-kp-p4-s4.2-rollout")} " +
                "target bp-dsk kubeconfig ${System.getProperty("user.home")}/.config/keporkak/secrets/kube/live.yaml tokens 0")
            r.plan("1")
            r.observe(log = log) shouldBe Datum.Bool(false)
            r.plan("3")
            r.observe(log = log) shouldBe null
            r.plan("hold")
            r.observe(log = log, limit = java.time.Duration.ofMillis(800)) shouldBe null
            said.last() shouldContain "did not end within a live fact's limit"
            r.left().shouldBeEmpty()
        }
    }

    // KP/P4/S4.25 T5 (#145; Amendment 99): the roll the fact reads is the last of the pin on the target in the target's GitOps
    // repository — a roll of the same pin on the same target in another repository is not it. The mutant drops the repository's
    // match from lastRoll.
    "live.rollout_complete: a roll of the pin on the target in another repository is not the target's roll — alone, false and nothing run; after the target's, the target's is read (#145)" {
        Rollouts().use { r ->
            r.observe(log = listOf(r.op("gitops.roll", "ok", sha = r.rolled, repository = "elsewhere"))) shouldBe Datum.Bool(false)
            r.seen().shouldBeEmpty()
            r.observe(log = listOf(r.op("gitops.roll", "ok", sha = r.rolled), r.op("gitops.roll", "ok", sha = r.first, repository = "elsewhere"))) shouldBe Datum.Bool(true)
            r.seen().map { it.substringBefore(" in ") } shouldBe listOf("verify-deploy bp-dsk v0.2.0 at ${r.rolled}")
            r.left().shouldBeEmpty()
        }
    }

    // KP/P4/S4.28 T2 (contracts.md §7 "For S4.28", Amendment 108): on an office that names a fence the recipe is never run
    // unfenced — a bwrap that refuses fails the reading: the fact is unknown, the recipe not run, no worktree left.
    "live.rollout_complete on an office with a fence whose bwrap refuses: unknown, the journal says why, and the recipe is not run" {
        Rollouts().use { r ->
            val programs = kp.ops.folder("programs-")
            programs.resolve("bwrap").toFile().apply { writeText("#!/bin/sh\necho 'bwrap: No permissions to create new namespace' >&2\nexit 1\n"); setExecutable(true) }
            r.observe(log = listOf(r.op("gitops.roll", "ok", sha = r.rolled)), fence = kp.rules.OfficeFence(), bwrap = programs) shouldBe null
            said.last() shouldContain "was not run: the office names a fence and $programs/bwrap refused it, exit 1: bwrap: No permissions to create new namespace — nothing was run"
            r.seen().shouldBeEmpty()
            r.left().shouldBeEmpty()
        }
    }

    "live.rollout_complete: a worktree an interrupted reading left is removed by the next; a target with no gitops entry is unknown" {
        Rollouts().use { r ->
            val left = r.worktrees.resolve("olymp-kp-p4-s4.2-rollout")
            kp.ops.git(r.main, "worktree", "add", "--quiet", "--detach", left.toString(), "HEAD")
            r.observe(log = listOf(r.op("gitops.roll", "ok", sha = r.rolled))) shouldBe Datum.Bool(true)
            r.left().shouldBeEmpty()
            r.observe(log = listOf(r.op("gitops.roll", "ok", sha = r.rolled)), gitops = emptyMap()) shouldBe null
            said.last() shouldContain "names no gitops entry for the live target bp-dsk"
        }
    }
})

/**
 * One case's GitOps repository for the fact (S4.2 T5): a remote `olymp.git` with two commits on `deploy` — [first], then
 * [rolled], the roll of `v0.2.0` — its main checkout, the worktrees' root, and the faked `just` on `seat_path`: `verify-deploy`
 * keeps what it saw and ends as [plan] says.
 */
private class Rollouts : AutoCloseable {
    val remote = kp.ops.Remote("olymp.git", mapOf("README.md" to "# olymp\n"))
    val main: java.nio.file.Path = remote.clone("olymp")
    val first: String
    val rolled: String
    val worktrees: java.nio.file.Path = kp.ops.folder("worktrees-")
    private val tools: java.nio.file.Path = kp.ops.folder("tools-")
    private val record = tools.resolve("seen")
    private val planned = tools.resolve("plan")

    init {
        kp.ops.git(main, "checkout", "--quiet", "-b", "deploy")
        kp.ops.write(main, "clusters/bp-dsk/toy-image.yaml", "image: toy-image:v0.1.0\n")
        kp.ops.git(main, "add", "-A"); kp.ops.git(main, "commit", "--quiet", "-m", "v0.1.0")
        first = kp.ops.git(main, "rev-parse", "HEAD")
        kp.ops.write(main, "clusters/bp-dsk/toy-image.yaml", "image: toy-image:v0.2.0\n")
        kp.ops.git(main, "add", "-A"); kp.ops.git(main, "commit", "--quiet", "-m", "v0.2.0")
        rolled = kp.ops.git(main, "rev-parse", "HEAD")
        kp.ops.git(main, "checkout", "--quiet", "master")
        tools.resolve("just").toFile().apply {
            writeText("#!/bin/sh\n[ \"$1\" = verify-deploy ] || exit 9\n" +
                "echo \"$1 $2 $3 at $(git rev-parse HEAD) in $(pwd -P) target ${'$'}KP_LIVE_TARGET kubeconfig ${'$'}KUBECONFIG tokens $(env | cut -d= -f1 | grep -ci token)\" >> '$record'\n" +
                "plan=${'$'}(cat '$planned' 2>/dev/null)\n[ \"${'$'}plan\" = hold ] && exec sleep 60\nexit ${'$'}{plan:-0}\n")
            setExecutable(true)
        }
    }

    fun plan(what: String) = planned.toFile().writeText(what)

    fun toolsPath(): String = tools.toString()

    fun seen(): List<String> = record.toFile().takeIf { it.exists() }?.readLines().orEmpty().filter { it.isNotBlank() }.also { record.toFile().delete() }

    fun left(): List<String> = worktrees.toFile().list().orEmpty().toList() +
        kp.ops.git(main, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1)

    private var seq = 0

    /** A record of the log: [op] ended [phase], its result naming the target, the pin, the repository and the commit. */
    fun op(op: String, phase: String, target: String = "bp-dsk", pin: String = "v0.2.0", sha: String = "0".repeat(40), repository: String = "olymp"): kp.model.Envelope =
        kp.model.Record.read(kotlinx.serialization.json.buildJsonObject {
            put("v", kotlinx.serialization.json.JsonPrimitive(1)); put("seq", kotlinx.serialization.json.JsonPrimitive(++seq))
            put("at", kotlinx.serialization.json.JsonPrimitive("2026-12-13T12:00:00Z")); put("event", kotlinx.serialization.json.JsonPrimitive("op"))
            put("op", kotlinx.serialization.json.JsonPrimitive(op)); put("phase", kotlinx.serialization.json.JsonPrimitive(phase)); put("cause", kotlinx.serialization.json.JsonPrimitive("m-dsk-000001"))
            if (phase == "ok") put("result", kotlinx.serialization.json.JsonObject(mapOf("sha" to sha, "target" to target, "pin" to pin, "repository" to repository, "branch" to "deploy")
                .mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
            if (phase == "failed") put("reason", kotlinx.serialization.json.JsonPrimitive("the push was refused"))
        })

    override fun close() {}
}
