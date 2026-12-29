package kp.tui

/** For each office the time its last head was made, on this machine's clock: [offset] says how many seconds that is ahead of UTC at an instant. */
fun times(state: State, offset: (epochSeconds: Long) -> Int): List<String?> = state.offices.map { office -> office.head?.let { clock(it.at, offset) } }

private val AT = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})Z""")

/** `2026-12-25T13:02:07Z` as hours, minutes and seconds of the clock [offset] ahead; a text of another form as it came. */
internal fun clock(at: String, offset: (Long) -> Int): String {
    val (year, month, day, hour, minute, second) = AT.matchEntire(at)?.groupValues?.drop(1)?.map(String::toInt)?.let(::Six) ?: return at
    val utc = days(year, month, day) * 86_400 + hour * 3_600 + minute * 60 + second
    val local = (utc + offset(utc)).mod(86_400L).toInt()
    return listOf(local / 3_600, local / 60 % 60, local % 60).joinToString(":") { it.toString().padStart(2, '0') }
}

private class Six(private val of: List<Int>) {
    operator fun component1() = of[0]
    operator fun component2() = of[1]
    operator fun component3() = of[2]
    operator fun component4() = of[3]
    operator fun component5() = of[4]
    operator fun component6() = of[5]
}

/** The days from 1970-01-01 to this date of the Gregorian calendar; the year is counted from March, so that a leap day ends it. */
private fun days(year: Int, month: Int, day: Int): Long {
    val from = if (month > 2) year else year - 1
    val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
    return from * 365L + from / 4 - from / 100 + from / 400 + dayOfYear - 719_468
}
