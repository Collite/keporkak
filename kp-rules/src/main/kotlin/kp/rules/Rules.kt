package kp.rules

/** One problem in the rule set: the file it is in, the rule's id when it has one, and what is wrong. */
data class Problem(val file: String, val id: String?, val message: String) {
    override fun toString(): String = listOfNotNull(file, id, message).joinToString(": ")
}

/** What [Rules.load] returns: a typed rule set, or every problem found. Never both. */
sealed interface Loaded {
    val problems: List<Problem>
    data class Valid(val ruleSet: RuleSet) : Loaded { override val problems: List<Problem> get() = emptyList() }
    data class Invalid(override val problems: List<Problem>) : Loaded
}

/** kp-rules' one entry point (architecture.md §2): the texts of the files in, a rule set or its problems out. It reads no file. */
object Rules {
    private val required = listOf(LIFECYCLE, KINDS, ENGAGEMENT, VOCABULARY, ROSTER, OFFICES, BUDGETS)
    private val robotFile = Regex("robots/[a-z0-9-]+\\.yaml")
    private val personaFile = Regex("agents/[a-z0-9-]+/AGENT\\.md")

    /**
     * [files] maps a path relative to the repository to its text: the four `rules/` files of contracts.md §4, every
     * `robots/<name>.yaml` (§8), the three `pool/` files (§9), and each `agents/<role>/AGENT.md` whose modes a robot may wake —
     * and (KP S5.8 T1) the company's settings and the project's, [COMPANY_SETTINGS] and [PROJECT_SETTINGS], where there are any;
     * and (KP S5.10 T1) each delegation of the company's, `settings/delegations/<id>.yaml`.
     */
    fun load(files: Map<String, String>): Loaded {
        val report = Report()
        files.keys.filterNot { it in required || it in SETTINGS_FILES || delegationFile.matches(it) || robotFile.matches(it) || personaFile.matches(it) }.sorted()
            .forEach { report.add(it, null, "not a file of the rule set") }
        required.filterNot { it in files }.forEach { report.add(it, null, "missing") }
        fun parsed(path: String): Node? = files[path]?.let { YamlText.parse(path, it, report) }

        val lifecycle = parsed(LIFECYCLE)?.let { readLifecycle(Doc(LIFECYCLE, report), it) }
        val kinds = parsed(KINDS)?.let { readKinds(Doc(KINDS, report), it) }
        val engagement = parsed(ENGAGEMENT)?.let { readEngagement(Doc(ENGAGEMENT, report), it) }
        val vocabulary = parsed(VOCABULARY)?.let { readVocabulary(Doc(VOCABULARY, report), it) }
        val read = files.keys.filter { robotFile.matches(it) }.sorted().mapNotNull { path ->
            parsed(path)?.let { readRobot(Doc(path, report), it) }?.let { path to it }
        }
        // Two files with one number: each is refused, naming the other (contracts.md §8, Amendment 45).
        read.filter { it.second.order != Robot.UNORDERED }.groupBy { it.second.order }.values.filter { it.size > 1 }.forEach { same ->
            same.forEach { (path, robot) -> report.add(path, null, "order ${robot.order} is also ${same.filter { it.first != path }.joinToString { it.first }}'s: each robot's order is its own") }
        }
        // The active robots are asked the lowest first: the rule set keeps them in that order.
        val robots = read.sortedBy { it.second.order }.toMap()
        val personaModes = files.filterKeys { personaFile.matches(it) }.toSortedMap().mapNotNull { (path, text) ->
            YamlText.frontmatter(path, text, report)?.let { readPersona(Doc(path, report), it) }
        }.toMap()
        val rosterNode = parsed(ROSTER)
        val roster = rosterNode?.let { readRoster(Doc(ROSTER, report), it) }
        val officesNode = parsed(OFFICES)
        // Without a roster there are no vendors to check against: a missing roster is one problem, not one per vendor named.
        val offices = officesNode?.let { readOffices(Doc(OFFICES, report), it, roster?.vendors?.keys, personaModes.keys) }
        val github = officesNode?.let { readGitHub(Doc(OFFICES, report), it, personaModes.keys) }
        val budgetsNode = parsed(BUDGETS)
        // Without the offices file there are no offices to check against: a missing file is one problem, not one per office named.
        val budgets = budgetsNode?.let { readBudgets(Doc(BUDGETS, report), it, roster?.vendors?.keys, offices?.keys) }
        // KP S5.8 T1: the company's settings and the project's — read against the gauges and the budgets of the engagement.
        val settings = engagement?.let { Settings(
            parsed(COMPANY_SETTINGS)?.let { readSettings(Doc(COMPANY_SETTINGS, report), it, company = true, engagement.gauges, engagement.budgets) },
            parsed(PROJECT_SETTINGS)?.let { readSettings(Doc(PROJECT_SETTINGS, report), it, company = false, engagement.gauges, engagement.budgets) },
        ) }
        // KP S5.10 T1, T2: each delegation of the company's, read against the kinds and their reserved mark — and the Admin's limit
        // (m-dsk-038501): the kinds the guard keeps from every act when a seat asked them, against the seats the office's robots send as.
        val askedByASeat = engagement?.forTheAdmin?.require.orEmpty().mapNotNull(::askedByASeat).toSet()
        val officeSeats = robots.values.map { it.role }.toSet() + "mailroom"
        val delegations = kinds?.let { known -> files.keys.mapNotNull { path -> delegationFile.matchEntire(path)?.groupValues?.get(1)?.let { path to it } }.sortedBy { it.second }
            .mapNotNull { (path, id) -> parsed(path)?.let { readDelegation(Doc(path, report), it, id, known, askedByASeat, officeSeats) } }.associateBy { it.id } }
        // KP S5.10 T11: the company's `delegable` names kinds reserved per repository, and no other.
        if (kinds != null) settings?.company?.delegable?.keys?.forEach { kind ->
            if (kinds[kind]?.reserved != Reserved.PER_REPOSITORY) report.add(COMPANY_SETTINGS, null, "delegable: '$kind' is no kind reserved per repository")
        }
        if (lifecycle == null || kinds == null || engagement == null || vocabulary == null || roster == null || offices == null || budgets == null || settings == null || delegations == null) {
            return Loaded.Invalid(report.problems)
        }

        val rules = RulesCheck(report, lifecycle, kinds, engagement, vocabulary, robots, personaModes).apply { run() }
        RobotsCheck(report, rules, kinds, engagement, vocabulary, robots, personaModes).run()
        val officeValues = (officesNode as Node.Mapping).entries["offices"].let { it as? Node.Mapping }?.entries?.values?.map { flatten(it) }.orEmpty()
        val values = mapOf(PoolFile.ROSTER to listOf(flatten(rosterNode)), PoolFile.OFFICE to officeValues, PoolFile.BUDGET to listOf(flatten(budgetsNode)))
        val uses = uses(lifecycle, kinds, engagement, robots)
        checkPoolValues(report, uses, values)
        checkCountersRead(report, lifecycle, uses)
        checkTheOfficesGate(report, uses)
        checkBlocksNotRepeated(report, engagement, uses)
        checkBlocksNameNoBlock(report, engagement)
        rosterRoles(report, roster, engagement)
        jobsCheck(report, kinds, offices)

        val problems = report.problems
        return if (problems.isNotEmpty()) Loaded.Invalid(problems)
        else Loaded.Valid(RuleSet(lifecycle, kinds, engagement, vocabulary, robots, Pool(roster, offices, budgets, values, github,
            mapOf(ROSTER to lines(rosterNode), OFFICES to lines(officesNode), BUDGETS to lines(budgetsNode))), personaModes, settings, delegations))
    }

