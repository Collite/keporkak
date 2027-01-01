package kp.rules

import java.math.BigDecimal

internal const val ROSTER = "pool/roster.yaml"
internal const val OFFICES = "pool/offices.yaml"
internal const val BUDGETS = "pool/budgets.yaml"
private const val GITHUB = "github"

private val sizes = listOf("S", "M", "L", "XL")
private val roots = listOf("worktrees", "scratch", "seats", "secrets")
private val computerUse = listOf("A", "B", "C", "off")
private val listener = Regex("127\\.0\\.0\\.1:([1-9][0-9]{0,4})")
private val officeName = Regex("[a-z][a-z0-9]*")
private val effortId = Regex("[A-Z][A-Z0-9-]*")
/** What an office's `keep_runs` that is not true or false is told (Amendment 104): check-rules.py and the office check say it too. */
private const val KEEP_RUNS = "keep_runs must be true or false"

/** KP S5.8 T3 (D-421): what an office's `company` that is no folder's path is told: check-rules.py says it too. */
private const val COMPANY = "company must be the company's folder, absolute or ~/…, holding no ':'"

/** What an office's `installs` that names no effort of its `project.efforts` is told (Amendment 121): check-rules.py says it too. */
private const val INSTALLS = "installs must name an effort of project.efforts"

/** A folder of the project checkout, written relative to it: not absolute, not from home, never above it. */
private fun insideCheckout(folder: String) = folder.isNotEmpty() && !folder.startsWith("/") && !folder.startsWith("~") && ".." !in folder.split("/")

private fun Doc.textOrNull(node: Node?): String? = ((node as? Node.Scalar)?.literal as? Literal.Text)?.value?.takeIf { it.isNotBlank() }

private fun Doc.positive(node: Node?): Int? {
    val number = ((node as? Node.Scalar)?.literal as? Literal.Number)?.value
    return number?.takeIf { it.signum() > 0 && it.stripTrailingZeros().scale() <= 0 }?.toInt()
}

private fun Doc.line(node: Node?): Line? {
    val mapping = node as? Node.Mapping ?: return null
    if (mapping.entries.keys != setOf("vendor", "model", "effort")) return null
    return Line(textOrNull(mapping.entries["vendor"]) ?: return null, textOrNull(mapping.entries["model"]) ?: return null,
        textOrNull(mapping.entries["effort"]) ?: return null)
}

