package kp.cast

import kotlin.system.exitProcess

/** The JVM program's entry: [entry], printed, and its exit — the same code as the native programs'. */
fun main(arguments: Array<String>) {
    val ran = entry(arguments.toList())
    ran.printed.forEach(::println)
    exitProcess(ran.exit)
}
