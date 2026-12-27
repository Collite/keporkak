package kp.cli

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The one request line (contracts.md §6; KP S5.15 T3), byte for byte as `scripts/kp` writes it with Python's `json.dumps`:
 * the cases here are what Python printed for the same words.
 */
class TheRequestSpec : FunSpec({
    val nowhere = { error("the folder is asked only for kp check") }

    test("no word is help") {
        request(emptyList(), nowhere, tty = false) shouldBe """{"v": 1, "cmd": "help", "args": [], "tty": false}"""
    }

    test("a command with words: the words are its args, as they were typed") {
        request(listOf("rule", "4127", "cleared", "seat=reviewer-5", "a reason"), nowhere, tty = false) shouldBe
            """{"v": 1, "cmd": "rule", "args": ["4127", "cleared", "seat=reviewer-5", "a reason"], "tty": false}"""
    }

    test("tty is the output's: true when it is a terminal") {
        request(listOf("status"), nowhere, tty = true) shouldBe """{"v": 1, "cmd": "status", "args": [], "tty": true}"""
    }

    test("check makes a relative path absolute against the caller's folder; an option it leaves as it is") {
        request(listOf("check", "mail/KP/_hand/p0.jsonl", "--quiet", "/abs/log.jsonl"), { "/home/bora/project" }, tty = false) shouldBe
            """{"v": 1, "cmd": "check", "args": ["/home/bora/project/mail/KP/_hand/p0.jsonl", "--quiet", "/abs/log.jsonl"], "tty": false}"""
    }

    test("only check's paths are made absolute") {
        request(listOf("show", "mail/x"), nowhere, tty = false) shouldBe """{"v": 1, "cmd": "show", "args": ["mail/x"], "tty": false}"""
    }

    test("a path is made absolute as Python's os.path.abspath makes it") {
        absolute("../b/./c//d/..", "/home/bora") shouldBe "/home/b/c"
        absolute("x", "/") shouldBe "/x"
        absolute("..", "/") shouldBe "/"
        absolute("", "/home/bora") shouldBe "/home/bora"
        absolute("//net/x/../y", "/") shouldBe "//net/y"
        absolute("///a", "/") shouldBe "/a"
    }

    test("a character past ASCII, a quote, a backslash and a control character are escaped as Python escapes them") {
        // Python's line, with each backslash written as `\\`.
        request(listOf("decline", "5", "nicht für \"dich\" \\ \t\u0001 \u007f 🐋"), nowhere, tty = false) shouldBe
            "{\"v\": 1, \"cmd\": \"decline\", \"args\": [\"5\", \"nicht f\\u00fcr \\\"dich\\\" \\\\ \\t\\u0001 \\u007f \\ud83d\\udc0b\"], \"tty\": false}"
    }
})