/** pool/roster.yaml (contracts.md §9): vendors, the order of (model, effort) pairs, the levels on it, the review floor, reserved models. */
internal fun readRoster(doc: Doc, node: Node): Roster? {
    val fields = doc.fields(doc.mapping(node, null, "the roster") ?: return null, null)
    doc.version(fields)
    val vendors = (fields["vendors"] as? Node.Mapping)?.entries.orEmpty().map { (name, definition) ->
        val vendor = definition as? Node.Mapping
        val read = vendor?.let { doc.fields(it, null) }
        val adapter = doc.textOrNull(read?.get("adapter"))
        if (adapter == null) doc.problem(null, "vendor '$name' has no adapter")
        val adapterVersion = read?.get("adapter_version")
        if (adapterVersion != null && (adapterVersion as? Node.Scalar)?.literal != Literal.Null && doc.textOrNull(adapterVersion) == null) {
            doc.problem(null, "vendor '$name' adapter_version must be a version or null")
        }
        read?.close()
        Vendor(name, adapter ?: "", doc.textOrNull(adapterVersion))
    }.associateBy { it.name }
    if (vendors.isEmpty()) doc.problem(null, "vendors must name at least one vendor")

    val order = mutableListOf<Line>()
    val models = mutableListOf<String>()
    val lines = (fields["order"] as? Node.Sequence)?.items.orEmpty()
    if (lines.isEmpty()) doc.problem(null, "order must list (model, effort) pairs")
    for ((index, node) in lines.withIndex()) {
        val line = doc.line(node) ?: continue.also { doc.problem(null, "order line $index must be {vendor, model, effort}") }
        if (line.vendor !in vendors) doc.problem(null, "order line $index names unknown vendor '${line.vendor}'")
        if (line in order) doc.problem(null, "order line $index repeats (${line.model}, ${line.effort})")
        order += line
        if (line.model in models && models.last() != line.model) doc.problem(null, "order line $index: model before effort — ${line.model}'s pairs must be adjacent")
        if (models.lastOrNull() != line.model) models += line.model
    }

    val levelNodes = (fields["levels"] as? Node.Mapping)?.entries.orEmpty()
    listOf("junior", "senior").filterNot { it in levelNodes }.forEach { doc.problem(null, "levels lack '$it'") }
    val levels = levelNodes.mapValues { (skill, node) ->
        val bySize = (node as? Node.Mapping)?.entries.orEmpty()
        if (bySize.keys != sizes.toSet()) doc.problem(null, "level $skill must map exactly ${sizes.joinToString(", ")}")
        bySize.mapNotNull { (size, line) ->
            val parsed = doc.line(line)
            if (parsed == null || parsed !in order) null.also { doc.problem(null, "level $skill $size is not a line of the order") } else size to parsed
        }.toMap()
    }

    val review = fields["review"] as? Node.Mapping
    val floor = doc.textOrNull(review?.entries?.get("floor"))
    if (floor == null || floor !in models) doc.problem(null, "review floor '$floor' is not a model of the order")
    review?.entries?.keys?.minus("floor")?.forEach { doc.problem(null, "unknown field 'review.$it'") }

    val reserved = (fields["reserved"]?.let { doc.mapping(it, null, "reserved") }?.entries.orEmpty()).mapNotNull { (model, roles) ->
        if (model !in models) doc.problem(null, "reserved model '$model' is not a model of the order")
        doc.texts(roles, null, "reserved $model")?.let { model to it }
    }.toMap()
    for ((skill, bySize) in levels) for ((size, line) in bySize) {
        if (line.model in reserved) doc.problem(null, "level $skill $size points at ${line.model}, which is reserved")
    }
    val roleModels = (fields["role_models"]?.let { doc.mapping(it, null, "role_models") }?.entries.orEmpty()).mapNotNull { (role, node) ->
        val mapping = node as? Node.Mapping
        val model = doc.textOrNull(mapping?.entries?.get("model"))
        val effort = doc.textOrNull(mapping?.entries?.get("effort"))
        if (mapping == null || model == null || effort == null || mapping.entries.keys != setOf("model", "effort")) {
            return@mapNotNull null.also { doc.problem(null, "role_models $role must be {model, effort}") }
        }
        if (order.none { it.model == model && it.effort == effort }) doc.problem(null, "role_models $role is not a line of the order")
        val allowed = reserved[model]
        if (allowed != null && role !in allowed) doc.problem(null, "role_models $role runs $model, which is reserved for ${allowed.joinToString(", ")}")
        role to RoleModel(model, effort)
    }.toMap()
    fields.close()
    return Roster(vendors, order, levels, floor ?: "", reserved, roleModels)
}

/** pool/offices.yaml (contracts.md §9): one entry per office. */
/**
 * [vendors]: the roster's, or null when the roster could not be read — then no vendor is checked. [personas]: the roles
 * the personas handed to the load declare, which a standing seat's role is one of (Amendment 56).
 */
