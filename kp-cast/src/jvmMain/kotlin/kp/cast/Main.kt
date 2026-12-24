package kp.cast

import okio.FileSystem
import kotlin.system.exitProcess

/**
 * The JVM program's entry: [entry] given the system's files and environment; what it printed on standard output, its
 * errors on standard error, and its exit — the same code as the native programs'.
 */
fun main(arguments: Array<String>) {
    val ran = entry(arguments.toList(), FileSystem.SYSTEM, System::getenv)
    ran.printed.forEach(::println)
    ran.errors.forEach(System.err::println)
    exitProcess(ran.exit)
}
