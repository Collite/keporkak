package kp.cast

/** The type a plan of the design phase is bound to (kt/contracts.md §6, AF-8). */
const val PLAN_TYPE = "plan-of-the-design-phase"

/** The section that holds the plan's block, and that its mark names: `<plan file>#plan`. */
const val PLAN_SECTION = "plan"

/** The four words of `why` (§6). */
const val REQUIRED = "required"
const val DECIDED = "decided"
const val TAKEN_OVER = "taken-over"
const val MANDATORY = "mandatory"

/** The type of the exit review: exactly one entry of the set is of it (§6). */
const val EXIT_REVIEW = "exit-review"

/** One entry of the set: who makes which paths of which type, why, gated by which ids; [at], one hash a path, only when [why] is taken-over. */
data class PlanEntry(
    val id: String,
    val type: String,
    val paths: List<String>,
    val personality: String,
    val crafts: List<String>,
    val profiles: List<String>,
    val why: String,
    val gatedBy: List<String>,
    val at: List<String>?,
)

/** The block of a plan's section `plan`, read (kt/contracts.md §6): its effort, its outcomes and its set, in the order written. */
data class Plan(val effort: String, val outcomes: List<String>, val set: List<PlanEntry>)

/** A plan read: the value when its form holds, and each breach of its form otherwise. */
class PlanRead(val plan: Plan?, val breaches: List<Breach>)

private val ids = Shape.ListOf(Shape.Id)

/** The form of the block (the list's flag 1): the fields of §6's example. A field it does not know is ignored, as in any artefact (§0). */
private val BLOCK_FORM = Shape.Fields(listOf(
    Field("effort", true, Shape.Text),
    Field("outcomes", true, ids),
    Field("set", true, Shape.ListOf(Shape.Fields(listOf(
        Field("id", true, Shape.Id),
        Field("type", true, Shape.Id),
        Field("paths", true, Shape.ListOf(Shape.Text)),
        Field("by", true, Shape.Fields(listOf(
            Field("personality", true, Shape.Id),
            Field("crafts", true, ids),
            Field("profiles", true, ids),
        ))),
        Field("why", true, Shape.OneOf(listOf(REQUIRED, DECIDED, TAKEN_OVER, MANDATORY))),
        Field("gated_by", true, ids),
        Field("at", false, Shape.Either(Shape.Text, Shape.ListOf(Shape.Text))),
    )))),
))

/** A hash of §4: 12 hex digits, lower case. */
private val planHash = Regex("[0-9a-f]{12}")

/**
 * The plan of the design phase in the file [text] (kt/contracts.md §6; the list's flag 1), read with no printing: the
 * section `plan` holds exactly one fenced `yaml` block, read by the cast's reader into its effort, outcomes and set.
 * Its breaches: the section missing or there twice (`section-missing`, `section-twice`), no block or two (`plan-block`),
 * a field missing (`field-missing`) or of the wrong shape (`field-shape`) — `at` only with `taken-over`, required with it,
 * one hash of §4 a path; an id twice in the set. [Unreadable] when the block is no YAML.
 */