internal fun readOffices(doc: Doc, node: Node, vendors: Set<String>?, personas: Set<String>): Map<String, Office>? {
    val fields = doc.fields(doc.mapping(node, null, "the offices file") ?: return null, null)
    doc.version(fields)
    val entries = (fields["offices"] as? Node.Mapping)?.entries.orEmpty()
    if (entries.isEmpty()) doc.problem(null, "offices must name at least one office")
    fields["github"] // read by readGitHub
    fields.close()
    return entries.map { (name, node) ->
        if (!officeName.matches(name) || name == "hand") doc.problem(null, "'$name' is not an office name (lower-case; 'hand' is reserved)")
        val office = node as? Node.Mapping
        val read = office?.let { doc.fields(it, name) }
        val text = listOf("os", "user").associateWith { key -> doc.textOrNull(read?.get(key)).also { if (it == null) doc.problem(name, "$key missing") } }
        val rootsMap = (read?.get("roots") as? Node.Mapping)?.entries.orEmpty().mapValues { doc.textOrNull(it.value) }
        roots.filter { rootsMap[it] == null }.forEach { doc.problem(name, "roots lack '$it'") }
        (rootsMap.keys - roots.toSet()).sorted().forEach { doc.problem(name, "unknown root '$it'") }
        val project = (read?.get("project") as? Node.Mapping)?.entries.orEmpty()
        val checkout = doc.textOrNull(project["checkout"])
        val efforts = (project["efforts"] as? Node.Mapping)?.entries.orEmpty().mapValues { doc.textOrNull(it.value) }
        if (checkout == null || efforts.isEmpty()) doc.problem(name, "project must name a checkout and a folder per effort")
        (project.keys - setOf("checkout", "efforts")).sorted().forEach { doc.problem(name, "unknown field 'project.$it'") }
        efforts.forEach { (effort, folder) ->
            if (!effortId.matches(effort) || folder == null || !insideCheckout(folder)) doc.problem(name, "project effort '$effort' must be an effort id with a folder inside the checkout")
        }
        val repos = (read?.get("repos") as? Node.Mapping)?.entries.orEmpty().mapValues { doc.textOrNull(it.value) }
        if (repos.isEmpty() || repos.values.any { it == null }) doc.problem(name, "repos must map repo names to checkouts")
        val targets = (read?.get("live_targets") as? Node.Sequence)?.items?.map { doc.textOrNull(it) }
        if (targets == null || targets.any { it == null }) doc.problem(name, "live_targets must be a list of names")
        val use = doc.textOrNull(read?.get("computer_use"))
        if (use !in computerUse) doc.problem(name, "unknown computer_use class '${(read?.get("computer_use") as? Node.Scalar)?.literal?.let(::show)}'")
        val qa = (read?.get("qa") as? Node.Mapping)
        val qaVendor = doc.textOrNull(qa?.entries?.get("vendor"))
        if (vendors != null && qaVendor !in vendors) doc.problem(name, "qa vendor '$qaVendor' is not a roster vendor")
        qa?.entries?.keys?.minus(setOf("vendor", "kubeconfig"))?.forEach { doc.problem(name, "unknown field 'qa.$it'") }
        // The file a QA seat is given as KUBECONFIG (contracts.md §9, Amendment 85; D-207): a path, absolute or `~/…`, as
        // `seat_path`'s folders are, and none holding ':'. An office may leave the key out. The file itself is not read here.
        val kubeconfig = qa?.entries?.takeIf { "kubeconfig" in it }?.let { entries ->
            doc.textOrNull(entries["kubeconfig"])?.takeIf { (it.startsWith("/") || it.startsWith("~/")) && ':' !in it }
                .also { if (it == null) doc.problem(name, "qa.kubeconfig must be a path, absolute or ~/…, holding no ':'") }
        }
        val listen = (read?.get("listen") as? Node.Mapping)?.entries.orEmpty().mapValues { doc.textOrNull(it.value) }
        val ports = listOf("mcp", "board").mapNotNull { key ->
            val port = listen[key]?.let { listener.matchEntire(it) }?.groupValues?.get(1)?.takeIf { it.toInt() <= 65535 }
            port.also { if (it == null) doc.problem(name, "listen.$key must be 127.0.0.1:<port>") }
        }
        if (ports.size == 2 && ports[0] == ports[1]) doc.problem(name, "mcp and board listen on one port")
        (listen.keys - setOf("mcp", "board")).forEach { doc.problem(name, "unknown field 'listen.$it'") }
        // How often the daemon reports its seats' facts (contracts.md §9, Amendment 22): a positive duration.
        val watch = (read?.get("watch") as? Node.Mapping)?.entries.orEmpty()
        val every = (watch["every"] as? Node.Scalar)?.text
        if (every == null || duration(every)?.isPositive() != true) doc.problem(name, "watch.every must be a duration such as 30s")
        // How often the daemon follows the project's origin (contracts.md §7, §10, Amendment 73): a positive duration, or left out.
        val originEvery = watch["origin_every"]?.let { node ->
            (node as? Node.Scalar)?.text.also { if (it == null || duration(it)?.isPositive() != true) doc.problem(name, "watch.origin_every must be a duration such as 2m") }
        }
        (watch.keys - setOf("every", "origin_every")).forEach { doc.problem(name, "unknown field 'watch.$it'") }
        // The folders of the office's build tools, on every seat's PATH (contracts.md §9, Amendment 54): a list of folders,
        // each absolute or `~/…` — the office user's home — and none holding ':'. An office may leave the key out.
        val seatPath = read?.get("seat_path")?.let { node ->
            val folders = (node as? Node.Sequence)?.items?.map { (it as? Node.Scalar)?.text }
            if (folders == null || folders.any { it == null }) emptyList<String>().also { doc.problem(name, "seat_path must be a list of folders") }
            else folders.filterNotNull().filter { folder ->
                when {
                    !folder.startsWith("/") && !folder.startsWith("~/") -> false.also { doc.problem(name, "seat_path: '$folder' is neither absolute nor ~/…") }
                    ':' in folder -> false.also { doc.problem(name, "seat_path: '$folder' holds ':'") }
                    else -> true
                }
            }
        }.orEmpty()
        val standing = read?.get("standing")?.let { doc.standing(name, it, personas) }.orEmpty()
        val gitops = read?.get("gitops")?.let { doc.gitops(name, it, targets.orEmpty().filterNotNull().toSet(), repos.keys) }.orEmpty()
        // Whether the office keeps a stage's run at its exit (contracts.md §9, Amendment 104): true or false, or left out — false.
        val keepRuns = read?.get("keep_runs")?.let { node ->
            ((node as? Node.Scalar)?.literal as? Literal.Bool)?.value ?: false.also { doc.problem(name, KEEP_RUNS) }
        } ?: false
        val fence = read?.get("fence")?.let { doc.fence(name, it) }
        val scheduled = read?.get("scheduled")?.let { doc.scheduled(name, it, personas, standing.map { it.seat }.toSet()) }
        val schedule = read?.get("schedule")?.let { doc.schedule(name, it) }.orEmpty()
        // The effort whose stages build the office (contracts.md §9 "For S4.34", Amendment 121): one of project.efforts, or left out.
        val installs = read?.get("installs")?.let { node ->
            doc.textOrNull(node)?.takeIf { it in efforts.keys }.also { if (it == null) doc.problem(name, INSTALLS) }
        }
        // KP S5.8 T3 (D-421): the folder of the company's settings — a folder of the project repository for now, a repository of its own
        // later: a line of data. An office may leave it out: the company's settings are then none, and every gauge at the first preset.
        val company = read?.get("company")?.let { node ->
            doc.textOrNull(node)?.takeIf { (it.startsWith("/") || it.startsWith("~/")) && ':' !in it }.also { if (it == null) doc.problem(name, COMPANY) }
        }
        read?.close()
        Office(name, text["os"] ?: "", text["user"] ?: "", rootsMap.mapValues { it.value ?: "" }, Project(checkout ?: "", efforts.mapValues { it.value ?: "" }),
            repos.mapValues { it.value ?: "" }, targets.orEmpty().filterNotNull(), use ?: "", qaVendor ?: "", listen.mapValues { it.value ?: "" }, every ?: "", seatPath, standing, originEvery, kubeconfig, gitops, keepRuns, fence,
            scheduled, schedule, installs, company)
    }.associateBy { it.name }
}

