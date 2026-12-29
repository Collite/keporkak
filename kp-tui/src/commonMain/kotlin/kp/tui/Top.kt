package kp.tui

import kp.cli.Head

/** What stands between the office's part of the top line and the Admin's (detailed design §7.1). */
private const val APART = "        "

/**
 * The top of the screen shown: the head's line, `as of` or `stale`, what the office believes of the Admin, and whether this program
 * may sign. Where they do not all [fits] they take two lines, and the second begins with `as of` or `stale`: that is never what the
 * terminal's edge cuts.
 */
internal fun top(state: State, times: List<String?>, fits: (String) -> Boolean): List<String> {
    val at = state.scope ?: return listOf(all(state, times))
    val office = state.offices[at]
    val head = office.head
    if (office.otherFeed != null || head == null) return listOf(silent(office))
    val rest = asOf(office, times.getOrNull(at)) + APART + head.presence + " · " + if (head.sitting?.gives == false) noHands(head) else sign(office)
    val whole = head.line + " · " + rest
    return if (fits(whole)) listOf(whole) else listOf(head.line, rest)
}

/** The one line of an office that shows nothing (`kb/contracts.md` §8; design §4.6). */
internal fun silent(office: Office): String = when {
    office.otherFeed != null -> "${office.name} speaks feed ${office.otherFeed}; this $PROGRAM reads feed $FEED"
    office.unreached != null -> "${office.name} cannot be reached: ${office.unreached} — it is tried again"
    else -> "${office.name} has not been heard yet"
}

internal fun asOf(office: Office, time: String?): String = (if (office.stale) "stale — last heard " else "as of ") + (time ?: office.head?.at.orEmpty())

/**
 * The top over all offices has no office's line. Its time is the oldest of those the offices were heard at: all that is shown is at
 * least that late. An office that is stale, or not heard, says so on its own row.
 */
private fun all(state: State, times: List<String?>): String {
    val oldest = state.offices.indices.filter { state.offices[it].head != null && !state.offices[it].stale }.minByOrNull { state.offices[it].head!!.at }
    return "all offices" + oldest?.let { " · " + asOf(state.offices[it], times.getOrNull(it)) }.orEmpty()
}

internal const val NOT_SIGNED_IN = "not signed in"

/** Whether this program may send the Admin's answers, in three words; the top adds the office's reason. */
internal fun sign(office: Office): String = when {
    office.head?.sitting?.gives == false -> "no hands"
    office.signedIn -> "signed in"
    else -> NOT_SIGNED_IN
}

/** Said on the top and, when a hand is pressed, below: the reason is the office's. */
internal fun noHands(head: Head): String = "no hands" + head.sitting?.reason?.let { ": $it" }.orEmpty()
