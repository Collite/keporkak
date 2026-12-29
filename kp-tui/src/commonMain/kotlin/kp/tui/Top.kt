package kp.tui

import kp.cli.Head

/** What stands between the office's part of the top line and the Admin's (detailed design §7.1). */
private const val APART = "        "

/**
 * The top of the screen shown: the head's line, `as of` or `stale`, what the office believes of the Admin, and whether this program
 * may sign. Where they do not fit [width] they take two lines, and the second begins with `as of` or `stale`: that is never what the
 * terminal's edge cuts.
 */
internal fun top(state: State, width: Int, cut: Cut, times: List<String?>): List<String> {
    val at = state.scope ?: 0
    val office = state.offices[at]
    val head = office.head
    if (office.otherFeed != null || head == null) return listOf(silent(office))
    val rest = asOf(office, times.getOrNull(at)) + APART + head.presence + " · " + signing(office, head)
    val whole = head.line + " · " + rest
    return if (cut(whole, width) == whole) listOf(whole) else listOf(head.line, rest)
}

/** The one line of an office that shows nothing (`kb/contracts.md` §8; design §4.6). */
internal fun silent(office: Office): String = when {
    office.otherFeed != null -> "${office.name} speaks feed ${office.otherFeed}; this $PROGRAM reads feed $FEED"
    office.unreached != null -> "${office.name} cannot be reached: ${office.unreached} — it is tried again"
    else -> "${office.name} has not been heard yet"
}

internal fun asOf(office: Office, time: String?): String = (if (office.stale) "stale — last heard " else "as of ") + (time ?: office.head?.at.orEmpty())

private fun signing(office: Office, head: Head): String = when {
    head.sitting?.gives == false -> noHands(head)
    office.signedIn -> "signed in"
    else -> "not signed in"
}

/** Said on the top and, when a hand is pressed, below: the reason is the office's. */
internal fun noHands(head: Head): String = "no hands" + head.sitting?.reason?.let { ": $it" }.orEmpty()