/**
 * An office's `standing` (contracts.md §9, Amendment 56): the seats it keeps for as long as it works — a list of
 * `{seat, role}`, nothing else in an entry, each role one a persona of [personas] declares, no seat named twice. What is
 * not so is a problem of the office [office], like a broken file; an entry that is no seat and role is left out.
 */
private fun Doc.standing(office: String, node: Node, personas: Set<String>): List<Standing> {
    val items = (node as? Node.Sequence)?.items ?: return emptyList<Standing>().also { problem(office, "standing must be a list of {seat, role}") }
    val seen = HashSet<String>()
    return items.withIndex().mapNotNull { (index, item) ->
        val entry = (item as? Node.Mapping)?.entries
        val seat = textOrNull(entry?.get("seat"))
        val role = textOrNull(entry?.get("role"))
        if (entry == null || entry.keys != setOf("seat", "role") || seat == null || role == null) {
            problem(office, "standing entry ${index + 1} must be {seat, role}")
            return@mapNotNull null
        }
        if (role !in personas) problem(office, "standing seat '$seat' names role '$role', which no persona declares")
        if (!seen.add(seat)) problem(office, "standing names seat '$seat' twice")
        Standing(seat, role)
    }
}

/**
 * An office's `scheduled` (contracts.md §9 "For S4.6", Amendment 119): `{linger, seats}` — `linger` a positive duration, `seats`
 * a list of `{seat, role}` as `standing`'s, each role one a persona of [personas] declares, no seat named twice nor one of
 * the office's [standing] seats. What is not so is a problem of the office [office], in the words `scripts/check-rules.py`
 * uses; an entry that is no seat and role is left out.
 */
