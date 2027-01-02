package kp.tui

import kp.cli.Head
import kp.cli.NO_DAEMON

/** What stands between the office's part of the top line and the Admin's (detailed design §7.1). */
private const val APART = "        "

/**
 * The top of the screen shown: the head's line, `as of` or `stale`, what the office believes of the Admin, and whether this program
 * may sign. Where they do not all [fits] they take two lines, and the second begins with `as of` or `stale`: that is never what the
 * terminal's edge cuts.
 */
internal fun top(state: State, times: List<String?>, fits: (String) -> Boolean): List<String> {
    val at = state.scope ?: return all(state, times, fits)
    val office = state.offices[at]
    val head = office.head
    if (office.otherFeed != null || head == null) return listOf(silent(office))
    val rest = asOf(office, times.getOrNull(at)) + APART + head.presence + " · " + if (head.sitting?.gives == false) noHands(head) else sign(office)
    val whole = head.line + " · " + rest
    return if (fits(whole)) listOf(whole) else listOf(head.line, rest)
}

/** The one line of an office that shows nothing (`kb/contracts.md` §8; design §4.6). */
internal fun silent(office: Office): String = when {
    office.otherFeed != null -> otherFeed(office)
    office.mute -> "${office.name}: its kp says nothing and may be too old — start $PROGRAM again once it is replaced"
    office.ended != null -> ended(office, office.ended) + " — it is tried again"
    else -> "${office.name} has not been heard yet"
}

internal fun otherFeed(office: Office): String = "${office.name} speaks feed ${office.otherFeed}; this $PROGRAM reads feed $FEED"

/** How the office's feed ended, and why. */
internal fun ended(office: Office, ended: Event.Ended): String = office.name + when (ended.code) {
    NO_DAEMON -> ": no daemon answers"
    UNREACHED -> " cannot be reached" + ended.reason
    else -> ": its feed ended with ${ended.code}" + ended.reason
}

private val Event.Ended.reason: String get() = last?.let { ": $it" }.orEmpty()

internal fun asOf(office: Office, time: String?): String = (if (office.stale) "stale — last heard " else "as of ") + office.heardAt(time)

private fun Office.heardAt(time: String?): String = time ?: head?.at.orEmpty()

/**
 * The top over all offices has no office's line. Its `as of` is the oldest time of the offices that are not stale: what is shown of
 * those is at least that late. Each stale office has a line of its own under it, which begins with `stale` and its name: its rows
 * may be all that is in sight, and its own row in the overview can be scrolled away or cut.
 */
private fun all(state: State, times: List<String?>, fits: (String) -> Boolean): List<String> {
    val (stale, late) = state.byName.filter { state.offices[it].head != null }.partition { state.offices[it].stale }
    val asOf = late.minByOrNull { state.offices[it].head!!.at }?.let { asOf(state.offices[it], times.getOrNull(it)) }
    val whole = listOfNotNull(ALL, asOf).joinToString(" · ")
    return (if (fits(whole)) listOf(whole) else listOfNotNull(ALL, asOf)) +
        stale.map { "stale — ${state.offices[it].name}, last heard ${state.offices[it].heardAt(times.getOrNull(it))}" }
}

private const val ALL = "all offices"

/** How many lines the top of the screen shown takes at this width, every time in it as long as a clock shows it. */
internal val State.topLines: Int get() = top(this, offices.map { "00:00:00" }) { text -> escaped(text).let { cut(it, size.width) == it } }.size

internal const val NOT_SIGNED_IN = "not signed in"

/** Whether this program may send the Admin's answers, in three words; the top adds the office's reason. */
internal fun sign(office: Office): String = when {
    office.head?.sitting?.gives == false -> "no hands"
    office.signedIn -> "signed in"
    else -> NOT_SIGNED_IN
}

/** Said on the top and, when a hand is pressed, below: the reason is the office's. */
internal fun noHands(head: Head): String = "no hands" + head.sitting?.reason?.let { ": $it" }.orEmpty()
