package kp.ops

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.writeText

/**
 * KP/P4/S4.28 T7 (#155; contracts.md §7 "For S4.28", Amendment 108) — [ProjectPush.lacking], what the watch's push when Bora is
 * asked reads: of messages' ids, those origin's log does not hold. A `git grep` that fails is not "origin lacks it" — whatever
 * it printed, nothing at all among it — so the watch pushes nothing for it and says why. The seam is `kp-ops`' push on a
 * remote and a checkout the spec builds with the real `git`, and a `git` of the spec's whose `grep` ends 128 and prints
 * nothing; every other command is the real one's. The mutant: the failure read only when it printed something, as before.
 */
class OriginsLogSpec : StringSpec({
    "origin's log holds one id and lacks the other: the other is lacking" {
        Logged().use { l ->
            l.push().lacking(listOf(HELD, LACKING)) shouldBe ProjectPush.Lacking.Ok(setOf(LACKING))
        }
    }

    "git grep fails and prints nothing: origin's log could not be read — no id is said to be lacking (#155)" {
        Logged().use { l ->
            l.push(GitCommand(l.failingGrep.toString())).lacking(listOf(HELD, LACKING)) shouldBe
                ProjectPush.Lacking.Failed("origin's log could not be read: git grep ended 128")
        }
    }
}) {
    private companion object {
        const val HELD = "m-dsk-000001"
        const val LACKING = "m-dsk-000002"
    }
}

/** A project's remote whose `mail/` holds one message's id, the office's checkout of it, and a `git` whose `grep` fails silently. */
private class Logged : AutoCloseable {
    val remote = Remote("keporkak-project.git", mapOf("mail/KP/log.jsonl" to "{\"id\":\"m-dsk-000001\"}\n"))
    val checkout = remote.clone("project")
    val failingGrep = remote.home.resolve("git").apply {
        writeText("#!/bin/sh\nfor a in \"\$@\"; do [ \"\$a\" = grep ] && exit 128; done\nexec git \"\$@\"\n")
        toFile().setExecutable(true)
    }

    fun push(git: GitCommand = GitCommand()) = ProjectPush(checkout, { Minted.Ok(Token("ghs_theSpecsOwnToken", "2026-12-15T10:00:00Z")) }, git)

    override fun close() = Unit
}
