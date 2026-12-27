package kp.cast

/**
 * The rules of kt/contracts.md §2's last paragraph, and the two of a file that read the rest of the cast (a personality's
 * backticks, §2.1; the markers' roles, §5), each a function of the cast giving its findings. A rule reads only what keeps
 * its shape; a breach of a form is the form's to name.
 */
val RULES: List<(Cast) -> List<Finding>> = listOf(
    ::idsNamed, ::makesAndCrafts, ::requiresCycle, ::ownTypes, ::defaultTone, ::grantedBy, ::idsUnique, ::marksRoles, ::personalityNames,
)

/** The kind a field names ids of, when its shape is a reference or a list of them. */
private fun named(shape: Shape): String? = when (shape) {
    is Shape.Ref -> shape.kind
    is Shape.ListOf -> (shape.item as? Shape.Ref)?.kind
    else -> null
}

private fun formOf(kind: String): Form = FORMS.first { it.kind == kind }

/** `id-missing`: every id named exists in its kind, or is under the naming file's `unwritten`. */
fun idsNamed(cast: Cast): List<Finding> = cast.files.flatMap { file ->
    val unwritten = file.list("unwritten").toSet()
    file.form.fields.flatMap { field ->
        val kind = named(field.shape) ?: return@flatMap emptyList()
        val ids = if (field.shape is Shape.Ref) listOfNotNull(file.text(field.name)) else file.list(field.name)
        ids.filter { cast.find(kind, it) == null && it !in unwritten }.map {
            Finding(file.path, "id-missing", "${field.name} names the $kind '$it', and ${formOf(kind).place(it)} is not there")
        }
    }
}

/** `makes-crafts`: a craft's `makes` and a type's `crafts` agree both ways. An id that is not there is `id-missing`'s. */
fun makesAndCrafts(cast: Cast): List<Finding> {
    val made = cast.ofKind("craft").flatMap { craft ->
        craft.list("makes").mapNotNull { cast.find("type", it) }.filter { craft.name !in it.list("crafts") }.map {
            Finding(craft.path, "makes-crafts", "makes names the type '${it.name}', and ${it.path} does not name '${craft.name}' in its crafts")
        }
    }
    val crafted = cast.ofKind("type").flatMap { type ->
        type.list("crafts").mapNotNull { cast.find("craft", it) }.filter { type.name !in it.list("makes") }.map {
            Finding(type.path, "makes-crafts", "crafts names the craft '${it.name}', and ${it.path} does not name '${type.name}' in its makes")
        }
    }
    return made + crafted
}

/**
 * `requires-cycle`: `requires` has no cycle. Each strongly connected part of the types' graph that holds a cycle is named
 * once, at its least id, as the shortest way from it back to it. An id that is not there is no node: the search goes on.
 */
fun requiresCycle(cast: Cast): List<Finding> {
    val types = cast.ofKind("type").filter { it.id != null }.associateBy { it.id!! }
    val edges = types.mapValues { (_, type) -> type.list("requires").filter { it in types }.distinct().sorted() }
    return parts(edges).mapNotNull { part ->
        val start = part.min()
        val cycle = shortestWayBack(start, edges, part) ?: return@mapNotNull null
        Finding(types.getValue(start).path, "requires-cycle", cycle.joinToString(" → "))
    }
}

/** Tarjan's strongly connected parts of [edges], each as a set of nodes. */
internal fun parts(edges: Map<String, List<String>>): List<Set<String>> {
    var counter = 0
    val index = mutableMapOf<String, Int>()
    val low = mutableMapOf<String, Int>()
    val stack = ArrayDeque<String>()
    val onStack = mutableSetOf<String>()
    val found = mutableListOf<Set<String>>()
    fun visit(node: String) {
        index[node] = counter
        low[node] = counter
        counter++
        stack.addLast(node)
        onStack += node
        for (next in edges.getValue(node)) {
            if (next !in index) {
                visit(next)
                low[node] = minOf(low.getValue(node), low.getValue(next))
            } else if (next in onStack) {
                low[node] = minOf(low.getValue(node), index.getValue(next))
            }
        }
        if (low[node] == index[node]) {
            val part = mutableSetOf<String>()
            do {
                val member = stack.removeLast()
                onStack -= member
                part += member
            } while (member != node)
            found += part
        }
    }
    edges.keys.sorted().forEach { if (it !in index) visit(it) }
    return found
}

