package kp.mailroom

import kp.rules.Engagement
import kp.rules.roleOf

/**
 * KP S5.6 (architecture.md §10.2, GI-1): whose the release of a hold is, when [party] waits — the manager of its role, its `reports_to`;
 * else the Admin. No hold is without an owner. The mailroom's, which writes the owner on the `held` record.
 */
internal fun Engagement.releaseOf(party: String?): String = party?.let(::roleOf)?.let(roles::get)?.reportsTo ?: ADMIN

/** The Admin, as a party and as the owner of a release (contracts.md §2.1). */
internal const val ADMIN = "bora"