fun readPlan(text: String): PlanRead {
    val split = frontMatter(text.removePrefix("\uFEFF"))
    val body = readBody(split.body, split.bodyLine)
    val ranges = body.sections(PLAN_SECTION)
    when {
        ranges.isEmpty() -> return PlanRead(null, listOf(Breach("section-missing", "no heading '## … {#$PLAN_SECTION}'; the plan's block stands in its section $PLAN_SECTION")))
        ranges.size > 1 -> return PlanRead(null, listOf(Breach("section-twice", "the section $PLAN_SECTION stands at lines ${ranges.joinToString(", ") { "${it.first}" }}; an id stands once")))
    }
    val yaml = blocks(body.lines.filter { it.number in ranges.single() }).filter { it.language == "yaml" }
    when {
        yaml.isEmpty() -> return PlanRead(null, listOf(Breach("plan-block", "the section $PLAN_SECTION holds no fenced yaml block; it holds exactly one (kt/contracts.md §6)")))
        yaml.size > 1 -> return PlanRead(null, listOf(Breach(
            "plan-block", "the section $PLAN_SECTION holds ${yaml.size} fenced yaml blocks, at lines ${yaml.joinToString(", ") { "${it.line}" }}; it holds exactly one (kt/contracts.md §6)",
        )))
    }
    val block = yaml.single()
    val tree = try {
        readYaml(block.text)
    } catch (refused: Unreadable) {
        throw Unreadable("the block of the section $PLAN_SECTION, at line ${block.line}, is not YAML that the program reads: ${refused.message}")
    }
    val shaped = holdShape(BLOCK_FORM, tree, PLAN_SECTION).filter { it.rule != "field-unknown" }
    if (shaped.isNotEmpty()) return PlanRead(null, shaped)

    val fields = (tree as Tree.Mapping).entries
    fun scalar(value: Tree?) = (value as Tree.Scalar).text
    fun scalars(value: Tree?) = (value as Tree.Sequence).items.map { (it as Tree.Scalar).text }
    val breaches = mutableListOf<Breach>()
    val seen = mutableSetOf<String>()
    val set = (fields.getValue("set") as Tree.Sequence).items.mapIndexed { index, item ->
        val entry = (item as Tree.Mapping).entries
        val at = "$PLAN_SECTION.set[$index]"
        val id = scalar(entry["id"])
        if (!seen.add(id)) breaches += Breach("field-shape", "$at.id '$id' stands twice in the set; an id is unique in it")
        val why = scalar(entry["why"])
        val paths = scalars(entry["paths"])
        val hashes = when (val written = entry["at"]) {
            null -> null
            is Tree.Scalar -> listOf(written.text)
            else -> scalars(written)
        }
        when {
            why == TAKEN_OVER && hashes == null -> breaches += Breach("field-missing", "$at.at is missing; with why: $TAKEN_OVER the entry has one hash a path")
            why != TAKEN_OVER && hashes != null -> breaches += Breach("field-shape", "$at.at stands only with why: $TAKEN_OVER; the entry's why is '$why'")
            hashes != null -> {
                val listed = entry["at"] is Tree.Sequence
                hashes.forEachIndexed { number, hash ->
                    if (!planHash.matches(hash)) breaches += Breach("field-shape", "$at.at${if (listed) "[$number]" else ""} is '$hash', not a hash of §4: 12 hex digits, lower case")
                }
                if (hashes.size != paths.size) {
                    breaches += Breach("field-shape", "$at.at holds ${hashes.size} ${if (hashes.size == 1) "hash" else "hashes"} for ${paths.size} ${if (paths.size == 1) "path" else "paths"}; one hash a path, in the order of paths")
                }
            }
        }
        val by = (entry.getValue("by") as Tree.Mapping).entries
        PlanEntry(id, scalar(entry["type"]), paths, scalar(by["personality"]), scalars(by["crafts"]), scalars(by["profiles"]), why, scalars(entry["gated_by"]), hashes)
    }
    if (breaches.isNotEmpty()) return PlanRead(null, breaches)
    return PlanRead(Plan(scalar(fields["effort"]), scalars(fields["outcomes"]), set), emptyList())
}

/**
 * §6's rules over [plan] and [cast] (the list's flag 2), each with a rule id of its own; [profile] says whether the
 * profile of a name is there (contracts §2.4: `docs/profiles/<name>.md` under the checkout that holds the cast):
 * - `plan-type`: every outcome and every entry's type is a type of the cast;
 * - `plan-personality`: every `by.personality` is a personality of the cast;
 * - `plan-closure`: each type of the closure of `outcomes` by `requires` — [closure], `walk`'s own — has an entry that is
 *   `required` or `taken-over`; an id that a type of the closure requires and the cast does not hold is named, with that
 *   type (S3.2 flag 7); a closure a cycle of `requires` ends cannot be judged, and is a breach;
 * - `plan-requires`: a `required` entry's `gated_by` holds, for each type its type requires, an entry of that type;
 * - `plan-gated-by`: `gated_by` names ids of the set, and has no cycle;
 * - `plan-exit-review`: exactly one entry is of the type `exit-review`, its `why` `mandatory`, gated by every other id;
 * - `plan-crafts`: `by.crafts` holds every craft of the entry's type, and names only crafts of the cast;
 * - `plan-profiles`: each name of `by.profiles` is a profile that is there.
 */
