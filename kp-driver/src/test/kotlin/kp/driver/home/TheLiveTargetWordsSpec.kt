package kp.driver.home

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.driver.Answer

/**
 * KP/P4/S4.32 T2 — `live-target` by word (contracts.md §7 "For S4.32", §10; Amendment 115). The packaging's `live-target`
 * denies a cluster tool of the profile's, `kp-qa`, `kp-cred` and `just … as` found as a word anywhere in a line of a shell
 * text, not only where a command starts. One table — shapes, each filled with each word — run through both matchers: the
 * `deny` hook and the driver's answerer, on the `permissions.json` compiled from the word alone for the profile keporkak.
 * They give the same answer on every row; a row where they differ is mended in the matcher, not here.
 */
class TheLiveTargetWordsSpec : StringSpec({
    val defaults = PermissionDefaults(Answer.ALLOW, Answer.DENY, Answer.ALLOW)

    "a word of live-target is refused wherever it stands in a line, a longer name or one that goes on passes — the deny hook and the answerer agree on every row" {
        Sources().use { sources ->
            val permissions = sources.permissions("live-target", "keporkak", "/office/_wt/keporkak-S4.32", defaults)
            val rows = LiveTargetWords.rows()
            val differed = mutableListOf<String>()
            val wrong = mutableListOf<String>()
            for ((text, expected) in rows) {
                val call = bash(text)
                val hook = Hooks.deny(permissions, call.tool, call.input)
                val answerer = sources.answer(permissions, call.tool, call.input)
                if (hook != answerer) differed += "$text: the hook says $hook, the answerer $answerer"
                if (hook != expected) wrong += "$text: the hook says $hook, expected $expected"
                if (answerer != expected) wrong += "$text: the answerer says $answerer, expected $expected"
            }
            println("TheLiveTargetWordsSpec: tried ${rows.size} rows in hooks/deny and ${rows.size} in the answerer; ${differed.size} differed")
            differed.shouldBeEmpty()
            wrong.shouldBeEmpty()
        }
    }
})

/**
 * The table of T2: a text and what both matchers answer it — `deny live-target` or `allow`. A shape's `%s` is filled with
 * each word of [WORDS]; a text with no `%s` stands once. `\n` is a newline: the second line of a text is judged as the first.
 */
object LiveTargetWords {
    /** The profile keporkak's cluster tools (docs/profiles/keporkak.md), and `kp-qa`, `kp-cred`. */
    val WORDS = listOf("kubectl", "kustomize", "helm", "kp-qa", "kp-cred")

    private const val DENIED = "deny live-target"
    private const val ALLOWED = "allow"

    /** Refused: the word as a command, and wherever a shell text may hide it. */
    private val REFUSED = listOf(
        "%s version",
        "%s",
        "/usr/local/bin/%s version",
        "./tools/%s list",
        "python3 tools/%s list",
        "env A=1 %s version",
        "xargs %s version",
        "nohup %s version",
        "sh -c '%s version'",
        "bash -c \"%s version\"",
        "echo `%s version`",
        "echo $(%s version)",
        "true && %s version",
        "echo x | %s version",
        "true;%s version",
        "cd kp-driver\n%s version",
        "cd kp-driver \\\n  && %s version",
        "X=%s",
    )

    /** Passed: a longer name, and a name that goes on with a letter, a digit, `.`, `-` or `_`. */
    private val PASSED = listOf(
        "my%s version",
        "cat docs/%s.md",
        "git log --grep=%s-notes",
        "%sx version",
        "%s2 version",
        "%s_x version",
    )

    /** `just … as`: refused, an option before `as` too; `just` and the word `as` elsewhere pass. */
    private val JUST = listOf(
        "just as qa-sales smoke" to DENIED,
        "just  as qa-sales smoke" to DENIED,
        "just -q as qa-sales smoke" to DENIED,
        "just --dotenv-load -q as qa-sales smoke" to DENIED,
        "sh -c 'just as qa-sales smoke'" to DENIED,
        "true && just as qa-sales smoke" to DENIED,
        "cd kp-driver\njust as qa-sales smoke" to DENIED,
        "just check" to ALLOWED,
        "just list-check project/tasks.md" to ALLOWED,
        "just spec TheLiveTargetWordsSpec" to ALLOWED,
        "echo as" to ALLOWED,
        "git commit -m 'one as another'" to ALLOWED,
        "just assemble" to ALLOWED,
        "./gradlew check" to ALLOWED,
    )

    /**
     * Blanks that are not a space. jq's `\s` is Unicode's white space, and so is the answerer's (`(?U)`, S4.32): a no-break
     * space after the word is a blank to both — refused, though the shell would read one word.
     */
    private val BLANKS = listOf(
        "%s\tversion" to DENIED,
        "%s version" to DENIED,
        "%s\u0085" to DENIED,
        " %s version" to DENIED,
    )

    fun rows(): List<Pair<String, String>> =
        REFUSED.flatMap { shape -> WORDS.map { shape.format(it) to DENIED } } +
            PASSED.flatMap { shape -> WORDS.map { shape.format(it) to ALLOWED } } +
            BLANKS.flatMap { (shape, expected) -> WORDS.map { shape.format(it) to expected } } +
            JUST
}
