package kp.daemon

import kp.daemon.seats.Roots
import kp.ops.App
import kp.ops.Asked
import kp.ops.GitHubApps
import kp.ops.Minted
import java.net.URI

/**
 * `just apps --check` (contracts.md §2.2 "For S4.20", §12, Amendment 89; P3's retro, row 7; D-137): what GitHub holds compared
 * with what `pool/` names, both ways, for the office's Apps of §9's block `github:`.
 *
 * - *An App's permissions.* What GitHub grants each App (`GET /app`, read with its claim: no token) against what `pool/`
 *   names for it — every permission of `github.seats` whose seat is that App's, at the highest level any of them names.
 *   A permission GitHub grants that `pool/` names for none of its seats, or at a higher level, fails it; so does one
 *   `pool/` names that GitHub does not grant, or grants lower. `metadata: read` is granted to every App by GitHub, and is
 *   not compared.
 * - *Each ruleset's options.* Every ruleset of every repository the Apps' installations reach — read with a token of
 *   `metadata: read`, one minted for each App to list what it reaches and read with that — rule by rule: a rule's type and
 *   each of its parameters is an option, and an option `pool/` does not name fails it. `pool/` names no ruleset option
 *   today: every option of every ruleset fails it, until a rule edit names them.
 *
 * It reads; it changes nothing on GitHub, prints no token, key or claim, and mints only the reading tokens above. Exit 0
 * when nothing differs, 1 otherwise — a read that fails among it, which it names.
 */
object AppsCheck {
    /** Compares, for [office], GitHub at [api] with [rules]' `pool/`, printing each line through [print]; 0 when nothing differs. */
    fun run(rules: InForceRules, office: String, api: URI = GitHubApps.GITHUB, print: (String) -> Unit): Int {
        val pool = rules.ruleSet.pool
        val block = pool.github ?: return 1.also { print("pool/offices.yaml has no block github:") }
        val entry = pool.offices[office] ?: return 1.also { print("pool/offices.yaml names no office '$office'") }
        val keys = Roots.of(entry.roots).secrets.resolve("apps")
        val apps = GitHubApps(keys, api)
        val differs = ArrayList<String>()
        fun fail(line: String) { differs += line; print("  FAIL $line") }
        print("apps --check: what GitHub holds for ${block.organization}'s Apps, against what pool/ names — read with the keys in $keys")
        val reaching = LinkedHashMap<String, kp.ops.Token>()
        for ((identity, ids) in block.apps) {
            val app = App(identity, ids.app, ids.installation)
            val seats = block.seats.filterValues { it.app == identity }
            val named = HashMap<String, String>()
            seats.values.forEach { seat -> seat.permissions.forEach { (name, level) -> if (rank(level) > rank(named[name])) named[name] = level } }
            val forSeats = seats.toSortedMap().keys.joinToString(", ").ifEmpty { "no seat" }
            when (val granted = apps.permissions(app)) {
                is Asked.Failed -> fail("$identity: its permissions could not be read — ${granted.reason}")
                is Asked.Ok -> {
                    val held = granted.value - METADATA
                    print("  $identity (for $forSeats) — GitHub grants ${listed(held)}; pool/ names ${listed(named)}")
                    held.toSortedMap().forEach { (name, level) ->
                        when {
                            name !in named -> fail("$identity: GitHub grants $name $level, which pool/ names for none of its seats ($forSeats)")
                            rank(level) > rank(named[name]) -> fail("$identity: GitHub grants $name $level, where pool/ names $name ${named[name]} ($forSeats)")
                        }
                    }
                    named.toSortedMap().forEach { (name, level) ->
                        if (rank(held[name]) < rank(level)) fail("$identity: pool/ names $name $level ($forSeats), which GitHub ${held[name]?.let { "grants only as $it" } ?: "does not grant"}")
                    }
                }
            }
            when (val minted = apps.mint(app, null, GitHubApps.METADATA)) {
                is Minted.Failed -> fail("$identity: no token to read what it reaches — ${minted.reason}")
                is Minted.Ok -> when (val repositories = apps.repositories(minted.token)) {
                    is Asked.Failed -> fail("$identity: what it reaches could not be read — ${repositories.reason}")
                    is Asked.Ok -> repositories.value.forEach { repository -> reaching.putIfAbsent(repository, minted.token) }
                }
            }
        }
        for ((repository, token) in reaching.toSortedMap()) {
            when (val read = apps.rulesets(token, repository)) {
                is Asked.Failed -> fail("$repository: its rulesets could not be read — ${read.reason}")
                is Asked.Ok -> {
                    print("  $repository — ${read.value.size} ruleset(s)" + read.value.joinToString("") { " · '${it.name}' (${it.id})" })
                    read.value.forEach { ruleset ->
                        ruleset.rules.forEach { rule ->
                            val options = listOf(rule.type) + rule.parameters.map { "${rule.type}.$it" }
                            options.forEach { option -> fail("$repository: ruleset '${ruleset.name}' (${ruleset.id}) holds the option $option, which pool/ does not name") }
                        }
                    }
                }
            }
        }
        print(if (differs.isEmpty()) "apps --check: what GitHub holds is what pool/ names" else "apps --check: ${differs.size} difference(s) between GitHub and pool/")
        return if (differs.isEmpty()) 0 else 1
    }

    /** The permission every App holds, which GitHub grants and no role asks for. */
    private const val METADATA = "metadata"

    /** A level's rank: none, `read`, `write`, `admin`. */
    private fun rank(level: String?): Int = when (level) {
        null -> 0
        "read" -> 1
        "write" -> 2
        "admin" -> 3
        else -> 1
    }

    private fun listed(permissions: Map<String, String>): String =
        permissions.toSortedMap().entries.joinToString(", ") { "${it.key} ${it.value}" }.ifEmpty { "nothing" }
}