private fun Doc.scheduled(office: String, node: Node, personas: Set<String>, standing: Set<String>): Scheduled? {
    val fields = (node as? Node.Mapping)?.entries ?: return null.also { problem(office, "scheduled must be {linger, seats}") }
    (fields.keys - setOf("linger", "seats")).sorted().forEach { problem(office, "scheduled: unknown field '$it'") }
    val linger = (fields["linger"] as? Node.Scalar)?.text
    if (linger == null || duration(linger)?.isPositive() != true) problem(office, "scheduled.linger must be a duration such as 10m")
    val items = (fields["seats"] as? Node.Sequence)?.items ?: return Scheduled(linger ?: "", emptyList()).also { problem(office, "scheduled.seats must be a list of {seat, role}") }
    val seen = HashSet<String>()
    val seats = items.withIndex().mapNotNull { (index, item) ->
        val entry = (item as? Node.Mapping)?.entries
        val seat = textOrNull(entry?.get("seat"))
        val role = textOrNull(entry?.get("role"))
        if (entry == null || !(entry.keys == setOf("seat", "role") || entry.keys == setOf("seat", "role", "job")) || seat == null || role == null) {
            problem(office, "scheduled entry ${index + 1} must be {seat, role}")
            return@mapNotNull null
        }
        if (role !in personas) problem(office, "scheduled seat '$seat' names role '$role', which no persona declares")
        if (!seen.add(seat)) problem(office, "scheduled names seat '$seat' twice")
        if (seat in standing) problem(office, "seat '$seat' is both standing and scheduled")
        Standing(seat, role, entry["job"]?.let { seatJob(office, seat, it) })
    }
    return Scheduled(linger ?: "", seats)
}

/**
 * A scheduled seat's `job` (contracts.md §9 "For S5.3", Amendment 124; D-434, D-435): `{closes, promised, notes}` — `closes` a
 * list of kinds, `promised` a positive duration, `notes` a relative path under `notes/` of the project checkout, with no `..`.
 * Whether its role sends each kind of `closes` is the rule set's to say ([jobsCheck]). Each problem in the words
 * `scripts/check-rules.py` uses.
 */
private fun Doc.seatJob(office: String, seat: String, node: Node): SeatJob? {
    val fields = (node as? Node.Mapping)?.entries ?: return null.also { problem(office, "scheduled seat '$seat': job must be {closes, promised, notes}") }
    (fields.keys - setOf("closes", "promised", "notes")).sorted().forEach { problem(office, "scheduled seat '$seat': job: unknown field '$it'") }
    val closes = (fields["closes"] as? Node.Sequence)?.items?.map { (it as? Node.Scalar)?.text }
    if (closes.isNullOrEmpty() || closes.any { it == null }) problem(office, "scheduled seat '$seat': job.closes must be a list of kinds")
    val promised = (fields["promised"] as? Node.Scalar)?.text
    if (promised == null || duration(promised)?.isPositive() != true) problem(office, "scheduled seat '$seat': job.promised must be a duration such as 30m")
    val notes = (fields["notes"] as? Node.Scalar)?.text
    if (notes == null || !notesPath(notes)) problem(office, "scheduled seat '$seat': job.notes must be a path under notes/")
    if (closes.isNullOrEmpty() || closes.any { it == null } || promised == null || notes == null) return null
    return SeatJob(closes.filterNotNull(), promised, notes)
}

/** A seat's notes (D-435): a relative path under the project checkout's `notes/`, a file in it, never out of it by `..`. */
internal fun notesPath(path: String): Boolean =
    path.startsWith("notes/") && path.length > "notes/".length && !path.endsWith("/") && "\\" !in path && path.split("/").none { it == ".." || it == "." || it.isEmpty() }

/** A time of day as `schedule` writes it (Amendment 119): `HH:MM`, from 00:00 to 23:59. */
private val timeOfDay = Regex("^([01][0-9]|2[0-3]):[0-5][0-9]$")

/**
 * An office's `schedule` (contracts.md §9 "For S4.6", Amendment 119): a map of a name to its time of day, `"HH:MM"`. A value
 * that is no time of day is a problem of the office [office], in the words `scripts/check-rules.py` uses, and is left out.
 */
