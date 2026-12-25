package kp.cast

/**
 * What the specs of `artefact-check` and `walk` share (KT-a S1.3): a small cast that holds, written under `cast/` of a
 * temporary checkout, and a stand-in for the program a check command starts — it records each call and answers as told.
 */
object Artefacts {
    private const val PERSONALITY_HEADINGS = "## How you work\n## What you may write\n## When you stop\n"

    /** A type's TYPE.md with [crafts], [requires], [since] and the `check` mapping [check], in flow style. */
    fun type(id: String, crafts: String, requires: String, check: String, since: String = "2026-12-21", personality: String? = null) =
        "---\nform: 1\nkind: type\nid: $id\ncrafts: $crafts\n" + (personality?.let { "personality: $it\n" } ?: "") +
            "requires: $requires\ninstance: {many: true, since: $since}\ncheck: $check\n---\n## What it is\n## A reader checks\n"

    /**
     * The cast: crafts design and planning; the types design (no check beyond `type`), plan (requires design; five
     * fields, two headings, two sections), stage-list (requires plan and design; a check command) and findings (the
     * reviewer's own, requires plan); the title designer (author; planning, with mapping unwritten).
     */
    val cast: Map<String, String> = mapOf(
        "cast/markers.yaml" to "form: 1\nroles:\n  project-owner: {identities: [\"owner@example.org\"]}\nmarks:\n  Ratified: [project-owner]\n",
        "cast/personalities/author.md" to "---\nform: 1\nkind: personality\nid: author\nsquads: [design]\n---\n$PERSONALITY_HEADINGS",
        "cast/personalities/reviewer.md" to "---\nform: 1\nkind: personality\nid: reviewer\nsquads: [design]\nown_types: [findings]\n---\n$PERSONALITY_HEADINGS",
        "cast/crafts/design/CRAFT.md" to "---\nform: 1\nkind: craft\nid: design\nmakes: [design]\nhandles: []\nresources: [project-repo]\nmade_from: []\n---\n## How\n",
        "cast/crafts/planning/CRAFT.md" to "---\nform: 1\nkind: craft\nid: planning\nmakes: [plan, stage-list]\nhandles: []\nresources: [project-repo]\nmade_from: []\n---\n## How\n",
        "cast/resources/project-repo.md" to "---\nform: 1\nkind: resource\nid: project-repo\ngranted_by: project-owner\nborder: read-write\n---\n## What it is\n## How a worker reaches it\n",
        "cast/tones/watson.md" to "---\nform: 1\nkind: tone\nid: watson\ndefault: true\n---\n## How you speak\n",
        "cast/types/design/TYPE.md" to type("design", "[design]", "[]", "{front_matter: [type], headings: []}"),
        "cast/types/plan/TYPE.md" to type(
            "plan", "[planning]", "[design]",
            "{front_matter: [type, effort, state, made_from, date], headings: [\"## 1. Phases\", \"## 2. Stages\"], sections: [plan, status]}",
        ),
        "cast/types/stage-list/TYPE.md" to type(
            "stage-list", "[planning]", "[plan, design]", "{front_matter: [type, date], headings: [], command: scripts/list-check}",
        ),
        "cast/types/findings/TYPE.md" to type("findings", "[]", "[plan]", "{front_matter: [type], headings: []}", personality = "reviewer"),
        "cast/types/design/template.md" to "",
        "cast/types/plan/template.md" to "",
        "cast/types/stage-list/template.md" to "",
        "cast/types/findings/template.md" to "",
        "cast/titles/designer.md" to "---\nform: 1\nkind: title\nid: designer\npersonality: author\ncrafts: [planning]\nunwritten: [mapping]\nlenses: []\n---\n",
    )

    /** A plan that keeps its type: §3's fields, both forms of `made_from`, a field beyond §3, both headings with their sections. */
    val plan = """
        ---
        type: plan
        effort: KT-a
        state: draft
        made_from:
          - kt/design/design.md
          - {path: kt/design/frame.md, at: 3f9c0a17be21}
        date: 2026-12-22
        persona: planner
        ---
        # The plan

        ## 1. Phases {#plan}
        One phase.

        ## 2. Stages {#status}
        One stage.
    """.trimIndent() + "\n"
}

/** A stand-in for running a program: each call is recorded, and each answered with [answer]. */
class StandIn(private val answer: (Call) -> Output = { Output(ByteArray(0), ByteArray(0), 0) }) : Runner {
    val calls = mutableListOf<Call>()

    override fun invoke(call: Call): Output {
        calls += call
        return answer(call)
    }
}

/** An answer of [exit] whose standard output is [out] and standard error [err]. */
fun answer(exit: Int, out: String = "", err: String = ""): Output = Output(out.encodeToByteArray(), err.encodeToByteArray(), exit)
