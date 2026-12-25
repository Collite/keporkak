package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * review-002's four follow-ups to S1.1 (KT-a S1.3 T4), each a case of `cast-check` over [Artefacts.cast]: exit 1 asserted
 * in the five rule cases whose lines S1.1 asserted alone · a role key that is no id · a day that is no day of the
 * calendar · a tone's `default: false`.
 */
class TheFollowUpsSpec : FunSpec({
    /** `cast-check` over [Artefacts.cast] with [changes] (a path to its new text, or null to take it out); the folder taken off. */
    fun check(changes: Map<String, String?>): Ran {
        val files = (Artefacts.cast + changes.filterValues { it != null }.mapValues { it.value!! }) - changes.filterValues { it == null }.keys
        return withCast(files) { folder ->
            val ran = entry(listOf("cast-check", "--cast", "$folder/cast"), disk, { null }, StandIn())
            Ran(ran.printed.map { it.replace("$folder/cast/", "") }, ran.exit, ran.errors)
        }
    }

    /** [path] of [Artefacts.cast] with [old] replaced by [new]. */
    fun edit(path: String, old: String, new: String) = mapOf("cast/$path" to Artefacts.cast.getValue("cast/$path").replace(old, new))

    test("the cast of the specs holds") {
        check(emptyMap()) shouldBe Ran(emptyList(), 0)
    }

    test("makes-crafts, own-type, tone-default, granted-by and id-unique each exit 1") {
        check(edit("crafts/design/CRAFT.md", "makes: [design]", "makes: [design, plan]")).exit shouldBe 1
        check(edit("types/findings/TYPE.md", "personality: reviewer\n", "")).exit shouldBe 1
        check(edit("tones/watson.md", "default: true\n", "")) shouldBe Ran(listOf("tones: tone-default: no tone is the default; exactly one says default: true"), 1)
        check(edit("resources/project-repo.md", "granted_by: project-owner", "granted_by: bora")).exit shouldBe 1
        check(mapOf("cast/tones/holmes.md" to Artefacts.cast.getValue("cast/tones/watson.md").replace("default: true\n", ""))).exit shouldBe 1
    }

    test("a role key that is no id fails as field-shape") {
        check(edit("markers.yaml", "marks:", "  Second_Role: {identities: []}\nmarks:")) shouldBe
            Ran(listOf("markers.yaml: field-shape: roles has the key 'Second_Role', not an id"), 1)
    }

    test("a day that is no day of the calendar fails, and a leap day passes") {
        check(edit("types/plan/TYPE.md", "since: 2026-12-21", "since: 2026-13-45")) shouldBe
            Ran(listOf("types/plan/TYPE.md: field-shape: instance.since is '2026-13-45', not a day (yyyy-mm-dd)"), 1)
        check(edit("types/plan/TYPE.md", "since: 2026-12-21", "since: 2026-02-29")).exit shouldBe 1
        check(edit("types/plan/TYPE.md", "since: 2026-12-21", "since: 2028-02-29")) shouldBe Ran(emptyList(), 0)
    }

    test("a tone's default: false fails; §2.6 writes it ?true") {
        check(mapOf("cast/tones/holmes.md" to "---\nform: 1\nkind: tone\nid: holmes\ndefault: false\n---\n## How you speak\n")) shouldBe
            Ran(listOf("tones/holmes.md: field-shape: default is 'false', not one of true"), 1)
    }
})
