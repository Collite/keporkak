package kp.cast

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import okio.FileSystem
import platform.posix.fflush
import platform.posix.fprintf
import platform.posix.getenv
import platform.posix.stderr
import platform.posix.stdout
import kotlin.system.exitProcess

/**
 * The native program's entry (macosArm64, linuxX64, linuxArm64): [entry] given the system's files and environment;
 * what it printed on standard output, its errors on standard error, and its exit.
 */
@OptIn(ExperimentalForeignApi::class)
fun main(arguments: Array<String>) {
    val ran = entry(arguments.toList(), FileSystem.SYSTEM, { name -> getenv(name)?.toKString() })
    ran.printed.forEach(::println)
    fflush(stdout)
    ran.errors.forEach { fprintf(stderr, "%s\n", it) }
    exitProcess(ran.exit)
}
