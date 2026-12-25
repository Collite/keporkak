package kp.cast

import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

actual fun runProgram(call: Call): Output {
    val process = try {
        ProcessBuilder(listOf(call.program) + call.arguments)
            .directory(File(call.folder))
            .redirectInput(ProcessBuilder.Redirect.INHERIT)
            .start()
    } catch (refused: IOException) {
        throw Unstartable(refused.message ?: "${call.program} cannot be started")
    }
    // Both streams are read at once, so a program that fills one while the other is read does not wait for ever.
    var err = ByteArray(0)
    val reader = thread(name = "kp-cast-stderr") { err = process.errorStream.readAllBytes() }
    val out = process.inputStream.readAllBytes()
    reader.join()
    return Output(out, err, process.waitFor())
}
