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

    "live.rollout_complete stays unknown; a fact not the live target's is not answered here" {
        world({ NamespaceAnswer.Absent("none") }).observe(FactRef("live.rollout_complete", emptyMap()), "KP/P4/S4.1") shouldBe null
        world({ NamespaceAnswer.Absent("none") }).observation(FactRef("stage.live", emptyMap()), "KP/P4/S4.1") shouldBe null
    }
})