private fun Doc.schedule(office: String, node: Node): Map<String, String> {
    val entries = (node as? Node.Mapping)?.entries ?: return emptyMap<String, String>().also { problem(office, "schedule must map names to times of day") }
    return entries.mapNotNull { (name, value) ->
        val time = (value as? Node.Scalar)?.text?.takeIf { timeOfDay.matches(it) }
        if (time == null) null.also { problem(office, "schedule.$name must be a time of day, \"HH:MM\"") } else name to time
    }.toMap()
}

/**
 * An office's `gitops` (contracts.md §9, §7 "For S4.2", Amendment 99): per live target of [targets], its GitOps repository — a
 * name under [repos] — and a branch not empty; nothing else in an entry. What is not so is a problem of the office [office],
 * in the words `scripts/check-rules.py` and `just office-check` use; an entry that is not so is left out.
 */
private fun Doc.gitops(office: String, node: Node, targets: Set<String>, repos: Set<String>): Map<String, GitOps> {
    val entries = (node as? Node.Mapping)?.entries ?: return emptyMap<String, GitOps>().also { problem(office, "gitops must map live targets to {repo, branch}") }
    return entries.mapNotNull { (target, value) ->
        val fields = (value as? Node.Mapping)?.entries ?: return@mapNotNull null.also { problem(office, "gitops.$target must be {repo, branch}") }
        var whole = true
        if (target !in targets) problem(office, "gitops: '$target' is not one of the office's live_targets").also { whole = false }
        val repo = textOrNull(fields["repo"])
        if (repo == null || repo !in repos) problem(office, "gitops.$target: repo '${repo ?: ""}' is not one of the office's repos").also { whole = false }
        val branch = textOrNull(fields["branch"])
        if (branch == null) problem(office, "gitops.$target: branch must not be empty").also { whole = false }
        (fields.keys - setOf("repo", "branch")).sorted().forEach { problem(office, "gitops.$target: unknown field '$it'").also { whole = false } }
        if (whole) target to GitOps(repo!!, branch!!) else null
    }.toMap()
}

/**
 * An office's `fence` (contracts.md §9, §7 "For S4.28", Amendment 108): `{reads: […], writes: […]}`, each a list of paths — a
 * folder or a file — absolute or `~/…`, none holding ':'; either may be left out; nothing else beside them. What is not so
 * is a problem of the office [office], in the words `scripts/check-rules.py` and `just office-check` use — a path that is
 * `/`, `~` alone, or holds `..` among them (S4.29, Amendment 109); a path that is not
 * so is left out. The paths themselves are not read here.
 */
private fun Doc.fence(office: String, node: Node): OfficeFence {
    val fields = (node as? Node.Mapping)?.entries ?: return OfficeFence().also { problem(office, "fence must be {reads, writes}") }
    (fields.keys - setOf("reads", "writes")).sorted().forEach { problem(office, "fence: unknown field '$it'") }
    fun paths(key: String): List<String> {
        val node = fields[key] ?: return emptyList()
        val paths = (node as? Node.Sequence)?.items?.map { textOrNull(it) }
        if (paths == null || paths.any { it == null }) return emptyList<String>().also { problem(office, "fence.$key must be a list of paths") }
        return paths.filterNotNull().filter { path ->
            // S4.29 (Amendment 109): neither the office user's home whole, nor the machine's root, nor a way out by `..`.
            when {
                path.trimEnd('/') == "~" -> false.also { problem(office, "fence.$key: '$path' is the office user's home whole") }
                !path.startsWith("/") && !path.startsWith("~/") -> false.also { problem(office, "fence.$key: '$path' is neither absolute nor ~/…") }
                ':' in path -> false.also { problem(office, "fence.$key: '$path' holds ':'") }
                path.trim('/').isEmpty() -> false.also { problem(office, "fence.$key: '$path' is the machine's root") }
                ".." in path.split('/') -> false.also { problem(office, "fence.$key: '$path' holds '..'") }
                else -> true
            }
        }
    }
    return OfficeFence(paths("reads"), paths("writes"))
}

private val permissionLevels = setOf("read", "write")

