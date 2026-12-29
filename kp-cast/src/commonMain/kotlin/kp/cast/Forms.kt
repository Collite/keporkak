package kp.cast

/** The shape a field's value must have (kt/contracts.md §1, §2, §5). */
sealed interface Shape {
    /** An id: lower-case ASCII letters, digits and `-` (§1). */
    data object Id : Shape

    /** An id of the cast's [kind]: what the rule `id-missing` looks for. */
    data class Ref(val kind: String) : Shape

    /** Any scalar. */
    data object Text : Shape

    /** `true` or `false`. */
    data object Flag : Shape

    /** A day of the calendar, `yyyy-mm-dd`. */
    data object Day : Shape

    data class OneOf(val values: List<String>) : Shape

    data class ListOf(val item: Shape) : Shape

    /** A mapping with fields of its own, held as a form's are. */
    data class Fields(val fields: List<Field>) : Shape

    /** A mapping whose keys are ids and whose values all have one shape. */
    data class MapOf(val value: Shape) : Shape

    data class Either(val first: Shape, val second: Shape) : Shape
}

data class Field(val name: String, val required: Boolean, val shape: Shape)

/**
 * A kind's form: where its files stand — `<folder>/<id>.md`, or `<folder>/<id>/<file>` when [file] is named — its fields,
 * and the headings that must be there, in this order. The markers file is a form too: no folder, a whole YAML file.
 */
data class Form(val kind: String, val folder: String, val file: String?, val fields: List<Field>, val headings: List<String>) {
    val frontMatter: Boolean get() = folder.isNotEmpty()

    /** Where the file of [id] stands, relative to the cast folder. */
    fun place(id: String): String = if (file == null) "$folder/$id.md" else "$folder/$id/$file"
}

private fun required(name: String, shape: Shape) = Field(name, true, shape)
private fun optional(name: String, shape: Shape) = Field(name, false, shape)
private val head = listOf(required("form", Shape.Text), required("kind", Shape.Text), required("id", Shape.Id))
private val ids = Shape.ListOf(Shape.Id)
private fun refs(kind: String) = Shape.ListOf(Shape.Ref(kind))
private val texts = Shape.ListOf(Shape.Text)

/** The kinds of kt/contracts.md §2 that cast-check reads — a profile is not read (flag 1) — in its order. */
val FORMS: List<Form> = listOf(
    Form("personality", "personalities", null, head + listOf(
        required("squads", Shape.ListOf(Shape.OneOf(listOf("design", "working")))),
        optional("own_types", refs("type")),
    ), listOf("## How you work", "## What you may write", "## When you stop")),
    Form("craft", "crafts", "CRAFT.md", head + listOf(
        required("makes", refs("type")),
        required("handles", texts),
        required("resources", refs("resource")),
        required("made_from", texts),
    ), listOf("## How")),
    Form("lens", "lenses", null, head, listOf("## When you explore", "## When you attack")),
    Form("resource", "resources", null, head + listOf(
        required("granted_by", Shape.Id),
        required("border", Shape.OneOf(listOf("read-only", "read-write", "scratch"))),
    ), listOf("## What it is", "## How a worker reaches it")),
    // §2.6 writes the field `default: ?true`: a tone is the default with it, and is none without it (review-002).
    Form("tone", "tones", null, head + listOf(optional("default", Shape.OneOf(listOf("true")))), listOf("## How you speak")),
    Form("type", "types", "TYPE.md", head + listOf(
        required("crafts", refs("craft")),
        optional("personality", Shape.Ref("personality")),
        required("requires", refs("type")),
        required("instance", Shape.Fields(listOf(required("many", Shape.Flag), required("since", Shape.Day)))),
        required("check", Shape.Fields(listOf(
            required("front_matter", texts),
            required("headings", texts),
            optional("sections", ids),
            optional("command", Shape.Text),
        ))),
    ), listOf("## What it is", "## A reader checks")),
    Form("title", "titles", null, head + listOf(
        required("personality", Shape.Ref("personality")),
        required("crafts", refs("craft")),
        required("unwritten", ids),
        required("lenses", refs("lens")),
    ), emptyList()),
)

/** The markers file, kt/contracts.md §5: who counts. Its roles and the roles its marks name are held by `marks-role`. */
val MARKERS: Form = Form("markers", "", "markers.yaml", listOf(
    required("form", Shape.Text),
    required("roles", Shape.MapOf(Shape.Fields(listOf(required("identities", texts))))),
    required("marks", Shape.Fields(listOf("Ratified", "Reopened", "Granted", "Audited").map { optional(it, Shape.Either(ids, Shape.OneOf(listOf("by-resource")))) })),
), emptyList())

/** A breach of a form within one file: its rule and what is wrong. */
data class Breach(val rule: String, val text: String)

/** Holds a file's fields and body to its [form]: each field missing, unknown or of the wrong shape; each heading missing or out of order. */
fun hold(form: Form, fields: Tree.Mapping, body: String): List<Breach> =
    holdFields("a ${form.kind}", form.fields, fields, "") + holdHeadings(form.headings, headings(body))

private fun holdFields(what: String, fields: List<Field>, mapping: Tree.Mapping, prefix: String): List<Breach> {
    val known = fields.map { it.name }.toSet()
    val missing = fields.filter { it.required && it.name !in mapping.entries }
        .map { Breach("field-missing", "$prefix${it.name} is missing; $what has it") }
    val unknown = mapping.entries.keys.filter { it !in known }.map { Breach("field-unknown", "$prefix$it is no field of $what") }
    val shaped = fields.flatMap { field -> mapping.entries[field.name]?.let { holdShape(field.shape, it, "$prefix${field.name}") } ?: emptyList() }
    return missing + unknown + shaped
}

