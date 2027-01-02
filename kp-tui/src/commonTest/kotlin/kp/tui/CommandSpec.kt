package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/** How `kp` is run on an office (`kb/contracts.md` §1; KB S1.2, flag 6). */
class CommandSpec : FunSpec({
    // The longest folder there is for it: macOS's, of the user's own; every user's is as long. `/run/user/1000` is Linux's.
    val mac = "/var/folders/lj/_pn831p566z6k_16hp38s5vm0000gn/T"
    val shared = listOf("ssh", "-T", "-o", "BatchMode=yes", "-o", "ServerAliveInterval=5", "-o", "ConnectTimeout=5", "-o", "ControlMaster=auto", "-o", "ControlPath=/run/user/1000/kp-ca501f18f423b4d1", "-o", "ControlPersist=60", "dsk")

    test("no word and a dot are this machine's own kp, its words as they are") {
        for (here in listOf("", ".")) withClue(here) {
            command(here, listOf("feed"), mac) shouldBe listOf("/usr/local/bin/kp", "feed")
            command(here, listOf("view", "item", "#4127"), mac) shouldBe listOf("/usr/local/bin/kp", "view", "item", "#4127")
            command(here, listOf("transcript", "coder-9", "--follow"), null) shouldBe listOf("/usr/local/bin/kp", "transcript", "coder-9", "--follow")
            command(here, listOf("view", "messages", "--match", "a b"), mac) shouldBe listOf("/usr/local/bin/kp", "view", "messages", "--match", "a b")
        }
    }

    test("any other word is a host of ssh's: no terminal, no question, an end when it is silent, one connection for all that is run there") {
        command("dsk", listOf("feed"), "/run/user/1000") shouldBe shared + listOf("kp", "feed")
        command("dsk", listOf("transcript", "coder-9", "--follow"), "/run/user/1000") shouldBe shared + listOf("kp", "transcript", "coder-9", "--follow")
    }

    test("a word that the office's shell would read as something else is quoted for it") {
        fun sent(word: String) = command("dsk", listOf("view", word), null)!!.last()
        sent("KP/P5/S5.9") shouldBe "KP/P5/S5.9"
        sent("m-dsk-012543") shouldBe "m-dsk-012543"
        sent("#4127") shouldBe "'#4127'"
        sent("a b") shouldBe "'a b'"
        sent("it's") shouldBe """'it'\''s'"""
        sent("") shouldBe "''"
        sent("\$(reboot)") shouldBe "'\$(reboot)'"
        sent("~") shouldBe "'~'"
        sent("čtyři") shouldBe "'čtyři'"
        sent("=ls") shouldBe "'=ls'"
        sent("a\\") shouldBe "'a\\'"
    }

    test("a word with a control character makes no command, on another machine or on this one") {
        for (word in listOf("a\u0000b", "\n", "a\rb", "\u001b[2J", "\u007f", "\u009b")) for (office in listOf("dsk", ".")) withClue(escaped(word)) {
            command(office, listOf("view", word), null) shouldBe null
        }
    }

    test("the control path is one for each word, and with what ssh adds to it for a moment it is within macOS's limit") {
        fun path(office: String, folder: String = mac) = command(office, listOf("feed"), folder)!!.single { it.startsWith("ControlPath=") }.removePrefix("ControlPath=")
        path("dsk") shouldNotBe path("hartland")
        path("dsk") shouldBe path("dsk")
        for (office in listOf("dsk", "x", "bora@a-very-long-name-of-a-machine.in-some-domain.example.com", "č".repeat(200))) withClue(office) {
            path(office).substringBeforeLast('/') shouldBe mac
            // ssh binds `<path>.<16 characters>` first and then gives it its name; the last byte of macOS's 104 is the end of the text.
            (path(office) + "." + "x".repeat(16)).encodeToByteArray().size shouldBeLessThan 104
        }
    }

    test("with no folder of his own, or one whose path is too long, every command has a connection of its own") {
        val alone = listOf("ssh", "-T", "-o", "BatchMode=yes", "-o", "ServerAliveInterval=5", "-o", "ConnectTimeout=5", "dsk", "kp", "feed")
        command("dsk", listOf("feed"), null) shouldBe alone
        command("dsk", listOf("feed"), "/" + "x".repeat(66)) shouldBe alone
        command("dsk", listOf("feed"), "/" + "x".repeat(65)) shouldNotBe alone
    }
})
