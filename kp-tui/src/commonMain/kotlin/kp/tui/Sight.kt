package kp.tui

/** What is in sight of a first screen: the places of its [lines] in the body, and how many [rows] of the cursor's band are among them. */
internal data class Sight(val lines: List<Int>, val rows: Int)

/** So many rows of a band stay in sight under its title while the cursor is in another one. */
private const val BESIDE_IT = 3

/**
 * What is in sight of an office's first screen when its bands do not all fit into the [room]: every title, [BESIDE_IT] rows of each band or
 * all where it has fewer, and in the lines that are left more of the band the cursor is in, then of the others from the first on. The
 * cursor's band goes with the cursor, the others show their beginning. So no long inbox pushes the other bands away
 * (Collite/keporkak#258), and nothing is left out: the cursor comes to every row. [bands] are their lines, the titles among them, with
 * an empty line between two; [at] is the cursor's line in the body. Null where all of it fits, and where not even this does: then the
 * screen is one list.
 */
internal fun sight(bands: List<Int>, at: Int?, room: Int): Sight? {
    val starts = bands.runningFold(0) { start, size -> start + size + 1 }
    if (bands.isEmpty() || starts.last() - 1 <= room) return null
    val sizes = bands.map { minOf(it, 1 + BESIDE_IT) }.toMutableList()
    var free = room - (bands.size - 1) - sizes.sum()
    if (free < 0) return null
    val on = bands.indices.last { starts[it] <= (at ?: 0) }
    for (band in listOf(on) + bands.indices) {
        val more = minOf(free, bands[band] - sizes[band])
        sizes[band] += more
        free -= more
    }
    val lines = bands.indices.flatMap { band ->
        val first = starts[band] + 1
        val rows = sizes[band] - 1
        val from = if (band == on && at != null) (at - first - rows / 2).coerceIn(0, bands[band] - sizes[band]) else 0
        listOf(starts[band]) + List(rows) { first + from + it } + if (band < bands.lastIndex) listOf(starts[band] + bands[band]) else emptyList()
    }
    return Sight(lines, sizes[on] - 1)
}
