package kp.cast

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.poll
import platform.posix.pollfd

@OptIn(ExperimentalForeignApi::class)
internal actual fun pollBoth(streams: CPointer<pollfd>): Int = poll(streams, 2uL, -1)
