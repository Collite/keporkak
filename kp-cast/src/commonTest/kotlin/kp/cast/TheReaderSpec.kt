package kp.cast

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** The reader below the forms (KT-a S1.1 T3): YAML to plain values, what it refuses, headings and code spans. */
class TheReaderSpec : FunSpec({
    test("YAML is read to plain values in the order written, a quoted scalar to its text") {
        readYaml("b: [x, 'true']\na: {c: 2026-12-21}\nd:\n") shouldBe Tree.Mapping(mapOf(
            "b" to Tree.Sequence(listOf(Tree.Scalar("x"), Tree.Scalar("true"))),
            "a" to Tree.Mapping(mapOf("c" to Tree.Scalar("2026-12-21"))),
            "d" to Tree.Null,
        ))
    }

    test("an anchor, an alias, a key written twice and an explicit tag cannot be read") {
        shouldThrow<Unreadable> { readYaml("a: &x 1\nb: *x\n") }.message shouldContain "anchor"
        shouldThrow<Unreadable> { readYaml("a: 1\na: 2\n") }.message shouldContain "key 'a' is written twice"
        shouldThrow<Unreadable> { readYaml("a: !!str 1\n") }.message shouldContain "tag"
        shouldThrow<Unreadable> { readYaml("a: [1\n") }
    }

    test("front matter that is no YAML cannot be read; front matter that is empty or a scalar is none") {
        shouldThrow<Unreadable> { frontMatter("---\na: [1\n---\nbody") }
        frontMatter("---\n---\nbody").front shouldBe null
        frontMatter("---\njust words\n---\nbody").front shouldBe null
    }

    test("headings are the lines that begin with '## ' outside fenced blocks of backticks or tildes; code spans likewise") {
        val body = "# Title\n## One  \n~~~\n## Not\n`x`\n~~~\n### Three\n## Two\nsay `y` and `z`\n"
        headings(body) shouldBe listOf("## One", "## Two")
        codeSpans(body) shouldBe listOf("y", "z")
    }
})
