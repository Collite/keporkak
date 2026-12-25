package kp.cast

/** kt/contracts.md §4's hash of [text]. */
fun hash(text: String): String = TODO("T3")

/** The lines of the section `{#id}` of the file [text]. */
fun section(text: String, id: String): String = TODO("T3")

/** The hash of the file [text], or of its section [id]. */
fun hashOf(text: String, id: String? = null): String = TODO("T3")