private val idPattern = Regex("[a-z0-9-]+")
private val dayPattern = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")

/**
 * [text] as a day of the calendar, `yyyy-mm-dd`, given as a number that orders as the days do; null when it is none —
 * `2026-13-45` among them. YAML gives a date and a quoted date as the same text: days are compared as days, never as text.
 */
fun day(text: String?): Int? {
    val (year, month, date) = dayPattern.matchEntire(text ?: return null)?.destructured?.let { (y, m, d) -> Triple(y.toInt(), m.toInt(), d.toInt()) } ?: return null
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val days = listOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    if (month !in 1..12 || date !in 1..days[month - 1]) return null
    return year * 10000 + month * 100 + date
}

/** What [value] at [at] breaks of [shape]; nothing when it keeps it. */
internal fun holdShape(shape: Shape, value: Tree, at: String): List<Breach> {
    fun wrong(expected: String) = listOf(Breach("field-shape", "$at is ${show(value)}, not $expected"))
    val text = (value as? Tree.Scalar)?.text
    return when (shape) {
        Shape.Id, is Shape.Ref -> if (text != null && idPattern.matches(text)) emptyList() else wrong("an id (lower-case letters, digits and -)")
        Shape.Text -> if (text != null) emptyList() else wrong("a scalar")
        Shape.Flag -> if (text == "true" || text == "false") emptyList() else wrong("true or false")
        Shape.Day -> if (day(text) != null) emptyList() else wrong("a day (yyyy-mm-dd)")
        is Shape.OneOf -> if (text in shape.values) emptyList() else wrong("one of ${shape.values.joinToString(", ")}")
        is Shape.ListOf -> if (value is Tree.Sequence) {
            value.items.flatMapIndexed { index, item -> holdShape(shape.item, item, "$at[$index]") }
        } else wrong("a list")
        is Shape.Fields -> if (value is Tree.Mapping) holdFields("$at", shape.fields, value, "$at.") else wrong("a mapping")
        is Shape.MapOf -> if (value is Tree.Mapping) {
            value.entries.flatMap { (key, item) ->
                (if (idPattern.matches(key)) emptyList() else listOf(Breach("field-shape", "$at has the key '$key', not an id"))) +
                    holdShape(shape.value, item, "$at.$key")
            }
        } else wrong("a mapping")
        is Shape.Either -> if (holdShape(shape.first, value, at).isEmpty() || holdShape(shape.second, value, at).isEmpty()) emptyList()
        else wrong("${describe(shape.first)} or ${describe(shape.second)}")
    }
}

private fun describe(shape: Shape): String = when (shape) {
    is Shape.ListOf -> "a list"
    is Shape.OneOf -> shape.values.joinToString(" or ")
    else -> "a ${shape::class.simpleName?.lowercase()}"
}

/** A value as a finding names it: a scalar's text, else its sort. */
fun show(value: Tree): String = when (value) {
    is Tree.Scalar -> "'${value.text}'"
    is Tree.Sequence -> "a list"
    is Tree.Mapping -> "a mapping"
    Tree.Null -> "empty"
}

/**
 * The headings named must be there, in this order; more may follow them. A named heading that is absent is missing; when
 * none is, they must be the body's first headings, in the form's order — so a missing one is not named twice.
 */
internal fun holdHeadings(named: List<String>, found: List<String>): List<Breach> {
    val missing = named.filter { it !in found }.map { Breach("heading-missing", "the heading '$it' is missing") }
    val order = if (missing.isNotEmpty() || found.take(named.size) == named) emptyList() else listOf(
        Breach("heading-order", "the headings begin ${found.take(named.size).joinToString(" · ") { "'$it'" }}; they begin ${named.joinToString(" · ") { "'$it'" }}, in this order"),
    )
    return missing + order
}

/**
 * A heading's name (kt/contracts.md §2.7, AF-19): its text after `## `, up to the first ` (`, blanks trimmed; [heading]
 * comes without its ` {#id}` ([Heading.title]). A type writes its headings as names, so a type's heading is its own name.
 */
fun headingName(heading: String): String {
    val text = heading.removePrefix("## ")
    val cut = text.indexOf(" (")
    return (if (cut < 0) text else text.substring(0, cut)).trim()
}

/**
 * An artefact's headings (AF-19), held otherwise than the cast's: each heading [named] is among [found] by its whole
 * name — never a name that only begins with it — and the named ones stand in the type's order; other headings stand
 * free before, between and after them. A named heading that is absent is missing; when none is, the order holds when
 * some choice of one occurrence each stands in the type's order (S3.2 flag 7: a named heading may stand twice) — each
 * taken at its first occurrence after the one before, which finds such a choice whenever there is one. The first named
 * one that has no occurrence after the one before it is out of order. No heading named holds for any file (AF-20).
 */
internal fun holdArtefactHeadings(named: List<String>, found: List<String>): List<Breach> {
    val names = found.map(::headingName)
    val missing = named.filter { headingName(it) !in names }.map { Breach("heading-missing", "the heading '$it' is missing") }
    if (missing.isNotEmpty()) return missing
    var after = -1
    for ((index, heading) in named.withIndex()) {
        val at = (after + 1 until names.size).firstOrNull { names[it] == headingName(heading) }
        if (at == null) {
            return listOf(Breach(
                "heading-order",
                "the heading '${named[index - 1]}' stands after '$heading'; the type names them in the order ${named.joinToString(" · ") { "'$it'" }}",
            ))
        }
        after = at
    }
    return emptyList()
}
