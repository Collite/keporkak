package kp.cast

import okio.FileSystem
import okio.IOException
import okio.Path

/** A breach of a form or of a rule across files: the file, relative to the cast folder, the rule's id and what is wrong. */
data class Finding(val path: String, val rule: String, val text: String)

/**
 * One file of the cast as read: where it stands relative to the cast folder, its [form], the name its place gives it,
 * its fields and its body. Its kind is its folder's, whatever its `kind` says (that is the rule `kind-folder`).
 */
class CastFile(val path: String, val form: Form, val name: String, val fields: Map<String, Tree>, val body: String) {
    val kind: String get() = form.kind

    /** Its `id`, when it is a scalar; the markers file has none. */
    val id: String? get() = text("id")

    /** The scalar at [field], or null. */
    fun text(field: String): String? = (fields[field] as? Tree.Scalar)?.text

    /** The scalars of the list at [field]; nothing when it is no list. */
    fun list(field: String): List<String> = ((fields[field] as? Tree.Sequence)?.items ?: emptyList()).mapNotNull { (it as? Tree.Scalar)?.text }
}

/**
 * The cast folder read whole: every file that could be read, by kind and id, with where it stands, and the markers file.
 * What S1.3 and S2.1 ask; it prints nothing and knows no exit code.
 */
class Cast(val files: List<CastFile>) {
    val markers: CastFile? get() = files.firstOrNull { it.form == MARKERS }

    fun ofKind(kind: String): List<CastFile> = files.filter { it.kind == kind }

    /** The file of [kind] whose id is [id], or null. */
    fun find(kind: String, id: String): CastFile? = files.firstOrNull { it.kind == kind && it.id == id }

    /** The roles of the markers file. */
    val roles: Set<String> get() = ((markers?.fields?.get("roles") as? Tree.Mapping)?.entries?.keys) ?: emptySet()
}

/** A cast folder as read: the cast, the breaches of its forms, and what could not be read (exit 2). */
class Read(val cast: Cast, val findings: List<Finding>, val unreadable: List<Finding>)

/** The form a file's `form` field must name (kt/contracts.md §0). */
const val FORM = "1"

/**
 * Reads the cast in [folder]: each kind's folder of [FORMS] and the markers file, each file held to its form. A file or a
 * folder that stands where no form is, is a finding; dot files are passed over. The order of the folder's listing is not
 * kept: the findings are sorted where they are printed.
 */
fun readCast(files: FileSystem, folder: Path): Read {
    val read = mutableListOf<CastFile>()
    val findings = mutableListOf<Finding>()
    val unreadable = mutableListOf<Finding>()

    fun entries(path: Path): List<Path> = files.list(path).filterNot { it.name.startsWith(".") }.sortedBy { it.name }
    fun isFolder(path: Path) = files.metadataOrNull(path)?.isDirectory == true

    fun load(form: Form, path: String, name: String) {
        val text = try {
            files.read(folder / path) { readUtf8() }
        } catch (failed: IOException) {
            unreadable += Finding(path, "unreadable", "the file cannot be read: ${failed.message}")
            return
        }
        val fields: Tree.Mapping
        val body: String
        try {
            if (form.frontMatter) {
                val split = frontMatter(text)
                fields = split.front ?: run {
                    findings += Finding(path, "front-matter", "has no front matter: a first line '---', a mapping, a line '---'")
                    return
                }
                body = split.body
            } else {
                fields = readYaml(text) as? Tree.Mapping ?: run {
                    findings += Finding(path, "field-shape", "is no mapping")
                    return
                }
                body = ""
            }
        } catch (refused: Unreadable) {
            val what = if (form.frontMatter) "the front matter" else "the file"
            unreadable += Finding(path, "unreadable", "$what is not YAML that the cast reads: ${refused.message}")
            return
        }
        val written = fields.entries["form"]
        if (written != null && written != Tree.Scalar(FORM)) {
            unreadable += Finding(path, "form", "form ${(written as? Tree.Scalar)?.text ?: show(written)} is no form this program reads; it reads form $FORM")
            return
        }
        val file = CastFile(path, form, name, fields.entries, body)
        findings += hold(form, fields, body).map { Finding(path, it.rule, it.text) }
        if (form.frontMatter) {
            file.text("kind")?.takeIf { it != form.kind }?.let {
                findings += Finding(path, "kind-folder", "kind is '$it', and a file under ${form.folder}/ is a ${form.kind}")
            }
            file.id?.takeIf { it != name }?.let {
                findings += Finding(path, "id-name", "id is '$it', and the ${if (form.file == null) "file's" else "folder's"} name is '$name'")
            }
        }
        read += file
    }

    for (entry in entries(folder)) {
        if (entry.name == MARKERS.file && !isFolder(entry)) continue
        val form = FORMS.firstOrNull { it.folder == entry.name }
        if (form == null || !isFolder(entry)) {
            findings += Finding(entry.name, "place", "stands where no form of the cast is; the cast holds ${FORMS.joinToString(", ") { it.folder + "/" }} and ${MARKERS.file}")
            continue
        }
        for (child in entries(entry)) {
            val at = "${form.folder}/${child.name}"
            if (form.file == null) {
                if (!isFolder(child) && child.name.endsWith(".md")) load(form, at, child.name.removeSuffix(".md"))
                else findings += Finding(at, "place", "stands where no form is; a ${form.kind} is ${form.folder}/<id>.md")
            } else if (!isFolder(child)) {
                findings += Finding(at, "place", "stands where no form is; a ${form.kind} is ${form.folder}/<id>/${form.file}")
            } else if (files.metadataOrNull(child / form.file)?.isRegularFile != true) {
                findings += Finding(at, "place", "holds no ${form.file}; a ${form.kind} is ${form.folder}/<id>/${form.file}")
            } else {
                load(form, "$at/${form.file}", child.name)
                if (form.kind == "type" && files.metadataOrNull(child / "template.md")?.isRegularFile != true) {
                    findings += Finding("$at/${form.file}", "type-template", "has no template.md beside it")
                }
            }
        }
    }
    if (files.metadataOrNull(folder / MARKERS.file!!)?.isRegularFile == true) load(MARKERS, MARKERS.file, "markers")
    else findings += Finding(MARKERS.file, "markers-missing", "the cast has no ${MARKERS.file}: who counts (kt/contracts.md §5)")

    return Read(Cast(read), findings, unreadable)
}

/** A cast folder checked: the breaches of its forms and of its rules across files, sorted; and what could not be read. */
class Checked(val cast: Cast, val findings: List<Finding>, val unreadable: List<Finding>)

private val order = compareBy<Finding>({ it.path }, { it.rule }, { it.text })

/** Reads the cast in [folder] and holds it to its forms and to [RULES]. */
fun checkCast(files: FileSystem, folder: Path): Checked {
    val read = readCast(files, folder)
    val ruled = RULES.flatMap { rule -> rule(read.cast) }
    return Checked(read.cast, (read.findings + ruled).distinct().sortedWith(order), read.unreadable.sortedWith(order))
}
