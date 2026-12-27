package kp.cast

import io.kotest.matchers.shouldBe
import okio.Path
import okio.Path.Companion.toPath

/**
 * What the specs of the plan of the design phase and of `gate` share (KT-a S2.3; kt/contracts.md §6, §7; the list's flag
 * 9): the second fixture cast, `fixtures/design-phase/cast` — the types of §6's example with their `requires`, a craft
 * that names two resources, the type `exit-review` — with `docs/profiles/` beside it; a plan as §6's example writes it;
 * and a project repository built in a temporary folder by real `git`, its identity the owner's, in its own configuration.
 */
object Plans {
    /** The fixture cast, as the specs give it: the module's folder is the JVM's working folder. */
    val cast: Path get() = disk.canonicalize("src/commonTest/fixtures/design-phase/cast".toPath())

    /** Where `gate` finds the plan of `KT-a` (flag 3): the effort's folder, then `design/design-phase-plan.md`. */
    const val PLAN = "kt/design/design-phase-plan.md"

    /**
     * §6's example made whole for the fixture cast: the outcome `architecture`, whose closure by `requires` is frame,
     * design and architecture, each `required`; a `decided` detailed design; the exit review gated by every other entry.
     * Entry 1 is gated by nothing (the score), entry 2 by 1, entries 3 and 4 by 2.
     */
    val BLOCK = """
        effort: KT-a
        outcomes: [architecture]
        set:
          - id: 1
            type: frame
            paths: [kt/design/01-frame-and-forks.md, kt/design/02-qb-grill.md]
            by: {personality: author, crafts: [framing], profiles: [keporkak]}
            why: required
            gated_by: []
          - id: 2
            type: design
            paths: [kt/design/design.md]
            by: {personality: author, crafts: [design], profiles: []}
            why: required
            gated_by: [1]
          - id: 3
            type: detailed-design
            paths: [kt/design/detailed-design.md]
            by: {personality: author, crafts: [design], profiles: []}
            why: decided
            gated_by: [2]
          - id: 4
            type: architecture
            paths: [kt/architecture.md, kt/contracts.md]
            by: {personality: author, crafts: [technical-architecture], profiles: [keporkak]}
            why: required
            gated_by: [2]
          - id: 5
            type: exit-review
            paths: [kt/review-001.md]
            by: {personality: reviewer, crafts: [], profiles: []}
            why: mandatory
            gated_by: [1, 2, 3, 4]
    """.trimIndent() + "\n"

    /** The status table: no command reads it (FC-17). */
    const val STATUS = "| id | state |\n|---|---|\n| 1 | draft |\n| 2 | draft |\n"

    /** A plan of the design phase whose section `plan` holds [block] — fenced as `yaml` — with prose around it. */
    fun plan(block: String = BLOCK, prose: String = "The set, and what gates each entry.", status: String = STATUS): String =
        "---\ntype: plan-of-the-design-phase\neffort: KT-a\nstate: draft\nmade_from: []\ndate: 2026-12-27\n---\n" +
            "# The plan of the design phase\n\n## 1. The plan {#plan}\n$prose\n\n```yaml\n$block```\n\n## 2. The status {#status}\n$status"

    /** [BLOCK] with each pair's first text, which must be there, made its second. */
    fun block(vararg changes: Pair<String, String>): String = changes.fold(BLOCK) { text, (old, new) ->
        check(old in text) { "the block holds no '$old'" }
        text.replace(old, new)
    }

    /** The paths of the set, each a file of its entry's type: what a repository of the gate's specs holds. */
    val FILES: Map<String, String> = mapOf(
        "kt/design/01-frame-and-forks.md" to "frame", "kt/design/02-qb-grill.md" to "frame", "kt/design/design.md" to "design",
        "kt/design/detailed-design.md" to "detailed-design", "kt/architecture.md" to "architecture", "kt/contracts.md" to "architecture",
        "kt/review-001.md" to "exit-review",
    )

    /** An artefact of [type] whose body is [words]. */
    fun artefact(type: String, words: String) = "---\ntype: $type\n---\n# $words\n\n$words.\n"
}

/** The rule of each finding line `<path>: <rule>: <text>`. */
fun Ran.rules(): List<String> = printed.map { it.split(": ")[1] }

/**
 * Runs `kp-cast <command> --cast <the fixture cast> --project <folder>/project <arguments>` through the writing specs'
 * runner, on [Writes.TODAY]: no `git` reads the seat's configuration.
 */
fun kp(folder: Path, command: String, vararg arguments: String): Ran =
    entry(listOf(command, "--cast", "${Plans.cast}", "--project", "$folder/project") + arguments, disk, { null }, Writes.runner()) { Writes.TODAY }

/**
 * A temporary folder holding `project/`, a repository on `master` whose own configuration names the owner, with the
 * folder `kt/`, every file of [Plans.FILES] and the plan [plan] committed once; given to [use], then removed.
 */
fun <T> withDesign(plan: String = Plans.plan(), use: (Repo, Path) -> T): T = withCast(emptyMap()) { temporary ->
    val folder = disk.canonicalize(temporary)
    disk.createDirectories(folder / "project")
    val repo = Repo(folder / "project")
    repo.git("init", "-q", "-b", "master")
    repo.git("config", "user.name", "someone")
    repo.git("config", "user.email", Repos.OWNER)
    Plans.FILES.forEach { (path, type) -> repo.write(path, Plans.artefact(type, path.substringAfterLast('/').removeSuffix(".md"))) }
    repo.write(Plans.PLAN, plan)
    repo.commit()
    use(repo, folder)
}

/** Holds that [ran] was written: exit 0. */
fun Ran.written(): Ran = also { exit shouldBe 0 }
