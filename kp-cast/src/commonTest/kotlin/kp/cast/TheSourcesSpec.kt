package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import okio.Path
import okio.Path.Companion.toPath

/**
 * The module's own sources (P2's retro, C3; KT-a S3.2 flag 10): a byte-order mark is written as the escape `\uFEFF`,
 * never as the raw character — it reads as nothing, and a reader sees an empty string where it stands. The specs
 * run with the module's folder as the JVM's working folder; its `build` folder and dot folders are no sources.
 */
class TheSourcesSpec : FunSpec({
    test("no .kt or .kts file under kp-cast holds a raw U+FEFF; the escape is the form") {
        val sources = sources(".".toPath())
        sources.shouldNotBeEmpty()
        sources.filter { file -> BOM in disk.read(file) { readUtf8() } }.map { "$it" }.shouldBeEmpty()
    }
})

/** The byte-order mark, as the escape this file writes it in. */
private const val BOM = '\uFEFF'

/** Every `.kt` and `.kts` file under [folder], its `build` folder and dot folders passed over. */
private fun sources(folder: Path): List<Path> = disk.list(folder).flatMap { path ->
    val metadata = disk.metadata(path)
    when {
        path.name.startsWith(".") || (metadata.isDirectory && path.name == "build") -> emptyList()
        metadata.isDirectory -> sources(path)
        path.name.endsWith(".kt") || path.name.endsWith(".kts") -> listOf(path)
        else -> emptyList()
    }
}
