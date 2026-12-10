package kp.facts

import java.nio.file.Files
import java.nio.file.InvalidPathException

/**
 * `fixture.exists(pointer)` (contracts.md §4.4, §2.2 "For S4.1", Amendment 85): true of a path inside the project checkout
 * that is there. The pointer is the path relative to the checkout — `project:` before it is read as nothing — or an
 * absolute path. One that is not there is false; so is one that leaves the checkout, by `..`, by an absolute path or by a
 * link: it is no fixture of the project, whatever is there.
 */
internal fun Reading.fixtureExists(): Observation {
    val pointer = asked.text("pointer").removePrefix("project:")
    val project = where.project.toAbsolutePath().normalize()
    val path = try {
        project.resolve(pointer).normalize()
    } catch (error: InvalidPathException) {
        return Observation.Value(false, "'$pointer' is no path")
    }
    if (pointer.isBlank() || !path.startsWith(project) || path == project) return Observation.Value(false, "'$pointer' is no path inside the project checkout $project")
    if (!Files.exists(path)) return Observation.Value(false, "${project.relativize(path)} is not in the project checkout")
    // A link, here or above, may lead out of the checkout: what it reaches is read where it is.
    val real = try {
        path.toRealPath()
    } catch (error: java.io.IOException) {
        return Observation.Value(false, "${project.relativize(path)} leads nowhere: ${error.message}")
    }
    if (!real.startsWith(project.toRealPath())) return Observation.Value(false, "${project.relativize(path)} leads out of the project checkout, to $real")
    return Observation.Value(true, "${project.relativize(path)} is in the project checkout")
}
