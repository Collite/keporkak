package kp.model

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * Compiles [source] as part of [module] in [fixture]. Outside the engine the module is given the engine and the rules
 * (a `Decision`'s constructor names `kp.rules.MessageClass`), so that a call can fail only on what it may reach.
 */
private fun constructorProbe(module: String, language: String, source: String, fixture: File = engineFixture()): CommandResult {
    val folder = File(fixture, "build/probes/$module-$language").apply { mkdirs() }
    File(folder, if (language == "java") "Counterfeit.java" else "Counterfeit.kt").writeText(source)
    val init = File(folder, "probe.init.gradle")
    val addDependency = if (module == "kp-engine") "" else
        "p.dependencies.add('implementation', rootProject.project(':kp-engine')); p.dependencies.add('implementation', rootProject.project(':kp-rules'))"
    val sourceSet = if (language == "java") "p.sourceSets.main.java" else "p.kotlin.sourceSets.main.kotlin"
    init.writeText("gradle.projectsEvaluated { def p = rootProject.project(':$module'); $addDependency; $sourceSet.srcDir('${folder.path}') }")
    return runCommand(listOf("./gradlew", "--console=plain", "--max-workers=1", "-I", init.path, ":$module:compile${if (language == "java") "Java" else "Kotlin"}"), fixture)
}
/** Adds [notation] to the engine's [configuration] in the fixture build and runs the engine's dependency fence. */
private fun engineFence(configuration: String, notation: String): CommandResult {
    val fixture = engineFixture()
    val init = File(fixture, "build/probes/fence-$configuration.init.gradle").apply { parentFile.mkdirs() }
    init.writeText("gradle.projectsEvaluated { rootProject.project(':kp-engine').dependencies.add('$configuration', '$notation') }")
    return runCommand(listOf("./gradlew", "--console=plain", "--max-workers=1", "-I", init.path, ":kp-engine:checkEngineDependencies"), fixture)
}
/**
 * The parameters of `Decision`'s primary constructor in [fixture]'s source, each as its declared type, in order (S6.5 T4):
 * the counterfeit takes their number and kinds from the class itself, so that the next field does not turn it red.
 */
private fun decisionParameters(fixture: File): List<String> {
    val source = File(fixture, "kp-engine/src/main/kotlin/kp/engine/Decision.kt").readText()
        .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
    val start = Regex("""class Decision (?:private )?constructor\(""").find(source) ?: error("Decision.kt: no primary constructor")
    var depth = 1
    var end = start.range.last + 1
    while (depth > 0) when (source[end++]) { '(' -> depth++; ')' -> depth-- }
    val parameters = mutableListOf<String>()
    var level = 0
    val current = StringBuilder()
    for (char in source.substring(start.range.last + 1, end - 1)) {
        if (char == ',' && level == 0) { parameters += current.toString(); current.clear(); continue }
        if (char in "<(") level++ else if (char in ">)") level--
        current.append(char)
    }
    parameters += current.toString()
    return parameters.map { it.trim() }.filter { it.isNotEmpty() }.map { parameter ->
        Regex("""^val\s+\w+\s*:\s*(.+?)\s*(=.*)?$""", RegexOption.DOT_MATCHES_ALL).find(parameter)?.groupValues?.get(1)
            ?: error("Decision.kt: a constructor parameter the probe cannot read: $parameter")
    }
}

/** A well-typed value of [type] for a counterfeit in [language]: null where the type allows it, else an empty or false one. */
private fun probeValue(type: String, language: String): String {
    val java = language == "java"
    return when {
        type.endsWith("?") -> "null"
        type.startsWith("List<") -> if (java) "java.util.List.of()" else "emptyList()"
        type.startsWith("Map<") -> if (java) "java.util.Map.of()" else "emptyMap()"
        type == "Boolean" -> "false"
        type == "Long" -> "0L"
        type == "Int" -> "0"
        type == "String" -> "\"\""
        type == "Outcome" -> "kp.engine.Outcome.NOTHING"
        else -> error("Decision's constructor takes a $type the probe has no value of: give it one here")
    }
}

/**
 * A call of `Decision`'s primary constructor with every argument it takes, well typed: the one thing that can stop it
 * compiling is that the constructor is private. A call with fewer arguments would not compile whatever the visibility
 * (in Java, which has no default arguments: the Java probes went red when S5.6 gave the class its fifteenth field).
 */
private fun counterfeit(language: String, fixture: File = engineFixture()): String {
    val arguments = decisionParameters(fixture).joinToString(", ") { probeValue(it, language) }
    return if (language == "java") "package probe; public class Counterfeit { public Object make() { return new kp.engine.Decision($arguments); } }"
    else "package probe; fun counterfeit() = kp.engine.Decision($arguments)"
}

/** The compiler refused the counterfeit's call because `Decision`'s constructor is private — and for no other reason. */
private fun refusedAsPrivate(result: CommandResult, language: String): Boolean = result.output.contains(
    if (language == "java") Regex("""Counterfeit\.java:1: error: Decision\([^)]*\) has private access in Decision""")
    else Regex("""e: \S*Counterfeit\.kt:1:\d+ Cannot access 'constructor\([^']*\): Decision': it is private in 'kp\.engine\.Decision'"""))

/** The bytecode fence stopped the counterfeit, so it compiled: the call is well typed and the constructor reachable. */
private fun stoppedByTheBytecodeFence(result: CommandResult): Boolean =
    result.output.contains(Regex("""Decision construction outside kp-engine is forbidden: kp-log: \S*Counterfeit(Kt)?\.class references kp/engine/Decision\."<init>""""))

/** The fixture build with `Decision`'s primary constructor public: what the probes must not accept. */
private val publicConstructor: File by lazy {
    engineFixtureWith("public-constructor", "kp-engine/src/main/kotlin/kp/engine/Decision.kt", "class Decision private constructor(", "class Decision constructor(")
}

class EngineBoundarySpec : StringSpec({
    "the engine's tests may carry the test framework" {
        val result = engineFence("testImplementation", "io.kotest:kotest-assertions-core:6.2.6")
        result.exitCode shouldBe 0
    }
    "a test dependency outside the test framework fails the engine fence" {
        val result = engineFence("testImplementation", "org.example:forbidden:1.0")
        result.exitCode shouldBe 1
        result.output.contains("kp-engine dependency is forbidden: org.example:forbidden") shouldBe true
    }
    "the test framework on the engine's production classpath fails the engine fence" {
        val result = engineFence("implementation", "io.kotest:kotest-runner-junit5:6.2.6")
        result.exitCode shouldBe 1
        result.output.contains("kp-engine dependency is forbidden: io.kotest:kotest-runner-junit5") shouldBe true
    }
    "a Kotlin module outside the engine cannot construct a decision, though it can read one" {
        val reads = constructorProbe("kp-log", "kotlin", "package probe; fun reads(decision: kp.engine.Decision) = decision.outcome")
        val result = constructorProbe("kp-log", "kotlin", counterfeit("kotlin"))
        reads.exitCode shouldBe 0
        result.exitCode shouldBe 1
        withClue(result.output) { refusedAsPrivate(result, "kotlin") shouldBe true }
    }
    "a Java module outside the engine cannot construct a decision, though it can read one" {
        val reads = constructorProbe("kp-log", "java", "package probe; public class Counterfeit { public Object reads(kp.engine.Decision decision) { return decision.getOutcome(); } }")
        val result = constructorProbe("kp-log", "java", counterfeit("java"))
        reads.exitCode shouldBe 0
        result.exitCode shouldBe 1
        withClue(result.output) { refusedAsPrivate(result, "java") shouldBe true }
    }
    "with Decision's constructor made public, the Kotlin probe goes red: the same call compiles and only the bytecode fence stops it" {
        val result = constructorProbe("kp-log", "kotlin", counterfeit("kotlin", publicConstructor), publicConstructor)
        withClue(result.output) {
            refusedAsPrivate(result, "kotlin") shouldBe false
            stoppedByTheBytecodeFence(result) shouldBe true
        }
    }
    "with Decision's constructor made public, the Java probe goes red: the same call compiles and only the bytecode fence stops it" {
        val result = constructorProbe("kp-log", "java", counterfeit("java", publicConstructor), publicConstructor)
        withClue(result.output) {
            refusedAsPrivate(result, "java") shouldBe false
            stoppedByTheBytecodeFence(result) shouldBe true
        }
    }
    "the probes' inputs: a change to the engine's sources, its build file or the construction check runs kp-model's tests again" {
        val fixture = engineFixture()
        val init = File(fixture, "build/probes/inputs.init.gradle").apply { parentFile.mkdirs() }
        init.writeText("gradle.projectsEvaluated { def p = rootProject.project(':kp-model'); p.tasks.register('printTestInputs') { " +
            "doLast { p.tasks.named('test').get().inputs.files.files.each { println('INPUT ' + it.path) } } } }")
        val result = runCommand(listOf("./gradlew", "--console=plain", "--max-workers=1", "-q", "-I", init.path, ":kp-model:printTestInputs"), fixture)
        val inputs = result.output.lines().filter { it.startsWith("INPUT ") }.map { it.removePrefix("INPUT ") }
        result.exitCode shouldBe 0
        inputs.contains(File(fixture, "kp-engine/src/main/kotlin/kp/engine/Decision.kt").path) shouldBe true
        inputs.contains(File(fixture, "kp-engine/build.gradle.kts").path) shouldBe true
        inputs.contains(File(fixture, "build-support/check_decision_construction.py").path) shouldBe true
    }
    "a Java module outside the engine cannot call the decision factory" {
        val result = constructorProbe("kp-log", "java", "package probe; public class Counterfeit { public Object make() { return kp.engine.Decision.Companion.create(); } }")
        result.exitCode shouldBe 1
        result.output.contains("Decision construction outside kp-engine is forbidden") shouldBe true
    }
    "suppressing Kotlin visibility cannot bypass the decision construction fence" {
        val source = "@file:Suppress(\"INVISIBLE_MEMBER\", \"INVISIBLE_REFERENCE\")\npackage probe; fun counterfeit() = kp.engine.Decision.create()"
        val result = constructorProbe("kp-log", "kotlin", source)
        result.exitCode shouldBe 1
        result.output.contains("Decision construction outside kp-engine is forbidden") shouldBe true
    }
    "the engine itself can construct a decision" {
        val result = constructorProbe("kp-engine", "kotlin", "package kp.engine; fun decisionInside() = Decision.create()")
        result.exitCode shouldBe 0
    }
    "an unapproved project dependency also fails the engine fence" {
        val fixture = engineFixture()
        val init = File(fixture, "build/probes/project.init.gradle").apply { parentFile.mkdirs() }
        init.writeText("gradle.projectsEvaluated { rootProject.project(':kp-engine').dependencies.add('implementation', rootProject.project(':kp-log')) }")
        val result = runCommand(listOf("./gradlew", "--console=plain", "--max-workers=1", "-I", init.path, ":kp-engine:checkEngineDependencies"), fixture)
        result.exitCode shouldBe 1
        result.output.contains("kp-engine dependency is forbidden: :kp-log") shouldBe true
    }
})
