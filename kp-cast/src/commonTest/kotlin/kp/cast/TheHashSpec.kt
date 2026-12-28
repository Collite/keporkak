package kp.cast

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain

/**
 * The hash and the sections (KT-a S2.1 T1; kt/contracts.md §4; the list's flag 8): SHA-256 of the text as UTF-8 after
 * its five rules, the first 12 hex digits; a section `path#id` from its heading to the line before the next `## `; a
 * code block read as Markdown reads it.
 */
class TheHashSpec : FunSpec({
    val text = "# Design\nPlan.\n"

    test("the reference text of the spike gives its reference digest") {
        hash(text) shouldBe "ee9b1f578441"
    }

    test("each rule of §4 alone leaves the hash as it was") {
        mapOf(
            "a byte-order mark" to "\uFEFF# Design\nPlan.\n",
            "CRLF" to "# Design\r\nPlan.\r\n",
            "CR" to "# Design\rPlan.\r",
            "blanks at a line's end" to "# Design  \nPlan. \n",
            "tabs there" to "# Design\t\nPlan.\t \t\n",
            "empty lines at the start" to "\n\n# Design\nPlan.\n",
            "at the end" to "# Design\nPlan.\n\n\n",
            "no LF at the end" to "# Design\nPlan.",
            "three LF at the end" to "# Design\nPlan.\n\n\n",
        ).forEach { (rule, written) -> withClue(rule) { hash(written) shouldBe "ee9b1f578441" } }
    }

    test("a changed word changes it; a changed front-matter field leaves the file's hash (it is the body's, S2.4)") {
        hash("# Design\nPlans.\n") shouldNotBe hash(text)
        hashOf("---\nstate: draft\n---\n$text") shouldBe hashOf("---\nstate: checked\n---\n$text")
    }

    val file = """
        ---
        type: plan
        ---
        # The plan
        ## 1. Phases {#plan}
        One phase.
        ### A part
        Its text.
        ## 2. Stages {#status}
        One stage.
    """.trimIndent() + "\n"

    test("path#id: from its heading to the line before the next '## '; the heading counts; a '### ' does not end it") {
        section(file, "plan") shouldBe "## 1. Phases {#plan}\nOne phase.\n### A part\nIts text."
        section(file, "status") shouldBe "## 2. Stages {#status}\nOne stage.\n"
        hashOf(file, "plan") shouldBe hash("## 1. Phases {#plan}\nOne phase.\n### A part\nIts text.\n")
        hashOf(file) shouldBe hash(file.substringAfter("type: plan\n---\n"))
    }

    test("a section's hash holds when another section changes, and when its own position in the file moves") {
        val plan = hashOf(file, "plan")
        hashOf(file.replace("One stage.", "Two stages."), "plan") shouldBe plan
        val moved = "---\ntype: plan\n---\n# The plan\n## 2. Stages {#status}\nOne stage.\n## 1. Phases {#plan}\nOne phase.\n### A part\nIts text.\n"
        hashOf(moved, "plan") shouldBe plan
        hashOf(moved, "status") shouldBe hashOf(file, "status")
    }

    test("an id that is not there, and one there twice, are errors (exit 2), each naming the id") {
        shouldThrow<Unreadable> { hashOf(file, "nowhere") }.message shouldContain "{#nowhere}"
        shouldThrow<Unreadable> { hashOf("## A {#twice}\n## B {#twice}\n", "twice") }.message shouldContain "{#twice}"
    }

    // KT-a S2.4 T1, Bora's ruling m-dsk-026252 (kt/contracts.md §4): a mark hashes an artefact's body, front matter
    // excluded, or one section's lines. The body is what the reader gives after the front matter; §4's five steps apply to it.
    val front = "---\ntype: design\nstate: draft\n---\n"

    test("S2.4: a file's hash is its body's — a front-matter field changed, added or taken out leaves it") {
        val drafted = hashOf("$front$text")
        drafted shouldBe "ee9b1f578441"
        hashOf("---\ntype: design\nstate: checked\n---\n$text") shouldBe drafted
        hashOf("---\ntype: design\nstate: draft\nrevised: today\n---\n$text") shouldBe drafted
        hashOf("---\ntype: design\n---\n$text") shouldBe drafted
    }

    test("S2.4: one word of the body changes a file's hash") {
        hashOf("$front# Design\nPlans.\n") shouldNotBe hashOf("$front$text")
    }

    test("S2.4: empty lines between the front matter and the body do not count") {
        hashOf("$front\n\n\n$text") shouldBe hashOf("$front$text")
        hashOf("---\r\ntype: design\r\n---\r\n\r\n# Design\r\nPlan.\r\n") shouldBe "ee9b1f578441"
    }

    test("S2.4: a byte-order mark before the front matter is dropped first: the file hashes as itself without the mark") {
        hashOf("\uFEFF$front$text") shouldBe hashOf("$front$text")
        hashOf("\uFEFF$front$text") shouldBe "ee9b1f578441"
    }

    test("S2.4: a file with no front matter hashes as before — all body; so does one whose first --- never closes (flag 3)") {
        hashOf(text) shouldBe "ee9b1f578441"
        hashOf(text) shouldBe hash(text)
        val open = "---\ntype: design\n# Design\nPlan.\n"
        hashOf(open) shouldBe hash(open)
    }

    test("S2.4: a first --- that closes over no mapping, or over YAML that cannot be read, is no front matter: all body") {
        val list = "---\n- a\n---\n$text"
        hashOf(list) shouldBe hash(list)
        val broken = "---\nkey: [open\n---\n$text"
        hashOf(broken) shouldBe hash(broken)
    }

    test("S2.4: a section's hash is what it was — it never held the front matter, and starts at its heading") {
        hashOf(file, "plan") shouldBe "f93eca134520"
        hashOf(file.replace("type: plan", "type: plan\nstate: checked"), "plan") shouldBe "f93eca134520"
        hashOf(file.replace("# The plan\n", "# The plan\nA line before.\n"), "plan") shouldBe "f93eca134520"
    }

    // Flag 8: a fence opens on a line that begins, after at most three blanks, with three or more backticks or tildes; it
    // closes only on a line of the same character, at least as long, with nothing after it but blanks; one never closed
    // runs to the file's end. A `## ` line inside a block is never a heading.
    fun headingsOf(body: String) = readBody(body).headings.map { it.text }

    test("flag 8: a tilde line inside a backtick block does not close it, nor a ## line inside it end a section") {
        headingsOf("## A {#a}\n```\n~~~\n## In\n```\n## B\n") shouldBe listOf("## A {#a}", "## B")
        headingsOf("## A {#a}\n~~~\n```\n## In\n~~~\n## B\n") shouldBe listOf("## A {#a}", "## B")
    }

    test("flag 8: a longer fence holds a shorter one, and a ## line inside it") {
        headingsOf("````\n```\n## In\n```\n## Still in\n````\n## Out\n") shouldBe listOf("## Out")
        headingsOf("```\n## In\n```` \n## Out\n") shouldBe listOf("## Out")
    }

    test("flag 8: a fence indented by three blanks opens a block, and by four does not") {
        headingsOf("   ```\n## In\n   ```\n## Out\n") shouldBe listOf("## Out")
        headingsOf("    ```\n## Heading\n    ```\n") shouldBe listOf("## Heading")
    }

    test("flag 8: a closing line with more after it than blanks does not close the block") {
        headingsOf("```\n## In\n``` kotlin\n## Still in\n```\n## Out\n") shouldBe listOf("## Out")
    }

    test("flag 8: a fence never closed runs to the file's end") {
        headingsOf("## A {#a}\n```\n## In\n## Also in\n") shouldBe listOf("## A {#a}")
        section("## A {#a}\nx\n~~~~\n## B {#b}\n", "a") shouldBe "## A {#a}\nx\n~~~~\n## B {#b}\n"
    }
})
