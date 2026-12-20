package kp.daemon

import kp.driver.Outcome
import kp.driver.home.Profile
import kp.facts.Pins
import kp.rules.RuleSet
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * What the pin facts are handed (KP/P4/S4.5; contracts.md §4.4, §7 "For S4.5", Amendment 118): `kp-facts` reads no YAML,
 * so the daemon reads, at each ask, each profile under [root]'s `docs/profiles/` — the profile a seat's home is built with
 * ([Profile], as the packaging reads it): its `effort` and its `pin_files` — and the names the roster in force ([rules])
 * gives the vendors' adapters. [root] is the office's checkout of its own repository, where its rules are read.
 */
object PinsOfTheOffice {
    /**
     * The pins of [root]'s profiles and [rules]' roster; null when a profile cannot be read, or two name one effort — the
     * readers of the pin files then say so, and a stage that touches a pin file is not merged until they can.
     */
    fun read(root: Path, rules: RuleSet): Pins? {
        val folder = root.resolve(PROFILES).takeIf { it.isDirectory() } ?: return Pins(emptyMap(), adapters(rules))
        val files = HashMap<String, List<String>>()
        for (file in folder.listDirectoryEntries("*.md").sortedBy { it.name }) {
            val name = file.name.removeSuffix(".md")
            val profile = (runCatching { Profile.read(name, Files.readString(file)) }.getOrNull() as? Outcome.Ok)?.value ?: return null
            val effort = profile.values[EFFORT] as? String ?: continue
            val globs = when (val pins = profile.values[PIN_FILES]) {
                null -> emptyList()
                is List<*> -> pins.map { it as? String ?: return null }
                else -> return null
            }
            if (files.put(effort, globs) != null) return null
        }
        return Pins(files, adapters(rules))
    }

    /** The adapters only, for a reader that reads no pin file: what `stage.moves_the_adapter` compares the list's move with. */
    fun adapters(rules: RuleSet): Set<String> = rules.pool.roster.vendors.values.map { it.adapter }.toSet()

    private const val PROFILES = "docs/profiles"
    private const val EFFORT = "effort"
    private const val PIN_FILES = "pin_files"
}