fun planRules(plan: Plan, cast: Cast, profile: (String) -> Boolean): List<Breach> {
    val breaches = mutableListOf<Breach>()
    fun breach(rule: String, text: String) = breaches.add(Breach(rule, text))
    fun where(index: Int) = "$PLAN_SECTION.set[$index]"
    val typeOf = plan.set.associate { it.id to it.type }

    plan.outcomes.filter { cast.find("type", it) == null }.forEach { breach("plan-type", "$PLAN_SECTION.outcomes: '$it' is no type of the cast") }
    plan.set.forEachIndexed { index, entry ->
        if (cast.find("type", entry.type) == null) breach("plan-type", "${where(index)}: type '${entry.type}' is no type of the cast")
    }

    plan.set.forEachIndexed { index, entry ->
        if (cast.find("personality", entry.personality) == null) {
            breach("plan-personality", "${where(index)}: by.personality '${entry.personality}' is no personality of the cast")
        }
    }

    val walked = closure(cast, plan.outcomes)
    val covered = plan.set.filter { it.why == REQUIRED || it.why == TAKEN_OVER }.map { it.type }.toSet()
    walked.cycle?.let { breach("plan-closure", "$PLAN_SECTION.outcomes: their closure by requires cannot be taken: requires has a cycle, ${it.joinToString(" → ")} (cast-check's requires-cycle)") }
    // S3.2 flag 7 (#264): an id a type of the closure requires that is no type of the cast; an outcome that is none is plan-type's.
    walked.missing.forEach { (id, from) ->
        if (from != null) breach("plan-closure", "$PLAN_SECTION.outcomes: the type '${from.name}' of their closure by requires names the type '$id', and types/$id/TYPE.md is not there")
    }
    walked.types.map { it.name }.filter { it !in covered }.forEach {
        breach("plan-closure", "$PLAN_SECTION.outcomes: the type '$it' is in the closure of the outcomes by requires, and no entry of it is $REQUIRED or $TAKEN_OVER")
    }

    plan.set.forEachIndexed { index, entry ->
        if (entry.why != REQUIRED) return@forEachIndexed
        val type = cast.find("type", entry.type) ?: return@forEachIndexed
        type.list("requires").filter { required -> entry.gatedBy.none { typeOf[it] == required } }.forEach {
            breach("plan-requires", "${where(index)}: it is $REQUIRED, its type '${entry.type}' requires '$it', and gated_by names no entry of type '$it'")
        }
    }

    plan.set.forEachIndexed { index, entry ->
        entry.gatedBy.filter { it !in typeOf }.forEach { breach("plan-gated-by", "${where(index)}: gated_by names '$it', no id of the set") }
    }
    val edges = plan.set.associate { entry -> entry.id to entry.gatedBy.filter { it in typeOf }.distinct().sorted() }
    parts(edges).forEach { part ->
        shortestWayBack(part.min(), edges, part)?.let { breach("plan-gated-by", "$PLAN_SECTION.set: gated_by has a cycle: ${it.joinToString(" → ")}") }
    }

    val exits = plan.set.withIndex().filter { it.value.type == EXIT_REVIEW }
    when (exits.size) {
        0 -> breach("plan-exit-review", "$PLAN_SECTION.set: no entry of type $EXIT_REVIEW; the set holds exactly one, $MANDATORY, gated by every other entry")
        1 -> {
            val (index, exit) = exits.single()
            if (exit.why != MANDATORY) breach("plan-exit-review", "${where(index)}: the exit review's why is '${exit.why}'; it is $MANDATORY")
            val ungated = plan.set.map { it.id }.filter { it != exit.id && it !in exit.gatedBy }
            if (ungated.isNotEmpty()) {
                breach("plan-exit-review", "${where(index)}: the exit review is not gated by ${ungated.joinToString(", ") { "'$it'" }}; it is gated by every other entry")
            }
        }
        else -> breach("plan-exit-review", "$PLAN_SECTION.set: ${exits.size} entries of type $EXIT_REVIEW (${exits.joinToString(", ") { where(it.index) }}); the set holds exactly one")
    }

    plan.set.forEachIndexed { index, entry ->
        val type = cast.find("type", entry.type)
        type?.list("crafts")?.filter { it !in entry.crafts }?.forEach {
            breach("plan-crafts", "${where(index)}: by.crafts lacks '$it', a craft of the type '${entry.type}'")
        }
        entry.crafts.filter { cast.find("craft", it) == null }.forEach { breach("plan-crafts", "${where(index)}: by.crafts names '$it', no craft of the cast") }
    }

    plan.set.forEachIndexed { index, entry ->
        entry.profiles.filterNot(profile).forEach {
            breach("plan-profiles", "${where(index)}: by.profiles names '$it', and docs/profiles/$it.md is not there beside the cast")
        }
    }
    return breaches
}
