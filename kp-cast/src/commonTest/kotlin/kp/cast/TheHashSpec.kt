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

    test("a changed word changes it; a changed front-matter field changes the file's hash (it is the file's text)") {
        hash("# Design\nPlans.\n") shouldNotBe hash(text)
        hash("---\nstate: draft\n---\n$text") shouldNotBe hash("---\nstate: checked\n---\n$text")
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
        hashOf(file) shouldBe hash(file)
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
