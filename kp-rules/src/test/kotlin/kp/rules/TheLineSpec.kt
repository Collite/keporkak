package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.4 T1 — the line in the loader (contracts.md §3 "For S5.4", Amendment 129; architecture.md §10.11 item 8). Per role,
 * optional: `reports_to` and `asks_first`, each a role of the engagement; `outside`, the prose of what lies outside its rights;
 * `beside`, true for a role beside the line. `reports_to` has no circle. A rule set without them loads as today. The seam: the
 * loader, on master's files with one edit. `daemon` and `mailroom` are on no line, on master or after this stage's edit.
 */
class TheLineSpec : StringSpec({
    val daemon = "  daemon:\n"
    val mailroom = "  mailroom:\n"

    fun loaded(vararg edits: Pair<String, String>): Engagement {
        var text = filesOnMaster().getValue(ENGAGEMENT)
        edits.forEach { (from, to) -> check(from in text) { "'$from' is not in $ENGAGEMENT" }; text = text.replaceFirst(from, to) }
        return when (val loaded = Rules.load(filesOnMaster() + (ENGAGEMENT to text))) {
            is Loaded.Valid -> loaded.ruleSet.engagement
            is Loaded.Invalid -> error(loaded.problems.joinToString("\n"))
        }
    }

    "the four forms are read, each where the role writes it" {
        val engagement = loaded(daemon to "$daemon    reports_to: bora\n    asks_first: principal\n    outside: decide\n    beside: true\n")
        engagement.roles.getValue("daemon") shouldBe engagement.roles.getValue("daemon").copy(reportsTo = "bora", asksFirst = "principal", outside = "decide", beside = true)
        engagement.roles.getValue("mailroom").let { listOf(it.reportsTo, it.asksFirst, it.outside, it.beside) } shouldBe listOf(null, null, null, false)
    }

    "the manager of a sender — a seat of a role, or the role — is its role's asks_first before its reports_to; none off the line" {
        val engagement = loaded(daemon to "$daemon    reports_to: bora\n    asks_first: principal\n", mailroom to "$mailroom    reports_to: daemon\n")
        engagement.managerOf("daemon") shouldBe "principal"
        engagement.managerOf("mailroom") shouldBe "daemon"
        engagement.managerOf("mailroom-2") shouldBe "daemon"
        engagement.managerOf("bora") shouldBe null
        engagement.managerOf("nobody-1") shouldBe null
    }

    "a reports_to or an asks_first that names no role of the engagement is reported" {
        problemsAfter(ENGAGEMENT, daemon, "$daemon    reports_to: nobody\n") shouldContainExactly listOf("$ENGAGEMENT: daemon: reports_to names unknown role 'nobody'")
        problemsAfter(ENGAGEMENT, daemon, "$daemon    asks_first: nobody\n") shouldContainExactly listOf("$ENGAGEMENT: daemon: asks_first names unknown role 'nobody'")
    }

    "a circle of reports_to is reported once, at each role of it" {
        problemsAfter(ENGAGEMENT, daemon, "$daemon    reports_to: mailroom\n").let { once ->
            once shouldBe emptyList()
        }
        val files = filesOnMaster()
        val text = files.getValue(ENGAGEMENT).replaceFirst(daemon, "$daemon    reports_to: mailroom\n").replaceFirst(mailroom, "$mailroom    reports_to: daemon\n")
        Rules.load(files + (ENGAGEMENT to text)).problems.map { it.toString() } shouldContainExactly listOf(
            "$ENGAGEMENT: daemon: reports_to goes round in a circle: daemon → mailroom → daemon",
            "$ENGAGEMENT: mailroom: reports_to goes round in a circle: mailroom → daemon → mailroom",
        )
        problemsAfter(ENGAGEMENT, daemon, "$daemon    reports_to: daemon\n") shouldContainExactly
            listOf("$ENGAGEMENT: daemon: reports_to goes round in a circle: daemon → daemon")
    }

    "beside is true or false, and the forms are text" {
        problemsAfter(ENGAGEMENT, daemon, "$daemon    beside: yes\n") shouldContainExactly listOf("$ENGAGEMENT: daemon: beside must be true or false")
        problemsAfter(ENGAGEMENT, daemon, "$daemon    outside: [a, b]\n") shouldContainExactly listOf("$ENGAGEMENT: daemon: outside must be text")
    }
})
