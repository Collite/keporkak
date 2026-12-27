package kp.cast

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Today's day in UTC, `yyyy-mm-dd` (the list's flag 3): the first ten characters of the instant ISO 8601 writes. */
@OptIn(ExperimentalTime::class)
fun utcToday(): String = Clock.System.now().toString().take(10)
