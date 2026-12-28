package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * One reading of a body (KT-a S1.3 T3; kt/contracts.md §4): its lines with their numbers in the file and whether each is
 * code, its `## ` headings outside code with the id of `{#id}`, and each section's lines. `artefact-check` reads it here,
 * S2.1's hash will.
 */
class TheBodySpec : FunSpec({
    val body = "# Title\n## One {#one}\ntext  \n```kotlin\n## Not {#not}\n```\n## Two\n~~~\n## Not either\n~~~\nmore\n## Three {#three}\nlast"

    test("each line has its number in the file and says whether it is code: a fence's line, or one between fences") {
        val read = readBody(body, first = 5)
        read.lines.map { it.number } shouldBe (5..17).toList()
        read.lines.filter { it.code }.map { it.number } shouldBe listOf(8, 9, 10, 12, 13, 14)
    }

    test("the headings are the lines outside code that begin '## ', with the id of {#id} at their end and their title without it") {
        readBody(body).headings shouldBe listOf(
            Heading(2, "## One {#one}", "one"),
            Heading(7, "## Two", null),
            Heading(12, "## Three {#three}", "three"),
        )
        readBody(body).headings.map { it.title } shouldBe listOf("## One", "## Two", "## Three")
    }

    test("a section runs from its heading to the line before the next heading outside code, or to the end") {
        val read = readBody(body)
        read.sections("one") shouldBe listOf(2..6)
        read.sections("three") shouldBe listOf(12..13)
        read.sections("not") shouldBe emptyList()
        readBody("## A {#a}\nx\n## B {#a}\n").sections("a") shouldBe listOf(1..2, 3..4)
    }

    test("a fence opens by backticks or by tildes, and closes only by its own character (S2.1, flag 8)") {
        readBody("```\n## In\n```\n## Out\n").headings.map { it.text } shouldBe listOf("## Out")
        readBody("~~~\n## In\n~~~\n## Out\n").headings.map { it.text } shouldBe listOf("## Out")
        readBody("```\n## In\n~~~\n## Still in\n").headings.map { it.text } shouldBe emptyList()
    }

    test("front matter's lines are counted: the body begins on the line after the closing ---") {
        frontMatter("---\na: 1\nb: 2\n---\nfirst").bodyLine shouldBe 5
        frontMatter("no front matter").bodyLine shouldBe 1
    }

    test("one CR at each line's end is dropped before front matter is looked for, for a cast's file too (flag 6)") {
        val split = frontMatter("---\r\nid: plan\r\n---\r\n## What it is\r\n")
        split.front shouldBe Tree.Mapping(mapOf("id" to Tree.Scalar("plan")))
        split.body shouldBe "## What it is\n"
        frontMatter("no front matter\r\nat all\r\n").body shouldBe "no front matter\nat all\n"
    }
    // S3.2 flag 7 (Collite/keporkak#243; CommonMark): a backtick fence's info string holds no backtick, or it opens no fence.
    test("a line of backticks whose info string holds a backtick opens no fence; a tilde fence's may hold one") {
        readBody("```a`b\n## Out\n```\n").headings.map { it.text } shouldBe listOf("## Out")
        readBody("``` kotlin `x`\n## Out too\n").lines.map { it.code } shouldBe listOf(false, false, false)
        readBody("~~~a`b\n## In\n~~~\n## Out\n").headings.map { it.text } shouldBe listOf("## Out")
        blocks(readBody("```a`b\nx\n```\ny\n```\n").lines) shouldBe listOf(Block("", 3, "y"))
    }
})
