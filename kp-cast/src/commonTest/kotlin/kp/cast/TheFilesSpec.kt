package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import okio.FileSystem
import okio.Path.Companion.toPath

/** A file's bytes, read by okio (KT-a S0.1 T4): the one use of the pin until the commands read the cast. */
class TheFilesSpec : FunSpec({
    test("a file's bytes are read as they are written, a byte-order mark and a CR among them") {
        val files = FileSystem.SYSTEM
        val written = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'a'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte(), 0)
        val path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kp-cast-the-files-spec.bin"
        files.write(path) { write(written) }
        try {
            readBytes(files, path).toList() shouldBe written.toList()
        } finally {
            files.delete(path)
        }
    }

    test("a file that is not there is no bytes but an error that names it") {
        val path = "/kp-cast-no-such-folder/no-such-file".toPath()
        val error = runCatching { readBytes(FileSystem.SYSTEM, path) }.exceptionOrNull()
        (error?.message ?: "no error") shouldContain "no-such-file"
    }
})
