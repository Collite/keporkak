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
    val split = frontMatter(text.removePrefix("﻿"))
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