    /**
     * A job's `closes` (contracts.md §4.2, §9 "For S5.3", Amendment 124): of a kind's `opens`, each a kind whose `from` is the
     * opening kind's `to` — a kind addressed to roles — and of a scheduled seat's `job`, each a kind its role sends. A job is
     * closed only by a delivery from its own seat: a kind that seat never sends would leave it open for ever.
     */
    private fun jobsCheck(report: Report, kinds: Map<String, Kind>, offices: Map<String, Office>) {
        kinds.values.forEach { kind ->
            val opens = kind.opens ?: return@forEach
            val to = (kind.to as? Destination.Parties)?.names ?: return@forEach report.add(KINDS, kind.name, "opens a job for no role: its to must name roles")
            opens.closes.forEach { closes ->
                val closer = kinds[closes] ?: return@forEach report.add(KINDS, kind.name, "opens.job.closes names unknown kind '$closes'")
                if (!to.all { it in closer.from }) report.add(KINDS, kind.name, "opens.job.closes names '$closes', which ${to.joinToString(" | ")} does not send")
            }
        }
        offices.forEach { (office, entry) ->
            entry.scheduled?.seats.orEmpty().forEach { seat ->
                seat.job?.closes?.forEach { closes ->
                    val closer = kinds[closes] ?: return@forEach report.add(OFFICES, office, "scheduled seat '${seat.seat}': job.closes names unknown kind '$closes'")
                    if (seat.role !in closer.from) report.add(OFFICES, office, "scheduled seat '${seat.seat}': job.closes names '$closes', which ${seat.role} does not send")
                }
            }
        }
    }

    /** A role the roster reserves a model for, or puts on a model outright, is a role of the engagement. */
    private fun rosterRoles(report: Report, roster: Roster, engagement: Engagement) {
        roster.reserved.forEach { (model, roles) -> roles.filterNot { it in engagement.roles }.forEach { report.add(ROSTER, null, "reserved model '$model' names unknown role '$it'") } }
        roster.roleModels.keys.filterNot { it in engagement.roles }.forEach { report.add(ROSTER, null, "role_models names unknown role '$it'") }
    }
}
