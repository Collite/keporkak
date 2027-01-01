package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.readText

/**
 * KP/P5/S5.7 T11 — the Admin's words: the page of his hands (`docs/wow/95-the-admins-hands.md`), `office/README.md` §28 and `kp help`
 * agree — each hand's command, as he types it, is in all three; the page says when to use `restart` and when `swap-back`.
 */
class TheAdminsHandsAgreeSpec : StringSpec({
    val hands = listOf("sudo kp tell --wait", "sudo kp as <role> <kind>", "kp log", "sudo kp stop", "sudo kp start", "sudo kp restart", "sudo kp swap-back")
    /** The help's form of each, as `kp help` writes its first words. */
    val helped = listOf("sudo kp tell [--wait] <seat> <text…>", "sudo kp as <role> <kind>", "kp log [--stage <stage>]", "sudo kp stop", "sudo kp start",
        "sudo kp restart [--now]", "sudo kp swap-back")

    "each hand is on the page, in the README's section and in kp help" {
        val page = checkout.resolve("docs/wow/95-the-admins-hands.md").readText()
        val readme = checkout.resolve("office/README.md").readText().substringAfter("## 28. The hands in `kp`")
        hands.filter { it.removePrefix("sudo ").let { hand -> hand !in page && hand.replace(" --wait", "") !in page } } shouldBe emptyList()
        hands.filter { it !in readme } shouldBe emptyList()
        TestOffice().use { office ->
            val help = office.kp("help").text.lines().map { it.trim() }
            helped.filter { form -> help.none { it.startsWith(form) } } shouldBe emptyList()
        }
    }

    "the page says when to use restart and when swap-back, and that neither is tried on a live office by a seat" {
        val page = checkout.resolve("docs/wow/95-the-admins-hands.md").readText()
        listOf("HA-5 Restart, and when.", "HA-6 Swap back, and when.", "Use it when the daemon is wrong but its install is right",
            "Use it when the new daemon itself is wrong", "Nothing of these is\ntried on a live office by a seat").filter { it !in page } shouldBe emptyList()
        (1..6).map { "HA-$it " }.let { ids -> page.lines().filter { line -> ids.any { it in line } }.size shouldBe 6 }
        listOf("HA-1", "HA-6").let { page.split(Regex("\\s+")).filter { word -> it.any { id -> word.startsWith("**$id") } } }.size shouldBe 2
    }
})
