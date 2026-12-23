package kp.cast

import okio.FileSystem
import okio.Path

/**
 * A file's bytes, as they are on the disk (architecture §3: files by okio). Each `main` gives the system's [FileSystem];
 * a file that cannot be read throws okio's IOException, which names it.
 */
fun readBytes(files: FileSystem, path: Path): ByteArray = files.read(path) { readByteArray() }
