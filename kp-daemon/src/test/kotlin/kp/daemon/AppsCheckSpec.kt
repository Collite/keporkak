package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kp.ops.FakeApp
import kp.ops.FakeApps
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.20 T1, T6 — `just apps --check` (contracts.md §2.2 "For S4.20", §12, Amendment 89; P3's retro, row 7; D-137): what
 * GitHub holds against what `pool/` names, both ways. The seam: [AppsCheck.run] on master's rules — `panda`'s secrets a
 * folder of the spec's — against the fake GitHub ([FakeApps]), whose four Apps hold, as the pool stands, what `github.seats`
 * names for their seats and nothing else, each reaching the three repositories, which hold no ruleset. Assumed of the real
 * GitHub, which no spec reaches: `GET /app` answers the App's `permissions`, `metadata: read` among them; a repository's
 * rulesets are listed to a token of `metadata: read` and each is read whole by its id, its rules with `type` and `parameters`.
 */
class AppsCheckSpec : StringSpec({
    "as the pool stands, the fake GitHub passes: every App's permissions are what pool/ names, and no ruleset holds an option" {
        Checked().use { checked ->
            checked.run() shouldBe 0
            checked.lines.last() shouldBe "apps --check: what GitHub holds is what pool/ names"
            checked.lines.filter { "FAIL" in it }.shouldBeEmpty()
        }
    }

    "an App's permission pool/ does not name fails it, by name" {
        Checked(extra = mapOf("kp-coder" to mapOf("issues" to "write"))).use { checked ->
            checked.run() shouldBe 1
            checked.lines shouldContain "  FAIL kp-coder: GitHub grants issues write, which pool/ names for none of its seats (coder)"
        }
    }

    "a ruleset's option pool/ does not name fails it, by name — an option GitHub added without notice is the case (D-137)" {
        Checked().use { checked ->
            checked.apps.rulesets("kp-toy", listOf(buildJsonObject {
                put("id", 28059173); put("name", "a pull request and green checks, for everyone")
                put("rules", JsonArray(listOf(buildJsonObject {
                    put("type", "pull_request")
                    put("parameters", buildJsonObject { put("required_approving_review_count", 0); put("require_extra_approval_for_unattributed_changes", true) })
                })))
            }))
            checked.run() shouldBe 1
            checked.lines shouldContain "  FAIL Collite/kp-toy: ruleset 'a pull request and green checks, for everyone' (28059173) holds the option pull_request.require_extra_approval_for_unattributed_changes, which pool/ does not name"
        }
    }

    "what pool/ names and GitHub lacks fails it too" {
        Checked().use { checked ->
            checked.apps.withdraw("kp-coder", "checks")
            checked.run() shouldBe 1
            checked.lines shouldContain "  FAIL kp-coder: pool/ names checks read (coder), which GitHub does not grant"
        }
    }

    "it reads, changes nothing and mints no token it does not need: one token of metadata: read for each App, and no token printed" {
        Checked().use { checked ->
            checked.run() shouldBe 0
            val requests = checked.apps.requests
            requests.filter { it.method != "GET" }.map { "${it.method} ${it.target} ${it.body}" } shouldBe
                checked.apps.issued.map { "POST /app/installations/${it.app.installation}/access_tokens {\"permissions\":{\"metadata\":\"read\"}}" }
            checked.apps.issued.size shouldBe 4
            checked.apps.issued.forEach { issued -> checked.lines.none { issued.token in it } shouldBe true }
        }
    }
})

/**
 * Master's rules with `panda`'s secrets a folder of the spec's, and the fake GitHub's four Apps made as `pool/` names them:
 * each holds the permissions of `github.seats` whose seats are its own, the highest level of each — and the [extra] the case
 * gives it.
 */
private class Checked(extra: Map<String, Map<String, String>> = emptyMap()) : AutoCloseable {
    private val folder: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "apps-check-")
    private val root: Path = TestOffice.copyOfTheRules().also { root ->
        val offices = root.resolve("pool/offices.yaml")
        offices.writeText(offices.readText().replace(Regex("(?m)^      secrets: .*$"), "      secrets: \"${folder.resolve("secrets")}\""))
    }
    private val rules: InForceRules = InForceRules.of(RuleFiles(root).read()).first ?: error("the copy's rules are not valid")
    val apps: FakeApps = FakeApps.start(folder.resolve("secrets/apps")).also { apps ->
        val block = rules.ruleSet.pool.github!!
        block.apps.forEach { (identity, ids) ->
            val named = HashMap<String, String>()
            block.seats.values.filter { it.app == identity }.forEach { seat ->
                seat.permissions.forEach { (name, level) -> if (named[name] != "write") named[name] = level }
            }
            apps.add(FakeApp(identity, ids.app, ids.installation, identity, named + extra[identity].orEmpty(), REPOSITORIES))
        }
        // Each repository holds no ruleset, as GitHub answers it: an empty list.
        REPOSITORIES.forEach { apps.rulesets(it, emptyList()) }
    }
    val lines = ArrayList<String>()

    fun run(): Int = AppsCheck.run(rules, "panda", apps.api) { lines += it }

    override fun close() = apps.close()
}

private val REPOSITORIES = listOf("keporkak", "kp-toy", "project")