/** The shortest way from [start] back to it within [part], breadth first in id order; null when it has none. */
internal fun shortestWayBack(start: String, edges: Map<String, List<String>>, part: Set<String>): List<String>? {
    val before = mutableMapOf<String, String>()
    val queue = ArrayDeque(listOf(start))
    while (queue.isNotEmpty()) {
        val node = queue.removeFirst()
        for (next in edges.getValue(node).filter { it in part }) {
            if (next == start) {
                val way = generateSequence(node) { if (it == start) null else before[it] }.toList().reversed()
                return way + start
            }
            if (next !in before) {
                before[next] = node
                queue.addLast(next)
            }
        }
    }
    return null
}

/** `own-type`: a type with `crafts: []` names a personality, and is among its `own_types`; a personality only with `crafts: []`. */
fun ownTypes(cast: Cast): List<Finding> = cast.ofKind("type").flatMap { type ->
    if (type.fields["crafts"] !is Tree.Sequence) return@flatMap emptyList()
    val personality = type.text("personality")
    when {
        type.list("crafts").isNotEmpty() && personality != null ->
            listOf(Finding(type.path, "own-type", "names a personality and crafts: a personality is named only with crafts: []"))
        type.list("crafts").isNotEmpty() -> emptyList()
        personality == null -> listOf(Finding(type.path, "own-type", "crafts is [] and no personality is named: whose own type is it?"))
        else -> {
            val owner = cast.find("personality", personality)
            if (owner == null || type.name in owner.list("own_types")) emptyList()
            else listOf(Finding(type.path, "own-type", "the own type of the personality '$personality', and ${owner.path} does not name '${type.name}' in its own_types"))
        }
    }
}

/** `tone-default`: exactly one tone is the default. None is named at the tones' folder; two or more, at each of them. */
fun defaultTone(cast: Cast): List<Finding> {
    val defaults = cast.ofKind("tone").filter { it.text("default") == "true" }
    return when (defaults.size) {
        0 -> listOf(Finding(formOf("tone").folder, "tone-default", "no tone is the default; exactly one says default: true"))
        1 -> emptyList()
        else -> defaults.map {
            Finding(it.path, "tone-default", "one of ${defaults.size} default tones (${defaults.map { tone -> tone.name }.sorted().joinToString(", ")}); exactly one is")
        }
    }
}

/** `granted-by`: every resource's `granted_by` is a role of the markers file. Without a markers file, that is `markers-missing`. */
fun grantedBy(cast: Cast): List<Finding> {
    if (cast.markers == null) return emptyList()
    val roles = cast.roles
    return cast.ofKind("resource").mapNotNull { resource ->
        resource.text("granted_by")?.takeIf { it !in roles }?.let {
            Finding(resource.path, "granted-by", "granted_by is '$it', no role of ${MARKERS.file} (its roles: ${roles.sorted().joinToString(", ")})")
        }
    }
}

/** `id-unique`: an id is unique within its kind; each file that shares one is named. */
fun idsUnique(cast: Cast): List<Finding> = cast.files.filter { it.id != null }.groupBy { it.kind to it.id!! }.values.filter { it.size > 1 }.flatMap { same ->
    val paths = same.map { it.path }.sorted().joinToString(", ")
    same.map { Finding(it.path, "id-unique", "the ${it.kind} '${it.id}' stands in ${same.size} files ($paths)") }
}

/** `marks-role`: every role a mark names under `marks` is a role of the markers file. */
fun marksRoles(cast: Cast): List<Finding> {
    val markers = cast.markers ?: return emptyList()
    val marks = markers.fields["marks"] as? Tree.Mapping ?: return emptyList()
    return marks.entries.flatMap { (mark, roles) ->
        ((roles as? Tree.Sequence)?.items ?: emptyList()).mapNotNull { (it as? Tree.Scalar)?.text }.filter { it !in cast.roles }.map {
            Finding(markers.path, "marks-role", "marks.$mark names the role '$it', and roles holds no such role")
        }
    }
}

/** `personality-names`: a personality names no id of another kind between backticks (§2.1). */
fun personalityNames(cast: Cast): List<Finding> {
    val others = cast.files.filter { it.kind != "personality" && it.id != null }.groupBy({ it.id!! }, { it.kind })
    return cast.ofKind("personality").flatMap { personality ->
        codeSpans(personality.body).distinct().mapNotNull { span ->
            others[span]?.let { kinds ->
                Finding(personality.path, "personality-names", "names the ${kinds.distinct().sorted().joinToString(" and the ")} '$span' between backticks; a personality names no craft, lens or other kind's id")
            }
        }
    }
}
