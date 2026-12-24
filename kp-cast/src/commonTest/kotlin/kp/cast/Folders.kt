package kp.cast

import okio.FileSystem
import okio.Path
import kotlin.random.Random

/** The disk the specs write their casts on, through okio: each cast in a temporary folder of its own. */
val disk: FileSystem = FileSystem.SYSTEM

/** A cast of [files] — a path under the cast folder to its text — written to a fresh temporary folder, given to [use], then removed. */
fun <T> withCast(files: Map<String, String>, use: (Path) -> T): T {
    val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kp-cast-spec-${Random.nextLong().toULong()}"
    disk.createDirectories(folder)
    try {
        files.forEach { (path, text) -> folder.write(path, text) }
        return use(folder)
    } finally {
        disk.deleteRecursively(folder)
    }
}

/** Writes [text] at [path] under this folder, making the folders between. */
fun Path.write(path: String, text: String) {
    val file = this / path
    file.parent?.let(disk::createDirectories)
    disk.write(file) { writeUtf8(text) }
}

/** The text with the line that begins with [start] taken out. */
fun String.without(start: String): String = lines().filterNot { it.startsWith(start) }.joinToString("\n")
