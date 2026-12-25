package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The fixture cast (KT-a S1.1 T7): one small cast that keeps every form and every rule — two personalities, one with a
 * type of its own; a craft that makes two types; a lens; two resources; two tones; three types, one requiring another; a
 * title with an unwritten craft; the markers file. The specs run on the JVM in the module's folder.
 */
class TheFixtureCastSpec : FunSpec({
    test("cast-check over the fixture cast exits 0 and prints no line") {
        entry(listOf("cast-check", "--cast", "src/commonTest/fixtures/cast"), disk) { null } shouldBe Ran(emptyList(), 0)
    }

    test("with -v it prints one ok line for each of its thirteen files: sixteen but the three templates") {
        val ran = entry(listOf("cast-check", "--cast", "src/commonTest/fixtures/cast", "-v"), disk) { null }
        ran.exit shouldBe 0
        ran.printed.size shouldBe 13
        ran.printed.first() shouldBe "src/commonTest/fixtures/cast/crafts/planning/CRAFT.md: ok: the craft 'planning' holds"
    }
})
