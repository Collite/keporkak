package kp.cast

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * The history (KT-a S2.1 T4; kt/contracts.md §5): one call of git, its output split on NUL as bytes, each commit its id,
 * its author's e-mail, its date and its trailers — key and value apart. The stand-in answers with git's bytes as git
 * 2.53 prints them.
 */
class TheHistorySpec : FunSpec({
    val one = "7719044700f63cb2280e10a67cf3ce15aab5f3a6"
    val two = "faff3e11c7cb49ca193ab1bf869135518414355b"
    val three = "205da9d22bfc1e8b92c10f531272eab8ab47720e"
    val printed = "$one\na@x\n2026-12-25\nRatified\nä.md 0123456789ab\u0000" +
        "$two\nb@x\n2026-12-24\nRatified\na b.md 0123456789ab\nReopened\nx:y.md\nNote\nlong folded\u0000" +
        "$three\na@x\n2026-12-23\n\u0000"

    test("git is called once, as §5 writes it, from HEAD in the project — after flag 6's guards (S2.2)") {
        val stand = StandIn { answer(0, out = printed) }
        readHistory("/the/project", stand)
        stand.calls shouldBe listOf(Call(
            "git",
            GIT_GUARDS + listOf("log", "--topo-order", "-z", "--format=%H%n%ae%n%as%n%(trailers:only,unfold,separator=%n,key_value_separator=%n)", "HEAD"),
            "/the/project",
        ))
        GIT_GUARDS.takeLast(1) shouldBe listOf("--literal-pathspecs")
    }

    test("each commit, in git's order, with its id, its author's e-mail, its date and its trailers as key and value") {
        readHistory("/p", StandIn { answer(0, out = printed) }) shouldBe listOf(
            Commit(one, "a@x", "2026-12-25", listOf(Trailer("Ratified", "ä.md 0123456789ab"))),
            Commit(two, "b@x", "2026-12-24", listOf(
                Trailer("Ratified", "a b.md 0123456789ab"),
                Trailer("Reopened", "x:y.md"),
                Trailer("Note", "long folded"),
            )),
            Commit(three, "a@x", "2026-12-23", emptyList()),
        )
    }

    test("the records are split on NUL as bytes before they are decoded: a byte that is no UTF-8 stays in its record") {
        val bytes = "$one\na@x\nd\nRatified\n".encodeToByteArray() + byteArrayOf(0xC3.toByte()) + ".md 0123456789ab".encodeToByteArray() +
            byteArrayOf(0) + "$three\na@x\nd\n".encodeToByteArray() + byteArrayOf(0)
        history(bytes).map { it.id } shouldBe listOf(one, three)
    }

    test("git's exit that is not 0 is the history not read, with git's last line; git not started too") {
        shouldThrow<Unreadable> {
            readHistory("/p", StandIn { answer(128, err = "fatal: your current branch 'master' does not have any commits yet\n") })
        }.message shouldContain "does not have any commits yet"
        shouldThrow<Unreadable> { readHistory("/p", StandIn { throw Unstartable("No such file or directory: git") }) }.message shouldContain "git cannot be started"
    }

    test("a record that is no commit is the history not read") {
        shouldThrow<Unreadable> { history("not a commit\nx\ny\n".encodeToByteArray()) }.message shouldContain "not a commit"
    }
})
