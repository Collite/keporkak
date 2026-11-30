package kp.daemon

import java.nio.file.Path

/** `just as-seat <role> [--in <folder>] -- <command…>` (contracts.md §12, Amendment 54): S3.17 T3 builds it. */
object AsSeat {
    fun run(root: Path, office: String, role: String, folder: Path?, command: List<String>, print: (String) -> Unit): Int =
        error("`just as-seat` is not built yet (S3.17 T3): $root $office $role $folder $command $print")
}
