package kp.facts

/**
 * KP S5.9 T10 (D-428; architecture.md §10.5, §10.12): what a re-plan changes of the `done` sentences — the stage's, its list's `DONE`
 * section, and the phase's, its hand-over's `done:` — read as the working tree holds each against the project's last commit, the one
 * the re-plan is made on. A file the commit does not hold yet changes no sentence: it is new. Each is read as the list's and the
 * hand-over's readers read it; nothing is written.
 */
internal class DoneSections(private val reading: Reading, private val stage: StageId) {
    /** Each file of the stage whose `done` sentences differ from the last commit's: its path, the text at the commit, the text now. */
    val changed: List<Triple<String, String, String>> by lazy {
        files().mapNotNull { (path, section) ->
            val now = section(reading.where.project.resolve(path).toFile().takeIf { it.isFile }?.readText()?.let { Text(path, it) } ?: return@mapNotNull null)
            val shown = reading.git.run(reading.git.root(reading.where.project), "show", "HEAD:./$path", ok = setOf(0, 128))
            if (shown.code != 0) return@mapNotNull null
            val then = section(Text(path, shown.output))
            if (then == now) null else Triple(path, then, now)
        }
    }

    /** The stage's list and its phase's hand-over, each with the reader of its `done` sentences; a file that is not there, none. */
    private fun files(): List<Pair<String, (Text) -> String>> {
        val list = reading.listFiles(stage).second.singleOrNull()
        val folder = Folder.of(reading.where, stage.effort)
        val handOver = folder.prefix + handOverFile(stage.phase)
        return listOfNotNull(
            list?.let { it to { text: Text -> StageList(text).section(StageList.DONE).joinToString("\n") { index -> text.lines[index] } } },
            handOver.takeIf { folder.dir.resolve(handOverFile(stage.phase)).toFile().isFile }?.let { it to ::handOverDone },
        )
    }

    /** The hand-over's `done:` key and its lines below it, as they stand; none when it has none. */
    private fun handOverDone(text: Text): String {
        val key = text.lines.indexOfFirst { it.startsWith("${HandOver.DONE}:") }.takeIf { it >= 0 } ?: return ""
        val end = (key + 1 until text.lines.size).firstOrNull { text.lines[it].isNotEmpty() && !text.lines[it][0].isWhitespace() } ?: text.lines.size
        return text.lines.subList(key, end).joinToString("\n")
    }
}

/** `done.changed(stage)`: the stage's or its phase's `done` sentences differ from the last commit's. */
internal fun Reading.doneChanged(): Observation {
    val changed = DoneSections(this, stage()).changed
    return Observation.Value(changed.isNotEmpty(), if (changed.isEmpty()) "the done sentences of ${stage().id} are as the last commit holds them" else "changed against HEAD: " + changed.joinToString(", ") { it.first })
}

/** `done.before(stage)`: by file, the `done` sentences a re-plan changed, as the last commit holds them. */
internal fun Reading.doneBefore(): Observation = DoneSections(this, stage()).changed.let { changed ->
    Observation.Value(changed.associateTo(LinkedHashMap()) { it.first to it.second }, "HEAD: " + changed.joinToString(", ") { it.first }.ifEmpty { "none changed" })
}

/** `done.after(stage)`: by file, the `done` sentences a re-plan changed, as the working tree holds them. */
internal fun Reading.doneAfter(): Observation = DoneSections(this, stage()).changed.let { changed ->
    Observation.Value(changed.associateTo(LinkedHashMap()) { it.first to it.third }, "the working tree: " + changed.joinToString(", ") { it.first }.ifEmpty { "none changed" })
}
