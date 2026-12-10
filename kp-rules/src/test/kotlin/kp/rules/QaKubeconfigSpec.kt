package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.1 T1 — `pool/offices.yaml`'s `qa.kubeconfig` (contracts.md §9, Amendment 85; D-207, D-208): the file an office's
 * QA seat is given as `KUBECONFIG`, as the daemon's load reads it — a path, absolute or `~/…`, and no other key beside
 * `vendor`. The path is no secret; the file is, and nothing here reads it.
 */
class QaKubeconfigSpec : StringSpec({
    "dsk names its kubeconfig as written; panda, which leaves the key out, names none" {
        val offices = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.pool.offices
        offices.getValue("dsk").qaKubeconfig shouldBe "~/.config/keporkak/secrets/kube/live.yaml"
        offices.getValue("panda").qaKubeconfig shouldBe null
    }

    "a path absolute or from the office user's home passes" {
        problemsAfter(OFFICES, QA, "qa: {vendor: claude, kubeconfig: /etc/keporkak/kube.yaml}") shouldBe emptyList()
        problemsAfter(OFFICES, QA, "qa: {vendor: claude, kubeconfig: ~/kube/live.yaml}") shouldBe emptyList()
    }

    "a kubeconfig that is no path is a problem: a number, a null, a map, a relative path, another user's home, a ':'" {
        listOf("5", "", "{file: x}", "kube/live.yaml", "~kp/live.yaml", "\"/a:b\"").forEach { value ->
            problemsAfter(OFFICES, QA, "qa: {vendor: claude, kubeconfig: $value}") shouldBe listOf("pool/offices.yaml: panda: $NO_PATH")
        }
    }

    "any other key of qa: is unknown" {
        problemsAfter(OFFICES, QA, "qa: {vendor: claude, kube: ~/live.yaml}") shouldBe listOf("pool/offices.yaml: panda: unknown field 'qa.kube'")
    }
}) {
    private companion object {
        const val QA = "qa: {vendor: claude}"
        const val NO_PATH = "qa.kubeconfig must be a path, absolute or ~/…, holding no ':'"
    }
}
