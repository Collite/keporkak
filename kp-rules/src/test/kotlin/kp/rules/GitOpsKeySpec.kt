package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.2 T2 — `pool/offices.yaml`'s `gitops` (contracts.md §9, §7 "For S4.2", Amendment 99): an office may name, per live
 * target, its GitOps repository and branch — `gitops: {<live target>: {repo: <a name under repos>, branch: <branch>}}`. Optional;
 * a target that is not one of the office's `live_targets`, a repo that is not under its `repos`, an empty branch are each
 * refused by the load in the words `scripts/check-rules.py` and `just office-check` use. No office names one before P6.
 */
class GitOpsKeySpec : StringSpec({
    "no office of master names one: each reads none" {
        val offices = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.pool.offices
        offices.values.map { it.gitops } shouldBe offices.values.map { emptyMap<String, GitOps>() }
    }

    "a live target of the office, a repo under its repos and a branch: read as written" {
        val files = filesOnMaster()
        val text = files.getValue(OFFICES).replaceFirst(QA, "$QA\n    gitops: {bp-dsk: {repo: kp-toy, branch: deploy/bp-dsk}}")
        val loaded = Rules.load(files + (OFFICES to text))
        loaded.problems shouldBe emptyList()
        (loaded as Loaded.Valid).ruleSet.pool.offices.getValue("panda").gitops shouldBe mapOf("bp-dsk" to GitOps("kp-toy", "deploy/bp-dsk"))
    }

    "a target not of live_targets, a repo not under repos, an empty branch, another key: each refused in its words" {
        mapOf(
            "{bp-prod: {repo: kp-toy, branch: main}}" to "gitops: 'bp-prod' is not one of the office's live_targets",
            "{bp-dsk: {repo: olymp, branch: main}}" to "gitops.bp-dsk: repo 'olymp' is not one of the office's repos",
            "{bp-dsk: {repo: kp-toy, branch: ''}}" to "gitops.bp-dsk: branch must not be empty",
            "{bp-dsk: {repo: kp-toy}}" to "gitops.bp-dsk: branch must not be empty",
            "{bp-dsk: {repo: kp-toy, branch: main, path: clusters}}" to "gitops.bp-dsk: unknown field 'path'",
            "{bp-dsk: kp-toy}" to "gitops.bp-dsk must be {repo, branch}",
            "[bp-dsk]" to "gitops must map live targets to {repo, branch}",
        ).forEach { (value, problem) ->
            problemsAfter(OFFICES, QA, "$QA\n    gitops: $value") shouldBe listOf("pool/offices.yaml: panda: $problem")
        }
    }
}) {
    private companion object {
        const val QA = "qa: {vendor: claude}"
    }
}