/**
 * The block `github:` of pool/offices.yaml (contracts.md §9, Amendment 33): the organization, each App's id and its
 * installation's id, and for each role the App it acts as and its permissions, each `read` or `write`. Each role is one a
 * persona declares — of [personas], the roles of the `agents/<role>/AGENT.md` handed to the load (Amendment 38, S3.10) —
 * not the engagement's: the shared fixtures load this file beside an engagement of three roles. Each problem names its
 * line. Null with no block.
 */
internal fun readGitHub(doc: Doc, node: Node, personas: Set<String>): GitHub? {
    val block = (node as? Node.Mapping)?.entries?.get("github") ?: return null
    fun problem(message: String, at: Node) = doc.problem(GITHUB, "$message (line ${at.line})")
    val fields = (block as? Node.Mapping)?.entries ?: return null.also { problem("must be a map", block) }
    (fields.keys - setOf("organization", "apps", "seats")).sorted().forEach { problem("unknown field '$it'", fields.getValue(it)) }
    val organization = doc.textOrNull(fields["organization"])
    if (organization == null) problem("organization must be a name", fields["organization"] ?: block)
    val appNodes = (fields["apps"] as? Node.Mapping)?.entries.orEmpty()
    if (appNodes.isEmpty()) problem("apps must name each App's id and its installation's id", fields["apps"] ?: block)
    val apps = appNodes.mapNotNull { (identity, app) ->
        val ids = (app as? Node.Mapping)?.entries ?: return@mapNotNull null.also { problem("apps.$identity must be {app: <id>, installation: <id>}", app) }
        val id = doc.id(ids["app"]).also { if (it == null) problem("apps.$identity has no app id", app) }
        val installation = doc.id(ids["installation"]).also { if (it == null) problem("apps.$identity has no installation id", app) }
        (ids.keys - setOf("app", "installation")).sorted().forEach { problem("apps.$identity: unknown field '$it'", app) }
        if (id == null || installation == null) null else identity to GitHubApp(id, installation)
    }.toMap()
    val seatsNode = fields["seats"]
    if (seatsNode != null && seatsNode !is Node.Mapping) problem("seats must map roles to an App and its permissions", seatsNode)
    val seats = (seatsNode as? Node.Mapping)?.entries.orEmpty().mapNotNull { (role, seat) ->
        if (role !in personas) problem("seats.$role: no persona declares the role '$role'", seat)
        val read = (seat as? Node.Mapping)?.entries ?: return@mapNotNull null.also { problem("seats.$role must be {app: <identity>, permissions: {…}}", seat) }
        val app = doc.textOrNull(read["app"])
        if (app == null || app !in appNodes) problem("seats.$role names the App '${app ?: (read["app"] as? Node.Scalar)?.literal?.let(::show)}', which github.apps does not hold", read["app"] ?: seat)
        val permissionNodes = (read["permissions"] as? Node.Mapping)?.entries.orEmpty()
        if (permissionNodes.isEmpty()) problem("seats.$role must give its permissions, each read or write", read["permissions"] ?: seat)
        val permissions = permissionNodes.mapNotNull { (name, level) ->
            val value = doc.textOrNull(level)
            if (value !in permissionLevels) null.also { problem("seats.$role gives $name '${(level as? Node.Scalar)?.literal?.let(::show)}', which is neither read nor write", level) }
            else name to value!!
        }.toMap()
        (read.keys - setOf("app", "permissions")).sorted().forEach { problem("seats.$role: unknown field '$it'", seat) }
        if (app == null) null else role to GitHubSeat(app, permissions)
    }.toMap()
    return GitHub(organization ?: "", apps, seats)
}

/** A positive whole number, as an App's or an installation's id is. */
private fun Doc.id(node: Node?): Long? {
    val number = ((node as? Node.Scalar)?.literal as? Literal.Number)?.value
    return number?.takeIf { it.signum() > 0 && it.stripTrailingZeros().scale() <= 0 }?.toLong()
}

