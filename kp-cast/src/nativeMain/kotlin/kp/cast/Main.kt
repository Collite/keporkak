package kp.cast

import kotlin.system.exitProcess

/** The native program's entry (macosArm64, linuxX64, linuxArm64): [entry], printed, and its exit. */
fun main(arguments: Array<String>) {
    val ran = entry(arguments.toList())
    ran.printed.forEach(::println)
    exitProcess(ran.exit)
}
