package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.8 T2 (D-449; architecture.md §10.1): the commit a scope's settings are read at is the one its last settings write made, which
 * the log names — the `ok` of the operation `settings.write`, with its scope and its commit. A failed write names none, and neither does
 * a commit of the project the office made for anything else. The start reads the same pairs before it folds ([settingsWritten]).
 */
class TheFoldOfSettingsSpec : StringSpec({
    val lines = log(
        """{"event":"op","op":"settings.write","phase":"requested","cause":"m-panda-000001","with":{"gauge":"stops","position":"careful","scope":"company"}}""",
        """{"event":"op","op":"settings.write","phase":"ok","cause":"m-panda-000001","result":{"scope":"company","commit":"aaaa1111","pushed":true}}""",
        """{"event":"op","op":"settings.write","phase":"ok","cause":"m-panda-000002","result":{"scope":"project","commit":"bbbb2222","pushed":false,"reason":"the push was refused"}}""",
        """{"event":"op","op":"settings.write","phase":"failed","cause":"m-panda-000003","reason":"the company's settings would not load"}""",
        """{"event":"op","op":"project.commit_push","phase":"ok","cause":"m-panda-000004","result":{"sha":"cccc3333"}}""",
        """{"event":"op","op":"settings.write","phase":"ok","cause":"m-panda-000005","result":{"scope":"company","commit":"dddd4444","pushed":true}}""",
    )

    "each scope's last settings write names its commit; a failed write and another commit name none" {
        folded(lines).settings shouldBe mapOf("company" to "dddd4444", "project" to "bbbb2222")
        folded(lines.take(4)).settings shouldBe mapOf("company" to "aaaa1111", "project" to "bbbb2222")
    }

    "the start reads the same pairs from the lines before it folds them" {
        settingsWritten(lines) shouldBe folded(lines).settings
        settingsWritten(emptyList()) shouldBe emptyMap()
    }
})