/** pool/budgets.yaml (contracts.md §9): slot limits per dimension and warning thresholds. */
/** [vendors]: the roster's, or null when the roster could not be read — then no subscription is checked. */
/** [vendors] and [offices] are null when their file is missing: then no name is checked against it — one problem, not a cascade. */
internal fun readBudgets(doc: Doc, node: Node, vendors: Set<String>?, offices: Set<String>?): Budgets? {
    val fields = doc.fields(doc.mapping(node, null, "the budgets file") ?: return null, null)
    doc.version(fields)
    val slots = (fields["slots"] as? Node.Mapping)?.entries.orEmpty()
    val single = listOf("total", "stages_in_flight_per_effort").associateWith { key ->
        doc.positive(slots[key]).also { if (it == null) doc.problem(null, "slots.$key must be a positive integer") }
    }
    val limits = listOf(Triple("per_subscription", vendors, "subscription"), Triple("per_office", offices, "office")).associate { (key, known, noun) ->
        val map = (slots[key] as? Node.Mapping)?.entries.orEmpty()
        if (map.isEmpty()) doc.problem(null, "slots.$key must name at least one $noun")
        key to map.mapNotNull { (name, limit) ->
            if (known != null && name !in known) doc.problem(null, "$key names unknown $noun '$name'")
            doc.positive(limit).also { if (it == null) doc.problem(null, "$key.$name must be a positive integer") }?.let { name to it }
        }.toMap()
    }
    (slots.keys - setOf("total", "stages_in_flight_per_effort", "per_subscription", "per_office")).forEach { doc.problem(null, "unknown field 'slots.$it'") }
    val warn = (fields["warn"] as? Node.Sequence)?.items?.map { ((it as? Node.Scalar)?.literal as? Literal.Number)?.value }
    val fractions = warn?.filterNotNull()?.takeIf { it.size == warn.size }
    if (fractions == null || fractions.isEmpty() || fractions.any { it <= BigDecimal.ZERO || it >= BigDecimal.ONE } || fractions != fractions.sorted().distinct()) {
        doc.problem(null, "warn must be ascending fractions between 0 and 1")
    }
    val onCap = doc.textOrNull(fields["on_cap"])
    if (onCap != "pause_provisioning") doc.problem(null, "on_cap must be pause_provisioning (a running seat is never stopped)")
    val usage = doc.usage(fields["usage"])
    fields.close()
    return Budgets(Slots(single["total"] ?: 0, limits.getValue("per_subscription"), limits.getValue("per_office"), single["stages_in_flight_per_effort"] ?: 0),
        fractions.orEmpty(), onCap ?: "", usage ?: return null)
}

/** A turn's four parts, as `usage.weights` names them. */
private val usageParts = listOf("input", "output", "cache_write", "cache_read")

/**
 * The block `usage:` of pool/budgets.yaml (contracts.md §9, Amendment 44): each part of a turn's tokens weighted against
 * an input token — all four, none negative — and DEP-6's baseline, the daily median over `median.days` days with at least
 * `median.least` of them. A file without the block is refused, like a broken one. Null when it is not whole.
 */
private fun Doc.usage(node: Node?): Usage? {
    val block = (node as? Node.Mapping)?.entries ?: return null.also { problem(null, "usage must say how a turn's tokens are counted: its weights and its median") }
    (block.keys - setOf("weights", "median")).sorted().forEach { problem(null, "unknown field 'usage.$it'") }
    val weightNodes = (block["weights"] as? Node.Mapping)?.entries.orEmpty()
    (weightNodes.keys - usageParts.toSet()).sorted().forEach { problem(null, "unknown field 'usage.weights.$it'") }
    val weights = usageParts.associateWith { part ->
        ((weightNodes[part] as? Node.Scalar)?.literal as? Literal.Number)?.value?.takeIf { it.signum() >= 0 }
            .also { if (it == null) problem(null, "usage.weights.$part must be a number, not negative") }
    }
    val median = (block["median"] as? Node.Mapping)?.entries.orEmpty()
    (median.keys - setOf("days", "least")).sorted().forEach { problem(null, "unknown field 'usage.median.$it'") }
    val days = positive(median["days"]).also { if (it == null) problem(null, "usage.median.days must be a positive integer") }
    val least = positive(median["least"])?.takeIf { days == null || it <= days }
    if (least == null) problem(null, "usage.median.least must be a positive integer at most usage.median.days")
    val (input, output, cacheWrite, cacheRead) = usageParts.map { weights[it] ?: return null }
    return Usage(Weights(input, output, cacheWrite, cacheRead), Median(days ?: return null, least ?: return null))
}

private fun show(literal: Literal): String = when (literal) {
    is Literal.Text -> literal.value
    is Literal.Number -> literal.value.toPlainString()
    is Literal.Bool -> if (literal.value) "True" else "False"
    Literal.Null -> "None"
}
