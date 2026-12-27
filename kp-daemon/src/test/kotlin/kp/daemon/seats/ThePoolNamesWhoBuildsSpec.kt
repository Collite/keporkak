package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.daemon.InForceRules
import kp.daemon.RuleFiles
import kp.daemon.TestOffice
import kp.daemon.checkRules
import kp.daemon.daemonLoad
import kp.daemon.rewrite
import java.nio.file.Path

/**
 * KP/P4/S4.34 T2 — the pool names who builds (contracts.md §9 "For S4.34", Amendment 121): an office's `installs`, an effort of
 * its own `project.efforts`, as both validators read it — `scripts/check-rules.py --pool` and the daemon's load
 * (`ReadPool.readOffices`) — on a copy of the checkout's pool a case writes. Anything else is refused by both in the same words.
 * An office that names none loads as before.
 */
class ThePoolNamesWhoBuildsSpec : StringSpec({
    "the checkout's dsk installs KP and carries KT; panda names none; both validators pass it" {
        val copy = TestOffice.copyOfTheRules()
        bothSay(copy).shouldBeEmpty()
        val offices = InForceRules.of(RuleFiles(copy).read()).first!!.ruleSet.pool.offices
        offices.getValue("dsk").installs shouldBe "KP"
        offices.getValue("dsk").project.efforts.keys shouldBe setOf("KP", "TOY", "KT", "KB")
        offices.getValue("panda").installs shouldBe null
    }

    "an office without the key loads as today: dsk without it reads as the checkout's dsk but for installs" {
        val without = installs(null)
        bothSay(without).shouldBeEmpty()
        val read = InForceRules.of(RuleFiles(without).read()).first!!.ruleSet.pool.offices.getValue("dsk")
        val checkout = InForceRules.of(RuleFiles(TestOffice.copyOfTheRules()).read()).first!!.ruleSet.pool.offices.getValue("dsk")
        read shouldBe checkout.copy(installs = null)
    }

    "another effort of the office's project is taken" {
        bothSay(installs("KT")).shouldBeEmpty()
        InForceRules.of(RuleFiles(installs("KT")).read()).first!!.ruleSet.pool.offices.getValue("dsk").installs shouldBe "KT"
    }

    // [check-rules.py check_offices · ReadPool.readOffices]
    "an effort the office's project does not name, or what is no effort, is refused by both" {
        listOf("KX", "kp", "[KP]", "''").forEach { value ->
            bothSay(installs(value)) shouldBe twice("pool/offices.yaml: dsk: installs must name an effort of project.efforts")
        }
    }
})

private const val OFFICES = "pool/offices.yaml"

/** dsk's `installs:` line as the pool's hunk writes it. */
private val LINE = Regex("(?m)^    installs: KP\n")

/** A copy of the checkout's rules whose dsk names [value] under `installs`, as the file writes it; null — dsk leaves the key out. */
private fun installs(value: String?): Path = TestOffice.copyOfTheRules().also { rules ->
    rules.resolve(OFFICES).rewrite { text ->
        check(LINE.containsMatchIn(text)) { "the checkout's dsk names no installs" }
        text.replace(LINE, value?.let { "    installs: $it\n" } ?: "")
    }
}

/** What check-rules.py says of [rules], then what the daemon's load says. */
private fun bothSay(rules: Path): List<String> = checkRules(rules) + daemonLoad(rules)

private fun twice(problem: String) = listOf(problem, problem)
